package editwar;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CliTest {
    @TempDir Path temp;

    @Test
    void watchNeverUsesTheOwnersFolderByDefault() {
        System.setProperty("editwar.state", temp.resolve("state").toString());
        try {
            // an unknown address and one minute: if the check is ever removed, this ends in an error or a wrong exception, not on the real feed
            Exception e = assertThrows(IllegalArgumentException.class, () -> App.run("watch", "--minutes", "1", "--endpoint", "http://127.0.0.1:9/"));
            assertTrue(e.getMessage().contains("--state-dir"), e.getMessage());
            assertFalse(Files.exists(temp.resolve("state")));
        } finally {
            System.clearProperty("editwar.state");
        }
    }

    @Test
    void replayWritesEvidenceMetricsAndEscapedHtml() throws Exception {
        List<String> events = new ArrayList<>();
        String title = "<script>alert(1)</script>";
        events.add(Ev.create("enwiki", 1, title, 1000, 999, "Base", "base", Ev.T0, ""));
        events.add(Ev.create("enwiki", 1, title, 1001, 1000, "Alice", "va", Ev.T0 + 1000, ""));
        for (int i = 0; i < 3; i++) {
            events.add(Ev.create("enwiki", 1, title, 1002+i, 1001+i, i%2==0 ? "Bob" : "Alice",
                    i%2==0 ? "base" : "va", Ev.T0 + (i+2)*1000, ""));
        }
        Path input = temp.resolve("events.jsonl");
        Files.write(input, events);
        Path out = temp.resolve("report");
        App.run("replay", input.toString(), "--out", out.toString());
        assertEquals(1, Files.readAllLines(out.resolve("alerts.jsonl")).size());
        assertEquals(3, Files.readAllLines(out.resolve("reverts.jsonl")).size());
        assertEquals(5, Json.tree(Files.readString(out.resolve("stats.json"))).path("lines_read").asInt());
        String html = Files.readString(out.resolve("report.html"));
        assertTrue(html.contains("&lt;script&gt;"));
        assertFalse(html.contains("<script>"));
    }
}
