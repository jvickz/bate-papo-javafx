package br.com.batepapo.client;

import javafx.animation.AnimationTimer;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.layout.Region;
import javafx.scene.paint.Color;
import javafx.scene.paint.CycleMethod;
import javafx.scene.paint.LinearGradient;
import javafx.scene.paint.Stop;

import java.util.Map;

/** Decorative scenery drawn on a pixel grid. All calls belong to the JavaFX thread. */
final class PixelBackdrop extends Region implements AutoCloseable {
    enum View { LOGIN, REGISTER, CHAT, DIRECT }
    private View view = View.LOGIN;
    private final HarborBackdrop harbor = new HarborBackdrop();
    private final CaveBackdrop cave = new CaveBackdrop();
    private static final int PIXEL = 2;
    private static final long FRAME_INTERVAL = 50_000_000L;

    private static final LinearGradient SKY = new LinearGradient(0, 0, 0, 1, true, CycleMethod.NO_CYCLE,
            new Stop(0, Color.web("#0a1423")), new Stop(.65, Color.web("#112130")),
            new Stop(1, Color.web("#1d3742")));
    private static final LinearGradient SEA = new LinearGradient(0, 0, 0, 1, true, CycleMethod.NO_CYCLE,
            new Stop(0, Color.web("#17313d")), new Stop(1, Color.web("#0e222e")));
    private static final Color STAR = Color.web("#405560");
    private static final Color BRIGHT_STAR = Color.web("#657e82");
    private static final Color MOON = Color.web("#98afac");
    private static final Color OUTER_MOONLIGHT = Color.web("#1b2d37");
    private static final Color INNER_MOONLIGHT = Color.web("#243942");
    private static final Color CLOUD = Color.web("#182b38");
    private static final Color LOW_CLOUD = Color.web("#203540");
    private static final Color LAND = Color.web("#142934");
    private static final Color FAR_LAND = Color.web("#203944");
    private static final Color HORIZON = Color.web("#213b46");
    private static final Color RIPPLE = Color.web("#1c3945");
    private static final Color DARK_RIPPLE = Color.web("#10232b");
    private static final Color REFLECTION = Color.web("#35535b");
    private static final Color WAKE = Color.web("#34535a");
    private static final Color LANTERN_REFLECTION = Color.web("#b29775");
    // Start and length of the lit pixels in each row of the crescent.
    private static final int[][] CRESCENT = {
            {-1, 1}, {-3, 2}, {-4, 2}, {-4, 2}, {-5, 3},
            {-5, 3}, {-4, 4}, {-4, 5}, {-3, 7}, {-2, 6}, {0, 3}
    };
    private static final int[] DISTANT_HEADLAND = {8, 13, 11, 8, 9, 6, 7, 4, 5, 2};
    private static final int[] NEAR_HEADLAND = {9, 12, 12, 7, 8, 5, 4, 4, 2, 1};
    private static final int[] EAST_HEADLAND = {6, 9, 8, 5, 3, 5, 3, 2, 1, 1};

    private static final Map<Character, Color> BOAT_PALETTE = Map.ofEntries(
            Map.entry('a', Color.web("#edb66c")),
            Map.entry('l', Color.web("#ffdda1")),
            Map.entry('m', Color.web("#ab8667")),
            Map.entry('n', Color.web("#695958")),
            Map.entry('t', Color.web("#f4ebce")),
            Map.entry('c', Color.web("#e8dec1")),
            Map.entry('s', Color.web("#d8d0b6")),
            Map.entry('i', Color.web("#b7bbae")),
            Map.entry('v', Color.web("#849f9e")),
            Map.entry('w', Color.web("#b4c5b6")),
            Map.entry('x', Color.web("#66888c")),
            Map.entry('z', Color.web("#9ab9b0")),
            Map.entry('o', Color.web("#ac7859")),
            Map.entry('d', Color.web("#764e45")),
            Map.entry('r', Color.web("#593d3e")),
            Map.entry('h', Color.web("#322d38"))
    );
    private static final String[] SAILBOAT = """
            .....................aaaa
            .....................aaaaaaaa
            .....................lllllll
            .....................llll
            .....................mn
            ....................tmn
            ....................tmn
            ...................tsmn
            ..................tssmn
            .................tss.mn
            ................tsss.mn.z
            ................tccs.mn.z
            ...............tccss.mn.vz
            ..............tccsss.mn.vvz
            .............tccssss.mn.vvvz
            ............tccsssss.mn.vvvvz
            ...........tccssssss.mn.wwwwvz
            ...........tccsiiiii.mn.wwwwvvz
            ..........tccsiiiiii.mn.wwwwvvvz
            .........tccsiiiiiii.mn.wwwwvvvvz
            ........tccsiiiiiiii.mn.wwwwvvvvvz
            .......tccsiiiiiiiii.mn.wwwwvvvvvvz
            ......tccsiiiiiiiiii.mn.wwwwxxxxxxxz
            ......tccsiiiiiiiiii.mn.wwwwxxxxxxxxz
            .....ttttttttttttttt.mn.wwwwxxxxxxxxxz
            ...................ooon.zzzzzzzzzzzzzzz
            .................ooooooooooooooo
            .m.......nnnnnnnnnndaadlllldaaddnnnnn.....mm
            .mmmmmmmmmm.........dddaaaadddd.......nnnnn
            oolllllllllllllllllllllllllllllllllllllllooo
            ...ddoooooooooooooooooooooooooooooooooodd
            ....ddrrrrrrrdddddddddrrrrrrrrrrrddddddd
            .....rddddddddddrrrrrrrrrrrrrrrrrrrrrr
            .......rrhhhhhhhhhhhhhhhhhhhhhhhhhrr
            ..........hhhhhhhhhhhhhhhhhhhhhhh
            .............hhhhhhhhhhhhhhhh
            """.lines().toArray(String[]::new);

    private final Canvas canvas = new Canvas();
    private boolean active;
    private boolean paused;
    private boolean running;
    private boolean closed;
    private long lastFrame;
    private long frames;
    private double phase;
    private double signal;
    private double pulseTime;
    private final AnimationTimer timer = new AnimationTimer() {
        @Override
        public void handle(long now) {
            if (lastFrame != 0 && now - lastFrame < FRAME_INTERVAL) return;
            double elapsed = lastFrame == 0 ? 0 : Math.min(0.1, (now - lastFrame) / 1_000_000_000.0);
            lastFrame = now;
            phase += elapsed;
            pulseTime = Math.max(0, pulseTime - elapsed);
            double signalTarget = pulseTime > 0 ? 1 : 0;
            signal += (signalTarget - signal) * elapsed * 3;
            frames++;
            draw();
        }
    };

    PixelBackdrop() {
        setId("pixelBackdrop");
        setMouseTransparent(true);
        setFocusTraversable(false);
        getChildren().add(canvas);
    }

    void setActive(boolean value) {
        active = value;
        updateTimer();
    }

    void setView(View next) {
        if (view == next) return;
        view = next;
        phase = 0;
        draw();
    }

    View view() { return view; }

    void setPaused(boolean value) {
        paused = value;
        updateTimer();
    }

    void pulse() {
        if (active && !paused && !closed) pulseTime = 0.7;
    }

    boolean isRunning() {
        return running;
    }

    long frameCount() {
        return frames;
    }

    private void updateTimer() {
        boolean next = active && !paused && !closed;
        if (next == running) return;
        running = next;
        lastFrame = 0;
        if (running) {
            timer.start();
        } else {
            timer.stop();
            signal = 0;
            pulseTime = 0;
        }
    }

    @Override
    protected void layoutChildren() {
        if (canvas.getWidth() != getWidth() || canvas.getHeight() != getHeight()) {
            canvas.setWidth(getWidth());
            canvas.setHeight(getHeight());
            draw();
        }
    }

    private void draw() {
        double width = canvas.getWidth();
        double height = canvas.getHeight();
        if (width <= 0 || height <= 0) return;

        var g = canvas.getGraphicsContext2D();
        if (view == View.DIRECT) {
            cave.draw(g, width, height, phase);
            return;
        }
        if (view != View.CHAT) {
            harbor.draw(g, width, height, phase, view == View.REGISTER);
            return;
        }
        double horizon = snap(height * 0.66, PIXEL);
        double moonX = snap(width * 0.76, PIXEL);
        g.setFill(SKY);
        g.fillRect(0, 0, width, horizon);
        drawSky(g, width, horizon, moonX);
        g.setFill(SEA);
        g.fillRect(0, horizon, width, height - horizon);
        drawWater(g, width, height, horizon, moonX);
        drawSailboat(g, width, height);
    }

    private static void drawSky(GraphicsContext g, double width, double horizon, double moonX) {
        for (int i = 0; i < 15; i++) {
            double x = snap(((i * 0.61803398875 + 0.13) % 1.0) * width, PIXEL);
            double y = snap(((i * 0.37157008664 + 0.19) % 1.0) * horizon * 0.86, PIXEL);
            block(g, i % 5 == 0 ? BRIGHT_STAR : STAR, x, y, PIXEL, PIXEL);
            if (i % 5 == 0) {
                block(g, STAR, x - PIXEL, y, PIXEL, PIXEL);
                block(g, STAR, x, y - PIXEL, PIXEL, PIXEL);
            }
        }
        for (int i = 0; i < 12; i++) {
            double x = snap(((i * .618 + .045) % 1) * width, PIXEL);
            double y = snap(horizon * (.29 + i * .061), PIXEL);
            double length = snap(width * (.035 + i % 4 * .025), PIXEL);
            block(g, i < 7 ? CLOUD : LOW_CLOUD, x, y, length, PIXEL);
            block(g, CLOUD, x + length / 4, y + PIXEL, length, PIXEL);
        }

        double moonY = snap(horizon * 0.64, PIXEL);
        for (int row = -8; row <= 8; row++) {
            int outer = (int) Math.sqrt(64 - row * row);
            block(g, OUTER_MOONLIGHT, moonX - outer * PIXEL, moonY + row * PIXEL,
                    (2 * outer + 1) * PIXEL, PIXEL);
            if (Math.abs(row) <= 6) {
                int inner = (int) Math.sqrt(36 - row * row);
                block(g, INNER_MOONLIGHT, moonX - inner * PIXEL, moonY + row * PIXEL,
                        (2 * inner + 1) * PIXEL, PIXEL);
            }
        }
        for (int row = 0; row < CRESCENT.length; row++) {
            int[] lit = CRESCENT[row];
            block(g, MOON, moonX + lit[0] * PIXEL, moonY + (row - 5) * PIXEL, lit[1] * PIXEL, PIXEL);
        }
        drawHeadland(g, width, horizon, false, FAR_LAND, DISTANT_HEADLAND);
        drawHeadland(g, width * .72, horizon, false, LAND, NEAR_HEADLAND);
        drawHeadland(g, width, horizon, true, FAR_LAND, EAST_HEADLAND);
    }

    private static void drawHeadland(GraphicsContext g, double width, double horizon, boolean right,
                                     Color color, int[] heights) {
        double span = snap(width * .021, PIXEL);
        for (int i = 0; i < heights.length; i++) {
            double height = Math.max(PIXEL, snap(heights[i] * horizon / 140, PIXEL));
            double x = right ? width - (i + 1) * span : i * span;
            block(g, color, x, horizon - height, span, height);
        }
    }

    private void drawWater(GraphicsContext g, double width, double height, double horizon, double moonX) {
        block(g, HORIZON, 0, horizon, width, PIXEL);
        for (int i = 0; i < 40; i++) {
            double depth = (i * .417 + .06) % 1.0;
            double drift = (2 + depth * 9) * Math.sin(phase * .35 + i);
            double x = snap(((i * .618 + .12) % 1.0) * width + drift, PIXEL);
            double y = snap(horizon + depth * (height - horizon), PIXEL);
            double length = snap(4 + depth * (14 + 4 * (i % 7)), PIXEL);
            block(g, RIPPLE, x, y, length, PIXEL);
            if (i % 6 == 0) block(g, DARK_RIPPLE, x + PIXEL * 2, y + PIXEL, length * 1.5, PIXEL);
        }
        for (int i = 0; i < 12; i++) {
            double y = snap(horizon + (i + 1) * (height - horizon) * .043, PIXEL);
            double length = snap(3 + (i % 6) * 3 + i, PIXEL);
            double offset = Math.sin(i * 2.18 + phase * .4) * (3 + i);
            double x = snap(moonX - length / 2 + offset, PIXEL);
            block(g, i % 3 == 0 ? HORIZON : REFLECTION, x, y, length, PIXEL);
            if (i % 4 == 0) block(g, RIPPLE, x - 10 - i, y, Math.max(PIXEL, length / 2), PIXEL);
        }
    }

    private void drawSailboat(GraphicsContext g, double width, double height) {
        int scale = Math.clamp((int) Math.round(Math.min(width / 350, height / 230)), 1, 3);
        double boatX = snap(width * 0.86 - scale * 22 + Math.sin(phase * 0.22) * 2, scale);
        double waterline = snap(height * 0.87, scale);
        double hullY = waterline + Math.round(Math.sin(phase * 0.6)) * scale;
        double boatY = hullY - (SAILBOAT.length - 1) * scale;

        block(g, WAKE, boatX - 3 * scale, waterline, 11 * scale, 1);
        block(g, WAKE, boatX + 37 * scale, waterline + scale, 10 * scale, 1);
        g.setGlobalAlpha(0.58);
        for (int row = 0; row < SAILBOAT.length; row++) {
            String pixels = SAILBOAT[row];
            for (int start = 0; start < pixels.length();) {
                char pixel = pixels.charAt(start);
                int end = start + 1;
                while (end < pixels.length() && pixels.charAt(end) == pixel) end++;
                Color color = BOAT_PALETTE.get(pixel);
                if (color != null) {
                    block(g, color, boatX + start * scale, boatY + row * scale, (end - start) * scale, scale);
                }
                start = end;
            }
        }

        g.setGlobalAlpha(0.40 + 0.12 * signal);
        block(g, LANTERN_REFLECTION, boatX + 18 * scale, waterline + 3 * scale, 7 * scale, 1);
        block(g, LANTERN_REFLECTION, boatX + 21 * scale, waterline + 5 * scale, 3 * scale, 1);
        g.setGlobalAlpha(1);
    }

    private static double snap(double coordinate, int grid) {
        return Math.round(coordinate / grid) * grid;
    }

    private static void block(GraphicsContext g, Color color, double x, double y, double width, double height) {
        g.setFill(color);
        g.fillRect(x, y, width, height);
    }

    @Override
    public void close() {
        closed = true;
        updateTimer();
    }
}
