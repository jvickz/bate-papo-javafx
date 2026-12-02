package br.com.batepapo.server;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.javalin.http.Context;
import java.io.IOException;
import java.sql.SQLException;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.concurrent.Semaphore;

final class GroupRoutes {
    private static final ObjectMapper JSON = new ObjectMapper().enable(
            DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);
    private final AccountSessions sessions;
    private final GroupStore groups;
    private final Room room;
    private final Semaphore workers = new Semaphore(8);

    GroupRoutes(AccountSessions sessions, GroupStore groups, Room room) {
        this.sessions = sessions;
        this.groups = groups;
        this.room = room;
    }

    void list(Context ctx) throws IOException { handle(ctx, null, (user, ignored) -> groups.list(user)); }
    void create(Context ctx) throws IOException {
        handle(ctx, "name", (user, title) -> {
            var group = groups.create(user, title);
            room.groupsChanged(group);
            ctx.status(201);
            return group;
        });
    }
    void channel(Context ctx) throws IOException {
        handle(ctx, "name", (user, title) -> {
            var group = groups.addChannel(user, ctx.pathParam("id"), title);
            room.groupsChanged(group);
            ctx.status(201);
            return group.channels().getLast();
        });
    }
    void member(Context ctx) throws IOException {
        handle(ctx, "username", (user, peer) -> {
            var group = groups.addMember(user, ctx.pathParam("id"), peer);
            room.groupsChanged(group);
            return group;
        });
    }

    private interface Action { Object run(String user, String argument) throws SQLException; }
    private void handle(Context ctx, String field, Action action) throws IOException {
        ctx.header("Cache-Control", "no-store");
        String bearer = ctx.header("Authorization");
        String user = bearer != null && bearer.startsWith("Bearer ") ? sessions.owner(bearer.substring(7)) : null;
        if (user == null) { error(ctx, 401, "Entre na sua conta para abrir os grupos."); return; }
        if (!workers.tryAcquire()) { error(ctx, 503, "Servidor ocupado. Tente novamente."); return; }
        try {
            String argument = null;
            if (field != null) {
                String type = ctx.contentType();
                if (type == null || !type.split(";", 2)[0].strip().equalsIgnoreCase("application/json")) {
                    error(ctx, 415, "Envie os dados em JSON."); return;
                }
                try (var input = ctx.bodyInputStream()) {
                    byte[] bytes = input.readNBytes(2049);
                    if (bytes.length > 2048) { error(ctx, 413, "Dados do grupo muito longos."); return; }
                    try {
                        var data = JSON.readTree(bytes);
                        if (data != null && data.isObject()) argument = data.path(field).textValue();
                    } catch (IOException ignored) { }
                    if (argument == null) { error(ctx, 400, "Dados do grupo inválidos."); return; }
                }
            }
            ctx.contentType("application/json").result(JSON.writeValueAsBytes(action.run(user, argument)));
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
