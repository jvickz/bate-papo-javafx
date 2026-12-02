package br.com.batepapo.server;

import br.com.batepapo.protocol.Event;
import br.com.batepapo.protocol.VoiceConfig;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;

/** Signaling for opted-in participants. Membership and sends are serialized by the Room monitor. */
final class ChannelCall<M> {
    private static final int CAPACITY = 6;
    private record Seat(String id, String channel) {}
    private final Object monitor;
    private final TurnCredentialsProvider turn;
    private final Function<M, String> name;
    private final Function<M, String> channel;
    private final BiConsumer<M, Event> send;
    private final Consumer<Event> broadcast;
    private final Map<M, Seat> seats = new LinkedHashMap<>();
    private final Map<M, Map<String, M>> pairs = new HashMap<>();

    ChannelCall(Object monitor, TurnCredentialsProvider turn, Function<M, String> name, Function<M, String> channel,
                BiConsumer<M, Event> send, Consumer<Event> broadcast) {
        this.monitor = monitor;
        this.turn = turn;
        this.name = name;
        this.channel = channel;
        this.send = send;
        this.broadcast = broadcast;
    }

    boolean contains(M member) { return seats.containsKey(member); }

    void command(M member, Event e) {
        String room = channel.apply(member);
        if (!Objects.equals(e.channel(), room) || e.id() == null || e.id().length() != 36) return;
        try { UUID.fromString(e.id()); } catch (IllegalArgumentException ignored) { return; }
        Seat seat = seats.get(member);
        switch (e.type()) {
            case "confjoin" -> {
                if (seat != null || seats.values().stream().filter(s -> s.channel().equals(room)).count() >= CAPACITY) {
                    send.accept(member, event("conferror", e.id(), null, "Chamada ocupada ou lotada (6 pessoas).", room));
                    return;
                }
                var joining = new Seat(e.id(), room);
                seats.put(member, joining);
                // A local development server can connect peers on the same network without TURN.
                var credentials = turn == null ? CompletableFuture.completedFuture(List.<VoiceConfig.IceServer>of())
                        : CompletableFuture.supplyAsync(turn::issue).thenCompose(stage -> stage);
                credentials.orTimeout(15, TimeUnit.SECONDS).whenComplete((ice, failure) -> {
                    synchronized (monitor) {
                        if (seats.get(member) != joining) return;
                        if (failure != null || ice == null || (turn != null && ice.isEmpty())) {
                            seats.remove(member);
                            send.accept(member, event("conferror", joining.id(), null, "Não foi possível preparar a chamada.", room));
                            return;
                        }
                        ready(member, joining, ice);
                    }
                });
            }
            case "confleave" -> { if (seat != null && seat.id().equals(e.id())) leave(member); }
            case "confsignal" -> {
                M other = pairs.getOrDefault(member, Map.of()).get(e.id());
                if (other != null && room.equals(channel.apply(other))) {
                    send.accept(other, event("confsignal", e.id(), name.apply(member), e.text(), room));
                }
            }
            default -> { }
        }
    }

    private void ready(M member, Seat seat, List<VoiceConfig.IceServer> ice) {
        var others = List.copyOf(pairs.keySet());
        pairs.put(member, new HashMap<>());
        send.accept(member, event("confready", seat.id(), null, new VoiceConfig(ice, false).encode(), seat.channel()));
        for (M other : others) {
            if (!pairs.containsKey(member)) return;
            if (!pairs.containsKey(other) || !seat.channel().equals(channel.apply(other))) continue;
            String id = UUID.randomUUID().toString();
            pairs.get(other).put(id, member);
            pairs.get(member).put(id, other);
            send.accept(other, event("confpeer", id, name.apply(member), "answer", seat.channel()));
            if (pairs.getOrDefault(member, Map.of()).containsKey(id))
                send.accept(member, event("confpeer", id, name.apply(other), "offer", seat.channel()));
        }
        broadcast.accept(roster(seat.channel()));
    }

    void leave(M member) {
        Seat seat = seats.remove(member);
        if (seat == null) return;
        var links = pairs.remove(member);
        if (links != null) for (var entry : links.entrySet()) {
            M other = entry.getValue();
            var remaining = pairs.get(other);
            if (remaining != null && remaining.remove(entry.getKey()) != null)
                send.accept(other, event("confleft", entry.getKey(), name.apply(member), null, seat.channel()));
        }
        broadcast.accept(roster(seat.channel()));
    }

    Event roster(String room) {
        var names = pairs.keySet().stream().filter(m -> room.equals(channel.apply(m))).map(name)
                .sorted(String.CASE_INSENSITIVE_ORDER).toList();
        return new Event("confroster", null, null, null, null, null, names, null, room);
    }

    private static Event event(String type, String id, String name, String text, String room) {
        return new Event(type, id, name, text, null, null, null, null, room);
    }
}
