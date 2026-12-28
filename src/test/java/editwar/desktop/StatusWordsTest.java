package editwar.desktop;

import editwar.radar.Board;
import editwar.radar.Radar;
import editwar.radar.Radar.Link;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class StatusWordsTest {
    private static Radar.Snapshot snap(Link link, String detail, long edits, long behindMs, int checked) {
        return new Radar.Snapshot(link, detail, 0, 0, edits, edits, 20, 0, behindMs, 0, checked, 21, 0, 0, 0,
                List.of(), List.of());
    }

    private static Words.Status live(Radar.Snapshot s) { return Words.status(s, false); }

    @Test
    void starting() {
        Words.Status s = live(snap(Link.CONNECTING, null, 0, 0, 0));
        assertEquals("Connecting", s.pill());
        assertEquals("", s.note());
    }

    @Test
    void liveAndUpToDate() {
        Words.Status s = live(snap(Link.LIVE, null, 500, 800, 21));
        assertEquals("Live", s.pill());
        assertEquals("20 edits/s · 500 total", s.note());
    }

    @Test
    void behindDoesNotClaimThereWasADisconnection() {
        Words.Status s = live(snap(Link.CATCHING_UP, null, 500, 180_000, 21));
        assertEquals("Behind", s.pill());
        assertEquals("20 edits/s · 500 total", s.note());
    }

    @Test
    void skippingToNow() {
        Words.Status s = Words.status(snap(Link.CATCHING_UP, null, 500, 400_000, 21), true);
        assertEquals("Skipping ahead", s.pill());
        assertEquals("Some edits may be missing", s.note());
    }

    @Test
    void offlineAtStartPromisesNothingThatIsNotThere() {
        Words.Status s = live(snap(Link.RECONNECTING, "No connection to Wikimedia", 0, 0, 0));
        assertEquals("Offline", s.pill());
        assertEquals("", s.note());
    }

    @Test
    void reconnectingDoesNotPromiseThatNothingIsMissed() {
        Words.Status s = live(snap(Link.RECONNECTING, "Connection lost", 500, 0, 21));
        assertEquals("Reconnecting", s.pill());
        assertEquals("List not updating", s.note());
    }

    @Test
    void placeholders() {
        assertEquals("No edit wars yet",
                Words.placeholder(snap(Link.CATCHING_UP, null, 500, 90_000, 21), false, false));
        assertEquals("",
                Words.placeholder(snap(Link.RECONNECTING, null, 0, 0, 0), false, false));
        assertEquals("No matches",
                Words.placeholder(snap(Link.FINISHED, "x", 5, 0, 0), true, true));
        assertEquals("No edit wars found",
                Words.placeholder(snap(Link.FINISHED, "x", 5, 0, 0), true, false));
    }

    @Test
    void recordingThatBreaksSaysSoPlainly() {
        Words.Status s = Words.status(snap(Link.FAILED, "Could not read this recording: invalid stored block lengths", 5, 0, 0),
                false);
        assertEquals("Problem", s.pill());
        assertEquals("Recording only partly readable", s.note());
    }

    @Test
    void skippingIsSaidOnlyWhileTheBacklogShows() {
        assertTrue(Words.skipping(false, true, Link.CATCHING_UP));
        assertTrue(Words.skipping(true, false, Link.CATCHING_UP));
        assertFalse(Words.skipping(true, false, Link.LIVE));
        assertFalse(Words.skipping(false, true, Link.LIVE));
        assertFalse(Words.skipping(false, false, Link.CATCHING_UP));
    }
}
