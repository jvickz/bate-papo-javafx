package br.com.batepapo.client;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.Clip;
import javax.sound.sampled.LineEvent;
import javax.sound.sampled.LineUnavailableException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Objects;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/** Converts call state changes into local sounds, with device I/O on a separate thread. */
final class CallSounds {
    enum Cue {
        SILENCE(0), RING_INCOMING(2_700), RING_OUTGOING(2_700), HANG_UP(350);

        private final int durationMillis;

        Cue(int durationMillis) { this.durationMillis = durationMillis; }

        private boolean loops() { return this == RING_INCOMING || this == RING_OUTGOING; }
    }

    private final Consumer<Cue> play;
    private VoiceController.Phase phase = VoiceController.Phase.IDLE;
    private String callId;
    private Cue cue = Cue.SILENCE;

    CallSounds() { this(new Player()::play); }

    CallSounds(Consumer<Cue> play) { this.play = play; }

    void update(VoiceController.View view) {
        if (phase == view.phase() && Objects.equals(callId, view.callId())) return;
        Cue next = switch (view.phase()) {
            case INCOMING -> Cue.RING_INCOMING;
            case OUTGOING -> Cue.RING_OUTGOING;
            case CONNECTING, CONNECTED -> Cue.SILENCE;
            case IDLE -> phase == VoiceController.Phase.IDLE ? Cue.SILENCE : Cue.HANG_UP;
        };
        phase = view.phase();
        callId = view.callId();
        if (cue != next || next.loops()) {
            cue = next;
            play.accept(cue);
        }
    }

    private static final class Player {
        private static final int SAMPLE_RATE = 44_100;
        private static final AudioFormat FORMAT = new AudioFormat(SAMPLE_RATE, 16, 1, true, false);

        private final ThreadPoolExecutor worker = new ThreadPoolExecutor(0, 1, 1, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(), Thread.ofPlatform().daemon().name("wavecove-call-sounds").factory());
        private final AtomicLong request = new AtomicLong();
        private Clip active;

        private void play(Cue next) {
            long version = request.incrementAndGet();
            worker.execute(() -> {
                if (version != request.get()) return;
                closeActive();
                if (next == Cue.SILENCE || version != request.get()) return;
                try {
                    byte[] pcm = synthesize(next);
                    if (version != request.get()) return;
                    Clip clip = AudioSystem.getClip();
                    active = clip;
                    clip.open(FORMAT, pcm, 0, pcm.length);
                    if (version != request.get()) {
                        closeActive();
                        return;
                    }
                    clip.addLineListener(event -> {
                        if (event.getType() == LineEvent.Type.STOP) {
                            worker.execute(() -> {
                                if (active == clip) closeActive();
                            });
                        }
                    });
                    if (next.loops()) clip.loop(Clip.LOOP_CONTINUOUSLY);
                    else clip.start();
                } catch (LineUnavailableException | RuntimeException | LinkageError unavailable) {
                    closeActive();
                }
            });
        }

        private void closeActive() {
            Clip clip = active;
            active = null;
            if (clip == null) return;
            try {
                try { clip.stop(); }
                finally { clip.close(); }
            } catch (RuntimeException | LinkageError unavailable) {
                // Audio output may disappear while the call is in progress.
            }
        }

        private static byte[] synthesize(Cue cue) {
            short[] samples = new short[SAMPLE_RATE * cue.durationMillis / 1_000];
            switch (cue) {
                case RING_INCOMING -> {
                    note(samples, 0, 240, 392.00);
                    note(samples, 165, 260, 493.88);
                    note(samples, 350, 365, 587.33);
                }
                case RING_OUTGOING -> {
                    note(samples, 0, 330, 440.00);
                    note(samples, 465, 330, 440.00);
                }
                case HANG_UP -> {
                    note(samples, 0, 135, 493.88);
                    note(samples, 120, 200, 329.63);
                }
                case SILENCE -> { }
            }
            var pcm = ByteBuffer.allocate(samples.length * Short.BYTES).order(ByteOrder.LITTLE_ENDIAN);
            pcm.asShortBuffer().put(samples);
            return pcm.array();
        }

        private static void note(short[] samples, int startMillis, int durationMillis, double frequency) {
            int length = SAMPLE_RATE * durationMillis / 1_000;
            int start = SAMPLE_RATE * startMillis / 1_000;
            for (int i = 0; i < length; i++) {
                double seconds = i / (double) SAMPLE_RATE;
                double decay = 1 - i / (double) length;
                double envelope = Math.min(1, seconds / 0.022) * decay * decay;
                double angle = 2 * Math.PI * frequency * seconds;
                double tone = Math.sin(angle) + 0.12 * Math.sin(2 * angle) + 0.035 * Math.sin(3 * angle);
                samples[start + i] += (short) (3_800 * envelope * tone);
            }
        }
    }
}
