package br.com.batepapo.client;

import com.sun.jna.Memory;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

class WindowsScreenAudioTest {
    @Test
    void groupsVariableWindowsPacketsIntoTenMillisecondChunksAndPreservesSilence() {
        var chunks = new ArrayList<byte[]>();
        var pcm = new WindowsScreenAudio.PcmChunks();
        try (var packet = new Memory(2_400)) {
            packet.setMemory(0, 1_200, (byte) 23);
            pcm.append(packet, 300, chunks::add);
            assertEquals(0, chunks.size());

            pcm.append(null, 200, chunks::add);
            packet.setMemory(0, 2_400, (byte) -37);
            pcm.append(packet, 600, chunks::add);
        }

        assertEquals(2, chunks.size());
        byte[] first = new byte[1_920];
        Arrays.fill(first, 0, 1_200, (byte) 23);
        assertArrayEquals(first, chunks.get(0));
        byte[] second = new byte[1_920];
        Arrays.fill(second, 80, 1_920, (byte) -37);
        assertArrayEquals(second, chunks.get(1));
    }
}
