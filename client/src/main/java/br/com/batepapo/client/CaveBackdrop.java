package br.com.batepapo.client;

import javafx.scene.SnapshotParameters;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.image.WritableImage;
import javafx.scene.paint.Color;

import java.util.Arrays;
import java.util.Random;

/** First-person rowboat on the underground waterway drawn behind the private message list. */
final class CaveBackdrop {
    private static final Color[] WATER = palette("#102b36", "#10303b", "#0c2430", "#0b1e29", "#091b25");
    private static final Color[] RIPPLE = palette("#1b3d47", "#17333e", "#12303a", "#0c232e");
    private static final Color[] STONE = palette("#182932", "#24353c", "#1b2b33", "#14232c", "#2a3b42");
    private static final Color[] EMBER = palette("#ff9a52", "#ffc278", "#ffe2a2");
    private static final Color[] AMBER = palette("#905641", "#704633", "#4f3831", "#392b2d");
    private static final Color AIR = Color.web("#0b181f");
    private static final Color VAULT = Color.web("#1a2b32");
    private static final Color DEEP_VAULT = Color.web("#14232c");
    private static final Color FAR_WATER = Color.web("#0c2028");
    private static final Color NEAR_WALL = Color.web("#0d191f");
    private static final Color TORCH_IRON = Color.web("#201c21");
    private static final Color TORCH_BRONZE = Color.web("#a56343");
    private static final Color SPARK = Color.web("#e99450");
    private static final Color WOOD_SHADOW = Color.web("#121820");
    private static final Color WOOD_FLOOR = Color.web("#2a2428");
    private static final Color WOOD_PLANK = Color.web("#362a29");
    private static final Color WOOD_FACE = Color.web("#47332e");
    private static final Color WOOD_RIM = Color.web("#684738");
    private static final Color WOOD_GRAIN = Color.web("#583b32");
    private static final Color WARM_RIM = Color.web("#8b5b42");
    private static final int LIGHT_WIDTH = 110;
    private static final int LIGHT_HEIGHT = 60;

    private WritableImage chamber;
    private WritableImage torchlight;
    private WritableImage rowboat;
    private int gridWidth;
    private int gridHeight;

    void draw(GraphicsContext g, double width, double height, double phase) {
        int grid = Math.clamp((int) Math.floor(Math.min(width / 180, height / 115)), 2, 4);
        int w = (int) Math.ceil(width / grid);
        int h = (int) Math.ceil(height / grid);
        if (chamber == null || w != gridWidth || h != gridHeight) {
            gridWidth = w;
            gridHeight = h;
            chamber = drawChamber(new Canvas(w, h), w, h);
            rowboat = drawBoat(new Canvas(w, h + 3), w, h);
        }
        if (torchlight == null) torchlight = makeTorchlight();

        g.save();
        g.scale(grid, grid);
        g.setImageSmoothing(false);
        int waterline = h * 54 / 100;
        // Keep the far end pinned to the waterline as the near walls draw a little closer.
        double approach = .035 * (1 - Math.cos(phase * .46));
        int margin = (int) Math.round(w * approach / 2);
        int top = (int) Math.round(waterline * approach);
        int chamberWidth = w + 2 * margin;
        int chamberHeight = (int) Math.round(h * (1 + approach));
        g.drawImage(chamber, -margin, -top, chamberWidth, chamberHeight);
        drawRipples(g, w, h, waterline, phase);

        int left = chamberWidth * 16 / 100 - margin;
        int right = chamberWidth * 85 / 100 - margin;
        drawTorch(g, left, chamberHeight * 43 / 100 - top, 1, phase);
        drawTorch(g, right, chamberHeight * 47 / 100 - top, -1, phase + 1.9);
        drawReflection(g, w, h, waterline, left, phase);
        drawReflection(g, w, h, waterline, right, phase + 1.9);
        int bob = (int) Math.round(Math.sin(phase * .68) * 1.5);
        int sway = (int) Math.round(Math.sin(phase * .43) * 1.5);
        g.drawImage(rowboat, sway, bob);
        g.restore();
    }

    private static WritableImage drawChamber(Canvas canvas, int w, int h) {
        GraphicsContext g = canvas.getGraphicsContext2D();
        rect(g, AIR, 0, 0, w, h);

        // Repeated arches give the narrow opening depth and leave the middle of the chat dark.
        shape(g, w, h, VAULT, 0,0, 100,0, 100,63, 81,61, 70,56, 67,46, 59,36,
                52,32, 47,32, 39,37, 34,45, 32,54, 25,62, 0,66);
        shape(g, w, h, DEEP_VAULT, 21,61, 26,45, 33,27, 43,19, 58,19, 69,27,
                73,38, 82,51, 85,61, 69,58, 60,48, 56,43, 51,40, 47,41,
                42,47, 39,55, 35,58);
        shape(g, w, h, STONE[2], 0,0, 72,0, 64,9, 58,12, 55,18, 51,18,
                46,16, 41,18, 39,25, 33,26, 28,34, 27,44, 22,48, 23,55,
                15,63, 0,67);
        shape(g, w, h, STONE[1], 100,0, 53,0, 60,6, 65,8, 69,15, 70,22,
                75,26, 77,36, 82,40, 80,47, 84,54, 92,60, 100,64);
        shape(g, w, h, STONE[0], 0,0, 53,0, 47,7, 39,6, 35,13, 30,16, 27,24,
                20,26, 17,35, 20,38, 16,45, 14,53, 6,58, 0,61);
        shape(g, w, h, STONE[2], 100,0, 65,0, 72,6, 77,8, 78,16, 86,23, 83,30,
                89,32, 91,42, 95,45, 94,54, 100,56);

        // Fault lines and fractured facets silhouette the two foreground walls.
        shape(g, w, h, STONE[4], 3,12, 13,9, 20,12, 26,10, 22,19, 13,22, 9,30, 0,32);
        shape(g, w, h, STONE[3], 5,27, 12,25, 18,27, 16,30, 11,32, 15,36, 10,42,
                6,43, 3,49, 0,49, 0,33);
        shape(g, w, h, STONE[1], 14,35, 18,34, 24,37, 24,43, 20,48, 17,54,
                9,59, 10,53, 12,47);
        shape(g, w, h, STONE[4], 82,39, 87,37, 91,39, 94,43, 90,49, 85,52, 83,48);
        shape(g, w, h, STONE[3], 99,22, 92,20, 87,23, 88,28, 95,31, 93,36,
                97,41, 100,39);
        shape(g, w, h, NEAR_WALL, 0,0, 32,0, 28,6, 27,13, 25,8, 22,5, 14,8, 11,14, 8,14,
                7,22, 4,28, 6,36, 4,44, 0,51);
        shape(g, w, h, NEAR_WALL, 100,0, 76,0, 79,6, 80,13, 82,6, 88,6, 95,10, 94,17, 97,23,
                96,29, 100,34);
        drawMineral(g, w, h);
        shape(g, w, h, FAR_WATER, 0,61, 15,59, 26,59, 35,55, 44,54, 57,54,
                64,55, 77,59, 87,58, 100,61, 100,100, 0,100);
        shape(g, w, h, STONE[3], 0,58, 9,56, 18,57, 27,55, 24,58, 17,59, 14,61,
                9,61, 6,64, 0,66);
        shape(g, w, h, NEAR_WALL, 100,56, 91,55, 87,57, 79,55, 73,55, 78,58,
                84,60, 92,61, 96,65, 100,65);
        for (int i = 0; i < WATER.length; i++) {
            int y = h * (63 + i * 8) / 100;
            rect(g, WATER[i], 0, y, w, h - y);
        }
        return canvas.snapshot(null, null);
    }

    private static void drawMineral(GraphicsContext g, int w, int h) {
        var random = new Random(78);
        for (int i = 0; i < 180; i++) {
            int y = random.nextInt(Math.max(1, h * 53 / 100));
            double depth = (double) y / h;
            int reach = (int) (w * (0.34 - depth * 0.30));
            int x = random.nextInt(Math.max(1, reach));
            if (i % 2 == 0) x = w - x - 1;
            Color color = switch (i % 5) {
                case 0 -> STONE[4];
                case 1, 2 -> STONE[2];
                default -> STONE[3];
            };
            rect(g, color, x, y, random.nextInt(1, 6), random.nextInt(1, 3));
        }
    }

    private static void drawRipples(GraphicsContext g, int w, int h, int waterline, double phase) {
        int depth = h - waterline;
        for (int i = 0; i < 54; i++) {
            double travel = (i * .417 + .07 + phase * .027) % 1;
            double distance = travel * travel;
            double lateral = ((i * .618 + .12) % 1) * 2 - 1;
            double offset = Math.sin(i * 1.34 + phase * .48) * (2 + 7 * distance);
            int x = (int) (w * .5 + lateral * w * (.11 + .49 * distance) + offset);
            int y = waterline + (int) (depth * distance);
            int length = 2 + (int) (distance * (4 + i % 13));
            g.setGlobalAlpha(Math.min(1, Math.min(travel * 15, (1 - travel) * 8)));
            rect(g, RIPPLE[i % RIPPLE.length], x, y, length, 1);
            if (i % 5 == 0) rect(g, RIPPLE[3], x + length / 2, y + 1, length, 1);
        }
        g.setGlobalAlpha(1);
    }

    private static WritableImage makeTorchlight() {
        var mask = new WritableImage(LIGHT_WIDTH, LIGHT_HEIGHT);
        var pixels = mask.getPixelWriter();
        for (int y = 0; y < LIGHT_HEIGHT; y++) {
            double dy = (y - LIGHT_HEIGHT / 2.0) / (LIGHT_HEIGHT / 2.0);
            for (int x = 0; x < LIGHT_WIDTH; x++) {
                double dx = (x - LIGHT_WIDTH / 2.0) / (LIGHT_WIDTH / 2.0);
                double radius = Math.hypot(dx, dy);
                double grazing = .055 * Math.sin(y * .93) * Math.cos(x * .25);
                double brightness = Math.max(0, 1 - radius + grazing);
                int opacity = Math.min(109, (int) (brightness * brightness * 116));
                if (opacity > 0) pixels.setArgb(x, y, opacity << 24 | 0xff9a52);
            }
        }
        return mask;
    }

    private void drawTorch(GraphicsContext g, int x, int y, int side, double phase) {
        double flicker = Math.sin(phase * 7.2) * .28 + Math.sin(phase * 12.4) * .16;
        g.setGlobalAlpha(.89 + flicker * .22);
        g.drawImage(torchlight, x - LIGHT_WIDTH / 2, y - LIGHT_HEIGHT / 2 - 7);
        g.setGlobalAlpha(1);
        rect(g, TORCH_IRON, x - side * 4 - 2, y + 4, 4, 9);
        rect(g, TORCH_IRON, Math.min(x - side * 5, x), y + 8, 6, 2);
        rect(g, TORCH_BRONZE, x - 1, y + 2, 2, 7);
        rect(g, TORCH_IRON, x - 3, y + 2, 6, 2);
        rect(g, TORCH_BRONZE, x - 2, y + 1, 4, 1);

        int tip = flicker > .1 ? -2 : flicker < -.14 ? 1 : 0;
        int height = flicker > .25 ? 3 : 0;
        polygon(g, EMBER[0], x - 3,y, x - 4,y - 4, x - 3,y - 7, x - 1,y - 6,
                x + tip,y - 13 - height, x + tip + 1,y - 12 - height, x + 1,y - 8,
                x + 3,y - 6, x + 4,y - 3, x + 3,y, x + 1,y + 1, x - 1,y + 1);
        polygon(g, EMBER[1], x - 2,y - 1, x - 2,y - 4, x + tip,y - 9, x + 1,y - 5,
                x + 2,y - 3, x + 2,y, x - 1,y + 1);
        rect(g, EMBER[2], x, y - 4, 1, 4);
        for (int i = 0; i < 3; i++) {
            double rise = (phase * (.74 + i * .14) + i * .31) % 1;
            int sparkX = x + (int) Math.round(Math.sin(rise * 5 + i * 2) * 4);
            g.setGlobalAlpha(.70 * (1 - rise));
            rect(g, SPARK, sparkX, y - 9 - (int) (rise * 16), 1, 1);
        }
        g.setGlobalAlpha(1);
    }

    private static void drawReflection(GraphicsContext g, int w, int h, int waterline, int x, double phase) {
        int nearest = h * 85 / 100;
        int first = waterline + h * 6 / 100;
        for (int i = 0; i < 13; i++) {
            double depth = i / 13.0;
            int y = first + (int) ((nearest - first) * depth);
            double shift = Math.sin(i * 1.45 + phase * 1.9);
            int reach = Math.min(w / 13, 5 + (int) (6 * depth));
            int offset = (int) (shift * reach);
            int length = 2 + (i * 5) % 8;
            int shade = Math.min(3, (int) (depth * 4) + (i % 3 == 0 ? 1 : 0));
            rect(g, AMBER[shade], x + offset - length / 2, y, length, 1);
            if (i % 3 == 0) rect(g, AMBER[shade], x + offset + length + 2, y, Math.max(1, length / 3), 1);
        }
    }

    private static WritableImage drawBoat(Canvas canvas, int w, int h) {
        GraphicsContext g = canvas.getGraphicsContext2D();
        shape(g, w, h, WOOD_SHADOW, 50,66, 53,67, 58,71, 63,78, 72,85,
                82,91, 99,100, 100,105, 0,105, 0,100, 18,91, 28,85, 37,78, 42,71, 47,67);
        shape(g, w, h, WOOD_RIM, 50,67, 54,69, 58,74, 63,80, 73,87, 86,94,
                100,102, 100,107, 0,107, 0,102, 14,94, 27,87, 37,80, 42,74, 46,69);
        shape(g, w, h, WOOD_FACE, 50,70, 54,72, 59,79, 65,84, 80,94, 98,105,
                2,105, 20,94, 35,84, 41,79, 46,72);
        shape(g, w, h, WOOD_FLOOR, 50,74, 53,75, 55,80, 63,88, 80,102, 82,106,
                18,106, 20,102, 37,88, 45,80, 47,75);
        shape(g, w, h, WOOD_PLANK, 50,75, 52,76, 54,85, 59,95, 64,106,
                49,106, 49,90, 49,82);
        shape(g, w, h, WOOD_SHADOW, 45,80, 46,80, 42,91, 36,106, 34,106, 41,91);
        shape(g, w, h, WOOD_SHADOW, 53,81, 54,81, 58,92, 66,106, 64,106, 57,92);
        shape(g, w, h, WOOD_GRAIN, 40,78, 42,79, 32,89, 27,92, 23,93, 27,89);
        shape(g, w, h, WOOD_GRAIN, 67,85, 70,86, 80,92, 85,96, 81,95, 76,92);
        shape(g, w, h, WOOD_SHADOW, 34,84, 66,84, 71,88, 29,88);
        shape(g, w, h, WOOD_RIM, 35,84, 65,84, 68,86, 32,86);
        shape(g, w, h, WOOD_GRAIN, 32,86, 68,86, 70,87, 30,87);
        shape(g, w, h, WOOD_SHADOW, 20,94, 80,94, 87,99, 13,99);
        shape(g, w, h, WOOD_RIM, 21,94, 79,94, 83,96, 17,96);
        shape(g, w, h, WOOD_GRAIN, 16,96, 84,96, 86,98, 14,98);
        // Broken edge highlights show the shape of the rails without lighting the whole foreground.
        shape(g, w, h, WARM_RIM, 47,69, 50,67, 51,68, 47,70, 44,73, 43,73);
        shape(g, w, h, WARM_RIM, 41,76, 42,76, 38,80, 32,84, 30,85, 31,84);
        shape(g, w, h, WARM_RIM, 24,88, 24,89, 16,94, 11,96, 12,95);
        shape(g, w, h, WARM_RIM, 54,70, 57,73, 59,76, 58,76, 55,73);
        shape(g, w, h, WARM_RIM, 63,80, 64,80, 70,84, 72,86, 68,84);
        shape(g, w, h, WARM_RIM, 78,89, 79,89, 87,94, 89,96, 83,93);
        var snapshot = new SnapshotParameters();
        snapshot.setFill(Color.TRANSPARENT);
        return canvas.snapshot(snapshot, null);
    }

    private static Color[] palette(String... hex) {
        return Arrays.stream(hex).map(Color::web).toArray(Color[]::new);
    }

    private static void rect(GraphicsContext g, Color color, int x, int y, int w, int h) {
        g.setFill(color);
        g.fillRect(x, y, w, h);
    }

    private static void shape(GraphicsContext g, int w, int h, Color color, int... points) {
        for (int i = 0; i < points.length; i += 2) {
            points[i] = points[i] * w / 100;
            points[i + 1] = points[i + 1] * h / 100;
        }
        polygon(g, color, points);
    }

    /** Rasterize horizontal runs on the logical grid to keep angled edges crisp. */
    private static void polygon(GraphicsContext g, Color color, int... points) {
        int minY = points[1];
        int maxY = minY;
        for (int i = 3; i < points.length; i += 2) {
            minY = Math.min(minY, points[i]);
            maxY = Math.max(maxY, points[i]);
        }
        g.setFill(color);
        int[] crossings = new int[points.length / 2];
        for (int y = minY; y < maxY; y++) {
            int count = 0;
            int a = points.length - 2;
            for (int b = 0; b < points.length; b += 2) {
                int ay = points[a + 1];
                int by = points[b + 1];
                if ((ay <= y && by > y) || (by <= y && ay > y)) {
                    double x = points[a] + (y + .5 - ay) * (points[b] - points[a]) / (by - ay);
                    crossings[count++] = (int) Math.round(x);
                }
                a = b;
            }
            Arrays.sort(crossings, 0, count);
            for (int i = 0; i + 1 < count; i += 2) {
                int length = crossings[i + 1] - crossings[i];
                if (length > 0) g.fillRect(crossings[i], y, length, 1);
            }
        }
    }
}
