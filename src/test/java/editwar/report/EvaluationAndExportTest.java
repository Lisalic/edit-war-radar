package editwar.report;

import editwar.Json;
import editwar.detect.DetectorConfig;
import editwar.model.Alert;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EvaluationAndExportTest {

    @Test
    void parsesProtectionEventsAndComputesLeadTime(@TempDir Path tmp) throws Exception {
        long t0 = Instant.parse("2026-12-11T18:00:00Z").toEpochMilli();
        long tTrigger = Instant.parse("2026-12-11T18:10:00Z").toEpochMilli();
        long tProtect = Instant.parse("2026-12-11T18:25:00Z").toEpochMilli();
        long tOldProtect = Instant.parse("2026-12-11T17:00:00Z").toEpochMilli();

        Path stream = tmp.resolve("stream.jsonl");
        String logProtect = Json.write(Map.of(
                "type", "log",
                "log_type", "protect",
                "log_action", "protect",
                "wiki", "enwiki",
                "page_id", 42L,
                "title", "Test_Page",
                "timestamp", tProtect / 1000L,
                "user", "Admin1",
                "comment", "Edit warring"));
        String oldProtect = Json.write(Map.of(
                "type", "log",
                "log_type", "protect",
                "log_action", "protect",
                "wiki", "enwiki",
                "page_id", 99L,
                "title", "Other_Page",
                "timestamp", tOldProtect / 1000L,
                "user", "Admin1"));
        String nonProtect = Json.write(Map.of(
                "type", "edit",
                "wiki", "enwiki",
                "page_id", 42L,
                "title", "Test_Page",
                "timestamp", tTrigger / 1000L));
        Files.writeString(stream, String.join("\n", logProtect, oldProtect, nonProtect) + "\n");

        List<ProtectionEvaluator.ProtectionEvent> protections = ProtectionEvaluator.extractProtections(List.of(stream));
        assertEquals(2, protections.size());
        assertNull(ProtectionEvaluator.parseProtection(Json.tree(nonProtect)));

        Alert matchedAlert = new Alert(
                "enwiki|42|mutual_revert|Alice|Bob", 3L, "mutual_revert",
                "enwiki", "en.wikipedia.org", 42L, "Test_Page", 0,
                List.of("Alice", "Bob"), 3, 2, 1,
                t0, t0 + 86_400_000L, t0, tTrigger, 1003L, tTrigger, tTrigger, tTrigger,
                false, Map.of("undo", 3), List.of(1001L, 1002L, 1003L),
                "https://en.wikipedia.org/wiki/Test_Page");

        Alert unmatchedAlert = new Alert(
                "enwiki|99|three_revert_rule|Mallory", 4L, "three_revert_rule",
                "enwiki", "en.wikipedia.org", 99L, "Other_Page", 0,
                List.of("Mallory", "Bob"), 4, 4, 0,
                t0, t0 + 86_400_000L, t0, tTrigger, 2004L, tTrigger, tTrigger, tTrigger,
                false, Map.of("rollback", 4), List.of(2001L, 2002L, 2003L, 2004L),
                "https://en.wikipedia.org/wiki/Other_Page");

        ProtectionEvaluator.EvaluationReport report = ProtectionEvaluator.evaluate(
                List.of(matchedAlert, unmatchedAlert), protections, 24 * 3600_000L);

        assertEquals(2, report.totalAlerts());
        assertEquals(2, report.totalProtections());
        assertEquals(1, report.matchedAlerts());
        assertEquals(1, report.protectedAfterAlert());
        assertEquals(0.5, report.matchRate(), 1e-6);
        assertEquals(15 * 60_000L, report.medianLeadTimeMs());
        assertNotNull(report.toMap().get("matches"));
    }

    @Test
    void exportsCsvWithTheRulesThatFoundTheAlerts(@TempDir Path tmp) throws Exception {
        long t0 = Instant.parse("2026-12-11T18:00:00Z").toEpochMilli();
        Alert alert = new Alert(
                "enwiki|42|mutual_revert|Alice|Bob", 3L, "mutual_revert",
                "enwiki", "en.wikipedia.org", 42L, "Title, \"Quoted\"", 0,
                List.of("Alice", "Bob"), 3, 2, 1,
                t0, t0 + 86_400_000L, t0, t0 + 120_000L, 1003L, t0 + 120_000L, t0 + 120_000L, t0 + 120_000L,
                true, Map.of("undo", 2, "sha1", 1), List.of(1001L, 1002L, 1003L),
                "https://en.wikipedia.org/wiki/Test");

        Path csv = tmp.resolve("alerts.csv");
        DetectorConfig cfg = DetectorConfig.defaults();

        AlertExporter.writeSpreadsheet(csv, List.of(alert), cfg, "Unit Test");

        String csvText = Files.readString(csv);
        assertTrue(csvText.contains("# source=Unit Test"));
        assertTrue(csvText.contains("\"Title, \"\"Quoted\"\"\""));
        assertTrue(csvText.contains("Alice | Bob"));
    }
}
