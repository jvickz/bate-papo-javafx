package br.com.batepapo.client;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static br.com.batepapo.client.CallSounds.Cue.*;
import static br.com.batepapo.client.VoiceController.Phase.*;
import static org.junit.jupiter.api.Assertions.assertEquals;

class CallSoundsTest {
    @Test
    void ringsUntilConnectingAndPlaysOneEndCuePerCall() {
        var cues = new ArrayList<CallSounds.Cue>();
        var sounds = new CallSounds(cues::add);

        sounds.update(view(IDLE, null, "Disponível"));
        sounds.update(view(IDLE, null, "Selecione um participante"));
        sounds.update(view(INCOMING, "first", "Recebendo"));
        sounds.update(view(INCOMING, "first", "Recebendo novamente"));
        sounds.update(view(CONNECTING, "first", "Conectando"));
        sounds.update(view(CONNECTED, "first", "Em chamada"));
        sounds.update(view(CONNECTED, "first", "Microfone silenciado"));
        sounds.update(view(IDLE, null, "Encerrada"));
        sounds.update(view(IDLE, null, "Disponível"));

        assertEquals(List.of(RING_INCOMING, SILENCE, HANG_UP), cues);
    }

    @Test
    void cancelsAndRejectsInvitesAndRestartsForAReplacementCall() {
        var cues = new ArrayList<CallSounds.Cue>();
        var sounds = new CallSounds(cues::add);

        sounds.update(view(OUTGOING, "first", "Chamando"));
        sounds.update(view(OUTGOING, "replacement", "Chamando"));
        sounds.update(view(IDLE, null, "Cancelada"));
        sounds.update(view(INCOMING, "next", "Recebendo"));
        sounds.update(view(IDLE, null, "Recusada"));

        assertEquals(List.of(RING_OUTGOING, RING_OUTGOING, HANG_UP, RING_INCOMING, HANG_UP), cues);
    }

    private static VoiceController.View view(VoiceController.Phase phase, String callId, String text) {
        return new VoiceController.View(phase, false, false, text, callId, "Teste", false,
                VoiceController.Sharing.OFF, false);
    }
}
