package br.com.wavecove.client;

import br.com.wavecove.protocol.VoiceConfig;
import dev.onvoid.webrtc.client.AudioOverflow;
import dev.onvoid.webrtc.client.CustomAudio;
import dev.onvoid.webrtc.client.LocalAudio;
import dev.onvoid.webrtc.client.LocalVideo;
import dev.onvoid.webrtc.client.PcmFormat;
import dev.onvoid.webrtc.client.RemoteAudio;
import dev.onvoid.webrtc.client.RemoteVideo;
import dev.onvoid.webrtc.client.Sender;
import dev.onvoid.webrtc.client.Encoding;
import dev.onvoid.webrtc.client.FrameDelivery;
import dev.onvoid.webrtc.client.Subscription;
import dev.onvoid.webrtc.media.video.VideoContentHint;
import dev.onvoid.webrtc.media.video.VideoFrame;
import dev.onvoid.webrtc.client.Peer;
import dev.onvoid.webrtc.client.PeerOptions;
import dev.onvoid.webrtc.client.PeerState;
import dev.onvoid.webrtc.client.SignalMessage;
import dev.onvoid.webrtc.client.WebRtc;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

public final class NativeVoiceEngine implements VoiceEngine {
    private static final String SCREEN_STREAM = "wavecove-screen";
    private static final PcmFormat SCREEN_PCM = PcmFormat.of(48_000, 2);
    // This worker serializes startup, signaling, media changes and cleanup, and exits when idle.
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(0, 1, 1, TimeUnit.SECONDS,
            new LinkedBlockingQueue<>(), Thread.ofPlatform().daemon().name("wavecove-voice").factory());
    private final Function<Consumer<Throwable>, WebRtc> openRuntime;
    private final Function<WebRtc, ? extends LocalAudio> openAudio;
    private final ScreenCapture capture;
    private final ScreenAudioCapture captureAudio;
    private boolean screenCapability;
    private volatile Consumer<Frame> viewer;
    private volatile Session active;

    public NativeVoiceEngine() {
        this(errors -> WebRtc.builder().errorHandler(errors).build(), rtc -> rtc.media().microphone(),
                ScreenCapture.DESKTOP, WindowsScreenAudio.isSupported() ? WindowsScreenAudio::start : null);
    }

    NativeVoiceEngine(Supplier<WebRtc> openRuntime, Function<WebRtc, ? extends LocalAudio> openAudio) {
        this(openRuntime, openAudio, ScreenCapture.DESKTOP);
    }

    NativeVoiceEngine(Supplier<WebRtc> openRuntime, Function<WebRtc, ? extends LocalAudio> openAudio, ScreenCapture capture) {
        this(openRuntime, openAudio, capture, null);
    }

    NativeVoiceEngine(Supplier<WebRtc> openRuntime, Function<WebRtc, ? extends LocalAudio> openAudio,
                      ScreenCapture capture, ScreenAudioCapture captureAudio) {
        this(errors -> openRuntime.get(), openAudio, capture, captureAudio);
    }

    private NativeVoiceEngine(Function<Consumer<Throwable>, WebRtc> openRuntime,
                              Function<WebRtc, ? extends LocalAudio> openAudio,
                              ScreenCapture capture, ScreenAudioCapture captureAudio) {
        this.openRuntime = openRuntime;
        this.openAudio = openAudio;
        this.capture = capture;
        this.captureAudio = captureAudio;
    }

    @Override public synchronized void enableScreenSharing(boolean supported) {
        if (active != null) throw new IllegalStateException("A chamada já começou.");
        screenCapability = supported;
    }

    @Override
    public synchronized void start(VoiceConfig config, Consumer<String> signals, Consumer<String> states) {
        Objects.requireNonNull(config);
        var session = new Session(Objects.requireNonNull(signals), Objects.requireNonNull(states), screenCapability);
        if (active != null) throw new IllegalStateException("Já existe uma chamada de voz em andamento.");
        active = session;
        submit(session, () -> initialize(session, config));
    }

    @Override
    public void signal(String json) {
        var session = active;
        submit(session, () -> {
            if (session.screenCapable && (ScreenSignal.START.equals(json) || ScreenSignal.STOP.equals(json))) {
                remoteSharing(session, ScreenSignal.START.equals(json));
                return;
            }
            var message = SignalMessage.fromJson(session.screenCapable ? ScreenSignal.unpack(json) : json);
            var description = message.description();
            if (description != null && description.sdp.lines()
                    .anyMatch(line -> line.startsWith("m=") && !line.startsWith("m=audio ")
                            && !(session.screenCapable && line.startsWith("m=video ")))) {
                finish(session, "failed");
                return;
            }
            session.peer.signal(message);
            if (description != null && !session.connected) scheduleRecovery(session, false);
        });
    }

    @Override
    public void setMuted(boolean muted) {
        var session = active;
        submit(session, () -> session.track.setEnabled(!muted));
    }

    @Override public void onScreenFrame(Consumer<Frame> viewer) {
        var session = active;
        long opened = System.nanoTime();
        this.viewer = viewer;
        if (viewer == null || session == null) return;

        // A static share may have sent its last frame before the viewer opened.
        // Ask once for a fresh image, only if normal playback has not started.
        CompletableFuture.delayedExecutor(120, TimeUnit.MILLISECONDS, worker).execute(() -> {
            if (active != session || this.viewer != viewer || !session.remoteSharing
                    || session.lastFrameNanos - opened >= 0) return;
            var track = session.remoteScreen;
            if (track == null) return;
            try {
                if (!track.isEnded()) track.requestKeyFrame();
            } catch (RuntimeException | LinkageError ignored) {
                // Refresh is optional. Keep receiving video and voice normally.
            }
        });
    }

    @Override public void listenToScreenAudio(boolean listen) {
        var session = active;
        submit(session, () -> {
            session.listenToScreen = listen && session.remoteSharing;
            updateScreenVolume(session);
        });
    }

    @Override public CompletableFuture<List<Screen>> screens() {
        var session = active;
        var result = new CompletableFuture<List<Screen>>();
        worker.execute(() -> {
            if (!canShare(session)) {
                result.complete(List.of());
                return;
            }
            try { result.complete(capture.displays(session.runtime)); }
            catch (RuntimeException | LinkageError failure) {
                result.completeExceptionally(new IllegalStateException("Não foi possível listar os monitores."));
            }
        });
        return result;
    }

    private boolean canShare(Session session) {
        return session != null && session == active && session.screenCapable && session.connected;
    }

    @Override public ScreenPreview createScreenPreview() {
        return new LocalScreenPreview(() -> openRuntime.apply(error -> {}), capture);
    }

    @Override public boolean supportsScreenAudio() { return captureAudio != null; }

    @Override public void startScreen(Screen selected) { startScreen(selected, false); }

    @Override public void startScreen(Screen selected, boolean includeAudio) {
        var session = active;
        submit(session, () -> {
            if (!canShare(session) || session.localScreen != null) return;
            try {
                if (selected == null || !capture.displays(session.runtime).contains(selected))
                    throw new IllegalArgumentException("Monitor indisponível.");
                if (session != active) return;
                LocalVideo screen = capture.open(session.runtime, selected);
                session.localScreen = screen;
                if (session != active) {
                    screen.close();
                    return;
                }
                screen.setContentHint(VideoContentHint.TEXT);
                CompletableFuture<Void> attached;
                if (session.videoSender == null) {
                    session.videoSender = session.peer.addTrack(screen, SCREEN_STREAM);
                    var encoding = Encoding.builder().maxBitrate(24_000_000).maxFrameRate(30).build();
                    attached = session.videoSender.configure(encoding);
                } else {
                    // Reuse the negotiated sender so toggling sharing never grows the SDP.
                    attached = session.videoSender.replaceTrack(screen);
                }
                attached.whenComplete((unused, failure) -> submit(session, () -> {
                    if (session.localScreen != screen) return;
                    if (failure == null) {
                        session.signals.accept(ScreenSignal.START);
                        session.states.accept("screenstarted");
                        if (includeAudio && active == session) startScreenAudio(session);
                    } else endScreen(session, "screenfailed");
                }));
            } catch (RuntimeException | LinkageError failure) { endScreen(session, "screenfailed"); }
        });
    }

    @Override public void stopScreen() {
        var session = active;
        submit(session, () -> endScreen(session, "screenstopped"));
    }

    private void endScreen(Session session, String state) {
        session.stopScreenAudio();
        var track = session.localScreen;
        var sender = session.videoSender;
        session.localScreen = null;
        if (track != null) {
            try {
                track.setEnabled(false);
                if (sender != null) sender.replaceTrack(null);
            } finally { track.close(); }
            session.signals.accept(ScreenSignal.STOP);
        }
        session.states.accept(state);
    }

    private void startScreenAudio(Session session) {
        if (captureAudio == null) {
            session.states.accept("screenaudiofailed");
            return;
        }
        try {
            var audio = new ScreenAudio(session.runtime.media().customAudio("wavecove-screen-audio"));
            session.screenAudio = audio;
            audio.track.queueLimit(Duration.ofMillis(100), AudioOverflow.DROP_OLDEST);
            CompletableFuture<Void> attached;
            if (session.audioSender == null) {
                session.audioSender = session.peer.addTrack(audio.track, SCREEN_STREAM);
                attached = CompletableFuture.completedFuture(null);
            } else {
                attached = session.audioSender.replaceTrack(audio.track);
            }
            attached.whenComplete((unused, failure) -> submit(session, () -> {
                if (session.screenAudio != audio) return;
                try {
                    if (failure != null) {
                        failScreenAudio(session);
                        return;
                    }
                    audio.capture = captureAudio.start(samples -> {
                        if (active == session) audio.push(samples);
                    }, error -> submit(session, () -> {
                        if (session.screenAudio == audio) failScreenAudio(session);
                    }));
                } catch (RuntimeException | LinkageError error) {
                    failScreenAudio(session);
                }
            }));
        } catch (RuntimeException | LinkageError error) {
            failScreenAudio(session);
        }
    }

    private void failScreenAudio(Session session) {
        session.stopScreenAudio();
        session.states.accept("screenaudiofailed");
    }

    private void remoteSharing(Session session, boolean enabled) {
        if (enabled == session.remoteSharing) return;
        session.remoteSharing = enabled;
        if (!enabled) {
            session.listenToScreen = false;
            updateScreenVolume(session);
        }
        session.states.accept(enabled ? "remotescreenstarted" : "remotescreenstopped");
    }

    private void remoteScreenAudio(Session session, RemoteAudio track) {
        if (track.isEnded()) return;
        if (session.remoteScreenAudio != track) {
            if (session.remoteScreenAudio != null) session.remoteScreenAudio.setVolume(0);
            session.remoteScreenAudio = track;
            track.onEnded(() -> submit(session, () -> {
                if (session.remoteScreenAudio == track) session.remoteScreenAudio = null;
            }));
        }
        updateScreenVolume(session);
    }

    private void updateScreenVolume(Session session) {
        if (session.remoteScreenAudio != null) {
            session.remoteScreenAudio.setVolume(session.listenToScreen ? 1 : 0);
        }
    }

    private void remoteScreen(Session session, RemoteVideo track) {
        if (track.isEnded() || track == session.remoteScreen) return;
        if (session.frameSubscription != null) session.frameSubscription.close();
        session.remoteScreen = track;
        track.onEnded(() -> submit(session, () -> {
            if (session.remoteScreen == track) {
                session.remoteScreen = null;
                session.frameSubscription = null;
                remoteSharing(session, false);
            }
        }));
        session.frameSubscription = track.onFrame(FrameDelivery.LATEST, video -> remoteFrame(session, track, video));
    }

    private void remoteFrame(Session session, RemoteVideo track, VideoFrame video) {
        var recipient = viewer;
        if (recipient == null || active != session || session.remoteScreen != track || !session.remoteSharing) return;
        try {
            Frame frame = session.pixels.convert(video);
            if (frame == null) return;
            try {
                if (active == session && session.remoteScreen == track && session.remoteSharing && viewer == recipient) {
                    session.lastFrameNanos = System.nanoTime();
                    recipient.accept(frame);
                    return;
                }
            } catch (RuntimeException ignored) { }
            frame.close();
        } catch (Exception | LinkageError ignored) {
            // A bad frame may be dropped without disrupting the ongoing audio call.
        }
    }

    @Override
    public synchronized void close() {
        var session = active;
        if (session == null) return;
        active = null;
        viewer = null;
        screenCapability = false;
        worker.execute(session::release);
    }

    private void initialize(Session session, VoiceConfig config) {
        session.states.accept("connecting");
        if (active != session) return;

        session.caller = config.caller();
        var options = PeerOptions.builder().polite(!config.caller())
                .signaling(message -> submit(session, () -> {
                    String signal = message.toJson();
                    session.signals.accept(session.screenCapable && message.description() != null ? ScreenSignal.pack(signal) : signal);
                }));
        for (var server : config.iceServers()) {
            if (server.username() == null) {
                options.iceServer(server.urls().toArray(String[]::new));
            } else {
                for (String url : server.urls()) {
                    options.iceServer(url, server.username(), server.credential());
                }
            }
        }

        session.runtime = openRuntime.apply(error -> submit(session, () -> fail(session, error)));
        if (active != session) return;
        session.peer = session.runtime.createPeer(options.build());
        session.peer.onError(error -> submit(session, () -> fail(session, error)));
        session.peer.onStateChange(state -> submit(session, () -> onState(session, state)));

        if (session.screenCapable) session.peer.onTrack(track -> {
            if (track.isVideo()) submit(session, () -> remoteScreen(session, track.asVideo()));
            if (track.isAudio() && track.streamIds().contains(SCREEN_STREAM)) {
                var audio = track.asAudio();
                // Suppress screen playout as soon as its track is announced, before UI dispatch.
                audio.setVolume(0);
                submit(session, () -> remoteScreenAudio(session, audio));
            }
        });

        if (active != session) return;
        // The library's microphone track enables echo cancellation and noise suppression.
        session.track = openAudio.apply(session.runtime);
        if (active == session) session.peer.addTrack(session.track);
    }

    private void onState(Session session, PeerState state) {
        switch (state) {
            case CONNECTED -> {
                session.recovery = null;
                session.restarts = 0;
                if (session.connected) return;
                session.connected = true;
                session.states.accept("connected");
            }
            case CLOSED -> finish(session, "disconnected");
            case DISCONNECTED, FAILED, CONNECTING -> scheduleRecovery(session, state == PeerState.DISCONNECTED);
            case NEW -> { }
        }
    }

    // Keep the same tracks and peer during a short interruption. The offerer
    // goes first so both clients do not renegotiate at the same time.
    private void scheduleRecovery(Session session, boolean interrupted) {
        if (session.recovery != null) return;
        var ticket = new Object();
        session.recovery = ticket;
        int grace = interrupted ? 1500 : 4000;
        int delay = session.restarts == 0 ? grace + (session.caller ? 0 : 2500) : 5000;
        CompletableFuture.delayedExecutor(delay, TimeUnit.MILLISECONDS).execute(() -> submit(session, () -> {
            if (session.recovery != ticket) return;
            session.recovery = null;
            if (session.peer.state() == PeerState.CONNECTED) return;
            if (session.restarts >= 2) {
                finish(session, session.connected ? "disconnected" : "failed");
                return;
            }
            session.restarts++;
            session.peer.restartIce();
            scheduleRecovery(session, false);
        }));
    }

    private void submit(Session session, Runnable work) {
        if (session == null || active != session) return;
        worker.execute(() -> {
            if (active != session) return;
            try {
                work.run();
            } catch (RuntimeException | LinkageError failure) {
                fail(session, failure);
            }
        });
    }

    static boolean hasLinkageFailure(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof LinkageError) return true;
        }
        return false;
    }

    private void fail(Session session, Throwable failure) {
        finish(session, hasLinkageFailure(failure) ? "mediaunavailable" : "failed");
    }

    private void finish(Session session, String state) {
        if (active != session) return;
        try {
            session.states.accept(state);
        } catch (RuntimeException ignored) {
            // An application callback must not interrupt native cleanup.
        } finally {
            synchronized (this) {
                if (active == session) close();
            }
        }
    }

    private static final class Session {
        private final Consumer<String> signals;
        private final Consumer<String> states;
        private WebRtc runtime;
        private Peer peer;
        private LocalAudio track;

        private final boolean screenCapable;
        private final ScreenPixels pixels = new ScreenPixels();
        private boolean connected;
        private boolean caller;
        private Object recovery;
        private int restarts;
        private LocalVideo localScreen;
        private Sender videoSender;
        private ScreenAudio screenAudio;
        private Sender audioSender;
        private volatile RemoteVideo remoteScreen;
        private volatile long lastFrameNanos = System.nanoTime();
        private volatile boolean remoteSharing;
        private RemoteAudio remoteScreenAudio;
        private boolean listenToScreen;
        private Subscription frameSubscription;

        private Session(Consumer<String> signals, Consumer<String> states, boolean screenCapable) {
            this.screenCapable = screenCapable;
            this.signals = signals;
            this.states = states;
        }

        private void stopScreenAudio() {
            var audio = screenAudio;
            screenAudio = null;
            if (audio != null) {
                try { audio.close(audioSender); }
                catch (RuntimeException | LinkageError ignored) {
                    // Failure to clean up loopback must not terminate the video or microphone.
                }
            }
        }

        private void release() {
            stopScreenAudio();
            // This runtime owns the peer, track, audio devices and native threads.
            if (runtime != null) runtime.close();
        }
    }

    private static final class ScreenAudio {
        private final CustomAudio track;
        private ScreenAudioCapture.Subscription capture;
        private boolean stopped;

        private ScreenAudio(CustomAudio track) { this.track = track; }

        private synchronized void push(byte[] samples) {
            if (!stopped) track.push(samples, SCREEN_PCM);
        }

        private void close(Sender sender) {
            synchronized (this) { stopped = true; }
            try {
                track.setEnabled(false);
                track.clear();
                if (sender != null) sender.replaceTrack(null);
            } finally {
                try { if (capture != null) capture.close(); }
                finally { track.close(); }
            }
        }
    }
}
