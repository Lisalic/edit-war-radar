package editwar.detect;

import editwar.Ev;
import editwar.model.RevertEvent;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class WindowAggTest {
    @Test
    void multiAuthorRevertsAreCountedOnceBeyondTheFiftyEvidenceLimit() {
        WindowAgg agg = new WindowAgg();
        for (long revision = 1; revision <= 60; revision++) {
            for (String target : new String[]{"Bob", "Carol"}) {
                agg = agg.addReverter(new RevertEvent("enwiki", "en.wikipedia.org", 1, "P", 0,
                        revision, Ev.T0 + revision * 1000, "Alice", false, false,
                        target, false, false, "manual", "sha1", true, 0, 0));
            }
        }
        assertEquals(60, agg.count, "one revert revision counts once even if it removes two users' edits");
        assertEquals(50, agg.revIds.size(), "displayed evidence remains capped");
        assertEquals(2, agg.others.size());
    }
}
