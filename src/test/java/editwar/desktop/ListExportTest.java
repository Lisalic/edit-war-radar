package editwar.desktop;

import com.fasterxml.jackson.databind.JsonNode;
import editwar.Json;
import editwar.detect.DetectorConfig;
import editwar.model.Alert;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.util.AbstractList;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ListExportTest {
    private static final long T0 = Instant.parse("2026-12-11T18:00:00Z").toEpochMilli();
    static final List<String> NAMES = List.of(
            "Comma, article", "Say \"hi\"", "\"quoted from the start", "two\nlines", "cr\r\nlf", "lone\rcr",
            "=HYPERLINK(\"http://example.org\",\"x\")", "+1", "-40", "@SUM(A1)", "\t=tab", "＝1+1",
            "東京タワー", "Київ, місто", "שלום עולם", "مرحبا \"بالعالم\"", "emoji 🛰, ok", "'s-Hertogenbosch",
            " leading and trailing ", "plain");

    /** What a spreadsheet must be given so that a name is not run as a formula. */
    private static String guarded(String s) {
        return "=+-@\t\r＝＋－＠".indexOf(s.charAt(0)) >= 0 ? "'" + s : s;
    }

    static Alert alert(int i, String title, List<String> users) {
        return new Alert("enwiki|" + i + "|mutual_revert", 3, "mutual_revert", "enwiki", "en.wikipedia.org", i, title, 0,
                users, 3, 2, 1, T0, T0 + 86_400_000L, T0, T0 + 120_000, 1003, T0 + 120_000, T0, T0, i % 2 == 0,
                Map.of("undo", 3), List.of(1L), "https://en.wikipedia.org/w/index.php?curid=" + i);
    }

    /** Python's csv module: a real parser, independent of the code that wrote the file. */
    static List<List<String>> parse(Path file) throws Exception {
        Process p = new ProcessBuilder("python3", "-I", "-c", "import csv,json,sys\n"
                + "f=open(sys.argv[1],encoding='utf-8-sig',newline='')\n"
                + "sys.stdout.buffer.write(json.dumps(list(csv.reader(f,strict=True))).encode())", file.toString())
                .redirectError(ProcessBuilder.Redirect.INHERIT).start();
        byte[] out = p.getInputStream().readAllBytes();
        assertEquals(0, p.waitFor(), "csv parser failed");
        List<List<String>> rows = new ArrayList<>();
        for (JsonNode row : Json.tree(new String(out, StandardCharsets.UTF_8))) {
            List<String> r = new ArrayList<>();
            row.forEach(c -> r.add(c.asText()));
            rows.add(r);
        }
        return rows;
    }

    private static ListExport.Outcome save(Path f, List<Alert> alerts) {
        return ListExport.save(f, alerts, DetectorConfig.defaults(), "live");
    }

    @Test
    void everyFieldOfHostileNamesComesBack(@TempDir Path tmp) throws Exception {
        List<Alert> alerts = new ArrayList<>();
        for (int i = 0; i < NAMES.size(); i++) {
            alerts.add(alert(i, NAMES.get(i), List.of(NAMES.get(i), NAMES.get((i + 1) % NAMES.size()))));
        }
        Path f = tmp.resolve("out.csv");
        assertTrue(save(f, alerts).ok());
        List<List<String>> rows = parse(f);
        assertEquals(alerts.size() + 2, rows.size());
        for (int i = 0; i < alerts.size(); i++) {
            Alert a = alerts.get(i);
            assertEquals(Arrays.asList(a.alertId(), "3", "mutual_revert", "enwiki", "" + i, guarded(a.title()),
                    guarded(String.join(" | ", a.users())), "3", "2", "1", "2026-12-11T18:00:00Z", "2026-12-11T18:02:00Z",
                    "2", "" + (i % 2 == 0), "undo:3", a.pageUrl()), rows.get(i + 2), "row " + i);
        }
        assertEquals(rows, Csv.parse(Files.readString(f)), "the reader the smoke run uses agrees with Python's");
    }

    @Test
    void startsWithAByteOrderMarkSoExcelReadsUtf8(@TempDir Path tmp) throws Exception {
        Path f = tmp.resolve("out.csv");
        save(f, List.of(alert(1, "東京", List.of("a", "b"))));
        byte[] b = Files.readAllBytes(f);
        assertArrayEquals(new byte[] {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF}, Arrays.copyOf(b, 3));
    }

    @Test
    void aRecordingsFileNameCannotPlantAFormulaInTheFirstLine(@TempDir Path tmp) throws Exception {
        Path f = tmp.resolve("out.csv");
        ListExport.save(f, List.of(), DetectorConfig.defaults(), "recording: a,=1+1,\"b.jsonl");
        List<String> first = parse(f).get(0);
        assertEquals(1, first.size(), first.toString());
        assertTrue(first.get(0).startsWith("# source=recording: a,=1+1,\"b.jsonl, exported_at="), first.get(0));
    }

    @Test
    void anEmptyListSavesTheColumnNamesAndSaysSo(@TempDir Path tmp) throws Exception {
        Path f = tmp.resolve("empty.csv");
        ListExport.Outcome o = save(f, List.of());
        assertTrue(o.ok());
        assertEquals(2, parse(f).size());
        assertTrue(o.message().contains("No edit-war signals") && o.message().contains("empty.csv"), o.message());
    }

    @Test
    void successIsSaidInWords(@TempDir Path tmp) {
        ListExport.Outcome o = save(tmp.resolve("two.csv"), List.of(alert(1, "a", List.of("x", "y")), alert(2, "b", List.of("x", "y"))));
        assertTrue(o.message().contains("Saved 2 edit-war signals to two.csv"), o.message());
    }

    private static void refused(ListExport.Outcome o, String reason) {
        assertFalse(o.ok(), o.message());
        assertTrue(o.message().startsWith("The file could not be saved"), o.message());
        assertTrue(o.message().contains(reason), o.message());
        assertFalse(o.message().contains("Exception"), o.message());
    }

    @Test
    void unwritableTargetsAreExplained(@TempDir Path tmp) throws Exception {
        List<Alert> some = List.of(alert(1, "a", List.of("x", "y")));
        Path dir = Files.createDirectory(tmp.resolve("folder.csv"));
        refused(save(dir, some), "folder");
        assertTrue(Files.isDirectory(dir), "the folder is still there");
        Path plain = Files.writeString(tmp.resolve("plain"), "x");
        refused(save(plain.resolve("in-a-file.csv"), some), "not a folder");
    }

    @Test
    @DisabledOnOs(value = OS.WINDOWS, disabledReason = "has no POSIX permissions")
    void aLockedFolderIsExplained(@TempDir Path tmp) throws Exception {
        Path locked = Files.createDirectory(tmp.resolve("locked"));
        Files.setPosixFilePermissions(locked, PosixFilePermissions.fromString("r-xr-xr-x"));
        try {
            refused(save(locked.resolve("no.csv"), List.of()), "permission");
        } finally {
            Files.setPosixFilePermissions(locked, PosixFilePermissions.fromString("rwxr-xr-x"));
        }
    }

    @Test
    void aReadOnlyFileIsLeftAlone(@TempDir Path tmp) throws Exception {
        Path f = Files.writeString(tmp.resolve("keep.csv"), "mine");
        assertTrue(f.toFile().setReadOnly());
        refused(save(f, List.of()), "permission");
        assertEquals("mine", Files.readString(f));
        assertTrue(f.toFile().setWritable(true), "so that the folder can be deleted");
    }

    @Test
    @DisabledOnOs(value = OS.WINDOWS, disabledReason = "has no POSIX permissions")
    void theNewFileKeepsThePermissionsOfTheOneItReplaces(@TempDir Path tmp) throws Exception {
        Path f = Files.writeString(tmp.resolve("old.csv"), "x");
        Files.setPosixFilePermissions(f, PosixFilePermissions.fromString("rw-------"));
        assertTrue(save(f, List.of()).ok());
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(f)));
    }

    @Test
    void aSaveThatFailsHalfWayKeepsTheOldFile(@TempDir Path tmp) throws Exception {
        Path f = Files.writeString(tmp.resolve("old.csv"), "yesterday's list");
        List<Alert> breaks = new AbstractList<>() {
            @Override public Alert get(int i) {
                if (i > 0) throw new IllegalStateException("broke half way");
                return alert(1, "a", List.of("x", "y"));
            }
            @Override public int size() { return 2; }
        };
        assertFalse(save(f, breaks).ok());
        assertEquals("yesterday's list", Files.readString(f));
        try (var s = Files.list(tmp)) {
            assertEquals(1, s.count(), "no leftovers");
        }
    }

    @Test
    void halfACharacterInANameDoesNotStopTheSave(@TempDir Path tmp) throws Exception {
        Path f = tmp.resolve("s.csv");
        ListExport.Outcome o = save(f, List.of(alert(1, "bad \uD800 name", List.of("x", "y"))));
        assertTrue(o.ok(), o.message());
        assertEquals("bad ? name", parse(f).get(2).get(5));
    }

    @Test
    void aNameTypedWithoutAnEndingBecomesACsvFile() {
        assertEquals(Path.of("a", "my-list.csv"), ListExport.named(Path.of("a", "my-list")));
        assertEquals(Path.of("a", "v1.2.csv"), ListExport.named(Path.of("a", "v1.2")));
        assertEquals(Path.of("a", "My.CSV"), ListExport.named(Path.of("a", "My.CSV")));
    }
}
