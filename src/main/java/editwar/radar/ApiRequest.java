package editwar.radar;

import java.util.List;

/** One request waiting for its turn at the MediaWiki API. */
final class ApiRequest {
    enum Kind {
        /** The recent revisions of one article. */
        HISTORY,
        /** Edits of one wiki that were undone later: where wars were going on before we watched. */
        UNDONE_EDITS,
        /** The newest revision of several articles found by the look-back. */
        LATEST,
        /** Every edit made on one wiki during a gap. */
        GAP_EDITS,
        /** The newest revision of articles already known, to see which were edited during a gap. */
        GAP_LATEST
    }

    /**
     * Lower goes first. On top of these, the languages are ranked: each large Wikipedia comes {@link #LANGUAGE_STEP}
     * after the one before it, so that English is complete before Czech begins.
     */
    static final class Priority {
        /** An article that is heating up right now. */
        static final double URGENT = 0;
        /** Reading a wiki's own gap comes just before looking back over the same wiki. */
        static final double GAP_LATEST = 0.99;
        static final double GAP_EDITS = 0.995;
        static final double LOOK_BACK = 1;
        static final double LANGUAGE_STEP = 0.04;
        static final double GAP_SMALL_WIKI = 1.86;
        static final double FURTHER_PAGES = 1.9;
        /** The history of an article: the more it looks like a war, the sooner. */
        static final double LIKELY_WAR = 2;
        static final double UNNAMED_UNDO = 3;
        static final double POSSIBLE_WAR = 4.5;
        static final double LOOK_BACK_SMALL_WIKI = 5.5;
        /** Fetched only when nothing else is waiting, and dropped when that takes too long. */
        static final double SINGLE_UNDO = 6;
        /** Added for talk pages, user pages and the like. */
        static final double NOT_AN_ARTICLE = 3;

        private Priority() {}
    }

    final Kind kind;
    final double priority;
    final long createdMs;
    final String wiki;
    final String domain;
    /** The article of a {@link Kind#HISTORY} request. */
    final PageRef page;
    final List<Long> pageIds;
    final long sinceMs;
    /** Where the API said to go on, and how many requests came before. */
    final String next;
    final int depth;
    /** The newer revisions a {@link Kind#HISTORY} request has already brought. */
    final List<RevRow> newer;
    final Gap gap;
    /** Once this one is answered, the gap is filled. */
    final boolean lastOfGap;
    int failures;

    private ApiRequest(Kind kind, double priority, long createdMs, String wiki, String domain, PageRef page,
                       List<Long> pageIds, long sinceMs, String next, int depth, List<RevRow> newer, Gap gap, boolean lastOfGap) {
        this.kind = kind;
        this.priority = priority;
        this.createdMs = createdMs;
        this.wiki = wiki;
        this.domain = domain;
        this.page = page;
        this.pageIds = pageIds;
        this.sinceMs = sinceMs;
        this.next = next;
        this.depth = depth;
        this.newer = newer;
        this.gap = gap;
        this.lastOfGap = lastOfGap;
    }

    static ApiRequest history(long now, double priority, PageRef page) {
        return new ApiRequest(Kind.HISTORY, priority, now, page.wiki(), page.domain(), page, null, 0, null, 0, List.of(), null, false);
    }

    static ApiRequest undoneEdits(long now, double priority, String wiki, String domain, long sinceMs) {
        return new ApiRequest(Kind.UNDONE_EDITS, priority, now, wiki, domain, null, null, sinceMs, null, 0, List.of(), null, false);
    }

    static ApiRequest latest(long now, double priority, String wiki, String domain, List<Long> pageIds) {
        return new ApiRequest(Kind.LATEST, priority, now, wiki, domain, null, pageIds, 0, null, 0, List.of(), null, false);
    }

    static ApiRequest gapEdits(long now, double priority, String wiki, String domain, Gap gap) {
        return new ApiRequest(Kind.GAP_EDITS, priority, now, wiki, domain, null, null, gap.from, null, 0, List.of(), gap, true);
    }

    static ApiRequest gapLatest(long now, double priority, String wiki, String domain, List<Long> pageIds, Gap gap, boolean last) {
        return new ApiRequest(Kind.GAP_LATEST, priority, now, wiki, domain, null, pageIds, 0, null, 0, List.of(), gap, last);
    }

    /** The same question, going on where the last answer ended. */
    ApiRequest continued(long now, double newPriority, String from) {
        return new ApiRequest(kind, newPriority, now, wiki, domain, page, pageIds, sinceMs, from, depth + 1, List.of(), gap, lastOfGap);
    }

    /** The older revisions of the same article. */
    ApiRequest older(List<RevRow> soFar, String from) {
        return new ApiRequest(kind, priority, createdMs, wiki, domain, page, null, 0, from, depth + 1, soFar, null, false);
    }

    boolean urgent() { return priority < 0.5; }

    @Override
    public String toString() {
        return domain + (page == null ? " " + kind.name().toLowerCase().replace('_', ' ') : " page " + page.pageId());
    }
}
