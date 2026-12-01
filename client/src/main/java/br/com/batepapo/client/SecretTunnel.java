package br.com.batepapo.client;

import br.com.batepapo.protocol.Attachment;
import br.com.batepapo.protocol.Protocol;
import org.bouncycastle.tls.*;
import org.bouncycastle.tls.crypto.impl.bc.BcTlsCrypto;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Vector;
import java.util.function.Consumer;

/** TLS runs between the two app instances, with the relay transporting its records verbatim. */
final class SecretTunnel {
    private static final int MAX_TEXT_BYTES = 8000; // Protocol permits 2000 Unicode code points.
    static final int MAX_MEDIA_CHUNK = 8000;
    private static final int MEDIA_FLAG = 0x8000;
    private static final int MAX_MEDIA_HEADER = 4 + 120 * 4;
    private final TlsProtocol tls;
    private final boolean mediaAllowed;
    private int nextLength;
    private boolean nextMedia;
    private String mediaName;
    private byte[] mediaBytes;
    private int mediaOffset;

    SecretTunnel(boolean host, String room, byte[] invitationKey) throws IOException {
        this(host, room, invitationKey, false);
    }

    SecretTunnel(boolean host, String room, byte[] invitationKey, boolean mediaAllowed) throws IOException {
        this.mediaAllowed = mediaAllowed;
        var crypto = new BcTlsCrypto(new SecureRandom());
        byte[] identity = ("wavecove/secret/v1/" + room).getBytes(StandardCharsets.US_ASCII);
        var psk = new BasicTlsPSKExternal(identity, crypto.createSecret(invitationKey));
        if (host) {
            var server = new TlsServerProtocol();
            server.accept(new AbstractTlsServer(crypto) {
                @Override protected ProtocolVersion[] getSupportedVersions() { return ProtocolVersion.TLSv13.only(); }
                @Override protected int[] getSupportedCipherSuites() { return new int[]{CipherSuite.TLS_AES_128_GCM_SHA256}; }
                @Override public int[] getSupportedGroups() { return new int[]{NamedGroup.x25519}; }
                @Override public TlsPSKExternal getExternalPSK(Vector identities) throws IOException {
                    if (!identities.contains(new PskIdentity(identity, 0))) throw authenticationFailure();
                    return psk;
                }
                @Override public TlsCredentials getCredentials() throws IOException { throw authenticationFailure(); }
            });
            tls = server;
        } else {
            var client = new TlsClientProtocol();
            client.connect(new AbstractTlsClient(crypto) {
                @Override protected ProtocolVersion[] getSupportedVersions() { return ProtocolVersion.TLSv13.only(); }
                @Override protected int[] getSupportedCipherSuites() { return new int[]{CipherSuite.TLS_AES_128_GCM_SHA256}; }
                @Override protected Vector<Integer> getSupportedGroups(Vector roles) { return new Vector<>(java.util.List.of(NamedGroup.x25519)); }
                @Override public short[] getPskKeyExchangeModes() { return new short[]{PskKeyExchangeMode.psk_dhe_ke}; }
                @Override public Vector<TlsPSKExternal> getExternalPSKs() { return new Vector<>(java.util.List.of(psk)); }
                @Override public void notifySelectedPSK(TlsPSK selected) throws IOException {
                    if (selected == null) throw authenticationFailure();
                }
                @Override public TlsAuthentication getAuthentication() throws IOException { throw authenticationFailure(); }
            });
            tls = client;
        }
    }

    private static TlsFatalAlert authenticationFailure() {
        return new TlsFatalAlert(AlertDescription.handshake_failure);
    }

    boolean connected() { return tls.isConnected(); }

    byte[] output() {
        byte[] bytes = new byte[tls.getAvailableOutputBytes()];
        tls.readOutput(bytes, 0, bytes.length);
        return bytes;
    }

    void receive(byte[] wire) throws IOException {
        tls.offerInput(wire);
        if (tls.isClosed()) throw new IOException("Conversa encerrada.");
    }

    /** Authenticate the length together with the text, independent of WebSocket or TLS boundaries. */
    void write(String text) throws IOException {
        byte[] utf8 = Protocol.validateText(text).getBytes(StandardCharsets.UTF_8);
        try {
            writeFrame(0, utf8, 0, utf8.length);
        } finally {
            Arrays.fill(utf8, (byte) 0);
        }
    }

    void startMedia(SecretMedia media) throws IOException {
        if (!mediaAllowed) throw new IllegalStateException("A sala ainda não aceita anexos.");
        byte[] name = media.name().getBytes(StandardCharsets.UTF_8);
        byte[] header = ByteBuffer.allocate(4 + name.length).putInt(media.data().length).put(name).array();
        try {
            writeFrame(MEDIA_FLAG, header, 0, header.length);
        } finally {
            Arrays.fill(header, (byte) 0);
            Arrays.fill(name, (byte) 0);
        }
    }

    void writeMediaChunk(byte[] data, int offset, int length) throws IOException {
        writeFrame(MEDIA_FLAG, data, offset, length);
    }

    private void writeFrame(int kind, byte[] bytes, int offset, int length) throws IOException {
        byte[] message = ByteBuffer.allocate(2 + length).putShort((short) (kind | length))
                .put(bytes, offset, length).array();
        try {
            tls.writeApplicationData(message, 0, message.length);
        } finally {
            Arrays.fill(message, (byte) 0);
        }
    }

    void readMessages(Consumer<String> messages) throws IOException {
        readMessages(messages, media -> media.clear());
    }

    void readMessages(Consumer<String> messages, Consumer<SecretMedia> attachments) throws IOException {
        while (tls.getAvailableInputBytes() > 0) {
            if (nextLength == 0) {
                if (tls.getAvailableInputBytes() < 2) return;
                byte[] header = new byte[2];
                tls.readInput(header, 0, header.length);
                int descriptor = Short.toUnsignedInt(ByteBuffer.wrap(header).getShort());
                nextMedia = (descriptor & MEDIA_FLAG) != 0;
                nextLength = descriptor & ~MEDIA_FLAG;
                int limit = nextMedia ? (mediaBytes == null ? MAX_MEDIA_HEADER : MAX_MEDIA_CHUNK) : MAX_TEXT_BYTES;
                if (nextLength == 0 || nextLength > limit || (nextMedia && !mediaAllowed)) {
                    throw new IOException("Tamanho inválido.");
                }
            }
            if (tls.getAvailableInputBytes() < nextLength) return;
            byte[] frame = new byte[nextLength];
            tls.readInput(frame, 0, frame.length);
            nextLength = 0;
            try {
                if (nextMedia) {
                    readMedia(frame, attachments);
                } else {
                    String decoded = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(frame)).toString();
                    messages.accept(Protocol.validateText(decoded));
                }
            } finally {
                Arrays.fill(frame, (byte) 0);
            }
        }
    }

    private void readMedia(byte[] frame, Consumer<SecretMedia> attachments) throws IOException {
        if (mediaBytes == null) {
            if (frame.length <= 4) throw new IOException("Anexo inválido.");
            var header = ByteBuffer.wrap(frame);
            long size = Integer.toUnsignedLong(header.getInt());
            String name = StandardCharsets.UTF_8.newDecoder().decode(header).toString();
            SecretMedia.validateSize(Attachment.forName(name), size);
            mediaBytes = new byte[(int) size];
            mediaName = name;
            return;
        }
        if (frame.length > mediaBytes.length - mediaOffset) throw new IOException("Anexo inválido.");
        System.arraycopy(frame, 0, mediaBytes, mediaOffset, frame.length);
        mediaOffset += frame.length;
        if (mediaOffset == mediaBytes.length) {
            byte[] data = mediaBytes;
            String name = mediaName;
            mediaBytes = null;
            mediaName = null;
            mediaOffset = 0;
            SecretMedia received;
            try {
                received = new SecretMedia(name, data);
            } catch (IllegalArgumentException invalid) {
                // The authenticated frame was valid. Discard only the unreadable file.
                Arrays.fill(data, (byte) 0);
                return;
            }
            attachments.accept(received);
        }
    }

    void clear() {
        if (mediaBytes != null) Arrays.fill(mediaBytes, (byte) 0);
        mediaBytes = null;
        mediaName = null;
        mediaOffset = 0;
    }
}
