package editwar.detect;

import editwar.model.Alert;
import editwar.model.RevertEvent;
import editwar.radar.Settings;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Why the window stores keep 72 h with a 24 h window and 24 h grace: an edit that arrives 24 h late needs the
 * edits of the 24 h before it, whose windows start another 24 h earlier. A shorter retention loses this alert.
 */
class WindowRetentionTest {
    private static final long H = 3_600_000L;
    private static final long T = 1_797_000_000_000L;

    private static RevertEvent revert(long page, long rev, long ts, String by, String undone) {
        return new RevertEvent("enwiki", "en.wikipedia.org", page, "Page " + page, 0, rev, ts, by, false, false,
                undone, false, false, "undo", "tag", false, 0, 0);
    }

    @Test
    void anEditArrivingADayLateStillCompletesAWar() throws Exception {
        try (LocalRunner r = new LocalRunner(new Settings().detector())) {
            r.restoreRevert(revert(1, 10, T, "Ann", "Bob"));
            r.restoreRevert(revert(1, 11, T + H, "Bob", "Ann"));
            // The stream moves on. Two reverts, so that the store sees a window starting at T+46h.
            r.restoreRevert(revert(2, 20, T + 46 * H, "Cat", "Dan"));
            r.restoreRevert(revert(2, 21, T + 47 * H, "Cat", "Dan"));
            assertEquals(List.of(), r.alerts());
            r.restoreRevert(revert(1, 12, T + 23 * H + H / 2, "Ann", "Bob"));      // 23.5 h behind the stream
            List<Alert> alerts = r.alerts();
            assertEquals(1, alerts.size(), "the late third revert completes a mutual war within 24 h");
            assertEquals(3, alerts.get(0).revertCount());
        }
    }
}
