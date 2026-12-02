package br.com.batepapo.client;

import javafx.scene.image.ImageView;
import javafx.scene.image.PixelFormat;
import javafx.scene.image.WritableImage;

/** Copies native BGRA frames into a reusable JavaFX surface on the UI thread. */
final class ScreenImage extends ImageView {
    private WritableImage frame;

    ScreenImage(String id, String peer) {
        setId(id);
        setPreserveRatio(true);
        setAccessibleText("Tela compartilhada por " + peer);
    }

    void display(VoiceEngine.Frame next) {
        int width = next.width(), height = next.height();
        if (frame == null || frame.getWidth() != width || frame.getHeight() != height) {
            frame = new WritableImage(width, height);
            setImage(frame);
        }
        frame.getPixelWriter().setPixels(0, 0, width, height, PixelFormat.getByteBgraPreInstance(), next.bgra(), 0, width * 4);
    }

    void clear() { setImage(null); frame = null; }
}
