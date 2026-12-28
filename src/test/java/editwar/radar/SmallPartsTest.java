package editwar.radar;

import editwar.Json;
import editwar.Wikimedia;
import editwar.detect.EventParser;
import editwar.model.RevEvent;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SmallPartsTest {
    @Test
    void budgetIsARollingMinuteWithAReserveAndServerImposedWaits() {
        long[] t = {1_000_000};
        RateBudget b = new RateBudget(3, () -> t[0]);
        for (int i = 0; i < 2; i++) b.take();
        assertEquals(0, b.waitMs(0));
        assertEquals(61_000, b.waitMs(1), "background work leaves the reserve alone");
        b.take();
        assertEquals(61_000, b.waitMs(0));
        t[0] += 61_000;
        assertEquals(0, b.waitMs(0));
        b.blockFor(5_000);
        assertEquals(5_000, b.waitMs(0));
    }

    @Test
    void apiRowsMatchTheStreamFormat() {
        // The same revision in both encodings of its SHA-1 (hex from the API, base 36 in the stream).
        assertEquals("phoiac9h4m842xq45sp7s6u21eteeq1", RevRow.base36("da39a3ee5e6b4b0d3255bfef95601890afd80709"));
        RevEvent e = EventParser.parseRevision(new RevRow("dewiki", "de.wikipedia.org", 7, "A b", 0, 3, 2, "U", true,
                "abc", 1_700_000_000_000L, "c", List.of("mw-undo")).toEventJson());
        assertEquals("dewiki|7", e.pageKey());
        assertEquals(1_700_000_000_000L, e.ts());
        assertEquals(List.of("mw-undo"), e.newTags());
        assertEquals(true, e.bot());
        assertEquals(null, Json.tree("{"));
    }

    @Test
    void contactIsOptionalAndSanitised() {
        assertEquals(Wikimedia.USER_AGENT, Wikimedia.userAgent(" "));
        assertEquals("edit-war-radar/1.0 (https://example.org/x)", Wikimedia.userAgent("https://example.org/x)\r\n"));
    }
}
