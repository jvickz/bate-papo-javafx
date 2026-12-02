package br.com.batepapo.client;

import br.com.batepapo.protocol.Protocol;
import java.net.URI;

record ChannelInvite(URI server, String channel, String title) {
    ChannelInvite(URI server, String channel) { this(server, channel, channel); }
    static ChannelInvite parse(String text) {
        if (text == null || text.length() > 4096) throw invalidInvite();
        String server = null;
        String channel = null;
        String title = null;
        for (String line : text.lines().map(String::strip).toList()) {
            if (line.startsWith("Servidor:")) {
                if (server != null) throw invalidInvite();
                server = line.substring("Servidor:".length()).strip();
            } else if (line.startsWith("Canal:")) {
                if (channel != null) throw invalidInvite();
                channel = line.substring("Canal:".length()).strip();
            } else if (line.startsWith("Nome:")) {
                if (title != null) throw invalidInvite();
                title = line.substring("Nome:".length()).strip();
                if (title.isEmpty() || title.length() > 96 || title.codePoints().anyMatch(c ->
                        Character.isISOControl(c) || Character.getType(c) == Character.FORMAT)) throw invalidInvite();
            }
        }
        if (server == null || channel == null) throw invalidInvite();
        String id = Protocol.validateChannel(channel);
        return new ChannelInvite(Protocol.serverUri(server), id, title == null ? id : title);
    }

    private static IllegalArgumentException invalidInvite() {
        return new IllegalArgumentException("Copie o convite inteiro, incluindo as linhas Servidor e Canal.");
    }

    String forSharing() {
        return "Vamos conversar no Wavecove!\nServidor: " + server + "\nCanal: " + channel + "\nNome: " + title
                + "\nNo Wavecove, clique em Colar convite antes de entrar ou criar sua conta."
                + "\nO dono do grupo precisa adicionar sua conta para você entrar.";
    }
}
