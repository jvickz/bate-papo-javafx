package br.com.batepapo.client;

import br.com.batepapo.server.ChatServer;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class SecretSessionTest {
    private final byte[] key = new SecureRandom().generateSeed(32);
    private final String room = HexFormat.of().formatHex(new SecureRandom().generateSeed(16));

    @Test void relayCannotReadTheTextOrKeyAndReplayingARecordFailsAuthentication() throws Exception {
        var guest = new SecretTunnel(false, room, key);
        var host = new SecretTunnel(true, room, key);
        byte[] hello = guest.output();
        assertFalse(contains(hello, key));
        host.receive(hello);
        guest.receive(host.output());
        host.receive(guest.output());
        assertTrue(host.connected() && guest.connected());
        String text = "Uma mensagem particular com acentuação.";
        guest.write(text);
        byte[] wire = guest.output();
        assertFalse(contains(wire, text.getBytes(StandardCharsets.UTF_8)));
        host.receive(Arrays.copyOfRange(wire, 0, 3));
        host.receive(Arrays.copyOfRange(wire, 3, wire.length));
        var messages = new ArrayList<String>();
        host.readMessages(messages::add);
        assertEquals(List.of(text), messages);
        assertThrows(IOException.class, () -> host.receive(wire));
    }

    @Test void changingACiphertextBytePreventsReadingTheMessage() throws Exception {
        var guest = new SecretTunnel(false, room, key);
        var host = new SecretTunnel(true, room, key);
        host.receive(guest.output());
        guest.receive(host.output());
        host.receive(guest.output());
        host.write("Outra mensagem");
        byte[] wire = host.output();
        wire[wire.length - 1] ^= 1;
        assertThrows(IOException.class, () -> guest.receive(wire));
        guest.readMessages(text -> fail("Não deve aceitar conteúdo alterado."));
    }

    @Test void mismatchedInvitationKeysAndRoomNamesFailDuringHandshake() throws Exception {
        var guest = new SecretTunnel(false, room, key);
        byte[] hello = guest.output();
        var wrongKey = new SecretTunnel(true, room, new SecureRandom().generateSeed(32));
        assertThrows(IOException.class, () -> wrongKey.receive(hello));
        var wrongRoom = new SecretTunnel(true, "00000000000000000000000000000000", key);
        assertThrows(IOException.class, () -> wrongRoom.receive(hello));
    }

    @Test void exchangesFullLengthMessagesAnonymouslyAndEndsWhenEitherParticipantLeaves() throws Exception {
        try (var server = new ChatServer("unused-account-token-for-local-test", 0).start()) {
            String address = "ws://127.0.0.1:" + server.port();
            var hostEvents = new Events();
            var guestEvents = new Events();
            try (var host = SecretSession.create(address, hostEvents)) {
                assertEquals("waiting", hostEvents.next());
                assertTrue(host.send("cedo").isCompletedExceptionally());
                try (var guest = SecretSession.join(address, host.invite(), guestEvents)) {
                    assertEquals("ready", hostEvents.next());
                    assertEquals("ready", guestEvents.next());
                    String text = "🌿".repeat(2000);
                    host.send(text).get(5, TimeUnit.SECONDS);
                    assertEquals(text, guestEvents.next());
                    guest.send("Olá!").get(5, TimeUnit.SECONDS);
                    assertEquals("Olá!", hostEvents.next());
                }
                assertEquals("ended", hostEvents.next());
            }
        }
    }

    @Test void validatesInvitesAndRejectsUnencryptedRemoteConnections() {
        var events = new Events();
        assertThrows(IllegalArgumentException.class, () -> SecretSession.create("http://example.org", events));
        assertThrows(IllegalArgumentException.class, () -> SecretSession.join("https://example.org", "inválido", events));
    }

    @Test void streamsAMultiFrameVideoThroughTheAnonymousRelayAndThenSendsText() throws Exception {
        byte[] bytes = new byte[97_000];
        new SecureRandom().nextBytes(bytes);
        System.arraycopy(new byte[]{'f', 't', 'y', 'p'}, 0, bytes, 4, 4);
        var media = new SecretMedia("férias.mp4", bytes);
        try (var server = new ChatServer("unused-account-token-for-local-test", 0).start()) {
            String address = "ws://127.0.0.1:" + server.port();
            var hostEvents = new Events();
            var guestEvents = new Events();
            try (var host = SecretSession.create(address, hostEvents)) {
                assertEquals("waiting", hostEvents.next());
                try (var guest = SecretSession.join(address, host.invite(), guestEvents)) {
                    assertEquals("ready", hostEvents.next());
                    assertEquals("ready", guestEvents.next());
                    assertTrue(host.supportsMedia());
                    assertTrue(guest.supportsMedia());
                    host.sendMedia(media).get(5, TimeUnit.SECONDS);
                    var received = guestEvents.media.poll(5, TimeUnit.SECONDS);
                    assertNotNull(received);
                    assertEquals("férias.mp4", received.name());
                    assertArrayEquals(bytes, received.data());
                    guest.send("continuamos conectados").get(5, TimeUnit.SECONDS);
                    assertEquals("continuamos conectados", hostEvents.next());
                }
            }
        }
    }

    @Test void rejectsUnsupportedOrDisguisedMediaBeforeSending() {
        assertThrows(IllegalArgumentException.class, () -> new SecretMedia("file.svg", new byte[16]));
        assertThrows(IllegalArgumentException.class, () -> new SecretMedia("file.png", new byte[16]));
        assertThrows(IllegalArgumentException.class, () -> new SecretMedia("file.mp4", new byte[15_000_001]));
    }

    @Test void unreadableAttachmentDoesNotInterruptAuthenticatedMessages() throws Exception {
        var receiver = new SecretTunnel(true, room, key, true);
        var sender = new SecretTunnel(false, room, key, true);
        receiver.receive(sender.output());
        sender.receive(receiver.output());
        receiver.receive(sender.output());

        var encoded = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(2, 2, java.awt.image.BufferedImage.TYPE_INT_RGB),
                "png", encoded);
        byte[] data = encoded.toByteArray();
        var attachment = new SecretMedia("foto.png", data);
        sender.startMedia(attachment);
        Arrays.fill(data, (byte) 0);
        sender.writeMediaChunk(data, 0, data.length);
        sender.write("A sala continua conectada.");

        var messages = new ArrayList<String>();
        receiver.receive(sender.output());
        receiver.readMessages(messages::add, media -> fail("A imagem inválida deve ser descartada."));
        assertEquals(List.of("A sala continua conectada."), messages);
    }

    private static boolean contains(byte[] haystack, byte[] needle) {
        return HexFormat.of().formatHex(haystack).contains(HexFormat.of().formatHex(needle));
    }

    private static final class Events implements SecretSession.Listener {
        final LinkedBlockingQueue<String> events = new LinkedBlockingQueue<>();
        final LinkedBlockingQueue<SecretMedia> media = new LinkedBlockingQueue<>();
        public void waiting() { events.add("waiting"); }
        public void ready() { events.add("ready"); }
        public void message(String text) { events.add(text); }
        public void media(SecretMedia received) { media.add(received); }
        public void ended(String reason) { events.add("ended"); }
        String next() throws InterruptedException { return events.poll(10, TimeUnit.SECONDS); }
    }
}
