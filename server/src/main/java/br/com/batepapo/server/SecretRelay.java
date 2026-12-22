package br.com.batepapo.server;

import br.com.batepapo.protocol.Protocol;
import io.javalin.websocket.WsConfig;
import io.javalin.websocket.WsContext;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** In-memory rendezvous for a single pair. The shared invite secret stays on the clients. */
final class SecretRelay {
    private static final Pattern ROOM_ID = Pattern.compile("[0-9a-f]{32}");
    private static final Pattern FRAME = Pattern.compile("DATA\\.[A-Za-z0-9_-]{22,}+");
    private static final int MAX_ROOMS = 32;
    private static final long WAIT_TIMEOUT = Duration.ofMinutes(10).toNanos();
    private static final Duration IDLE_TIMEOUT = Duration.ofMinutes(30);
    private final Map<String, Pair> rooms = new HashMap<>();
    // A path without the room identifier keeps it out of HTTP access logs.
    private record Pending(SocketPeer socket, long since) {}
    private final Map<String, Pending> pending = new HashMap<>();
    private final Map<String, String> membership = new HashMap<>();
    private static final long JOIN_TIMEOUT = Duration.ofSeconds(10).toNanos();
    private boolean stopping;

    // Charge tiny frames a minimum size to bound both bytes and dispatches per participant.
    static final class FrameBudget {
        private int burstBytes = 64 * 1024;
        private int bytesPerSecond = 32 * 1024;
        private int minCharge = 2048;
        private double credit = burstBytes;
        private long updated;

        FrameBudget(long now) { updated = now; }

        void enableMedia() {
            burstBytes = 256 * 1024;
            bytesPerSecond = 512 * 1024;
            minCharge = 8192;
            credit = burstBytes;
        }

        boolean admit(int frameBytes, long now) {
            credit = Math.min(burstBytes, credit + (now - updated) * (bytesPerSecond / 1_000_000_000.0));
            updated = now;
            int cost = Math.max(minCharge, frameBytes);
            if (cost > credit) return false;
            credit -= cost;
            return true;
        }
    }

    private record Member(String sessionId, SocketPeer socket, FrameBudget budget, boolean media, boolean leaveNotice) {
        Member(WsContext ctx) {
            this(ctx.sessionId, new SocketPeer(ctx.session), new FrameBudget(System.nanoTime()),
                    "1".equals(ctx.queryParam("media")), "1".equals(ctx.queryParam("leave")));
        }
    }

    private static final class Pair {
        final Member host;
        Member guest;
        long lastActivity = System.nanoTime();

        Pair(Member host) { this.host = host; }

        Member find(String sessionId) {
            if (host.sessionId.equals(sessionId)) return host;
            return guest != null && guest.sessionId.equals(sessionId) ? guest : null;
        }
    }

    void configure(WsConfig ws) {
        ws.onConnect(this::awaitJoin);
        handlers(ws);
    }

    // Existing releases send the room in the path. They can still join a new client.
    void configureLegacy(WsConfig ws) {
        ws.onConnect(ctx -> open(ctx, ctx.pathParam("room"), ctx.pathParam("slot")));
        handlers(ws);
    }

    private void handlers(WsConfig ws) {
        ws.onMessage(ctx -> receive(ctx, ctx.message()));
        ws.onBinaryMessage(ctx -> ctx.closeSession(1003, "Formato inválido."));
        ws.onClose(this::depart);
        ws.onError(this::depart);
    }

    private synchronized void awaitJoin(WsContext ctx) {
        if (stopping || pending.size() >= MAX_ROOMS * 2) {
            ctx.closeSession(1008, "Sala indisponível.");
            return;
        }
        ctx.session.setIdleTimeout(Duration.ofNanos(JOIN_TIMEOUT));
        pending.put(ctx.sessionId, new Pending(new SocketPeer(ctx.session), System.nanoTime()));
    }

    private synchronized void open(WsContext ctx, String id, String slot) {
        var pair = rooms.get(id);
        if (!stopping && ROOM_ID.matcher(id).matches()) {
            ctx.session.setIdleTimeout(IDLE_TIMEOUT);
            if ("host".equals(slot) && pair == null && rooms.size() < MAX_ROOMS) {
                var host = new Member(ctx);
                membership.put(ctx.sessionId, id);
                rooms.put(id, new Pair(host));
                host.socket.send("WAIT");
                return;
            }
            if ("guest".equals(slot) && pair != null && pair.guest == null) {
                membership.put(ctx.sessionId, id);
                pair.guest = new Member(ctx);
                pair.lastActivity = System.nanoTime();
                boolean media = pair.host.media && pair.guest.media;
                if (media) {
                    pair.host.budget.enableMedia();
                    pair.guest.budget.enableMedia();
                }
                String ready = media ? "READY.MEDIA" : "READY";
                pair.host.socket.send(ready);
                pair.guest.socket.send(ready);
                return;
            }
        }
        ctx.closeSession(1008, "Sala indisponível.");
    }

    private synchronized void receive(WsContext ctx, String frame) {
        var joining = pending.remove(ctx.sessionId);
        if (joining != null) {
            int separator = frame.indexOf('.');
            if (separator < 4 || separator > 5 || frame.length() != separator + 33
                    || System.nanoTime() - joining.since >= JOIN_TIMEOUT) {
                ctx.closeSession(1008, "Sala indisponível.");
                return;
            }
            open(ctx, frame.substring(separator + 1), frame.substring(0, separator));
            return;
        }
        String id = membership.get(ctx.sessionId);
        var pair = rooms.get(id);
        var sender = pair == null ? null : pair.find(ctx.sessionId);
        if (sender == null) return;
        if ("LEAVE".equals(frame)) {
            finish(id, sender);
            return;
        }
        long now = System.nanoTime();
        if (pair.guest == null || frame.length() > Protocol.MAX_BYTES ||
                !sender.budget.admit(frame.length(), now) || !FRAME.matcher(frame).matches()) {
            finish(id);
            return;
        }
        pair.lastActivity = now;
        var recipient = sender == pair.host ? pair.guest : pair.host;
        recipient.socket.send(frame);
    }

    private synchronized void depart(WsContext ctx) {
        pending.remove(ctx.sessionId);
        String id = membership.get(ctx.sessionId);
        var pair = rooms.get(id);
        // A late close from an old socket must not tear down a new pair.
        if (pair != null && pair.find(ctx.sessionId) != null) finish(id);
    }

    synchronized void expire() {
        long now = System.nanoTime();
        for (var id : List.copyOf(pending.keySet())) {
            var joining = pending.get(id);
            if (joining != null && now - joining.since >= JOIN_TIMEOUT) pending.remove(id).socket.close();
        }
        for (var id : List.copyOf(rooms.keySet())) {
            var pair = rooms.get(id);
            long timeout = pair.guest == null ? WAIT_TIMEOUT : IDLE_TIMEOUT.toNanos();
            if (now - pair.lastActivity >= timeout) finish(id);
        }
    }

    synchronized void shutdown() {
        stopping = true;
        for (var joining : List.copyOf(pending.values())) joining.socket.close();
        pending.clear();
        for (var id : List.copyOf(rooms.keySet())) finish(id);
    }

    private void finish(String id) {
        finish(id, null);
    }

    private void finish(String id, Member leaving) {
        var pair = rooms.remove(id);
        if (pair == null) return;
        membership.remove(pair.host.sessionId);
        if (pair.guest != null) membership.remove(pair.guest.sessionId);
        // Drain the notice before closing. Older clients only understand DATA after pairing.
        if (leaving != null && pair.guest != null) {
            Member other = leaving == pair.host ? pair.guest : pair.host;
            if (other.leaveNotice) other.socket.send("LEFT");
        }
        pair.host.socket.close();
        if (pair.guest != null) pair.guest.socket.close();
    }
}
