package editwar.model;

import java.util.List;
import java.util.Map;

/** An edit-war alert. Updated alerts reuse alertId with a higher version (= revert count). */
public record Alert(
        String alertId,
        long version,
        String rule,                 // MUTUAL_REVERT or THREE_REVERT
        String wiki,
        String domain,
        long pageId,
        String title,
        int ns,
        List<String> users,          // the pair (mutual_revert) or [reverter] + reverted (3RR)
        int revertCount,
        int aToB,
        int bToA,
        long windowStart,
        long windowEnd,
        long firstRevertTs,
        long lastRevertTs,
        long triggerRevId,
        long triggerTs,
        long triggerIngestMs,
        long emitMs,
        boolean involvesAnon,
        Map<String, Integer> methods,
        List<Long> revIds,
        String pageUrl) {
    /** Two editors keep undoing each other. */
    public static final String MUTUAL_REVERT = "mutual_revert";
    /** One editor undoes others more than three times in a day. */
    public static final String THREE_REVERT = "three_revert_rule";

    /** Of two versions of the same alert, the later one. */
    public static Alert newer(Alert a, Alert b) { return b.version >= a.version ? b : a; }
}
