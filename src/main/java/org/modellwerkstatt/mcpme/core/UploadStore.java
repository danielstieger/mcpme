package org.modellwerkstatt.mcpme.core;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.UUID;

/**
 * Legt eine hochgeladene Datei ab, wie der UploadEditor von turkuforms: unter UploadFsLocationStore der
 * AppFactory, das Feld erhält dann den Dateinamen. Ist kein Verzeichnis eingestellt, bleibt die Datei im
 * temporären Verzeichnis und das Feld erhält den vollständigen Pfad. Eine vorhandene Datei gleichen Namens
 * wird ersetzt.
 */
public final class UploadStore {

    /** Die Datei ist größer als UploadMaxSize. */
    public static final class TooLargeException extends IOException {
        TooLargeException(String message) {
            super(message);
        }
    }

    private UploadStore() {
    }

    /**
     * @param fileName  Dateiname, wie ihn der Client nennt; Verzeichnisanteile sind nicht erlaubt
     * @param directory UploadFsLocationStore, oder null/leer
     * @param maxBytes  UploadMaxSize
     * @return der Text für das Feld: Dateiname, ohne eingestelltes Verzeichnis der vollständige Pfad
     * @throws IllegalArgumentException wenn der Dateiname nicht verwendbar ist
     */
    static String store(String fileName, InputStream content, String directory, long maxBytes) throws IOException {
        String name = fileName == null ? "" : fileName.trim();
        if (name.isEmpty() || name.equals(".") || name.equals("..") || name.contains("/") || name.contains("\\")
                || name.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("'" + name + "' is not a usable file name.");
        }

        boolean configured = directory != null && !directory.isBlank();
        Path dir = configured ? Path.of(directory)
                : Path.of(System.getProperty("java.io.tmpdir"), "mcpme-upload");
        Files.createDirectories(dir);

        // Nicht Files.createTempFile: Das legt die Datei nur für den Besitzer lesbar an, und ein Webserver
        // unter anderem Benutzer könnte sie dann nicht ausliefern.
        Path partial = dir.resolve(".upload-" + UUID.randomUUID() + ".part");
        try {
            long total = 0;
            byte[] buffer = new byte[16 * 1024];
            try (OutputStream out = Files.newOutputStream(partial)) {
                int read;
                while ((read = content.read(buffer)) >= 0) {
                    total += read;
                    if (total > maxBytes) {
                        throw new TooLargeException("The file is larger than the " + maxBytes + " bytes allowed.");
                    }
                    out.write(buffer, 0, read);
                }
            }
            if (total == 0) {
                throw new IllegalArgumentException("The request carried no file content.");
            }
            Path target = dir.resolve(name);
            Files.move(partial, target, StandardCopyOption.REPLACE_EXISTING);
            return configured ? name : target.toAbsolutePath().toString();
        } finally {
            Files.deleteIfExists(partial);
        }
    }
}
