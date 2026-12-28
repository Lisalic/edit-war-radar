package editwar.report;

import editwar.Json;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;

/**
 * Append-only JSONL writer with optional per-file byte limit and rotated file retention so
 * sustained runs cannot grow disk usage without bound.
 */
public final class BoundedJsonlWriter implements AutoCloseable {
    private final Path basePath;
    private final long maxBytesPerFile;
    private final int maxFiles;
    private BufferedWriter writer;
    private long bytesWritten;

    public BoundedJsonlWriter(Path basePath, long maxBytesPerFile, int maxFiles) throws IOException {
        if (maxBytesPerFile > 0 && maxFiles < 1) {
            throw new IllegalArgumentException("maxFiles must be >= 1 when rotation is enabled");
        }
        this.basePath = basePath;
        this.maxBytesPerFile = maxBytesPerFile;
        this.maxFiles = maxFiles;
        Path parent = basePath.toAbsolutePath().getParent();
        if (parent != null) Files.createDirectories(parent);
        open();
    }

    public static BoundedJsonlWriter unbounded(Path file) throws IOException { return new BoundedJsonlWriter(file, 0, 1); }

    private void open() throws IOException {
        this.bytesWritten = Files.exists(basePath) ? Files.size(basePath) : 0L;
        this.writer = Files.newBufferedWriter(basePath, StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }

    public void writeValue(Object value) {
        writeLine(Json.write(value));
    }

    public void writeLine(String jsonLine) {
        try {
            if (maxBytesPerFile > 0) {
                long size = jsonLine.getBytes(StandardCharsets.UTF_8).length + 1L;
                if (bytesWritten > 0 && bytesWritten + size > maxBytesPerFile) rotate();
                bytesWritten += size;
            }
            writer.write(jsonLine);
            writer.write('\n');
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public void flush() throws IOException {
        if (writer != null) writer.flush();
    }

    private void rotate() throws IOException {
        writer.close();
        writer = null;
        if (maxFiles == 1) {
            Files.deleteIfExists(basePath);
        } else {
            Files.deleteIfExists(rotatedPath(maxFiles - 1));
            for (int i = maxFiles - 2; i >= 1; i--) {
                Path src = rotatedPath(i);
                if (Files.exists(src)) {
                    Files.move(src, rotatedPath(i + 1), StandardCopyOption.REPLACE_EXISTING);
                }
            }
            if (Files.exists(basePath)) {
                Files.move(basePath, rotatedPath(1), StandardCopyOption.REPLACE_EXISTING);
            }
        }
        open();
    }

    private Path rotatedPath(int index) {
        return basePath.resolveSibling(basePath.getFileName() + "." + index);
    }

    @Override
    public void close() throws IOException {
        if (writer != null) {
            writer.flush();
            writer.close();
            writer = null;
        }
    }
}
