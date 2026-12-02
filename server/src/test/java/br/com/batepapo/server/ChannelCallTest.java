package br.com.batepapo.server;

import br.com.batepapo.protocol.Event;
import br.com.batepapo.protocol.VoiceConfig;
import org.junit.jupiter.api.Test;

import java.util.*;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;

class ChannelCallTest {
    private final Map<String, List<Event>> inboxes = new HashMap<>();
    private final Map<String, String> channels = new HashMap<>();
    private final Object monitor = new Object();

    private ChannelCall<String> call(TurnCredentialsProvider turn) {
        return new ChannelCall<>(monitor, turn, name -> name, channels::get,
                (name, event) -> inboxes.computeIfAbsent(name, ignored -> new ArrayList<>()).add(event),
                event -> {});
    }

    private String join(ChannelCall<String> call, String name, String channel) {
        channels.put(name, channel);
        String id = UUID.randomUUID().toString();
        call.command(name, new Event("confjoin", id, null, null, null, null, null, null, channel));
        return id;
    }

    @Test void forwardsOnlyAlongAnActivePairAndKeepsOtherPairsWhenSomeoneLeaves() {
        var call = call(null);
        join(call, "Ana", "group-a");
        join(call, "Bia", "group-a");
        join(call, "Cris", "group-a");
        join(call, "Lia", "group-b");
        assertEquals(List.of("Ana", "Bia", "Cris"), call.roster("group-a").users());
        var peer = inboxes.get("Ana").stream().filter(e -> e.type().equals("confpeer") && e.name().equals("Bia")).findFirst().orElseThrow();
        var signal = new Event("confsignal", peer.id(), "Ana", "{}", null, null, null, null, "group-a");
        call.command("Cris", signal);
        call.command("Lia", signal);
        assertTrue(inboxes.get("Bia").stream().noneMatch(e -> e.type().equals("confsignal")));
        call.leave("Cris");
        call.command("Ana", signal);
        assertEquals("Ana", inboxes.get("Bia").getLast().name());
        assertEquals("confsignal", inboxes.get("Bia").getLast().type());
        assertEquals(List.of("Ana", "Bia"), call.roster("group-a").users());
    }

    @Test void reservesSixPlacesAndReleasesOneWhenSomeoneLeaves() {
        var call = call(null);
        for (int i = 0; i < 7; i++) join(call, "p" + i, "group");
        assertEquals("conferror", inboxes.get("p6").getLast().type());
        assertFalse(call.contains("p6"));
        call.leave("p1");
        join(call, "p6", "group");
        assertTrue(call.contains("p6"));
    }

    @Test void lateCredentialsCannotReviveAnAbandonedCall() throws Exception {
        var issued = new java.util.concurrent.CountDownLatch(1);
        var ice = new CompletableFuture<List<VoiceConfig.IceServer>>();
        var call = call(() -> { issued.countDown(); return ice; });
        synchronized (monitor) {
            join(call, "Ana", "group");
            call.leave("Ana");
        }
        assertTrue(issued.await(5, java.util.concurrent.TimeUnit.SECONDS));
        ice.complete(List.of(new VoiceConfig.IceServer(List.of("stun:example.test"), null, null)));
        synchronized (monitor) {
            assertFalse(call.contains("Ana"));
            assertTrue(call.roster("group").users().isEmpty());
        }
    }
}
