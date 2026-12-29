package editwar.desktop;

import editwar.ingest.StreamFiles;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.stream.Collectors;
import java.util.zip.GZIPOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class RecordingsTest {
    private static String demo() throws Exception {
        return Files.readString(Path.of("data/demo.jsonl").toAbsolutePath());
    }

    /** Many different edits, so that a cut gzip still holds readable ones. */
    private static String long_() throws Exception {
        String first = demo().lines().findFirst().orElseThrow();
        Random r = new Random(1);
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < 4000; i++) {
            s.append(first.replace("\"rev_id\": 1000", "\"rev_id\": " + (5000 + i))
                    .replace("\"base\"", "\"" + Long.toHexString(r.nextLong()) + "\"")).append('\n');
        }
        return s.toString();
    }

    private static byte[] gz(String s) throws Exception {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        try (GZIPOutputStream o = new GZIPOutputStream(b)) {
            o.write(s.getBytes(StandardCharsets.UTF_8));
        }
        return b.toByteArray();
    }

    private static Recordings.Check refused(Path f, String... say) {
        Recordings.Check c = Recordings.check(f);
        assertFalse(c.ok(), "should be refused: " + f.getFileName() + " said “" + c.message() + "”");
        said(c, f, say);
        return c;
    }

    private static void said(Recordings.Check c, Path f, String... say) {
        for (String w : say) assertTrue(c.message().contains(w), "expected “" + w + "” in “" + c.message() + "”");
        assertTrue(c.message().contains(f.getFileName().toString()), "names the file: " + c.message());
        assertFalse(c.message().contains("Exception"), c.message());
    }

    @Test
    void goodFilesOpenWithNothingToReport(@TempDir Path tmp) throws Exception {
        Path plain = Files.writeString(tmp.resolve("good.jsonl"), demo());
        Path packed = Files.write(tmp.resolve("good.jsonl.gz"), gz(demo()));
        for (Path f : new Path[] {plain, packed}) {
            assertEquals(new Recordings.Check(true, 5, ""), Recordings.check(f), f.toString());
        }
    }

    @Test
    void aCutOffGzipOpensAndSaysItIsCutOff(@TempDir Path tmp) throws Exception {
        byte[] all = gz(long_());
        Path f = Files.write(tmp.resolve("cut.jsonl.gz"), Arrays.copyOf(all, all.length / 2));
        Recordings.Check c = Recordings.check(f);
        assertTrue(c.ok(), c.message());
        assertTrue(c.edits() > 100 && c.edits() < 4000, "edits " + c.edits());
        said(c, f, "cut off");
    }

    @Test
    void aGzipCutBeforeTheFirstEditIsRefused(@TempDir Path tmp) throws Exception {
        refused(Files.write(tmp.resolve("stub.jsonl.gz"), Arrays.copyOf(gz(demo()), 8)), "cut off");
        refused(Files.write(tmp.resolve("stub2.jsonl.gz"), Arrays.copyOf(gz(demo()), 14)), "cut off");
    }

    @Test
    void aCutOffLastLineOpensAndSaysSo(@TempDir Path tmp) throws Exception {
        String d = demo().stripTrailing();
        Path f = Files.writeString(tmp.resolve("tail.jsonl"), d.substring(0, d.length() - 40));
        Recordings.Check c = Recordings.check(f);
        assertTrue(c.ok(), c.message());
        assertEquals(4, c.edits());
        said(c, f, "last line");
    }

    @Test
    void damageInTheMiddleIsCounted(@TempDir Path tmp) throws Exception {
        Path f = Files.writeString(tmp.resolve("hole.jsonl"), "{\"meta\": {\n" + demo());
        Recordings.Check c = Recordings.check(f);
        assertTrue(c.ok(), c.message());
        said(c, f, "1 line could not be read");
    }

    @Test
    void emptyFiles(@TempDir Path tmp) throws Exception {
        refused(Files.createFile(tmp.resolve("nothing.jsonl")), "is empty");
        refused(Files.createFile(tmp.resolve("nothing.jsonl.gz")), "is empty");
        refused(Files.write(tmp.resolve("hollow.jsonl.gz"), gz("")), "no Wikipedia edits");
    }

    @Test
    void wrongFiles(@TempDir Path tmp) throws Exception {
        byte[] png = new byte[20_000];
        new Random(2).nextBytes(png);
        System.arraycopy(new byte[] {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n'}, 0, png, 0, 8);
        refused(Files.write(tmp.resolve("picture.jsonl"), png), "no Wikipedia edits");
        refused(Files.write(tmp.resolve("picture.gz"), png), "gzip");
        refused(Files.writeString(tmp.resolve("other.jsonl"), "{\"name\": \"x\", \"items\": [1, 2]}\n"), "no Wikipedia edits");
        refused(Files.writeString(tmp.resolve("pretty.jsonl"), "{\n  \"name\": \"x\"\n}\n"), "no Wikipedia edits");
        refused(Files.writeString(tmp.resolve("endless.jsonl"), "{" + "x".repeat(20_000_000)), "no Wikipedia edits");
    }

    @Test
    void missingAndFolder(@TempDir Path tmp) throws Exception {
        refused(tmp.resolve("gone.jsonl"), "no file");
        refused(Files.createDirectory(tmp.resolve("dir.jsonl")), "folder");
    }

    @Test
    @DisabledOnOs(value = OS.WINDOWS, disabledReason = "has no POSIX permissions")
    void unreadable(@TempDir Path tmp) throws Exception {
        Path f = Files.writeString(tmp.resolve("private.jsonl"), demo());
        Files.setPosixFilePermissions(f, PosixFilePermissions.fromString("---------"));
        try {
            refused(f, "permission");
        } finally {
            Files.setPosixFilePermissions(f, PosixFilePermissions.fromString("rw-------"));
        }
    }

    @Test
    void aFileIsAcceptedOnlyIfReplayCanReadIt(@TempDir Path tmp) throws Exception {
        Path f = Files.writeString(tmp.resolve("indented.jsonl"), "  " + demo().lines().findFirst().orElseThrow() + "\n");
        try (StreamFiles.Reader lines = StreamFiles.read(List.of(f))) {
            assertEquals(lines.hasNext(), Recordings.check(f).ok());
        }
    }

    @Test
    void aSmallGzipKeepsTheEditsBeforeTheCut(@TempDir Path tmp) throws Exception {
        byte[] all = gz(long_().lines().limit(100).collect(Collectors.joining("\n", "", "\n")));
        for (int percent : new int[] {50, 80}) {
            Path f = Files.write(tmp.resolve("small" + percent + ".jsonl.gz"), Arrays.copyOf(all, all.length * percent / 100));
            Recordings.Check c = Recordings.check(f);
            assertTrue(c.ok(), c.message());
            assertTrue(c.edits() > 100 * percent / 200 && c.edits() < 100, "edits " + c.edits());
            assertEquals("“" + f.getFileName() + "” is cut off", c.message());
            int replayed = 0;
            try (StreamFiles.Reader lines = StreamFiles.read(List.of(f))) {
                for (; lines.hasNext(); lines.next()) replayed++;
            }
            assertTrue(replayed >= c.edits() && replayed <= c.edits() + 1, "replay reads " + replayed + " of " + c.edits());
        }
    }
}
