package br.com.wavecove.client;

import br.com.wavecove.protocol.Protocol;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.net.http.WebSocketHandshakeException;
import java.nio.ByteBuffer;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/** A single-use anonymous room. Callers marshal listener notifications onto their UI thread. */
final class SecretSession implements AutoCloseable {
    interface Listener {
        void waiting();
        void ready();
        void message(String text);
        default void media(SecretMedia received) { received.clear(); }
        void ended(String reason);
    }
    private enum State { CONNECTING, WAITING, HANDSHAKE, READY, CLOSED }
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(90);
    private static final Duration HANDSHAKE_TIMEOUT = Duration.ofSeconds(20);
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(20)).build();
    private static final Base64.Encoder BASE64 = Base64.getUrlEncoder().withoutPadding();
    private static final Pattern INVITE = Pattern.compile("WC1\\.([a-f0-9]{32})\\.([A-Za-z0-9_-]{43})");
    private static final String UNAVAILABLE = "Sala indisponível. Confira o servidor e o convite.";
    private final String room;
    private final boolean host;
    private final byte[] key;
    private Listener listener;
    private String invite;
    private State state = State.CONNECTING;
    private WebSocket socket;
    private SecretTunnel tunnel;
    private CompletableFuture<Void> writes = CompletableFuture.completedFuture(null);
    private CompletableFuture<Void> mediaWrite;
    private SecretMedia outboundMedia;
    private int mediaOffset;
    private boolean mediaSupported;
    private int pendingWrites;
    private long receiveWindow = System.nanoTime();
    private int receivedInWindow;

    static SecretSession create(String serverAddress, Listener listener) {
        byte[] roomBytes = new byte[16], key = new byte[32];
        RANDOM.nextBytes(roomBytes);
        RANDOM.nextBytes(key);
        return new SecretSession(serverAddress, HexFormat.of().formatHex(roomBytes), key, true, listener);
    }

    static SecretSession join(String serverAddress, String invite, Listener listener) {
        if (invite == null || invite.length() > 256) throw invalidInvite();
        var match = INVITE.matcher(invite.strip());
        if (!match.matches()) throw invalidInvite();
        byte[] key = Base64.getUrlDecoder().decode(match.group(2));
        if (!BASE64.encodeToString(key).equals(match.group(2))) throw invalidInvite();
        return new SecretSession(serverAddress, match.group(1), key, false, listener);
    }

    private static IllegalArgumentException invalidInvite() {
        return new IllegalArgumentException("Cole o código de convite completo.");
    }

    private SecretSession(String address, String room, byte[] key, boolean host, Listener listener) {
        URI endpoint = Protocol.serverUri(address).resolve("/secret?media=1&leave=1");
        this.room = room;
        this.key = key;
        this.host = host;
        this.listener = Objects.requireNonNull(listener);
        invite = "WC1." + room + "." + BASE64.encodeToString(key);
        HTTP.newWebSocketBuilder().connectTimeout(CONNECT_TIMEOUT).buildAsync(endpoint, new SocketListener())
                .whenComplete((ws, failure) -> {
                    if (failure == null) return;
                    Throwable cause = failure instanceof java.util.concurrent.CompletionException ? failure.getCause() : failure;
                    if (cause instanceof WebSocketHandshakeException handshake && handshake.getResponse().statusCode() == 404) {
                        finish("Este servidor precisa ser atualizado para oferecer a Sala da Cachoeira.");
                    } else {
                        finish("Não foi possível abrir a sala. Confira a conexão e o endereço do servidor.");
                    }
                });
        timeout(State.CONNECTING, CONNECT_TIMEOUT);
    }

    synchronized String invite() { return invite; }
    synchronized boolean supportsMedia() { return state == State.READY && mediaSupported; }

    synchronized CompletableFuture<Void> send(String text) {
        if (state != State.READY) return CompletableFuture.failedFuture(new IllegalStateException("Aguarde a outra pessoa entrar."));
        if (mediaWrite != null) return CompletableFuture.failedFuture(new IllegalStateException("Aguarde o envio do anexo."));
        if (pendingWrites >= 32) return CompletableFuture.failedFuture(new IllegalStateException("Aguarde o envio das mensagens anteriores."));
        try {
            tunnel.write(text);
            return flush().copy();
        } catch (IllegalArgumentException invalid) {
            return CompletableFuture.failedFuture(invalid);
        } catch (IOException e) {
            finish("A conexão foi interrompida.");
            return CompletableFuture.failedFuture(e);
        }
    }

    synchronized CompletableFuture<Void> sendMedia(SecretMedia media) {
        Objects.requireNonNull(media);
        if (!supportsMedia()) return CompletableFuture.failedFuture(new IllegalStateException("A sala ainda não aceita anexos."));
        if (mediaWrite != null || pendingWrites >= 32) {
            return CompletableFuture.failedFuture(new IllegalStateException("Aguarde o término do envio atual."));
        }
        var result = new CompletableFuture<Void>();
        mediaWrite = result;
        outboundMedia = media;
        try {
            tunnel.startMedia(media);
            scheduleMediaChunk(flush());
        } catch (IOException error) {
            finish("A conexão foi interrompida durante o envio do anexo.");
        }
        return result.copy();
    }

    private void scheduleMediaChunk(CompletableFuture<Void> write) {
        // Each 8 kB chunk fits one relay frame. Pace its base64 overhead within the room budget.
        write.thenRunAsync(this::writeMediaChunk, CompletableFuture.delayedExecutor(24, TimeUnit.MILLISECONDS));
    }

    private synchronized void writeMediaChunk() {
        if (state != State.READY || outboundMedia == null) return;
        try {
            byte[] bytes = outboundMedia.data();
            int size = Math.min(SecretTunnel.MAX_MEDIA_CHUNK, bytes.length - mediaOffset);
            tunnel.writeMediaChunk(bytes, mediaOffset, size);
            mediaOffset += size;
            var write = flush();
            if (mediaOffset < bytes.length) {
                scheduleMediaChunk(write);
            } else {
                write.thenRun(this::mediaSent);
            }
        } catch (IOException error) {
            finish("A conexão foi interrompida durante o envio do anexo.");
        }
    }

    private synchronized void mediaSent() {
        if (mediaWrite == null) return;
        var result = mediaWrite;
        clearSend();
        result.complete(null);
    }

    private void clearSend() {
        outboundMedia = null;
        mediaOffset = 0;
        mediaWrite = null;
    }

    private CompletableFuture<Void> flush() {
        byte[] wire = tunnel.output();
        if (wire.length == 0) return writes;
        String data = "DATA." + BASE64.encodeToString(wire);
        WebSocket target = socket;
        pendingWrites++;
        writes = writes.thenCompose(ignored -> target.sendText(data, true)).thenAccept(ignored -> {});
        writes.whenComplete((ignored, error) -> {
            synchronized (SecretSession.this) {
                pendingWrites--;
                if (error != null) finish("A conexão foi interrompida.");
            }
        });
        return writes;
    }

    private void timeout(State expected, Duration duration) {
        CompletableFuture.delayedExecutor(duration.toSeconds(), TimeUnit.SECONDS).execute(() -> {
            synchronized (SecretSession.this) {
                if (state == expected) finish("Tempo de conexão esgotado. Abra uma nova sala.");
            }
        });
    }

    private synchronized void receive(String frame) {
        if (state == State.CLOSED) return;
        try {
            if (frame.equals("LEFT")) {
                finish("A outra pessoa saiu. Sala encerrada.");
                return;
            }
            if (host && state == State.CONNECTING && frame.equals("WAIT")) {
                state = State.WAITING;
                listener.waiting();
                return;
            }
            if ((state == State.CONNECTING || state == State.WAITING) && (frame.equals("READY") || frame.equals("READY.MEDIA"))) {
                mediaSupported = frame.equals("READY.MEDIA");
                state = State.HANDSHAKE;
                tunnel = new SecretTunnel(host, room, key, mediaSupported);
                Arrays.fill(key, (byte) 0);
                timeout(State.HANDSHAKE, HANDSHAKE_TIMEOUT);
                flush();
                return;
            }
            if (tunnel == null || !frame.startsWith("DATA.")) throw new IOException();
            tunnel.receive(Base64.getUrlDecoder().decode(frame.substring(5)));
            flush();
            if (state == State.HANDSHAKE && tunnel.connected()) {
                state = State.READY;
                listener.ready();
            }
            if (state == State.READY) tunnel.readMessages(this::dispatch, this::dispatchMedia);
        } catch (IOException | RuntimeException failure) {
            finish("Não foi possível autenticar a conversa. Crie um novo convite.");
        }
    }

    private void dispatch(String text) {
        if (admitMessage()) listener.message(text);
    }

    private void dispatchMedia(SecretMedia media) {
        if (admitMessage()) listener.media(media);
        else media.clear();
    }

    private boolean admitMessage() {
        if (state != State.READY) return false;
        long now = System.nanoTime();
        if (now - receiveWindow >= TimeUnit.SECONDS.toNanos(1)) {
            receiveWindow = now;
            receivedInWindow = 0;
        }
        if (++receivedInWindow > 32) {
            finish("A sala foi encerrada por excesso de mensagens.");
            return false;
        }
        return true;
    }

    private synchronized void finish(String reason) {
        if (state == State.CLOSED) return;
        state = State.CLOSED;
        if (socket != null) {
            if (reason == null) signalLeave(socket);
            else socket.abort();
        }
        socket = null;
        if (tunnel != null) tunnel.clear();
        tunnel = null;
        invite = null;
        Arrays.fill(key, (byte) 0);
        var transfer = mediaWrite;
        if (outboundMedia != null) outboundMedia.clear();
        clearSend();
        Listener previous = listener;
        listener = null;
        if (transfer != null) transfer.completeExceptionally(new IOException("O envio do anexo foi interrompido."));
        if (reason != null) previous.ended(reason);
    }

    private void signalLeave(WebSocket target) {
        // A TCP abort can go unnoticed by a proxy. Flush LEAVE after pending frames,
        // without blocking JavaFX. Keep the last window's JVM alive only for that write.
        var sent = writes.thenCompose(unused -> target.sendText("LEAVE", true))
                .thenCompose(ws -> ws.sendClose(WebSocket.NORMAL_CLOSURE, ""))
                .orTimeout(2, TimeUnit.SECONDS)
                .exceptionally(error -> { target.abort(); return null; });
        if (!sent.isDone()) Thread.ofPlatform().daemon(false).name("wavecove-room-exit").start(sent::join);
        CompletableFuture.delayedExecutor(3, TimeUnit.SECONDS).execute(() -> {
            if (!target.isInputClosed()) target.abort();
        });
    }

    @Override public void close() { finish(null); }

    private final class SocketListener implements WebSocket.Listener {
        private final StringBuilder fragments = new StringBuilder();
        @Override public void onOpen(WebSocket ws) {
            synchronized (SecretSession.this) {
                if (state == State.CLOSED) { ws.abort(); return; }
                socket = ws;
                writes = ws.sendText((host ? "host." : "guest.") + room, true).thenAccept(ignored -> {});
                writes.whenComplete((ignored, error) -> {
                    if (error != null) finish(UNAVAILABLE);
                });
                ws.request(1);
            }
        }
        @Override public CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean last) {
            if (data.length() > Protocol.MAX_BYTES - fragments.length()) {
                finish("Mensagem recebida inválida.");
                return null;
            }
            fragments.append(data);
            if (last) {
                receive(fragments.toString());
                fragments.setLength(0);
            }
            ws.request(1);
            return null;
        }
        @Override public CompletionStage<?> onBinary(WebSocket ws, ByteBuffer data, boolean last) {
            finish("Formato de mensagem inválido.");
            return null;
        }
        @Override public CompletionStage<?> onClose(WebSocket ws, int code, String reason) {
            synchronized (SecretSession.this) {
                finish(state == State.READY ? "A conexão com a outra pessoa foi encerrada." : UNAVAILABLE);
            }
            return null;
        }
        @Override public void onError(WebSocket ws, Throwable error) { finish(UNAVAILABLE); }
    }
}
