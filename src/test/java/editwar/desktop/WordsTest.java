package editwar.desktop;

import editwar.radar.Board;
import editwar.radar.Radar;
import editwar.radar.Replay;
import editwar.radar.Settings;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WordsTest {
    @Test
    void recordingReplaysIntoItsOwnBoardWithReadableText() throws Exception {
        try (Replay r = new Replay(Path.of("data/demo.jsonl").toAbsolutePath(), "example", new Settings())) {
            long end = System.currentTimeMillis() + 15_000;
            while (r.snapshot().link() == Radar.Link.RECORDING && System.currentTimeMillis() < end) Thread.sleep(20);
            Radar.Snapshot s = r.snapshot();
            assertEquals(Radar.Link.FINISHED, s.link());
            assertEquals(1, s.cards().stream().filter(c -> c.status() == Board.Status.WAR).count());
            String text = Words.sentence(s.cards().get(0));
            assertTrue(text.startsWith("3 undos in "), text);
        }
    }

    @Test
    void plainWords() {
        assertEquals("Undid revision 5 by Ann (talk)", Words.summary(
                "Undid revision [[Special:Diff/5|5]] by [[Special:Contributions/Ann|Ann]] ([[User talk:Ann|talk]])"));
        assertEquals("History: rv", Words.summary("/* History */ rv"));
        assertEquals("Turkish", Words.language("tr.wikipedia.org"));
        assertEquals("2 hours 5 min", Words.span(125 * 60_000));
        assertEquals("https://en.wikipedia.org/w/index.php?diff=9&oldid=prev", Words.diffUrl("en.wikipedia.org", 9));
    }
}
