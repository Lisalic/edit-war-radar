package editwar.ingest;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Recorded stream files: one event per line, {@code <ingest_ms>\t<event-json>}, optionally gzipped
 * (concatenated gzip members are fine). Plain JSON lines without the prefix are accepted too.
 */
public final class StreamFiles {
    private static final int BUFFER = 1 << 16;

    private StreamFiles() {}

    public record Line(long ingestMs, String json) {}

    /** Expands directories into their *.jsonl / *.jsonl.gz files, sorted by name. */
    public static List<Path> expand(List<Path> inputs) throws IOException {
        List<Path> out = new ArrayList<>();
        for (Path p : inputs) {
            if (!Files.isDirectory(p)) {
                out.add(p);
                continue;
            }
            try (Stream<Path> files = Files.list(p)) {
                files.filter(f -> f.toString().endsWith(".jsonl") || f.toString().endsWith(".jsonl.gz"))
                        .sorted().forEach(out::add);
            }
        }
        return out;
    }

    public static Reader read(List<Path> files) {
        return new Reader(files);
    }

    /**
     * A gzip file whose end may be missing: what comes before the cut is read as an ordinary, shorter file. Passed on
     * as an error, the cut would take the text just unpacked with it, up to a whole buffer.
     */
    public static final class CuttableGzip extends GZIPInputStream {
        private boolean cut;

        public CuttableGzip(InputStream in) throws IOException { super(in, BUFFER); }

        /** Whether the end was found to be missing. */
        public boolean cut() { return cut; }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (cut) return -1;
            try {
                return super.read(b, off, len);
            } catch (EOFException e) {
                cut = true;
                return -1;
            }
        }
    }

    /** Appends to a recording, as another gzip member if the name ends in .gz. */
    public static BufferedWriter writer(Path f) throws IOException {
        Files.createDirectories(f.toAbsolutePath().getParent());
        OutputStream out = Files.newOutputStream(f, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        if (f.toString().endsWith(".gz")) out = new GZIPOutputStream(out, BUFFER, true);
        return new BufferedWriter(new OutputStreamWriter(out, StandardCharsets.UTF_8), BUFFER);
    }

    static Line parse(String line) {
        if (line.isEmpty()) return null;
        if (line.charAt(0) == '{') return new Line(0L, line);
        int tab = line.indexOf('\t');
        if (tab <= 0 || tab >= 20) return null;
        try {
            return new Line(Long.parseLong(line.substring(0, tab)), line.substring(tab + 1));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** The lines of several files, one after the other. Close it when stopping before the end. */
    public static final class Reader implements Iterator<Line>, AutoCloseable {
        private final Iterator<Path> files;
        private BufferedReader current;
        private Line next;
        private boolean closed;

        private Reader(List<Path> files) { this.files = List.copyOf(files).iterator(); }

        @Override
        public boolean hasNext() {
            try {
                while (next == null && !closed && (current != null || openNextFile())) {
                    String line = current.readLine();
                    if (line == null) closeCurrent();
                    else next = parse(line);
                }
                return next != null;
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }

        @Override
        public Line next() {
            if (!hasNext()) throw new NoSuchElementException();
            Line line = next;
            next = null;
            return line;
        }

        private boolean openNextFile() throws IOException {
            if (!files.hasNext()) return false;
            Path f = files.next();
            InputStream in = Files.newInputStream(f);
            if (f.toString().endsWith(".gz")) in = new CuttableGzip(in);
            current = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8), BUFFER);
            return true;
        }

        private void closeCurrent() throws IOException {
            BufferedReader r = current;
            current = null;
            if (r != null) r.close();
        }

        @Override
        public void close() throws IOException {
            closed = true;
            next = null;
            closeCurrent();
        }
    }
}
