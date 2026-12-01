package br.com.batepapo.client;

import br.com.batepapo.protocol.VoiceConfig;
import dev.onvoid.webrtc.RTCStats;
import dev.onvoid.webrtc.RTCStatsType;
import dev.onvoid.webrtc.client.AudioMode;
import dev.onvoid.webrtc.client.CustomAudio;
import dev.onvoid.webrtc.client.PcmFormat;
import dev.onvoid.webrtc.client.Peer;
import dev.onvoid.webrtc.client.PeerOptions;
import dev.onvoid.webrtc.client.RemoteTrack;
import dev.onvoid.webrtc.client.SignalMessage;
import dev.onvoid.webrtc.client.WebRtc;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;

import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.fail;

@EnabledOnOs(OS.WINDOWS)
class ScreenAudioListeningTest {
    private static final String SCREEN_STREAM = "wavecove-screen";
    private static final PcmFormat PCM = PcmFormat.of(48_000, 1);

    @Test @Timeout(35)
    void olderSenderCanTransmitWhileOnlyTheMicrophonePlaysUntilTheViewerOptsIn() throws Exception {
        var receivingRuntime = new AtomicReference<WebRtc>();
        var states = new LinkedBlockingQueue<String>();
        var screenInput = new AtomicReference<CustomAudio>();
        try (var senderRuntime = headless();
             var receiver = new NativeVoiceEngine(() -> {
                 var rtc = headless();
                 receivingRuntime.set(rtc);
                 return rtc;
             }, rtc -> rtc.media().customAudio("local-microphone"));
             var input = Executors.newSingleThreadScheduledExecutor()) {
            var sender = senderRuntime.createPeer(PeerOptions.builder().polite(true)
                    .signaling(signal -> receiver.signal(signal.toJson())).build());
            receiver.enableScreenSharing(true);
            receiver.start(new VoiceConfig(List.of(), true),
                    signal -> sender.signal(SignalMessage.fromJson(ScreenSignal.unpack(signal))), states::add);
            var microphone = senderRuntime.media().customAudio("remote-microphone");
            sender.addTrack(microphone);
            awaitState(states, "connected");
            var receiverPeer = receivingRuntime.get().peers().getFirst();

            byte[] voiceTone = tone(400);
            byte[] screenTone = tone(700);
            input.scheduleAtFixedRate(() -> {
                microphone.push(voiceTone, PCM);
                var screen = screenInput.get();
                if (screen != null) screen.push(screenTone, PCM);
            }, 0, 10, MILLISECONDS);
            awaitMeters(receiverPeer, meters -> meters.voice.energy > 0);

            // An older sender sends computer audio without requiring a request from the viewer.
            receiver.signal(ScreenSignal.START);
            awaitState(states, "remotescreenstarted");
            var screen = senderRuntime.media().customAudio("wavecove-screen-audio");
            sender.addTrack(screen, SCREEN_STREAM);
            screenInput.set(screen);
            var muted = awaitMeters(receiverPeer, meters -> meters.screen.packets >= 20);
            assertEquals(0.0, muted.screen.energy, "No screen samples should reach playout before opt-in");

            receiver.listenToScreenAudio(true);
            awaitMeters(receiverPeer, meters -> meters.screen.level > 0.01 && meters.screen.energy > muted.screen.energy
                    && meters.voice.energy > muted.voice.energy);

            receiver.listenToScreenAudio(false);
            var silenced = awaitMeters(receiverPeer, meters -> meters.screen.level == 0.0);
            assertStillSilent(receiverPeer, silenced);

            receiver.listenToScreenAudio(true);
            var resumed = awaitMeters(receiverPeer, meters -> meters.screen.level > 0.01
                    && meters.screen.energy > silenced.screen.energy);
            receiver.signal(ScreenSignal.STOP);
            awaitState(states, "remotescreenstopped");
            var stopped = awaitMeters(receiverPeer, meters -> meters.screen.packets > resumed.screen.packets
                    && meters.screen.level == 0.0);
            receiver.signal(ScreenSignal.START);
            awaitState(states, "remotescreenstarted");
            assertStillSilent(receiverPeer, stopped);
        }
    }

    private static void assertStillSilent(Peer peer, Meters before) throws Exception {
        var after = awaitMeters(peer, meters -> meters.screen.packets >= before.screen.packets + 15
                && meters.voice.energy > before.voice.energy);
        assertEquals(before.screen.energy, after.screen.energy,
                "Computer-audio packets should keep arriving while only microphone audio plays");
    }

    private static Meters awaitMeters(Peer peer, Predicate<Meters> condition) throws Exception {
        long deadline = System.nanoTime() + SECONDS.toNanos(5);
        Meters meters;
        Collection<RTCStats> stats;
        do {
            stats = peer.stats().get(2, SECONDS).report().getStats().values();
            meters = new Meters(meter(stats, trackId(peer, false)), meter(stats, trackId(peer, true)));
            if (condition.test(meters)) return meters;
            Thread.sleep(45);
        } while (System.nanoTime() < deadline);
        var inbound = stats.stream().filter(stat -> stat.getType() == RTCStatsType.INBOUND_RTP).toList();
        return fail("Unexpected receive meters: " + meters + " from " + inbound);
    }

    private static String trackId(Peer peer, boolean screen) {
        return peer.remoteTracks().stream()
                .filter(RemoteTrack::isAudio)
                .filter(track -> track.streamIds().contains(SCREEN_STREAM) == screen)
                .map(RemoteTrack::id)
                .findFirst().orElse("");
    }

    private static Meter meter(Iterable<RTCStats> stats, String id) {
        for (var stat : stats) {
            var fields = stat.getAttributes();
            if (stat.getType() == RTCStatsType.INBOUND_RTP && id.equals(fields.get("trackIdentifier"))) {
                return new Meter(((Number) fields.get("packetsReceived")).longValue(),
                        ((Number) fields.get("totalAudioEnergy")).doubleValue(),
                        ((Number) fields.get("audioLevel")).doubleValue());
            }
        }
        return new Meter(0, 0, 0);
    }

    private static void awaitState(LinkedBlockingQueue<String> states, String expected) throws InterruptedException {
        long deadline = System.nanoTime() + SECONDS.toNanos(6);
        do {
            if (expected.equals(states.poll(100, MILLISECONDS))) return;
        } while (System.nanoTime() < deadline);
        fail("Missing state " + expected);
    }

    private static byte[] tone(int frequency) {
        var buffer = ByteBuffer.allocate(480 * Short.BYTES).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < 480; i++) {
            buffer.putShort((short) (12_000 * Math.sin(2 * Math.PI * frequency * i / 48_000)));
        }
        return buffer.array();
    }

    private static WebRtc headless() {
        return WebRtc.builder().audio(AudioMode.HEADLESS).build();
    }

    private record Meters(Meter voice, Meter screen) { }
    private record Meter(long packets, double energy, double level) { }
}
