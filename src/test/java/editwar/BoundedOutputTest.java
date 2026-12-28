package editwar;

import editwar.detect.DetectorConfig;
import editwar.detect.LocalRunner;
import editwar.detect.TopologyTest;
import editwar.model.Alert;
import editwar.model.RevertEvent;
import editwar.report.BoundedJsonlWriter;
import editwar.report.HtmlReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class BoundedOutputTest {
    @TempDir Path temp;

    @Test
    void localRunnerStreamsRevertsAndEvictsBoundedAlertsWithoutLosingOutput() throws Exception {
        List<RevertEvent> streamedReverts = new ArrayList<>();
        List<Alert> evictedAlerts = new ArrayList<>();
        try (LocalRunner r = new LocalRunner(DetectorConfig.defaults())
                .onRevert(streamedReverts::add)
                .maxRetainedAlerts(2, evictedAlerts::add)) {
            for (int page = 1; page <= 4; page++) {
                TopologyTest.war(r, page, Ev.T0 + page * 1000L, 60_000L, 3, "Alice", "Bob");
            }
            List<Alert> retained = r.alerts();
            assertEquals(12, streamedReverts.size());
            assertTrue(r.reverts().isEmpty(), "reverts should not accumulate in memory when keepReverts is false");
            assertEquals(2, retained.size(), "in-memory retained alerts must stay bounded at maxRetainedAlerts");
            assertEquals(2, evictedAlerts.size(), "oldest episodes must stream to eviction callback");
            assertEquals(4, r.stats.alertEpisodes);
        }
    }

    @Test
    void boundedJsonlWriterRotatesAndCapsFiles() throws Exception {
        Path base = temp.resolve("alerts.jsonl");
        try (BoundedJsonlWriter w = new BoundedJsonlWriter(base, 50, 3)) {
            for (int i = 0; i < 10; i++) {
                w.writeLine("{\"id\":" + i + ",\"pad\":\"012345678901234567890123456789\"}");
            }
        }
        assertTrue(Files.exists(base));
        assertTrue(Files.exists(temp.resolve("alerts.jsonl.1")));
        assertTrue(Files.exists(temp.resolve("alerts.jsonl.2")));
        assertFalse(Files.exists(temp.resolve("alerts.jsonl.3")), "maxFiles=3 retains base + .1 + .2 only");
    }

    @Test
    void htmlReportCapsRenderedRowsAndReplayMaxAlertsWritesAllEpisodes() throws Exception {
        List<String> events = new ArrayList<>();
        for (int page = 1; page <= 5; page++) {
            long rev = page * 1000L;
            events.add(Ev.create("enwiki", page, "Page " + page, rev, rev - 1, "Base", "base", Ev.T0, ""));
            events.add(Ev.create("enwiki", page, "Page " + page, rev + 1, rev, "Alice", "va", Ev.T0 + 60_000L, ""));
            for (int i = 0; i < 3; i++) {
                boolean b = i % 2 == 0;
                events.add(Ev.create("enwiki", page, "Page " + page, rev + 2 + i, rev + 1 + i,
                        b ? "Bob" : "Alice", b ? "base" : "va", Ev.T0 + (i + 2) * 60_000L, "rv"));
            }
        }
        Path input = temp.resolve("multi.jsonl");
        Files.write(input, events);
        Path out = temp.resolve("out");
        App.run("replay", input.toString(), "--out", out.toString(), "--max-alerts", "2");

        assertEquals(5, Files.readAllLines(out.resolve("alerts.jsonl")).size(),
                "evicted + retained alerts must all be written to alerts.jsonl");
        assertEquals(15, Files.readAllLines(out.resolve("reverts.jsonl")).size());

        Path cappedHtml = temp.resolve("capped.html");
        List<Alert> many = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            many.add(new Alert("id-" + i, 3, "mutual_revert", "enwiki", "en.wikipedia.org", i, "P" + i, 0,
                    List.of("A", "B"), 3, 2, 1, Ev.T0, Ev.T0 + 1000, Ev.T0, Ev.T0 + 1000,
                    100 + i, Ev.T0 + 1000, 0, 0, false, Map.of("manual", 3), List.of(100L), "https://example.org"));
        }
        HtmlReport.write(cappedHtml, Map.of("alert_episodes", 5), many, 5, 2, "note");
        String html = Files.readString(cappedHtml);
        assertTrue(html.contains("Showing 2 most recently updated alert episodes out of 5 total"));
        assertTrue(html.contains("P4"));
        assertFalse(html.contains(">P0<"));
    }
}
