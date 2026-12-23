package br.com.wavecove.server;

import br.com.wavecove.protocol.Protocol;
import br.com.wavecove.protocol.Attachment;
import io.javalin.Javalin;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.*;

public final class ChatServer implements AutoCloseable {
    private final Javalin app;
    private final Room room;
    private final AccountStore accounts;
    private final SecretRelay secretRelay = new SecretRelay();
    private final int port;
    private final TurnCredentialsProvider turn;
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name("room-heartbeat").factory());
    public ChatServer(String token, int port) { this(token, port, null); }

    public static ChatServer localAccounts(Path file, int port) {
        return localAccounts(file, port, null);
    }

    static ChatServer localAccounts(Path file, int port, TurnCredentialsProvider turn) {
        return new ChatServer(null, port, turn, AccountStore.local(file));
    }

    ChatServer(String token, int port, TurnCredentialsProvider turn) {
        this(token, port, turn, null);
    }

    ChatServer(String token, int port, TurnCredentialsProvider turn, AccountStore store) {
        this.port = port;
        this.accounts = store;
        this.turn = turn;
        var sessions = store == null ? null : new AccountSessions(System::nanoTime);
        var groups = store == null ? null : new GroupStore(store);
        room = new Room(token, turn, System::nanoTime, sessions, groups);
        var attachments = new AttachmentRoutes(room);
        app = Javalin.create(config -> {
            config.startup.showJavalinBanner = false;
            config.startup.showOldJavalinVersionWarning = false;
            // TLS terminates at the hosting proxy. This header is only a browser policy,
            // never a way to authorize the request. Leave plain local HTTP unchanged.
            config.routes.before(ctx -> {
                if (ctx.req().isSecure() || "https".equalsIgnoreCase(ctx.header("X-Forwarded-Proto"))) {
                    ctx.header("Strict-Transport-Security", "max-age=2592000");
                }
            });
            config.jetty.host = System.getenv().getOrDefault("WAVECOVE_BIND_ADDRESS", "0.0.0.0");
            if (store != null) {
                config.staticFiles.add(files -> {
                    files.directory = "/web";
                    files.headers = java.util.Map.of(
                            "Cache-Control", "no-cache",
                            "Content-Security-Policy", "default-src 'self'; script-src 'self' 'wasm-unsafe-eval'; connect-src 'self'; img-src 'self' blob:; media-src 'self' blob:; object-src 'none'; base-uri 'none'; frame-ancestors 'none'; form-action 'self'",
                            "Referrer-Policy", "no-referrer",
                            "X-Content-Type-Options", "nosniff");
                });
            }
            config.jetty.modifyWebSocketServletFactory(factory -> {
                factory.setMaxTextMessageSize(Protocol.MAX_BYTES);
                factory.setMaxBinaryMessageSize(1);
                factory.setIdleTimeout(Duration.ofSeconds(60));
            });
            config.routes.get("/health", ctx -> ctx.contentType("application/json").result(store == null
                    ? "{\"status\":\"ok\"}" : "{\"status\":\"ok\",\"directMessages\":true,\"profileAvatars\":true,\"privateGroups\":true}"));
            if (store != null) {
                var groupRoutes = new GroupRoutes(sessions, groups, room);
                config.routes.get("/groups", groupRoutes::list);
                config.routes.post("/groups", groupRoutes::create);
                config.routes.get("/groups/{id}/presence", groupRoutes::presence);
                config.routes.patch("/groups/{id}", groupRoutes::renameGroup);
                config.routes.patch("/groups/{id}/channels/{channelId}", groupRoutes::renameChannel);
                config.routes.post("/groups/{id}/channels", groupRoutes::channel);
                config.routes.post("/groups/{id}/members", groupRoutes::member);
                var direct = new DirectRoutes(sessions, new DirectStore(store), room);
                config.routes.get("/direct/threads", direct::threads);
                config.routes.get("/direct/messages/{peer}", direct::messages);
                config.routes.post("/direct/messages/{peer}", direct::send);
                config.routes.post("/direct/read/{peer}", direct::read);
                config.routes.get("/direct/people/{peer}", direct::findPerson);
                config.routes.get("/direct/friends", direct::friends);
                config.routes.post("/direct/friends/{peer}", direct::addFriend);
                config.routes.post("/direct/images/{peer}/{clientId}", direct::sendImage);
                config.routes.get("/direct/images/{id}", ctx -> direct.image(ctx, false));
                config.routes.post("/direct/images/{id}", ctx -> direct.image(ctx, true));
                var accounts = new AccountRoutes(store, sessions, room);
                config.routes.post("/accounts/register", ctx -> accounts.authenticate(ctx, true));
                config.routes.post("/accounts/login", ctx -> accounts.authenticate(ctx, false));
                config.routes.post("/accounts/logout", accounts::logout);
                var avatars = new AvatarRoutes(store, sessions, groups, room);
                config.routes.get("/groups/{id}/avatar", avatars::getGroup);
                config.routes.put("/groups/{id}/avatar", avatars::putGroup);
                config.routes.delete("/groups/{id}/avatar", avatars::removeGroup);
                config.routes.get("/profiles/{name}/avatar", avatars::get);
                config.routes.put("/profile/avatar", avatars::put);
                config.routes.delete("/profile/avatar", avatars::remove);
            }
            config.routes.post(Attachment.PATH, attachments::upload);
            config.routes.get(Attachment.PATH + "/{id}", attachments::download);
            config.routes.ws("/secret", secretRelay::configure);
            config.routes.ws("/secret/{room}/{slot}", secretRelay::configureLegacy);
            config.routes.ws("/chat", ws -> {
                ws.onConnect(ctx -> room.open(ctx.sessionId, new SocketPeer(ctx.session)));
                ws.onMessage(ctx -> room.receive(ctx.sessionId, ctx.message()));
                ws.onBinaryMessage(ctx -> ctx.closeSession(1003, "Envie apenas texto."));
                ws.onClose(ctx -> room.remove(ctx.sessionId));
                ws.onError(ctx -> room.remove(ctx.sessionId));
            });
        });
    }
    public ChatServer start() {
        app.start(port);
        timer.scheduleAtFixedRate(room::tick, 1, 1, TimeUnit.SECONDS);
        timer.scheduleAtFixedRate(secretRelay::expire, 15, 15, TimeUnit.SECONDS);
        return this;
    }
    public int port() { return app.port(); }
    @Override public void close() {
        timer.shutdownNow();
        room.shutdown();
        secretRelay.shutdown();
        if (turn != null) turn.close();
        try { app.stop(); }
        finally { if (accounts != null) accounts.close(); }
    }
}
