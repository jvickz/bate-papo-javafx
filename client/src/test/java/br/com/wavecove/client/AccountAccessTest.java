package br.com.wavecove.client;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class AccountAccessTest {
    @Test void recognizesMissingAccountServerAndRejectsRedirectsWithoutSendingCredentialsAgain() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var forwarded = new AtomicInteger();
        server.createContext("/accounts/login", exchange -> {
            exchange.getResponseHeaders().add("Location", "/forward");
            exchange.sendResponseHeaders(307, -1);
            exchange.close();
        });
        server.createContext("/forward", exchange -> {
            forwarded.incrementAndGet();
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        server.start();
        String address = "ws://127.0.0.1:" + server.getAddress().getPort() + "/chat";
        try (var access = new AccountAccess()) {
            var error = assertThrows(ExecutionException.class, () -> access.authenticate(address, "Marina", "senha de teste", true).get(5, TimeUnit.SECONDS));
            assertTrue(error.getCause().getMessage().contains("contas"));
            assertThrows(ExecutionException.class, () -> access.authenticate(address, "Marina", "senha de teste", false).get(5, TimeUnit.SECONDS));
            assertEquals(0, forwarded.get());
        } finally { server.stop(0); }
    }

    @Test void logoutRetriesOnlyTransientFailuresAndWaitsForConfirmationOnClose() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var attempts = new AtomicInteger();
        var unexpected = new AtomicInteger();
        String token = "x".repeat(43);
        server.createContext("/accounts/logout", exchange -> {
            try (exchange) {
                if (!"POST".equals(exchange.getRequestMethod())
                        || !("Bearer " + token).equals(exchange.getRequestHeaders().getFirst("Authorization")))
                    unexpected.incrementAndGet();
                int status = switch (attempts.incrementAndGet()) {
                    case 1 -> 204;
                    case 2 -> 401;
                    case 3, 4, 5 -> 503;
                    default -> 204;
                };
                exchange.sendResponseHeaders(status, -1);
            }
        });
        server.start();
        String address = "http://127.0.0.1:" + server.getAddress().getPort();
        try (var access = new AccountAccess()) {
            assertTrue(access.logout(address, token).get(5, TimeUnit.SECONDS));
            assertEquals(1, attempts.get());
            assertFalse(access.logout(address, token).get(5, TimeUnit.SECONDS));
            assertEquals(2, attempts.get());
            assertFalse(access.logout(address, token).get(5, TimeUnit.SECONDS));
            assertEquals(4, attempts.get());
            var pending = access.logout(address, token);
            access.close();
            assertTrue(pending.get(5, TimeUnit.SECONDS));
            assertEquals(6, attempts.get());
            assertEquals(0, unexpected.get());
        } finally { server.stop(0); }
    }

    @Test void rejectsUnrelatedIdentityAndMasksTheSessionToken() throws Exception {
        String token = "a".repeat(43);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/accounts/login", exchange -> {
            var bytes = ("{\"username\":\"Marina\",\"token\":\"" + token + "\"}").getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            try (var stream = exchange.getResponseBody()) { stream.write(bytes); }
        });
        server.start();
        String address = "http://127.0.0.1:" + server.getAddress().getPort();
        try (var access = new AccountAccess()) {
            var session = access.authenticate(address, "marina", "senha de teste", false).get(5, TimeUnit.SECONDS);
            assertEquals("Marina", session.username());
            assertFalse(session.toString().contains(token));
            assertThrows(ExecutionException.class, () -> access.authenticate(address, "Pedro", "senha de teste", false).get(5, TimeUnit.SECONDS));
        } finally { server.stop(0); }
    }
}
