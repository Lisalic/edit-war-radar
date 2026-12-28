package editwar.detect;

import editwar.Ev;
import editwar.model.Alert;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

public class TopologyTest {
    static final long M = 60_000, H = 60 * M;

    /** A and B alternately restore their own version: B reverts A, A reverts B, B reverts A ... */
    public static void war(LocalRunner r, long pageId, long t0, long gap, int reverts, String a, String b) {
        long rev = pageId * 1000;
        r.feed(0, Ev.create("enwiki", pageId, "Page " + pageId, rev, rev - 1, "Base", "base", t0, ""));
        r.feed(0, Ev.create("enwiki", pageId, "Page " + pageId, rev + 1, rev, a, "va", t0 + gap, "my version"));
        for (int i = 0; i < reverts; i++) {
            boolean bTurn = i % 2 == 0;
            String who = bTurn ? b : a;
            r.feed(0, Ev.create("enwiki", pageId, "Page " + pageId, rev + 2 + i, rev + 1 + i, who,
                    bTurn ? "base" : "va", t0 + (i + 2) * gap, "rv"));
        }
    }

    @Test
    void mutualRevertWarIsFlaggedOnceAndUpdated() throws Exception {
        try (LocalRunner r = new LocalRunner(DetectorConfig.defaults())) {
            war(r, 1, Ev.T0, 10 * M, 2, "Alice", "Bob");
            assertTrue(r.alerts().isEmpty(), "two reverts is not yet a war");
            r.feed(0, Ev.create("enwiki", 1, "Page 1", 1004, 1003, "Bob", "base", Ev.T0 + 40 * M, "rv"));
            List<Alert> alerts = r.alerts();
            assertEquals(1, alerts.size());
            Alert a = alerts.get(0);
            assertEquals("mutual_revert", a.rule());
            assertEquals(List.of("Alice", "Bob"), a.users());
            assertEquals(3, a.revertCount());
            assertEquals(1004, a.triggerRevId());
            // a fourth revert updates the same alert
            r.feed(0, Ev.create("enwiki", 1, "Page 1", 1005, 1004, "Alice", "va", Ev.T0 + 50 * M, "rv"));
            alerts = r.alerts();
            assertEquals(1, alerts.size());
            assertEquals(4, alerts.get(0).version());
            assertEquals(a.alertId(), alerts.get(0).alertId());
        }
    }

    @Test
    void slowRevertsOutsideWindowAreNotAWar() throws Exception {
        try (LocalRunner r = new LocalRunner(DetectorConfig.defaults())) {
            war(r, 2, Ev.T0, 13 * H, 3, "Alice", "Bob");    // reverts 13h apart: never 3 inside 24h
            assertTrue(r.alerts().isEmpty());
        }
    }

    @Test
    void oneWayRevertsAreNotMutual() throws Exception {
        try (LocalRunner r = new LocalRunner(DetectorConfig.defaults())) {
            long t = Ev.T0;
            r.feed(0, Ev.create("enwiki", 3, "P3", 3000, 2999, "Base", "base", t, ""));
            for (int i = 0; i < 3; i++) {
                r.feed(0, Ev.create("enwiki", 3, "P3", 3001 + 2 * i, 3000 + 2 * i, "Vandal", "junk" + i, t + (2 * i + 1) * M, ""));
                r.feed(0, Ev.create("enwiki", 3, "P3", 3002 + 2 * i, 3001 + 2 * i, "Patroller", "base", t + (2 * i + 2) * M, "rv"));
            }
            assertTrue(r.alerts().isEmpty(), "Patroller reverting Vandal 3 times is one-directional and <4");
        }
    }

    @Test
    void threeRevertRule() throws Exception {
        try (LocalRunner r = new LocalRunner(DetectorConfig.defaults())) {
            long t = Ev.T0;
            r.feed(0, Ev.create("enwiki", 4, "P4", 4000, 3999, "Owner", "mine", t, ""));
            for (int i = 0; i < 4; i++) {
                r.feed(0, Ev.create("enwiki", 4, "P4", 4001 + 2 * i, 4000 + 2 * i, "Other" + i, "theirs" + i, t + (2 * i + 1) * H, ""));
                r.feed(0, Ev.create("enwiki", 4, "P4", 4002 + 2 * i, 4001 + 2 * i, "Owner", "mine", t + (2 * i + 2) * H, ""));
            }
            List<Alert> alerts = r.alerts();
            assertEquals(1, alerts.size());
            assertEquals("three_revert_rule", alerts.get(0).rule());
            assertEquals("Owner", alerts.get(0).users().get(0));
            assertEquals(4, alerts.get(0).revertCount());
        }
    }

    @Test
    void botsAreExcluded() throws Exception {
        try (LocalRunner r = new LocalRunner(DetectorConfig.defaults())) {
            war(r, 5, Ev.T0, 5 * M, 6, "Alice", "CleanupBot");
            assertTrue(r.alerts().isEmpty());
            assertTrue(r.stats.reverts >= 6, "reverts are still emitted to the reverts topic");
        }
    }

    @Test
    void secondEpisodeGetsNewAlertId() throws Exception {
        try (LocalRunner r = new LocalRunner(DetectorConfig.defaults())) {
            war(r, 6, Ev.T0, 5 * M, 3, "Alice", "Bob");
            // same pair, same page, three days later
            long t = Ev.T0 + 72 * H;
            for (int i = 0; i < 3; i++) {
                // First episode ended on Bob's base version. Alice must change it first;
                // another Bob/base edit would be unchanged content, not the third revert.
                boolean bTurn = i % 2 != 0;
                r.feed(0, Ev.create("enwiki", 6, "Page 6", 6010 + i, i == 0 ? 6004 : 6009 + i, bTurn ? "Bob" : "Alice",
                        bTurn ? "base" : "va", t + i * M, "rv"));
            }
            List<Alert> alerts = r.alerts();
            assertEquals(2, alerts.size());
            assertNotEquals(alerts.get(0).alertId(), alerts.get(1).alertId());
        }
    }
}
