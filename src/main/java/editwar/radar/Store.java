package editwar.radar;

import editwar.AppFolders;
import editwar.AtomicFiles;
import editwar.Json;
import editwar.detect.PageHistory;
import editwar.model.RevertEvent;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/** Atomic on-disk state in one directory. A damaged file is set aside and never blocks start-up. */
public final class Store implements AutoCloseable {
    static final int VERSION = 1;

    public static final class State {
        public int version = VERSION;
        public long savedMs;
        public String lastEventId;
        public long lastEventMs;
        public long historySinceMs;
        public List<RevertEvent> reverts = new ArrayList<>();
        public Map<String, PageHistory> histories = new HashMap<>();
        public Map<String, Map<Long, String>> summaries = new HashMap<>();
        public List<String> historyChecked = new ArrayList<>();
        public Map<String, Board.Found> found = new HashMap<>();
        /** Wikis whose earlier edits still have to be checked -> since when (epoch ms). */
        public Map<String, Long> wikisOwed = new HashMap<>();
        public List<PageRef> pagesOwed = new ArrayList<>();
        /** Wikis with a gap in the stream that still has to be filled. */
        public Map<String, Gap> gapsOwed = new HashMap<>();
    }

    private final Path dir;
    private FileChannel lockChannel;
    private FileLock lock;

    public Store(Path dir) throws IOException {
        this.dir = Files.createDirectories(dir);
    }

    public static Path defaultDir() {
        String chosen = System.getProperty("editwar.state");
        return chosen != null ? Path.of(chosen) : AppFolders.data();
    }

    /** False when another copy of the app already owns this directory. */
    public boolean tryLock() throws IOException {
        lockChannel = FileChannel.open(dir.resolve("lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        try {
            lock = lockChannel.tryLock();
        } catch (OverlappingFileLockException e) {
            lock = null;
        }
        return lock != null;
    }

    public State load() {
        State s = read("state.json.gz", State.class);
        return s == null || s.version != VERSION ? null : s;
    }

    public void save(State s) throws IOException { write("state.json.gz", s); }

    public Settings loadSettings() {
        Settings s = read("settings.json", Settings.class);
        return s == null ? new Settings() : s;
    }

    public void saveSettings(Settings s) throws IOException { write("settings.json", s); }

    private <T> T read(String name, Class<T> cls) {
        Path f = dir.resolve(name);
        if (!Files.isRegularFile(f)) return null;
        try (InputStream raw = new BufferedInputStream(Files.newInputStream(f));
             InputStream in = name.endsWith(".gz") ? new GZIPInputStream(raw) : raw) {
            return Json.MAPPER.readValue(in, cls);
        } catch (Exception e) {
            System.err.println("Ignoring unreadable " + name + ": " + e.getMessage());
            try {
                Files.move(f, dir.resolve(name + ".bad"), StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException ignored) { }
            return null;
        }
    }

    private synchronized void write(String name, Object value) throws IOException {
        Path tmp = dir.resolve(name + ".tmp");
        try (OutputStream raw = new BufferedOutputStream(Files.newOutputStream(tmp));
             OutputStream out = name.endsWith(".gz") ? new GZIPOutputStream(raw) : raw) {
            Json.MAPPER.writeValue(out, value);
        }
AtomicFiles.replace(tmp, dir.resolve(name));
    }

    @Override
    public void close() {
        try {
            if (lock != null) lock.release();
            if (lockChannel != null) lockChannel.close();
        } catch (IOException ignored) { }
    }
}
