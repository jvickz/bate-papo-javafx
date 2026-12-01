package br.com.batepapo.client;

import br.com.batepapo.protocol.Protocol;
import java.net.URI;

record ChannelInvite(URI server, String channel) {
    static ChannelInvite parse(String text) {
        if (text == null || text.length() > 4096) throw invalidInvite();
        String server = null;
        String channel = null;
        for (String line : text.lines().map(String::strip).toList()) {
            if (line.startsWith("Servidor:")) {
                if (server != null) throw invalidInvite();
                server = line.substring("Servidor:".length()).strip();
            } else if (line.startsWith("Canal:")) {
                if (channel != null) throw invalidInvite();
                channel = line.substring("Canal:".length()).strip();
            }
        }
        if (server == null || channel == null) throw invalidInvite();
        return new ChannelInvite(Protocol.serverUri(server), Protocol.validateChannel(channel));
    }

    private static IllegalArgumentException invalidInvite() {
        return new IllegalArgumentException("Copie o convite inteiro, incluindo as linhas Servidor e Canal.");
    }

    String forSharing() {
        return "Vamos conversar no Wavecove!\nServidor: " + server + "\nCanal: " + channel
                + "\nNo Wavecove, clique em Colar convite antes de entrar ou criar sua conta."
                + "\nSe já estiver conectado nesse servidor, selecione #" + channel + ".";
    }
}
