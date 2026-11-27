package org.modellwerkstatt.mcpme.core;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Iterator;
import java.util.Locale;

/**
 * Liest das Bild eines Bildfelds aus dem Verzeichnis der hochgeladenen Dateien (UploadFsLocationStore)
 * und bereitet es für den Agenten auf: Große Bilder werden verkleinert, weil das Modell von mehr Pixeln
 * nichts hat und das Ergebnis sonst unnötig groß wird.
 */
public final class ImageStore {

    /** Längste Kante, bis zu der ein Bild unverändert bleibt. */
    static final int MAX_EDGE = 1568;
    /** Größe, bis zu der eine Datei unverändert geliefert wird. */
    static final long MAX_UNCHANGED_BYTES = 1_500_000;
    /** Größere Dateien liest der Server nicht ein. */
    static final long MAX_FILE_BYTES = 30_000_000;

    /** Ein Bild, wie es der Agent erhält. */
    public record Image(String fileName, String mimeType, byte[] data, int width, int height, boolean scaledDown) {
    }

    private ImageStore() {
    }

    /**
     * @param fileName  Dateiname aus dem Feld; Verzeichnisanteile sind nicht erlaubt
     * @param directory UploadFsLocationStore
     * @throws IllegalArgumentException mit einer Meldung für den Agenten, wenn es kein lieferbares Bild gibt
     */
    static Image load(String fileName, String directory) throws IOException {
        String name = fileName.trim();
        if (name.equals("..") || name.contains("/") || name.contains("\\") || name.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("'" + name + "' is not a file name in the server's file store.");
        }
        Path file = Path.of(directory).resolve(name);
        if (!Files.isRegularFile(file)) {
            throw new IllegalArgumentException("The file '" + name + "' is not in the server's file store.");
        }
        long size = Files.size(file);
        if (size > MAX_FILE_BYTES) {
            throw new IllegalArgumentException("The file '" + name + "' is too large to be shown (" + size + " bytes).");
        }

        String format = null;
        BufferedImage picture = null;
        try (ImageInputStream in = ImageIO.createImageInputStream(file.toFile())) {
            Iterator<ImageReader> readers = in == null ? null : ImageIO.getImageReaders(in);
            if (readers != null && readers.hasNext()) {
                ImageReader reader = readers.next();
                try {
                    format = reader.getFormatName().toLowerCase(Locale.ROOT);
                    reader.setInput(in);
                    picture = reader.read(0);
                } finally {
                    reader.dispose();
                }
            }
        }
        if (picture == null) {
            // Java liest kein WebP; Clients zeigen es aber an. Ungeprüft und unverändert weiterreichen.
            if (name.toLowerCase(Locale.ROOT).endsWith(".webp") && size <= MAX_UNCHANGED_BYTES) {
                return new Image(name, "image/webp", Files.readAllBytes(file), 0, 0, false);
            }
            throw new IllegalArgumentException("The file '" + name + "' is not a picture this server can show. "
                    + "Supported: JPEG, PNG, GIF.");
        }

        int width = picture.getWidth();
        int height = picture.getHeight();
        String mimeType = switch (format) {
            case "jpeg", "jpg" -> "image/jpeg";
            case "png" -> "image/png";
            case "gif" -> "image/gif";
            default -> null;
        };
        if (mimeType != null && Math.max(width, height) <= MAX_EDGE && size <= MAX_UNCHANGED_BYTES) {
            return new Image(name, mimeType, Files.readAllBytes(file), width, height, false);
        }

        double factor = Math.min(1.0, (double) MAX_EDGE / Math.max(width, height));
        int newWidth = Math.max(1, (int) Math.round(width * factor));
        int newHeight = Math.max(1, (int) Math.round(height * factor));
        // JPEG kennt keine Transparenz: auf Weiß zeichnen.
        BufferedImage scaled = new BufferedImage(newWidth, newHeight, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = scaled.createGraphics();
        try {
            graphics.setColor(Color.WHITE);
            graphics.fillRect(0, 0, newWidth, newHeight);
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            graphics.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            graphics.drawImage(picture, 0, 0, newWidth, newHeight, null);
        } finally {
            graphics.dispose();
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        if (!ImageIO.write(scaled, "jpeg", out)) {
            throw new IOException("No JPEG writer available.");
        }
        return new Image(name, "image/jpeg", out.toByteArray(), newWidth, newHeight, factor < 1.0);
    }
}
