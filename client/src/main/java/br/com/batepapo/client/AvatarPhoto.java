package br.com.batepapo.client;

import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

final class AvatarPhoto {
    static final int SIZE = 96;
    static final int PNG_LIMIT = 64 * 1024;
    private static final int FILE_LIMIT = 8 * 1024 * 1024;

    private AvatarPhoto() {}

    static byte[] prepare(Path file) {
        try (var input = Files.newInputStream(file)) {
            byte[] bytes = input.readNBytes(FILE_LIMIT + 1);
            if (bytes.length > FILE_LIMIT) throw new IllegalArgumentException("Escolha uma foto de até 8 MB.");
            try (var source = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
                var readers = ImageIO.getImageReaders(source);
                if (!readers.hasNext()) throw invalid();
                var reader = readers.next();
                try {
                    String format = reader.getFormatName();
                    if (!format.equalsIgnoreCase("PNG") && !format.equalsIgnoreCase("JPEG")) throw invalid();
                    reader.setInput(source, true, true);
                    int width = reader.getWidth(0);
                    int height = reader.getHeight(0);
                    if (width <= 0 || height <= 0 || width > 16_384 || height > 16_384
                            || (long) width * height > 32_000_000)
                        throw new IllegalArgumentException("Escolha uma foto de até 32 megapixels e 16.384 pixels por lado.");
                    int side = Math.min(width, height);
                    var crop = reader.getDefaultReadParam();
                    crop.setSourceRegion(new Rectangle((width - side) / 2, (height - side) / 2, side, side));
                    int step = Math.max(1, side / (SIZE * 2));
                    crop.setSourceSubsampling(step, step, 0, 0);
                    var square = reader.read(0, crop);
                    var result = new BufferedImage(SIZE, SIZE, BufferedImage.TYPE_INT_ARGB);
                    var graphics = result.createGraphics();
                    try {
                        graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
                        graphics.drawImage(square, 0, 0, SIZE, SIZE, null);
                    } finally { graphics.dispose(); }
                    var encoded = new ByteArrayOutputStream();
                    ImageIO.write(result, "png", encoded);
                    if (encoded.size() > PNG_LIMIT) throw invalid();
                    return encoded.toByteArray();
                } finally { reader.dispose(); }
            }
        } catch (IOException ex) {
            throw new IllegalArgumentException("Não foi possível ler a foto. Escolha outro arquivo JPG ou PNG.", ex);
        }
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("Escolha uma imagem JPG ou PNG válida.");
    }
}
