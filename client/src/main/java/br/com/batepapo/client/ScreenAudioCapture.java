package br.com.batepapo.client;

import java.util.function.Consumer;

@FunctionalInterface
interface ScreenAudioCapture {
    /** Delivers signed 16-bit little-endian PCM at 48 kHz with two interleaved channels. */
    Subscription start(Consumer<byte[]> samples, Consumer<Throwable> failure);

    interface Subscription extends AutoCloseable {
        @Override void close();
    }
}
