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
                (name, event) -> inboxes.computeIfAbsent(name, ignored -> new ArrayList<>()).add(event));
    }

    private String join(ChannelCall<String> call, String name, String channel) {
        return join(call, name, channel, false);
    }

    private String join(ChannelCall<String> call, String name, String channel, boolean screen) {
        channels.put(name, channel);
        String id = UUID.randomUUID().toString();
        call.command(name, new Event("confjoin", id, null, screen ? VoiceConfig.SCREEN_CAPABILITY : null, null, null, null, null, channel));
        return id;
    }

    @Test void forwardsOnlyAlongAnActivePairAndKeepsOtherPairsWhenSomeoneLeaves() {
        var call = call(null);
        join(call, "Ana", "group-a");
        join(call, "Bia", "group-a");
        join(call, "Cris", "group-a");
        join(call, "Lia", "group-b");
        assertEquals(List.of("Ana", "Bia", "Cris"), inboxes.get("Ana").getLast().users());
        var peer = inboxes.get("Ana").stream().filter(e -> e.type().equals("confpeer") && e.name().equals("Bia")).findFirst().orElseThrow();
        var signal = new Event("confsignal", peer.id(), "Ana", "{}", null, null, null, null, "group-a");
        call.command("Cris", signal);
        call.command("Lia", signal);
        assertTrue(inboxes.get("Bia").stream().noneMatch(e -> e.type().equals("confsignal")));
        int deliveredBeforeLeaving = inboxes.get("Cris").size();
        call.leave("Cris");
        assertEquals(List.of("Ana", "Bia"), inboxes.get("Bia").getLast().users());
        call.command("Ana", signal);
        assertEquals("Ana", inboxes.get("Bia").getLast().name());
        assertEquals("confsignal", inboxes.get("Bia").getLast().type());
        assertEquals(deliveredBeforeLeaving, inboxes.get("Cris").size());
    }

    @Test void negotiatesScreenForEachPairAndKeepsAnAudioOnlyParticipantCompatible() {
        var call = call(null);
        join(call, "Ana", "group", true);
        join(call, "Bia", "group", true);
        join(call, "Cris", "group", false);
        var ana = inboxes.get("Ana").stream().filter(e -> e.type().equals("confpeer")).toList();
        assertEquals(List.of("answer-screen", "answer"), ana.stream().map(Event::text).toList());
        assertTrue(call.screenPair("Ana", ana.getFirst().id()));
        assertFalse(call.screenPair("Ana", ana.getLast().id()));
        assertFalse(call.screenPair("Cris", ana.getFirst().id()));
        assertEquals("offer-screen", inboxes.get("Bia").stream().filter(e -> e.type().equals("confpeer")).findFirst().orElseThrow().text());
        assertTrue(inboxes.get("Cris").stream().filter(e -> e.type().equals("confpeer")).allMatch(e -> e.text().equals("offer")));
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
            assertFalse(inboxes.containsKey("Ana"));
        }
    }
}
