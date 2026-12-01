package br.com.batepapo.client;

import br.com.batepapo.protocol.DirectChat;
import br.com.batepapo.protocol.Attachment;
import br.com.batepapo.server.ChatServer;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class DirectAccessTest {
    @TempDir Path directory;

    @Test void desktopUploadsAndOpensPrivateImagesThroughItsAuthenticatedClient() throws Exception {
        Path photo = directory.resolve("foto.png");
        javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(3, 2, java.awt.image.BufferedImage.TYPE_INT_RGB),
                "png", photo.toFile());
        try (var server = ChatServer.localAccounts(directory.resolve("accounts"), 0).start();
             var accounts = new AccountAccess()) {
            String address = "http://localhost:" + server.port();
            String password = "Senha de teste de imagens";
            var sender = accounts.authenticate(address, "Alice", password, true).get(15, TimeUnit.SECONDS);
            var recipient = accounts.authenticate(address, "Beto", password, true).get(15, TimeUnit.SECONDS);
            try (var alice = new DirectAccess(address, sender.username(), sender.token());
                 var beto = new DirectAccess(address, recipient.username(), recipient.token())) {
                var once = alice.sendImage("Beto", UUID.randomUUID(), photo, Attachment.PNG, true)
                        .get(15, TimeUnit.SECONDS);
                var received = beto.messages("Alice", null).get(15, TimeUnit.SECONDS).getFirst();
                assertEquals(once, received);
                assertTrue(received.image().viewOnce());
                assertArrayEquals(Files.readAllBytes(photo), beto.image(received).get(15, TimeUnit.SECONDS));
                var replay = assertThrows(ExecutionException.class, () -> beto.image(received).get(15, TimeUnit.SECONDS));
                assertEquals(410, assertInstanceOf(DirectAccess.RequestFailure.class, replay.getCause()).status);
            }
        }
    }

    @Test void pollsInboxWithItsSessionValidatorAndAcceptsANewLatestIdWhenItChanges() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var revision = new AtomicInteger(1);
        var requestsWithBody = new AtomicInteger();
        var json = new ObjectMapper();
        server.createContext("/direct/threads", exchange -> {
            int latest = revision.get();
            String tag = "\"" + latest + "\"";
            exchange.getResponseHeaders().set("ETag", tag);
            if (tag.equals(exchange.getRequestHeaders().getFirst("If-None-Match"))) {
                exchange.sendResponseHeaders(304, -1);
                exchange.close();
                return;
            }
            requestsWithBody.incrementAndGet();
            var thread = new DirectChat.Thread("Beto", "Oi", "2026-11-20T01:00:00Z", false, latest);
            var bytes = json.writeValueAsBytes(List.of(thread));
            exchange.sendResponseHeaders(200, bytes.length);
            try (var output = exchange.getResponseBody()) { output.write(bytes); }
        });
        server.start();
        String address = "http://127.0.0.1:" + server.getAddress().getPort();
        try (var alice = new DirectAccess(address, "Alice", "ticket-alice");
             var clara = new DirectAccess(address, "Clara", "ticket-clara")) {
            var initial = alice.threads().get(5, TimeUnit.SECONDS);
            assertEquals(1, initial.getFirst().latestId());
            assertEquals(initial, alice.threads().get(5, TimeUnit.SECONDS));
            assertEquals(1, requestsWithBody.get());
            clara.threads().get(5, TimeUnit.SECONDS);
            assertEquals(2, requestsWithBody.get());
            revision.incrementAndGet();
            assertEquals(2, alice.threads().get(5, TimeUnit.SECONDS).getFirst().latestId());
            assertEquals(3, requestsWithBody.get());
        } finally { server.stop(0); }
    }

    @Test void acceptsFullSizedHistoryAndChecksConversationMembershipAndCursor() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var rows = new AtomicReference<List<DirectChat.Message>>();
        var query = new AtomicReference<String>();
        var auth = new AtomicReference<String>();
        String time = "2026-11-20T01:00:00Z";
        String body = "🌊".repeat(2000);
        var row = new DirectChat.Message(5, "Beto", "Alice", body, time);
        rows.set(List.of(row));
        server.createContext("/direct/messages/Beto", exchange -> {
            auth.set(exchange.getRequestHeaders().getFirst("Authorization"));
            query.set(exchange.getRequestURI().getQuery());
            var bytes = new ObjectMapper().writeValueAsBytes(rows.get());
            exchange.sendResponseHeaders(200, bytes.length);
            try (var output = exchange.getResponseBody()) { output.write(bytes); }
        });
        server.start();
        try (var access = new DirectAccess("http://127.0.0.1:" + server.getAddress().getPort(), "Alice", "test-token")) {
            assertEquals(List.of(row), access.messages("Beto", 7L).get(5, TimeUnit.SECONDS));
            assertEquals("Bearer test-token", auth.get());
            assertEquals("before=7", query.get());
            assertThrows(ExecutionException.class, () -> access.messages("Beto", 5L).get(5, TimeUnit.SECONDS));
            assertEquals(List.of(row), access.messagesAfter("Beto", 4).get(5, TimeUnit.SECONDS));
            assertEquals("after=4", query.get());
            assertThrows(ExecutionException.class, () -> access.messagesAfter("Beto", 5).get(5, TimeUnit.SECONDS));
            rows.set(List.of(new DirectChat.Message(1, "Beto", "Clara", "Outra conversa", time)));
            assertThrows(ExecutionException.class, () -> access.messages("Beto", null).get(5, TimeUnit.SECONDS));
        } finally { server.stop(0); }
    }

    @Test void sendsTwoThousandEmojiWithinTheServerRequestLimit() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var length = new AtomicInteger();
        String body = "🌊".repeat(2000);
        var json = new ObjectMapper();
        server.createContext("/direct/messages/Beto", exchange -> {
            var bytes = exchange.getRequestBody().readAllBytes();
            length.set(bytes.length);
            var sent = json.readValue(bytes, DirectChat.Send.class);
            var row = new DirectChat.Message(1, "Alice", "Beto", sent.text(), "2026-11-20T01:00:00Z");
            byte[] reply = json.writeValueAsString(row).getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, reply.length);
            try (var out = exchange.getResponseBody()) { out.write(reply); }
        });
        server.start();
        String url = "http://127.0.0.1:" + server.getAddress().getPort();
        try (var access = new DirectAccess(url, "Alice", "ticket-alice")) {
            assertEquals(body, access.send("Beto", UUID.randomUUID(), body).get(5, TimeUnit.SECONDS).text());
            assertTrue(length.get() < br.com.batepapo.protocol.Protocol.MAX_BYTES);
        } finally { server.stop(0); }
    }

    @Test void distinguishesAnOlderServerFromAnUnknownAccountAndKeepsBearerAtTheOrigin() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var redirected = new AtomicInteger();
        server.createContext("/redirected", exchange -> {
            redirected.incrementAndGet();
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        server.createContext("/direct/messages/Beto", exchange -> {
            exchange.getResponseHeaders().add("Location", "/redirected");
            exchange.sendResponseHeaders(307, -1);
            exchange.close();
        });
        server.start();
        try (var access = new DirectAccess("http://127.0.0.1:" + server.getAddress().getPort(), "Alice", "test-token")) {
            var legacy = assertThrows(ExecutionException.class, () -> access.threads().get(5, TimeUnit.SECONDS));
            assertTrue(legacy.getCause().getMessage().contains("servidor"));
            var unknown = assertThrows(ExecutionException.class, () -> access.messages("Clara", null).get(5, TimeUnit.SECONDS));
            assertTrue(unknown.getCause().getMessage().contains("Conta não encontrada"));
            assertThrows(ExecutionException.class, () -> access.messages("Beto", null).get(5, TimeUnit.SECONDS));
            assertEquals(0, redirected.get());
        } finally { server.stop(0); }
    }
}
