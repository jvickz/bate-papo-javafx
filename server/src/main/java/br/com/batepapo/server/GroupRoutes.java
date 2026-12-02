package br.com.batepapo.server;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectWriter;
import io.javalin.http.Context;
import java.io.IOException;
import java.sql.SQLException;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.concurrent.Semaphore;

final class GroupRoutes {
    private static final ObjectMapper JSON = new ObjectMapper().enable(
            DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);
    private static final String CHANNEL_TYPES = "X-Wavecove-Channel-Types";
    @JsonIgnoreProperties("type")
    private interface LegacyChannel {}
    private static final ObjectWriter LEGACY = JSON.copy().addMixIn(GroupStore.Channel.class, LegacyChannel.class).writer();
    private static final ObjectWriter TYPED = JSON.writer();
    private final AccountSessions sessions;
    private final GroupStore groups;
    private final Room room;
    private final Semaphore workers = new Semaphore(8);

    GroupRoutes(AccountSessions sessions, GroupStore groups, Room room) {
        this.sessions = sessions;
        this.groups = groups;
        this.room = room;
    }

    void list(Context ctx) throws IOException { handle(ctx, false, (user, ignored) -> groups.list(user)); }

    void presence(Context ctx) throws IOException {
        handle(ctx, false, (user, ignored) -> Map.of("online", room.onlineAccounts(groups.groupMembers(user, ctx.pathParam("id")))));
    }

    void renameGroup(Context ctx) throws IOException {
        handle(ctx, true, (user, data) -> {
            var group = groups.renameGroup(user, ctx.pathParam("id"), data.path("name").textValue());
            room.groupsChanged(group);
            return group;
        });
    }

    void renameChannel(Context ctx) throws IOException {
        handle(ctx, true, (user, data) -> {
            if (data.has("type")) throw new IllegalArgumentException("O tipo do canal é definido na criação.");
            String channelId = ctx.pathParam("channelId");
            var group = groups.renameChannel(user, ctx.pathParam("id"), channelId, data.path("name").textValue());
            room.groupsChanged(group);
            return group.channels().stream().filter(channel -> channel.id().equals(channelId)).findFirst().orElseThrow();
        });
    }
    void create(Context ctx) throws IOException {
        handle(ctx, true, (user, data) -> {
            var group = groups.create(user, data.path("name").textValue());
            room.groupsChanged(group);
            ctx.status(201);
            return group;
        });
    }
    void channel(Context ctx) throws IOException {
        handle(ctx, true, (user, data) -> {
            String type = data.has("type") ? data.get("type").textValue() : "text";
            var group = groups.addChannel(user, ctx.pathParam("id"), data.path("name").textValue(), type);
            room.groupsChanged(group);
            ctx.status(201);
            return group.channels().getLast();
        });
    }
    void member(Context ctx) throws IOException {
        handle(ctx, true, (user, data) -> {
            var group = groups.addMember(user, ctx.pathParam("id"), data.path("username").textValue());
            room.groupsChanged(group);
            return group;
        });
    }

    private interface Action { Object run(String user, JsonNode data) throws SQLException; }
    private void handle(Context ctx, boolean expectsBody, Action action) throws IOException {
        ctx.header("Cache-Control", "no-store");
        ctx.header("Vary", "Authorization, " + CHANNEL_TYPES);
        String bearer = ctx.header("Authorization");
        String user = bearer != null && bearer.startsWith("Bearer ") ? sessions.owner(bearer.substring(7)) : null;
        if (user == null) { error(ctx, 401, "Entre na sua conta para abrir os grupos."); return; }
        if (!workers.tryAcquire()) { error(ctx, 503, "Servidor ocupado. Tente novamente."); return; }
        try {
            JsonNode data = null;
            if (expectsBody) {
                String type = ctx.contentType();
                if (type == null || !type.split(";", 2)[0].strip().equalsIgnoreCase("application/json")) {
                    error(ctx, 415, "Envie os dados em JSON."); return;
                }
                try (var input = ctx.bodyInputStream()) {
                    byte[] bytes = input.readNBytes(2049);
                    if (bytes.length > 2048) { error(ctx, 413, "Dados do grupo muito longos."); return; }
                    try {
                        data = JSON.readTree(bytes);
                    } catch (IOException ignored) { }
                    if (data == null || !data.isObject()) { error(ctx, 400, "Dados do grupo inválidos."); return; }
                }
            }
            var writer = "1".equals(ctx.header(CHANNEL_TYPES)) ? TYPED : LEGACY;
            ctx.contentType("application/json").result(writer.writeValueAsBytes(action.run(user, data)));
        } catch (GroupStore.Denied ex) { error(ctx, 403, ex.getMessage()); }
        catch (NoSuchElementException ex) { error(ctx, 404, ex.getMessage()); }
        catch (IllegalArgumentException ex) { error(ctx, 400, ex.getMessage()); }
        catch (IllegalStateException ex) { error(ctx, 409, ex.getMessage()); }
        catch (SQLException ex) { error(ctx, 503, "Grupos indisponíveis. Tente novamente."); }
        finally { workers.release(); }
    }

    private static void error(Context ctx, int status, String message) throws IOException {
        ctx.status(status).contentType("application/json").result(JSON.writeValueAsBytes(Map.of("error", message)));
    }
}
