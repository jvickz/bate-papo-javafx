package br.com.wavecove.server;

import br.com.wavecove.protocol.VoiceConfig;

import java.util.List;
import java.util.concurrent.CompletionStage;

@FunctionalInterface
interface TurnCredentialsProvider extends AutoCloseable {
    CompletionStage<List<VoiceConfig.IceServer>> issue();

    @Override default void close() {}
}
