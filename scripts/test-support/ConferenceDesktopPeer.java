package br.com.batepapo.client;

import br.com.batepapo.protocol.Event;
import dev.onvoid.webrtc.client.*;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.image.ImageView;
import javafx.stage.Stage;
import javafx.stage.Window;
import dev.onvoid.webrtc.media.video.NativeI420Buffer;
import dev.onvoid.webrtc.media.video.VideoFrame;

import java.io.*;
import java.nio.*;
import java.util.List;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;

/** Drives the Windows conference panel and native WebRTC audio using a generated microphone signal. */
public final class ConferenceDesktopPeer {
    private final List<WebRtc> runtimes = new CopyOnWriteArrayList<>();
    private final List<CustomAudio> microphones = new CopyOnWriteArrayList<>();
    private final List<CustomVideo> screens = new CopyOnWriteArrayList<>();
    private static final VoiceEngine.Screen MONITOR = new VoiceEngine.Screen(1, "Monitor de teste");
    private ConferencePanel panel;
    private ProfileAvatars profiles;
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
        }, new ScreenCapture() {
            public List<VoiceEngine.Screen> displays(WebRtc rtc) { return List.of(MONITOR); }
            public LocalVideo open(WebRtc rtc, VoiceEngine.Screen selected) {
                if (!MONITOR.equals(selected)) throw new IllegalArgumentException();
                var video = rtc.media().customVideo("wavecove-test-screen");
                screens.add(video);
                return video;
            }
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

    private void awaitUi(BooleanSupplier action) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(25);
        while (System.nanoTime() < end) {
            var result = new FutureTask<Boolean>(action::getAsBoolean);
            Platform.runLater(result);
            if (result.get(5, TimeUnit.SECONDS)) return;
            Thread.sleep(100);
        }
        throw new AssertionError("O controle esperado não ficou disponível.");
    }

    private boolean click(String id) {
        var button = (Button)panel.lookup("#" + id);
        if (button == null || !button.isVisible() || button.isDisabled()) return false;
        Platform.runLater(button::fire);
        return true;
    }

    private void receiveScreen(String browserName) throws Exception {
        awaitUi(() -> click("watchScreen-" + browserName));
        awaitUi(() -> {
            var view = (ImageView)panel.lookup("#channelScreenImage");
            if (view == null || view.getImage() == null) return false;
            var frame = view.getImage();
            var color = frame.getPixelReader().getColor((int)frame.getWidth()/2, (int)frame.getHeight()/2);
            return color.getGreen() > 0.7 && color.getRed() < 0.3;
        });
        System.out.println("WINDOWS_VIDEO_OK");
    }

    private void shareScreen() throws Exception {
        awaitUi(() -> click("channelShareScreen"));
        awaitUi(() -> {
            for (var window : List.copyOf(Window.getWindows())) {
                var picker = window.getScene().lookup("#screenPicker");
                if (picker instanceof DialogPane dialog) {
                    ((Button)dialog.lookupButton(ButtonType.OK)).fire();
                    return true;
                }
            }
            return false;
        });
        awaitUi(() -> {
            var view = (ImageView) panel.lookup("#localScreenImage");
            if (view == null || view.getImage() == null) return false;
            var frame = view.getImage();
            var color = frame.getPixelReader().getColor((int) frame.getWidth()/2, (int) frame.getHeight()/2);
            return color.getRed() > 0.7 && color.getGreen() < 0.3;
        });
        System.out.println("WINDOWS_PREVIEW_OK");
    }

    private void checkAudio(int expected, String name, String browserName) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(45);
        while (runtimes.stream().filter(this::inbound).count() < expected) {
            if (System.nanoTime() > deadline) throw new AssertionError("Missing remote RTP audio in Windows");
            Thread.sleep(100);
        }
        awaitUi(() -> panel.lookupAll(".call-tile").size() == expected + 1
                && panel.lookup("#callTile-" + name) != null
                && panel.lookup("#callTile-" + browserName) != null);
        System.out.println("WINDOWS_AUDIO_OK");
    }

    private static VideoFrame redFrame() {
        var data = NativeI420Buffer.allocate(320, 180);
        fill(data.getDataY(), 81);
        fill(data.getDataU(), 90);
        fill(data.getDataV(), 240);
        return new VideoFrame(data, 0);
    }

    private static void fill(ByteBuffer plane, int value) {
        while (plane.hasRemaining()) plane.put((byte)value);
    }

    private void run(String origin, String name, String channel, int expected, String browserName) throws Exception {
        this.channel = channel;
        var input = new BufferedReader(new InputStreamReader(System.in));
        String token = input.readLine();
        var started = new CountDownLatch(1);
        Platform.startup(() -> {
            panel = new ConferencePanel(connection::conference, this::engine);
            profiles = new ProfileAvatars(origin, name, token);
            panel.setProfiles(profiles, name);
            var stage = new Stage();
            stage.setScene(new Scene(panel, 780, 480));
            stage.setX(-10000);
            stage.show();
            started.countDown();
        });
        started.await();
        var audio = Executors.newSingleThreadScheduledExecutor();
        var red = redFrame();
        try {
            var tone = ByteBuffer.allocate(960 * 2).order(ByteOrder.LITTLE_ENDIAN);
            for (int i = 0; i < 960; i++) tone.putShort((short)(12000 * Math.sin(2 * Math.PI * 500 * i / 48000)));
            audio.scheduleAtFixedRate(() -> {
                for (var mic : microphones) {
                    try { mic.push(tone.array(), PcmFormat.of(48000, 1)); }
                    catch (RuntimeException ignored) { /* A participant may just have disconnected. */ }
                }
            }, 0, 20, TimeUnit.MILLISECONDS);
            audio.scheduleAtFixedRate(() -> {
                for (var screen : screens) {
                    try { if (!screen.isEnded()) screen.push(red); }
                    catch (RuntimeException ignored) { /* Capture may have just stopped. */ }
                }
            }, 0, 100, TimeUnit.MILLISECONDS);
            connection.connect(origin, name, token, channel);
            for (String command; (command = input.readLine()) != null && !command.equals("close");) {
                switch (command) {
                    case "audio" -> checkAudio(expected, name, browserName);
                    case "solo" -> {
                        awaitUi(() -> panel.lookupAll(".call-tile").size() == 1
                                && panel.lookup("#callTile-" + name) != null);
                        System.out.println("WINDOWS_SOLO");
                    }
                    case "receive" -> receiveScreen(browserName);
                    case "share" -> shareScreen();
                    case "stop" -> {
                        awaitUi(() -> click("channelShareScreen"));
                        awaitUi(() -> panel.lookup("#localScreenImage") == null);
                        System.out.println("WINDOWS_STOPPED");
                    }
                    default -> throw new IllegalArgumentException(command);
                }
            }
        } finally {
            audio.shutdownNow();
            audio.awaitTermination(3, TimeUnit.SECONDS);
            red.release();
            var closed = new CountDownLatch(1);
            Platform.runLater(() -> { panel.disconnect(); profiles.close(); closed.countDown(); });
            closed.await(3, TimeUnit.SECONDS);
            connection.close();
            Platform.exit();
        }
    }

    public static void main(String[] args) throws Exception {
        new ConferenceDesktopPeer().run(args[0], args[1], args[2], Integer.parseInt(args[3]), args[4]);
    }
}
