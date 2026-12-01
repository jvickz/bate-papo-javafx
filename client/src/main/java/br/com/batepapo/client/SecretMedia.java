package br.com.batepapo.client;

import br.com.batepapo.protocol.Attachment;

import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

/** An attachment whose bytes are owned by the anonymous session and its view. */
record SecretMedia(String name, byte[] data) {
    SecretMedia {
        var kind = Attachment.forName(name);
        if (name.chars().anyMatch(ch -> "\\/:*?\"<>|".indexOf(ch) >= 0)) {
            throw new IllegalArgumentException("Use um nome de arquivo válido de até 120 caracteres.");
        }
        validateSize(kind, data.length);
        if (!matches(kind, data)) {
            throw new IllegalArgumentException("Escolha um JPG/PNG de até 8 megapixels ou um MP4 válido.");
        }
    }

    Attachment kind() { return Attachment.forName(name); }
    void clear() { Arrays.fill(data, (byte) 0); }

    static SecretMedia read(Path path) throws IOException {
        String name = path.getFileName().toString();
        var kind = Attachment.forName(name);
        validateSize(kind, Files.size(path));
        byte[] data;
        try (var input = Files.newInputStream(path)) {
            data = input.readNBytes(kind.limit() + 1);
        }
        try {
            return new SecretMedia(name, data);
        } catch (IllegalArgumentException invalid) {
            Arrays.fill(data, (byte) 0);
            throw invalid;
        }
    }

    static void validateSize(Attachment kind, long size) {
        if (size <= 0) throw new IllegalArgumentException("Escolha um arquivo com conteúdo.");
        if (size > kind.limit()) {
            throw new IllegalArgumentException("O arquivo excede o limite de " + kind.limit() / 1_000_000 + " MB.");
        }
    }

    private static boolean matches(Attachment kind, byte[] data) {
        if (kind == Attachment.MP4) {
            return data.length >= 16 && data[4] == 'f' && data[5] == 't' && data[6] == 'y' && data[7] == 'p';
        }
        try (var image = new MemoryCacheImageInputStream(new ByteArrayInputStream(data))) {
            var readers = ImageIO.getImageReaders(image);
            if (!readers.hasNext()) return false;
            var reader = readers.next();
            try {
                if (!reader.getFormatName().equalsIgnoreCase(kind.name())) return false;
                reader.setInput(image, true, true);
                int width = reader.getWidth(0), height = reader.getHeight(0);
                return width > 0 && height > 0 && (long) width * height <= Attachment.MAX_IMAGE_PIXELS;
            } finally {
                reader.dispose();
            }
        } catch (IOException | RuntimeException invalid) {
            return false;
        }
    }
}
