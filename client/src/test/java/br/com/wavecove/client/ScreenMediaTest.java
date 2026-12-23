package br.com.wavecove.client;

import br.com.wavecove.protocol.Event;
import br.com.wavecove.protocol.Protocol;
import br.com.wavecove.protocol.VoiceConfig;
import dev.onvoid.webrtc.client.*;
import dev.onvoid.webrtc.media.video.NativeI420Buffer;
import dev.onvoid.webrtc.media.video.VideoFrame;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

@EnabledOnOs(OS.WINDOWS)
class ScreenMediaTest {
    private static final VoiceEngine.Screen MONITOR = new VoiceEngine.Screen(11, "Monitor de teste");

    private static class MonitorCapture implements ScreenCapture {
        final AtomicInteger opened = new AtomicInteger();
        final AtomicReference<CustomVideo> capture = new AtomicReference<>();
        @Override public List<VoiceEngine.Screen> displays(WebRtc rtc) { return List.of(MONITOR); }
        @Override public LocalVideo open(WebRtc rtc, VoiceEngine.Screen selected) {
            assertEquals(MONITOR, selected);
            opened.incrementAndGet();
            var track = rtc.media().customVideo("screen-test");
            capture.set(track);
            return track;
        }
    }

    @Test @Timeout(15)
    void soloPreviewDecodesSelectedSyntheticDisplayAndReleasesCaptureWithoutCreatingAPeer() throws Exception {
        var capture = new MonitorCapture();
        var opened = new CompletableFuture<WebRtc>();
        var closed = new CountDownLatch(1);
        try (var engine = new NativeVoiceEngine(() -> {
            var rtc = WebRtc.builder().audio(AudioMode.HEADLESS).build();
            opened.complete(rtc);
            return rtc;
        }, rtc -> { throw new AssertionError("A prévia não utiliza microfone"); }, capture);
             var preview = engine.createScreenPreview()) {
            assertEquals(List.of(MONITOR), preview.screens().get(5, SECONDS));
            assertEquals(0, capture.opened.get());
            var colors = new LinkedBlockingQueue<List<Integer>>();
            preview.start(MONITOR, frame -> colors.offer(readColor(frame)), () -> {}).get(5, SECONDS);
            var video = capture.capture.get();
            video.onEnded(closed::countDown);
            assertReceivesRed(video, colors);
            assertTrue(opened.get().peers().isEmpty());
        }
        assertTrue(closed.await(4, SECONDS), "A captura selecionada deve ser liberada ao sair.");
    }

    @Test @Timeout(55)
    void sendsOnlySelectedScreenAndReceivesDecodedColorEvenAfterRestartingTheShare() throws Exception {
        var source = new MonitorCapture();
        var reverseSource = new MonitorCapture();
        try (var sender = engine(source); var receiver = engine(reverseSource)) {
            var sendStates = new LinkedBlockingQueue<String>();
            var receiveStates = new LinkedBlockingQueue<String>();
            var sentSignals = new LinkedBlockingQueue<String>();
            var colors = new LinkedBlockingQueue<List<Integer>>();
            receiver.enableScreenSharing(true);
            sender.enableScreenSharing(true);
            receiver.start(new VoiceConfig(List.of(), false), signal -> {
                sentSignals.add(signal);
                sender.signal(signal);
            }, receiveStates::add);
            sender.start(new VoiceConfig(List.of(), true), signal -> {
                sentSignals.add(signal);
                receiver.signal(signal);
            }, sendStates::add);
            receiver.onScreenFrame(frame -> colors.offer(readColor(frame)));
            var reverseColors = new LinkedBlockingQueue<List<Integer>>();
            sender.onScreenFrame(frame -> reverseColors.offer(readColor(frame)));
            awaitState(sendStates, "connected");
            awaitState(receiveStates, "connected");
            assertEquals(List.of(MONITOR), sender.screens().get(5, SECONDS));
            assertEquals(0, source.opened.get());
            assertTrue(sentSignals.stream().map(ScreenSignal::unpack).noneMatch(s -> s.contains("m=video")));
            sender.startScreen(new VoiceEngine.Screen(77, "indisponível"));
            awaitState(sendStates, "screenfailed");
            assertEquals(0, source.opened.get());
            for (int round = 1; round <= 2; round++) {
                colors.clear();
                sender.startScreen(MONITOR);
                awaitState(sendStates, "screenstarted");
                awaitState(receiveStates, "remotescreenstarted");
                var track = source.capture.get();
                assertEquals(round, source.opened.get());
                assertReceivesRed(track, colors);
                if (round == 1) {
                    receiver.onScreenFrame(null);
                    var reopened = new LinkedBlockingQueue<List<Integer>>();
                    receiver.onScreenFrame(frame -> reopened.offer(readColor(frame)));
                    assertReceivesRed(track, reopened);
                    receiver.onScreenFrame(frame -> colors.offer(readColor(frame)));
                    receiver.startScreen(MONITOR);
                    awaitState(receiveStates, "screenstarted");
                    awaitState(sendStates, "remotescreenstarted");
                    assertReceivesRed(reverseSource.capture.get(), reverseColors);
                    assertReceivesRed(track, colors);
                    receiver.stopScreen();
                    awaitState(receiveStates, "screenstopped");
                    awaitState(sendStates, "remotescreenstopped");
                    assertTrue(reverseSource.capture.get().isEnded());
                }
                sender.stopScreen();
                awaitState(sendStates, "screenstopped");
                awaitState(receiveStates, "remotescreenstopped");
                assertTrue(track.isEnded(), "Stopping screen sharing releases capture without ending the voice call");
            }
            int maxDescription = sentSignals.stream().mapToInt(s -> s.getBytes(java.nio.charset.StandardCharsets.UTF_8).length).max().orElseThrow();
            assertTrue(maxDescription <= 10 * 1024, "The largest signal must fit the chat server limit: " + maxDescription);
            String id = java.util.UUID.randomUUID().toString();
            int maxEnvelope = sentSignals.stream()
                    .map(s -> Protocol.encode(new Event("callsignal", id, "Contato", s, null, null, null, null, "geral")))
                    .mapToInt(s -> s.getBytes(java.nio.charset.StandardCharsets.UTF_8).length)
                    .max().orElseThrow();
            assertTrue(maxEnvelope <= Protocol.MAX_BYTES);
            System.out.printf("Screen signaling maxima: %d bytes, %d bytes with chat envelope.%n", maxDescription, maxEnvelope);
        }
    }

    @Test @Timeout(30)
    void optInSharesComputerSoundWithMicrophoneMutedAndStopsCaptureWithVideo() throws Exception {
        var input = new AtomicReference<Consumer<byte[]>>();
        var failure = new AtomicReference<Consumer<Throwable>>();
        var started = new LinkedBlockingQueue<Boolean>();
        var closed = new AtomicInteger();
        var microphone = new AtomicReference<CustomAudio>();
        var capture = new MonitorCapture();
        try (var remote = WebRtc.builder().audio(AudioMode.HEADLESS).build();
             var sender = new NativeVoiceEngine(() -> WebRtc.builder().audio(AudioMode.HEADLESS).build(), rtc -> {
                 var track = rtc.media().customAudio("microphone-test");
                 microphone.set(track);
                 return track;
             }, capture, (samples, error) -> {
                 input.set(samples);
                 failure.set(error);
                 started.add(true);
                 return closed::incrementAndGet;
             })) {
            var states = new LinkedBlockingQueue<String>();
            var decoded = new LinkedBlockingQueue<Short>();
            var peer = remote.createPeer(PeerOptions.builder().polite(true)
                    .signaling(signal -> sender.signal(signal.toJson())).build());
            peer.onTrack(track -> {
                if (track.isAudio() && track.streamIds().contains("wavecove-screen")) {
                    track.asAudio().onAudio(chunk -> {
                        var samples = ByteBuffer.wrap(chunk.samples()).order(ByteOrder.LITTLE_ENDIAN);
                        while (samples.remaining() >= Short.BYTES) {
                            short sample = samples.getShort();
                            if (Math.abs((int) sample) > 500) {
                                decoded.offer(sample);
                                break;
                            }
                        }
                    });
                }
            });
            sender.enableScreenSharing(true);
            sender.start(new VoiceConfig(List.of(), true), signal -> {
                if (!ScreenSignal.START.equals(signal) && !ScreenSignal.STOP.equals(signal)) {
                    peer.signal(SignalMessage.fromJson(ScreenSignal.unpack(signal)));
                }
            }, states::add);
            awaitState(states, "connected");

            sender.startScreen(MONITOR);
            awaitState(states, "screenstarted");
            assertNull(input.get(), "Screen sharing does not capture computer sound by default");
            sender.stopScreen();
            awaitState(states, "screenstopped");

            sender.setMuted(true);
            sender.startScreen(MONITOR, true);
            awaitState(states, "screenstarted");
            assertNotNull(started.poll(5, SECONDS), "Opting in must start computer-audio capture");
            assertFalse(microphone.get().isEnabled());
            assertNotNull(input.get());
            var tone = ByteBuffer.allocate(480 * 2 * Short.BYTES).order(ByteOrder.LITTLE_ENDIAN);
            for (int i = 0; i < 480; i++) {
                short sample = (short) (10000 * Math.sin(2 * Math.PI * 440 * i / 48000));
                tone.putShort(sample).putShort(sample);
            }
            assertReceivesAudio(input.get(), tone.array(), decoded);

            failure.get().accept(new IllegalStateException("Simulated device loss"));
            awaitState(states, "screenaudiofailed");
            assertEquals(1, closed.get());
            assertFalse(capture.capture.get().isEnded(), "Losing capture must preserve screen video");
            assertFalse(microphone.get().isEnded(), "Losing capture must preserve the microphone");
            assertEquals(PeerState.CONNECTED, peer.state());
            sender.stopScreen();
            awaitState(states, "screenstopped");
            sender.startScreen(MONITOR, true);
            awaitState(states, "screenstarted");
            assertNotNull(started.poll(5, SECONDS), "Restarting the share must restart capture");
            decoded.clear();
            assertReceivesAudio(input.get(), tone.array(), decoded);
            sender.stopScreen();
            awaitState(states, "screenstopped");
            assertEquals(2, closed.get(), "Stopping sharing must release computer audio capture");
            assertFalse(microphone.get().isEnded());
        }
    }

    private static void assertReceivesAudio(Consumer<byte[]> input, byte[] tone, BlockingQueue<Short> decoded)
            throws InterruptedException {
        for (int attempt = 0; attempt < 120; attempt++) {
            input.accept(tone);
            if (decoded.poll(25, TimeUnit.MILLISECONDS) != null) return;
        }
        fail("The second WebRTC peer must decode computer audio independently of the microphone");
    }

    private static List<Integer> readColor(VoiceEngine.Frame frame) {
        try (frame) {
            byte[] pixels = frame.bgra();
            int offset = ((frame.height() / 2) * frame.width() + frame.width() / 2) * 4;
            return List.of(pixels[offset] & 255, pixels[offset + 1] & 255,
                    pixels[offset + 2] & 255, pixels[offset + 3] & 255);
        }
    }

    private static void assertReceivesRed(CustomVideo track, BlockingQueue<List<Integer>> colors) throws Exception {
        var frame = redFrame(320, 180);
        try {
            List<Integer> bgra = null;
            for (int i = 0; i < 70 && bgra == null; i++) {
                track.push(frame);
                bgra = colors.poll(65, TimeUnit.MILLISECONDS);
            }
            assertNotNull(bgra, "Screen receiver must decode the RTP video stream");
            assertTrue(bgra.get(0) < 40 && bgra.get(1) < 40 && bgra.get(2) > 210 && bgra.get(3) == 255, bgra.toString());
        } finally { frame.release(); }
    }

    @Test @Timeout(45)
    void decodesHighResolutionScreenAndReleasesCaptureOnHangup() throws Exception {
        var source = new MonitorCapture();
        var sender = engine(source);
        try (sender; var receiver = engine(new MonitorCapture())) {
            var sendStates = new LinkedBlockingQueue<String>();
            var receiveStates = new LinkedBlockingQueue<String>();
            var sizes = new LinkedBlockingQueue<List<Integer>>();
            receiver.enableScreenSharing(true);
            sender.enableScreenSharing(true);
            receiver.onScreenFrame(frame -> {
                try (frame) { sizes.offer(List.of(frame.width(), frame.height())); }
            });
            receiver.start(new VoiceConfig(List.of(), false), sender::signal, receiveStates::add);
            sender.start(new VoiceConfig(List.of(), true), receiver::signal, sendStates::add);
            awaitState(sendStates, "connected");
            awaitState(receiveStates, "connected");
            sender.startScreen(MONITOR);
            awaitState(sendStates, "screenstarted");
            awaitState(receiveStates, "remotescreenstarted");
            var track = source.capture.get();
            var frame = redFrame(3840, 2160);
            int largestWidth = 0, largestHeight = 0;
            try {
                for (int i = 0; i < 110 && largestWidth < 3840; i++) {
                    track.push(frame);
                    var size = sizes.poll(75, TimeUnit.MILLISECONDS);
                    if (size != null && size.get(0) > largestWidth) {
                        largestWidth = size.get(0);
                        largestHeight = size.get(1);
                    }
                }
            } finally { frame.release(); }
            System.out.printf("3840x2160 synthetic screen: largest decoded frame was %dx%d.%n", largestWidth, largestHeight);
            assertTrue(largestWidth >= 1920 && largestHeight >= 1080);
            sender.close();
            long deadline = System.nanoTime() + SECONDS.toNanos(5);
            while (!track.isEnded() && System.nanoTime() < deadline) Thread.sleep(20);
            assertTrue(track.isEnded());
        }
    }

    @Test void rejectsExcessiveDescriptionsDuringPackingAndUnpacking() throws Exception {
        String text = "m=video meaningful description ".repeat(1024);
        assertEquals(text, ScreenSignal.unpack(ScreenSignal.pack(text)));
        byte[] input = new byte[64 * 1024 + 1];
        assertThrows(IllegalArgumentException.class, () -> ScreenSignal.pack("a".repeat(input.length)));
        var compressed = new java.io.ByteArrayOutputStream();
        try (var z = new java.util.zip.DeflaterOutputStream(compressed)) { z.write(input); }
        String data = java.util.Base64.getEncoder().encodeToString(compressed.toByteArray());
        assertThrows(IllegalArgumentException.class, () -> ScreenSignal.unpack("{\"screenSdp\":\"" + data + "\"}"));
    }

    private static NativeVoiceEngine engine(ScreenCapture capture) {
        return new NativeVoiceEngine(() -> WebRtc.builder().audio(AudioMode.HEADLESS).build(),
                rtc -> rtc.media().customAudio("audio-test"), capture);
    }

    private static void awaitState(BlockingQueue<String> states, String expected) throws InterruptedException {
        long end = System.nanoTime() + SECONDS.toNanos(8);
        java.util.ArrayList<String> seen = new java.util.ArrayList<>();
        while (System.nanoTime() < end) {
            String state = states.poll(100, TimeUnit.MILLISECONDS);
            if (expected.equals(state)) return;
            if (state != null) seen.add(state);
        }
        fail("Missing state " + expected + "; observed " + seen);
    }

    private static VideoFrame redFrame(int width, int height) {
        var data = NativeI420Buffer.allocate(width, height);
        fill(data.getDataY(), 81);
        fill(data.getDataU(), 90);
        fill(data.getDataV(), 240);
        return new VideoFrame(data, 0);
    }

    private static void fill(ByteBuffer plane, int value) {
        while (plane.hasRemaining()) plane.put((byte)value);
    }
}
