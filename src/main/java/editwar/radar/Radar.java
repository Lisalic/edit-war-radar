package editwar.radar;

import java.util.List;

/** What the window shows: either the live engine or a clearly separate recording. */
public interface Radar extends AutoCloseable {
    enum Link { CONNECTING, CATCHING_UP, LIVE, RECONNECTING, RECORDING, FINISHED, FAILED }

    /** One line of the "latest reverts" feed. */
    record Feed(String key, String domain, String title, int ns, long revId, long ts, String reverter, String reverted) {}

    /**
     * @param now       wall clock, or the last event time of a recording
     * @param behindMs  delay between an edit and its arrival here
     * @param checked   languages whose earlier edits have been checked, of {@code toCheck}
     */
    record Snapshot(Link link, String detail, long now, long startedMs, long events, long edits, double editsPerSec,
                    long reverts, long behindMs, long lastEventMs, int checked, int toCheck, long historySinceMs,
                    long alertsLive, long reconnects, List<Board.Card> cards, List<Feed> feed) {}

    Snapshot snapshot();

    @Override
    void close();
}
