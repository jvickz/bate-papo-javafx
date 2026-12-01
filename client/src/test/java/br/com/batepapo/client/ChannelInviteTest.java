package br.com.batepapo.client;

import br.com.batepapo.protocol.Protocol;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ChannelInviteTest {
    @Test void acceptsSharedTextFromNewAndOlderClients() {
        var original = new ChannelInvite(Protocol.serverUri("https://example.org"), "porto");
        assertEquals(original, ChannelInvite.parse(original.forSharing()));
        assertEquals(original, ChannelInvite.parse("Vamos conversar no Wavecove!\r\nServidor: https://example.org"
                + "\r\nCanal: PORTO\r\nAbra o Wavecove e entre com sua conta."));
    }

    @Test void rejectsAmbiguousIncompleteAndUnsafeInvites() {
        for (String text : new String[]{null, "", "Canal: porto", "Servidor: https://example.org",
                "Servidor: http://example.org\nCanal: geral", "Servidor: https://example.org\nCanal: a b",
                "Servidor: https://a.org\nServidor: https://b.org\nCanal: geral",
                "Servidor: https://a.org\nCanal: geral\nCanal: porto", "x".repeat(4097)}) {
            assertThrows(IllegalArgumentException.class, () -> ChannelInvite.parse(text));
        }
    }
}
