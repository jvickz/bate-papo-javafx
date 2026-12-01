package br.com.batepapo.protocol;

import com.fasterxml.jackson.annotation.JsonInclude;

/** Authenticated private messaging over HTTP. A page is ordered from oldest to newest. */
public final class DirectChat {
    public static final int PAGE_SIZE = 50;
    public static final String IMAGE_HISTORY_HEADER = "X-Wavecove-Direct-Images";

    private DirectChat() {}

    public record Message(long id, String sender, String recipient, String text, String time,
                          @JsonInclude(JsonInclude.Include.NON_NULL) Image image) {
        public Message(long id, String sender, String recipient, String text, String time) {
            this(id, sender, recipient, text, time, null);
        }
    }
    public record Image(String mime, boolean viewOnce, boolean opened) {}
    public record Person(String username) {}
    public record Thread(String peer, String preview, String time, boolean unread, long latestId) {}
    public record Send(String clientId, String text) {}
    public record Read(long through) {}
}
