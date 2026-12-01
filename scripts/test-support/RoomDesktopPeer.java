package br.com.batepapo.client;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.HexFormat;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** Test driver for the actual SecretSession classes in the distributed Windows JAR. */
public final class RoomDesktopPeer implements SecretSession.Listener {
    private static final byte[] PHOTO = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1PeAAAADElEQVR4nGMwmpUMAAIxATBrBnovAAAAAElFTkSuQmCC");
    private static final byte[] VIDEO_HEADER = HexFormat.of().parseHex("000000186674797069736f6d0000000069736f6d6d703431");
    private static final String MARKER = "dados privados do vídeo ";
    private final LinkedBlockingQueue<String> events = new LinkedBlockingQueue<>();

    public void waiting() { events.add("waiting"); }
    public void ready() { events.add("ready"); }
    public void message(String text) { events.add("text " + text); }
    public void media(SecretMedia media) {
        events.add("media " + media.name() + " " + digest(media.data()));
        media.clear();
    }
    public void ended(String reason) { events.add("ended"); }

    private void expect(String expected) throws InterruptedException {
        String received = events.poll(90, TimeUnit.SECONDS);
        if (!expected.equals(received)) throw new AssertionError("Esperado " + expected + ", recebido " + received);
    }

    private static String digest(byte[] data) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data)); }
        catch (NoSuchAlgorithmException error) { throw new AssertionError(error); }
    }

    private static byte[] testVideo() {
        byte[] payload = MARKER.repeat(4000).getBytes(StandardCharsets.UTF_8);
        byte[] data = new byte[VIDEO_HEADER.length + payload.length];
        System.arraycopy(VIDEO_HEADER, 0, data, 0, VIDEO_HEADER.length);
        System.arraycopy(payload, 0, data, VIDEO_HEADER.length, payload.length);
        return data;
    }

    public static void main(String[] args) throws Exception {
        var listener = new RoomDesktopPeer();
        var input = new BufferedReader(new InputStreamReader(System.in, java.nio.charset.StandardCharsets.UTF_8));
        boolean host = args[1].equals("host");
        try (var session = host ? SecretSession.create(args[0], listener)
                                : SecretSession.join(args[0], input.readLine(), listener)) {
            if (host) {
                listener.expect("waiting");
                System.out.println(session.invite());
            }
            if (args[1].equals("reject")) {
                listener.expect("ended");
                System.out.println("REJECTED");
                return;
            }
            listener.expect("ready");
            session.send("Mensagem do Windows 🌊").get(15, TimeUnit.SECONDS);
            listener.expect("text Resposta do navegador 🌿");
            session.sendMedia(new SecretMedia("foto do Windows.png", PHOTO.clone())).get(15, TimeUnit.SECONDS);
            session.sendMedia(new SecretMedia("vídeo privado.mp4", testVideo())).get(15, TimeUnit.SECONDS);
            listener.expect("media foto da página.png " + digest(PHOTO));
            System.out.println("DELIVERED");
            listener.expect("ended");
            System.out.println("CLOSED");
        }
    }
}
