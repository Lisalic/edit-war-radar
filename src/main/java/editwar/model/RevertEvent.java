package editwar.model;

/** "reverter undid reverted's work on page" — one record per (revert revision, reverted user). */
public record RevertEvent(
        String wiki,
        String domain,
        long pageId,
        String title,
        int ns,
        long revId,
        long ts,              // event time of the reverting revision, epoch ms
        String reverter,
        boolean reverterBot,
        boolean reverterAnon,
        String reverted,
        boolean revertedBot,
        boolean revertedAnon,
        String method,        // rollback | undo | manual
        String source,        // sha1 | tag | comment  (what identified the revert)
        boolean exact,        // content hash identical to an earlier revision
        long ingestMs,        // wall clock when the triggering event was ingested
        long detectedMs) {    // wall clock when the revert was identified

    public String pageKey() {
        return wiki + "|" + pageId;
    }

    /** The two editors in a fixed order, so that "A undid B" and "B undid A" count for the same pair. */
    public String firstOfPair() { return reverter.compareTo(reverted) <= 0 ? reverter : reverted; }

    public String secondOfPair() { return reverter.compareTo(reverted) <= 0 ? reverted : reverter; }
}
