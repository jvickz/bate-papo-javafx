package br.com.batepapo.server;

import br.com.batepapo.protocol.Event;
import br.com.batepapo.protocol.Attachment;
import br.com.batepapo.protocol.Protocol;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.net.http.*;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class GroupIntegrationTest {
    static final String PASSWORD = "Uma senha de teste 456!";
    static final ObjectMapper JSON = new ObjectMapper();
    @TempDir Path directory;
    HttpClient http = HttpClient.newHttpClient();
    ChatServer server;

    void start() { server = ChatServer.localAccounts(directory.resolve("accounts"), 0).start(); }
    @AfterEach void stop() { if (server != null) server.close(); http.close(); }

    JsonNode request(String token, String path, Map<String, String> body, int status) throws Exception {
        return request(token, path, body, status, true);
    }
    JsonNode request(String token, String path, Map<String, String> body, int status, boolean typed) throws Exception {
        return request(token, path, body, status, typed, body == null ? "GET" : "POST");
    }
    JsonNode request(String token, String path, Map<String, String> body, int status, boolean typed, String method) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://localhost:" + server.port() + path));
        if (typed && path.startsWith("/groups")) builder.header("X-Wavecove-Channel-Types", "1");
        if (token != null) builder.header("Authorization", "Bearer " + token);
        if (body != null) builder.header("Content-Type", "application/json")
                .method(method, HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)));
        var reply = http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(status, reply.statusCode(), reply.body());
        return JSON.readTree(reply.body());
    }
    JsonNode rename(String token, String path, String name, int status) throws Exception {
        return request(token, path, Map.of("name", name), status, true, "PATCH");
    }
    String account(String action, String name) throws Exception {
        return request(null, "/accounts/" + action, Map.of("username", name, "password", PASSWORD),
                action.equals("register") ? 201 : 200).get("token").asText();
    }

    private record OldChannel(String id, String name) {}
    private record OldGroup(String id, String name, String owner, boolean personal, List<OldChannel> channels, List<String> members) {}

    @Test void onlyMembersCanReadGroupPresenceAcrossChannelsAndOtherGroups() throws Exception {
        start();
        String owner = account("register", "Dona"), member = account("register", "Brisa"), stranger = account("register", "Nico");
        var group = request(owner, "/groups", Map.of("name", "Time"), 201);
        String path = "/groups/" + group.get("id").asText();
        var presence = path + "/presence";
        request(owner, path + "/members", Map.of("username", "brisa"), 200);
        request(null, presence, null, 401);
        request(stranger, presence, null, 404);
        assertEquals(JSON.readTree("{\"online\":[]}"), request(owner, presence, null, 200));
        try (var outsider = new ChatServerTest.Peer(server.port()); var personal = new ChatServerTest.Peer(server.port());
             var ownerSocket = new ChatServerTest.Peer(server.port())) {
            login(outsider, "Nico", stranger, null);
            outsider.next("welcome");
            login(personal, "brisa", member, null);
            assertNotEquals(group.at("/channels/0/id").asText(), personal.next("welcome").channel());
            assertEquals(JSON.readTree("[\"Brisa\"]"), request(owner, presence, null, 200).get("online"));
            login(ownerSocket, "Dona", owner, group.at("/channels/0/id").asText());
            ownerSocket.next("welcome");
            assertEquals(JSON.readTree("[\"Brisa\",\"Dona\"]"), request(member, presence, null, 200).get("online"));
            request(member, "/accounts/logout", Map.of(), 204);
            assertEquals(JSON.readTree("[\"Dona\"]"), request(owner, presence, null, 200).get("online"));
        }
    }

    @Test void ownerCanRenameGroupsAndChannelsWithoutChangingIdentityOrType() throws Exception {
        start();
        String owner = account("register", "Dona"), member = account("register", "Brisa"), stranger = account("register", "Nico");
        var group = request(owner, "/groups", Map.of("name", "Time"), 201);
        String id = group.get("id").asText(), path = "/groups/" + id;
        request(owner, path + "/members", Map.of("username", "brisa"), 200);
        var channel = request(owner, path + "/channels", Map.of("name", "Palco", "type", "voice"), 201);
        String channelPath = path + "/channels/" + channel.get("id").asText();
        String foreign = request(stranger, "/groups", null, 200).at("/0/channels/0/id").asText();
        for (var resource : List.of(path, channelPath)) {
            rename(null, resource, "Invasão", 401);
            rename(stranger, resource, "Invasão", 404);
            rename(member, resource, "Invasão", 403);
            rename(owner, resource, " ", 400);
        }
        rename(owner, path + "/channels/" + foreign, "Troca", 404);
        rename(owner, channelPath, "GERAL", 409);
        request(owner, channelPath, Map.of("name", "Banda", "type", "text"), 400, true, "PATCH");
        assertEquals(channel, request(member, "/groups", null, 200).at("/1/channels/1"));
        try (var viewer = new ChatServerTest.Peer(server.port())) {
            login(viewer, "Brisa", member, null);
            viewer.next("welcome");
            var renamed = rename(owner, path, "Banda", 200);
            assertEquals(id, renamed.get("id").asText());
            assertEquals("Banda", renamed.get("name").asText());
            assertEquals(id, viewer.next("groupschanged").id());
            var renamedChannel = rename(owner, channelPath, "Música", 200);
            assertEquals(channel.get("id"), renamedChannel.get("id"));
            assertEquals("voice", renamedChannel.get("type").asText());
            assertEquals("Música", renamedChannel.get("name").asText());
            assertEquals(id, viewer.next("groupschanged").id());
        }
        server.close();
        start();
        var restored = request(account("login", "Brisa"), "/groups", null, 200).get(1);
        assertEquals("Banda", restored.get("name").asText());
        assertEquals("Música", restored.at("/channels/1/name").asText());
        assertEquals("voice", restored.at("/channels/1/type").asText());
    }

    @Test void legacyClientsCanReadEveryGroupResponseWithoutOptingIntoChannelTypes() throws Exception {
        start();
        String token = account("register", "Antiga");
        account("register", "Brisa");
        var group = JSON.treeToValue(request(token, "/groups", Map.of("name", "Equipe"), 201, false), OldGroup.class);
        String path = "/groups/" + group.id();
        var channel = JSON.treeToValue(request(token, path + "/channels", Map.of("name", "Palco", "type", "voice"), 201, false), OldChannel.class);
        var invited = JSON.treeToValue(request(token, path + "/members", Map.of("username", "Brisa"), 200, false), OldGroup.class);
        assertEquals(channel, invited.channels().getLast());
        var previous = JSON.treeToValue(request(token, "/groups", null, 200, false), OldGroup[].class);
        assertEquals(invited, previous[1]);
        var typed = request(token, "/groups", null, 200);
        assertEquals(channel.id(), typed.at("/1/channels/1/id").asText());
        assertEquals("voice", typed.at("/1/channels/1/type").asText());
        assertEquals("text", typed.at("/1/channels/0/type").asText());
    }

    @Test void upgradesAnExistingChannelRowToText() throws Exception {
        var accounts = AccountStore.local(directory.resolve("accounts"));
        accounts.register("Antiga", PASSWORD.toCharArray());
        var groups = new GroupStore(accounts);
        var original = groups.create("Antiga", "Grupo anterior");
        var originalChannel = original.channels().getFirst();
        try (var db = accounts.open(); var sql = db.createStatement()) {
            sql.executeUpdate("ALTER TABLE wavecove.group_channels DROP COLUMN channel_type");
        }
        start();
        var upgraded = request(account("login", "Antiga"), "/groups", null, 200).get(1);
        assertEquals(original.id(), upgraded.get("id").asText());
        assertEquals(originalChannel.id(), upgraded.at("/channels/0/id").asText());
        assertEquals("text", upgraded.at("/channels/0/type").asText());
    }

    @Test void createsDistinctPersonalSpacesForExistingAndNewAccountsAndPersistsPrivateGroups() throws Exception {
        var old = AccountStore.local(directory.resolve("accounts"));
        old.register("Anterior", PASSWORD.toCharArray()); // Account predates group tables.
        start();
        String a = account("login", "Anterior"), b = account("register", "Brisa");
        request(null, "/groups", null, 401);
        var personal = request(a, "/groups", null, 200).get(0);
        var other = request(b, "/groups", null, 200).get(0);
        assertTrue(personal.get("personal").asBoolean());
        assertEquals("geral", personal.at("/channels/0/name").asText());
        assertEquals("text", personal.at("/channels/0/type").asText());
        assertNotEquals(personal.at("/channels/0/id"), other.at("/channels/0/id"));
        assertEquals("Anterior", personal.at("/members/0").asText());
        request(a, "/groups/" + personal.get("id").asText() + "/members", Map.of("username", "Brisa"), 409);
        var group = request(a, "/groups", Map.of("name", "🎵 Coral"), 201);
        String path = "/groups/" + group.get("id").asText();
        assertEquals(1, request(b, "/groups", null, 200).size());
        request(b, path + "/channels", Map.of("name", "privado"), 404);
        request(a, path + "/members", Map.of("username", "Ausente"), 404);
        var members = request(a, path + "/members", Map.of("username", "@bRiSa"), 200).get("members");
        assertEquals(2, members.size());
        assertEquals(members, request(a, path + "/members", Map.of("username", "Brisa"), 200).get("members"));
        request(b, path + "/members", Map.of("username", "Brisa"), 403);
        request(b, path + "/channels", Map.of("name", "ensaio"), 403);
        var channel = request(a, path + "/channels", Map.of("name", "Ensaio"), 201);
        assertEquals("Ensaio", channel.get("name").asText());
        assertEquals("text", channel.get("type").asText());
        assertEquals(channel.get("id").asText(), Protocol.validateChannel(channel.get("id").asText()));
        request(a, path + "/channels", Map.of("name", "eNsAiO"), 409);
        request(a, path + "/channels", Map.of("name", "Erro", "type", "video"), 400);
        var voice = request(a, path + "/channels", Map.of("name", "Palco", "type", "voice"), 201);
        assertEquals("voice", voice.get("type").asText());
        server.close();
        start();
        var after = request(account("login", "Brisa"), "/groups", null, 200);
        assertEquals(other, after.get(0));
        assertEquals(channel, after.at("/1/channels/1"));
        assertEquals(voice, after.at("/1/channels/2"));
        assertEquals(members, after.at("/1/members"));
        assertEquals(personal, request(account("login", "Anterior"), "/groups", null, 200).get(0));
    }

    @Test void authorizesWelcomeJoinMessagesAndConferenceAdmissionPerAccount() throws Exception {
        start();
        String a = account("register", "Marina"), b = account("register", "Brisa"), c = account("register", "Caio");
        var group = request(a, "/groups", Map.of("name", "Equipe"), 201);
        String channel = group.at("/channels/0/id").asText();
        String channelB = request(b, "/groups", null, 200).at("/0/channels/0/id").asText();
        try (var marina = new ChatServerTest.Peer(server.port()); var brisa = new ChatServerTest.Peer(server.port());
             var caio = new ChatServerTest.Peer(server.port())) {
            login(marina, "Marina", a, channel);
            assertEquals(channel, marina.next("welcome").channel());
            var uploadToken = marina.next("attachments").session();
            login(brisa, "Brisa", b, channel);
            assertEquals(channelB, brisa.next("welcome").channel());
            assertEquals(List.of(channelB), brisa.next("channels").users());
            var brisaUploadToken = brisa.next("attachments").session();
            login(caio, "Caio", c, "geral");
            var own = caio.next("welcome").channel();
            assertNotEquals("geral", own);
            command(brisa, "join", channel);
            assertEquals("request", brisa.next("error").id());
            command(brisa, "create", channel);
            assertEquals("request", brisa.next("error").id());
            command(brisa, "confjoin", channel);
            brisa.next("conferror");
            brisa.send(new Event("message", "forjado", null, "Oi", null, null, null, null, channel));
            assertEquals("forjado", brisa.next("error").id());
            request(a, "/groups/" + group.get("id").asText() + "/members", Map.of("username", "@Brisa"), 200);
            assertTrue(brisa.next("channels").users().contains(channel));
            brisa.next("groupschanged");
            command(brisa, "join", channel);
            assertEquals(channel, brisa.next("joined").channel());
            marina.send(new Event("message", "agora", null, "Olá equipe", null, null, null, null, channel));
            assertEquals("Olá equipe", brisa.next("message").text());
            marina.send(new Event("confjoin", UUID.randomUUID().toString(), null, "screen-v1", null, null, null, null, channel));
            marina.next("conferror");
            byte[] png = java.util.Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jRVEAAAAASUVORK5CYII=");
            assertEquals(201, upload(uploadToken, channel, png));
            String voice = request(a, "/groups/" + group.get("id").asText() + "/channels",
                    Map.of("name", "Chamada", "type", "voice"), 201).get("id").asText();
            command(marina, "join", voice);
            assertEquals(voice, marina.next("joined").channel());
            command(brisa, "join", voice);
            assertEquals(voice, brisa.next("joined").channel());
            brisa.send(new Event("message", "texto-em-voz", null, "Texto", null, null, null, null, voice));
            assertEquals("texto-em-voz", brisa.next("error").id());
            assertEquals(403, upload(brisaUploadToken, voice, png));
            marina.send(new Event("confjoin", UUID.randomUUID().toString(), null, "screen-v1", null, null, null, null, voice));
            marina.next("confready");
            assertEquals(List.of("Marina"), marina.next("confroster").users());
            command(brisa, "join", voice);
            assertReceivesNoPresenceThrough(brisa, "joined");
            brisa.send(new Event("confjoin", UUID.randomUUID().toString(), null, "screen-v1", null, null, null, null, voice));
            var link = brisa.next("confpeer");
            assertEquals("offer-screen", link.text());
            assertEquals("answer-screen", marina.next("confpeer").text());
            assertEquals(List.of("Brisa", "Marina"), brisa.next("confroster").users());
            for (String signal : List.of("{\"screen\":\"started\"}", "{\"screenSdp\":\"eJyrVkrLz1eyUkpKLFKqBQAdJgQ0\"}",
                    "{\"candidate\":\"candidate:example\"}", "{\"screen\":\"stopped\"}")) {
                marina.send(new Event("confsignal", link.id(), null, signal, null, null, null, null, voice));
                assertEquals(signal, brisa.next("confsignal").text());
            }
            caio.send(new Event("message", "barreira", null, "Meu espaço", null, null, null, null, own));
            assertEquals("barreira", caio.next("message").id());
            command(caio, "join", channel);
            assertEquals("request", caio.next("error").id());
        }
    }

    @Test void typingAndConferenceRulesAlsoApplyWhenOpeningAPersonalChannelDirectly() throws Exception {
        start();
        String token = account("register", "Dona");
        var personal = request(token, "/groups", null, 200).get(0);
        String text = personal.at("/channels/0/id").asText();
        String voice = request(token, "/groups/" + personal.get("id").asText() + "/channels",
                Map.of("name", "Voz", "type", "voice"), 201).get("id").asText();
        try (var peer = new ChatServerTest.Peer(server.port())) {
            login(peer, "Dona", token, voice);
            assertEquals(voice, peer.next("welcome").channel());
            peer.send(new Event("message", "recusada", null, "Texto", null, null, null, null, voice));
            assertEquals("recusada", peer.next("error").id());
            peer.send(new Event("confjoin", UUID.randomUUID().toString(), null, null, null, null, null, null, voice));
            peer.next("confready");
            command(peer, "join", text);
            assertEquals(text, peer.next("joined").channel());
            peer.send(new Event("confjoin", UUID.randomUUID().toString(), null, null, null, null, null, null, text));
            assertEquals("Chamada indisponível neste canal.", peer.next("conferror").text());
            peer.send(new Event("message", "aceita", null, "Lembrete", null, null, null, null, text));
            assertEquals("Lembrete", peer.next("message").text());
        }
    }

    private int upload(String token, String channel, byte[] png) throws Exception {
        var req = HttpRequest.newBuilder(URI.create("http://localhost:" + server.port() + Attachment.PATH))
                .header(Attachment.SESSION_HEADER, token).header(Attachment.CHANNEL_HEADER, channel)
                .header(Attachment.FILENAME_HEADER, "cGhvdG8ucG5n")
                .POST(HttpRequest.BodyPublishers.ofByteArray(png)).build();
        return http.send(req, HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    static void login(ChatServerTest.Peer peer, String name, String token, String channel) {
        peer.send(new Event("hello", "channels-v1", name, null, token, null, List.of("conference-v1", Attachment.CAPABILITY), null, channel));
    }
    static void command(ChatServerTest.Peer peer, String type, String channel) {
        peer.send(new Event(type, "request", null, null, null, null, null, null, channel));
    }

    static void assertReceivesNoPresenceThrough(ChatServerTest.Peer peer, String barrier) throws InterruptedException {
        long until = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < until) {
            var event = peer.events.poll(100, java.util.concurrent.TimeUnit.MILLISECONDS);
            if (event == null) continue;
            assertFalse(List.of("presence", "system", "confroster").contains(event.type()), event.toString());
            if (barrier.equals(event.type())) return;
        }
        fail("Evento não recebido: " + barrier);
    }
}
