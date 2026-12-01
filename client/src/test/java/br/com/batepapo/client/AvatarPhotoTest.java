package br.com.batepapo.client;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.CRC32;

import static org.junit.jupiter.api.Assertions.*;

class AvatarPhotoTest {
    @TempDir Path directory;

    @Test void squaresTheCenterOfALandscapeImageAndKeepsItsTransparency() throws Exception {
        var original = new BufferedImage(192, 96, BufferedImage.TYPE_INT_ARGB);
        var g = original.createGraphics();
        g.setColor(Color.RED);
        g.fillRect(0, 0, 48, 96);
        g.setColor(Color.BLUE);
        g.fillRect(144, 0, 48, 96);
        g.setColor(Color.GREEN);
        g.fillRect(80, 0, 32, 96);
        g.dispose();
        Path file = directory.resolve("paisagem.png");
        assertTrue(ImageIO.write(original, "png", file.toFile()));

        byte[] png = AvatarPhoto.prepare(file);
        var cropped = ImageIO.read(new ByteArrayInputStream(png));
        assertEquals(96, cropped.getWidth());
        assertEquals(96, cropped.getHeight());
        assertEquals(0, cropped.getRGB(0, 48));
        assertEquals(0, cropped.getRGB(95, 48));
        assertEquals(Color.GREEN.getRGB(), cropped.getRGB(48, 48));
        assertTrue(png.length <= AvatarPhoto.PNG_LIMIT);
    }

    @Test void convertsAPortraitJpegAndRejectsUnsupportedOrOversizedImages() throws Exception {
        var image = new BufferedImage(160, 320, BufferedImage.TYPE_INT_RGB);
        Path file = directory.resolve("foto");
        assertTrue(ImageIO.write(image, "jpg", file.toFile()));
        var png = AvatarPhoto.prepare(file);
        assertEquals(0x89504e470d0a1a0aL, ByteBuffer.wrap(png).getLong());

        assertTrue(ImageIO.write(image, "gif", file.toFile()));
        assertThrows(IllegalArgumentException.class, () -> AvatarPhoto.prepare(file));

        // Rewrite the PNG header to declare an enormous canvas without allocating one.
        var header = ByteBuffer.wrap(png);
        header.putInt(16, 16000);
        header.putInt(20, 16000);
        var crc = new CRC32();
        crc.update(png, 12, 17);
        header.putInt(29, (int) crc.getValue());
        Files.write(file, png);
        assertTrue(assertThrows(IllegalArgumentException.class, () -> AvatarPhoto.prepare(file))
                .getMessage().contains("megapixels"));
    }
}
