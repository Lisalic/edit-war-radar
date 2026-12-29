package editwar.desktop;

import com.fasterxml.jackson.databind.JsonNode;
import editwar.Json;
import editwar.detect.EventParser;
import editwar.ingest.StreamFiles;
import editwar.model.RevEvent;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipException;

/**
 * Looks through a recording the user has picked before the window switches to it, so that a wrong or broken file is
 * explained instead of showing as a recording with nothing in it. No JavaFX.
 */
final class Recordings {
    /** {@code message}: why it cannot be opened, or what is wrong with a file that still can. */
    record Check(boolean ok, long edits, String message) {}

    /** A recorded event is a few kilobytes; a longer "line" is not one, and must not fill the memory. */
    private static final int MAX_LINE = 4_000_000;

    private long edits;
    private long revisions;
    private long unreadable;

    private Recordings() {}

    /** Where the recordings that come with the program are: beside the packaged app's code, or in the project. */
    static Path examples() { return Path.of(System.getProperty("editwar.recordings", "data")).toAbsolutePath(); }

    /** A small one with invented articles and editors, and exactly one edit war. */
    static Path example() { return examples().resolve("demo.jsonl"); }

    static Check check(Path file) {
        String name = "“" + file.getFileName() + "”";
        try {
            if (Files.notExists(file)) return refuse("There is no file called " + name + ".");
            if (Files.isDirectory(file)) return refuse(name + " is a folder, not a recording file.");
            if (Files.isRegularFile(file) && Files.size(file) == 0) return refuse(name + " is empty.");
            if (!Files.isRegularFile(file)) return refuse(name + " is not an ordinary file.");
            return new Recordings().read(file, name);
        } catch (AccessDeniedException e) {
            return refuse(name + ": no permission to read it.");
        } catch (EOFException e) {
            return refuse(name + " is cut off before its first edit.");
        } catch (ZipException e) {
            return refuse(name + " is not a readable gzip file.");
        } catch (IOException | RuntimeException e) {
            return refuse(name + " could not be read: " + e.getMessage());
        }
    }

    private static Check refuse(String why) { return new Check(false, 0, why); }

    private Check read(Path file, String name) throws IOException {
        boolean cut = false, damaged = false, cutLine = false;
        try (InputStream raw = Files.newInputStream(file);
             InputStream bytes = file.toString().endsWith(".gz") ? new StreamFiles.CuttableGzip(raw) : raw;
             Reader in = new InputStreamReader(bytes, StandardCharsets.UTF_8)) {
            char[] buf = new char[1 << 16];
            StringBuilder line = new StringBuilder();
            boolean tooLong = false;
            try {
                for (int n; (n = in.read(buf)) >= 0; ) {
                    for (int i = 0; i < n; i++) {
                        if (buf[i] == '\n') {
                            if (tooLong || !take(line.toString())) unreadable++;
                            line.setLength(0);
                            tooLong = false;
                        } else if (line.length() < MAX_LINE) {
                            line.append(buf[i]);
                        } else {
                            tooLong = true;
                        }
                    }
                }
                cut = bytes instanceof StreamFiles.CuttableGzip gzip && gzip.cut();
                if (!line.isEmpty()) cutLine = (tooLong || !take(line.toString())) && !cut;
            } catch (ZipException e) {
                damaged = true;
            }
        }
        if (revisions == 0) {
            return refuse(cut ? name + " is cut off before its first edit."
                    : name + " has no Wikipedia edits. Needs .jsonl or .jsonl.gz, one event per line.");
        }
        List<String> notes = new ArrayList<>();
        if (cut) notes.add(name + " is cut off");
        if (damaged) notes.add(name + " is damaged partway");
        if (cutLine) notes.add("last line of " + name + " is incomplete");
        if (unreadable > 0) {
            notes.add(unreadable + (unreadable == 1 ? " line" : " lines") + " could not be read in " + name);
        }
        return new Check(true, edits, String.join("  ·  ", notes));
    }

    /** One line as {@code StreamFiles} reads it; false if it is neither blank nor an event. */
    private boolean take(String line) {
        if (line.isBlank()) return true;
        String s = line;
        int tab = s.indexOf('\t');
        if (tab > 0 && tab < 20 && s.charAt(0) != '{') s = s.substring(tab + 1);
        JsonNode n = s.startsWith("{") ? Json.tree(s) : null;
        if (n == null) return false;
        RevEvent e = EventParser.parseRevision(n);
        if (e != null) {
            revisions++;
            if (!e.tagChange()) edits++;
        }
        return true;
    }
}
