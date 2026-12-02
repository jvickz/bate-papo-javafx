package br.com.batepapo.client;

import br.com.batepapo.protocol.Event;
import dev.onvoid.webrtc.client.*;
import javafx.application.Platform;
import javafx.scene.control.Button;

import java.io.*;
import java.nio.*;
import java.util.List;
import java.util.concurrent.*;

/** Drives the Windows conference panel and native WebRTC audio using a generated microphone signal. */
public final class ConferenceDesktopPeer {
    private final List<WebRtc> runtimes = new CopyOnWriteArrayList<>();
    private final List<CustomAudio> microphones = new CopyOnWriteArrayList<>();
    private ConferencePanel panel;
    private final ChatConnection connection = new ChatConnection(this::receive, ignored -> {});
    private String channel;

    private VoiceEngine engine() {
        return new NativeVoiceEngine(() -> {
            var rtc = WebRtc.builder().audio(AudioMode.HEADLESS).build();
            runtimes.add(rtc);
            return rtc;
        }, rtc -> {
            var mic = rtc.media().customAudio("wavecove-test");
            microphones.add(mic);
            return mic;
        });
    }

    private void receive(Event e) {
        Platform.runLater(() -> {
            if (e.type().equals("welcome") && channel.equals(e.channel())) {
                panel.context(channel, true);
                ((Button) panel.lookup("#channelCallAction")).fire();
            } else if (e.type().startsWith("conf")) panel.receive(e);
        });
    }

    private boolean inbound(WebRtc rtc) {
        try {
            return rtc.peers().getFirst().stats().get(1, TimeUnit.SECONDS).inboundAudio().stream()
                    .anyMatch(stat -> stat.packetsReceived() != null && stat.packetsReceived() > 5);
        } catch (Exception ignored) { return false; }
    }

    private void run(String origin, String name, String channel, int expected) throws Exception {
        this.channel = channel;
        var input = new BufferedReader(new InputStreamReader(System.in));
        String token = input.readLine();
        var started = new CountDownLatch(1);
        Platform.startup(() -> {
            panel = new ConferencePanel(connection::conference, this::engine);
            started.countDown();
        });
        started.await();
        var audio = Executors.newSingleThreadScheduledExecutor();
        try {
            var tone = ByteBuffer.allocate(960 * 2).order(ByteOrder.LITTLE_ENDIAN);
            for (int i = 0; i < 960; i++) tone.putShort((short)(12000 * Math.sin(2 * Math.PI * 500 * i / 48000)));
            audio.scheduleAtFixedRate(() -> {
                for (var mic : microphones) {
                    try { mic.push(tone.array(), PcmFormat.of(48000, 1)); }
                    catch (RuntimeException ignored) { /* A participant may just have disconnected. */ }
                }
            }, 0, 20, TimeUnit.MILLISECONDS);
            connection.connect(origin, name, token, channel);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(45);
            while (runtimes.stream().filter(this::inbound).count() < expected) {
                if (System.nanoTime() > deadline) throw new AssertionError("Missing remote RTP audio in Windows");
                Thread.sleep(100);
            }
            System.out.println("WINDOWS_AUDIO_OK");
            input.readLine();
        } finally {
            audio.shutdownNow();
            var closed = new CountDownLatch(1);
            Platform.runLater(() -> { panel.disconnect(); closed.countDown(); });
            closed.await(3, TimeUnit.SECONDS);
            connection.close();
            Platform.exit();
        }
    }

    public static void main(String[] args) throws Exception {
        new ConferenceDesktopPeer().run(args[0], args[1], args[2], Integer.parseInt(args[3]));
    }
}
