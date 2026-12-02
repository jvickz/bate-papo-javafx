package br.com.batepapo.client;

import dev.onvoid.webrtc.client.LocalVideo;
import dev.onvoid.webrtc.client.WebRtc;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** A selected display stays open independently of the WebRTC peer sessions. */
final class LocalScreenPreview implements VoiceEngine.ScreenPreview {
    private final java.util.concurrent.ExecutorService worker = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().daemon().name("wavecove-screen-preview").factory());
    private final Supplier<WebRtc> openRuntime;
    private final ScreenCapture capture;
    private final ScreenPixels pixels = new ScreenPixels();
    private WebRtc runtime;
    private LocalVideo video;
    private volatile boolean closed;

    LocalScreenPreview(Supplier<WebRtc> openRuntime, ScreenCapture capture) {
        this.openRuntime = openRuntime;
        this.capture = capture;
    }

    @Override public CompletableFuture<List<VoiceEngine.Screen>> screens() {
        return CompletableFuture.supplyAsync(() -> {
            if (closed) return List.of();
            runtime = openRuntime.get();
            return capture.displays(runtime);
        }, worker);
    }

    @Override public CompletableFuture<Void> start(VoiceEngine.Screen screen, Consumer<VoiceEngine.Frame> frames, Runnable ended) {
        return CompletableFuture.runAsync(() -> {
            if (closed) return;
            if (!capture.displays(runtime).contains(screen)) throw new IllegalArgumentException("Monitor indisponível.");
            video = capture.open(runtime, screen);
            video.onEnded(() -> { if (!closed) ended.run(); });
            video.onFrame(frame -> {
                if (closed) return;
                try {
                    var picture = pixels.convert(frame);
                    if (picture != null) frames.accept(picture);
                } catch (Exception | LinkageError ignored) { /* Skip a frame that could not be decoded. */ }
            });
        }, worker);
    }

    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        worker.execute(() -> {
            try { if (video != null) video.close(); }
            finally { if (runtime != null) runtime.close(); }
        });
        worker.shutdown();
    }
}
