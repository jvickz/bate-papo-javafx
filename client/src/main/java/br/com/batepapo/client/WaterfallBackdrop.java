package br.com.batepapo.client;

import javafx.animation.Animation;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.beans.value.ObservableValue;
import javafx.geometry.Rectangle2D;
import javafx.scene.Scene;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.Region;
import javafx.stage.Window;
import javafx.util.Duration;

import java.util.Objects;

/** Twin cascades on the green escarpment. A small sprite sheet keeps the pixel art crisp. */
final class WaterfallBackdrop extends Region implements AutoCloseable {
    private static final int WIDTH = 416;
    private static final int HEIGHT = 248;
    private static final int COLUMNS = 4;
    private static final int FRAMES = 12;
    private static final Image ART = new Image(Objects.requireNonNull(
            WaterfallBackdrop.class.getResource("/waterfall-atlas.png")).toExternalForm());

    private int frame;
    private final ImageView art = new ImageView(ART);
    private final Timeline flow = new Timeline(new KeyFrame(Duration.millis(110), event -> {
        frame = (frame + 1) % FRAMES;
        updateViewport();
    }));
    private final ObservableValue<Boolean> showing = sceneProperty()
            .flatMap(Scene::windowProperty).flatMap(Window::showingProperty).orElse(false);

    private boolean paused;
    private boolean closed;

    WaterfallBackdrop() {
        setId("waterfallBackdrop");
        setMouseTransparent(true);
        setMinSize(0, 0);
        art.setSmooth(false);
        art.setManaged(false);
        art.setViewport(new Rectangle2D(0, 0, WIDTH, HEIGHT));
        getChildren().add(art);
        flow.setCycleCount(Animation.INDEFINITE);
        showing.addListener((obs, previous, current) -> updatePlayback());
        visibleProperty().addListener((obs, previous, current) -> updatePlayback());
    }

    void setPaused(boolean paused) {
        this.paused = paused;
        updatePlayback();
    }

    private void updatePlayback() {
        if (showing.getValue() && isVisible() && !paused && !closed) flow.play();
        else flow.pause();
    }

    @Override
    protected void layoutChildren() {
        art.setFitWidth(getWidth());
        art.setFitHeight(getHeight());
        updateViewport();
    }

    private void updateViewport() {
        if (getWidth() <= 0 || getHeight() <= 0) return;
        double scale = Math.max(getWidth() / WIDTH, getHeight() / HEIGHT);
        double cropWidth = getWidth() / scale;
        double cropHeight = getHeight() / scale;
        // Keep the falls in the right quarter even as the chat panel is resized.
        double x = (WIDTH - cropWidth) * .76;
        double y = (HEIGHT - cropHeight) * .57;
        art.setViewport(new Rectangle2D((frame % COLUMNS) * WIDTH + x,
                (frame / COLUMNS) * HEIGHT + y, cropWidth, cropHeight));
    }

    @Override
    public void close() {
        closed = true;
        flow.stop();
    }
}
