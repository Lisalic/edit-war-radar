package editwar.radar;

import editwar.radar.ApiRequest.Priority;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.LongSupplier;
import java.util.function.ObjLongConsumer;

/**
 * Remembers what the stream skipped, and queues the requests that read it back. A short gap on a large Wikipedia is
 * read edit by edit. Otherwise the articles already known are checked for anything new, many to a request, and the
 * large Wikipedias are looked back over as at start. Owned by the engine thread.
 */
final class GapFiller {
    /** Up to this long a gap is read edit by edit; English Wikipedia needs about 2 requests for 5 minutes. */
    static final long LIST_EDITS_MS = 20 * 60_000;
    /** Read a little more on both sides: the two clocks differ, and the API lags behind the stream. */
    private static final long EARLIER_MS = 60_000;
    private static final long LATER_MS = 5_000;

    private final Board board;
    private final RequestQueue requests;
    private final LongSupplier clock;
    private final ObjLongConsumer<String> lookBack;
    private final Map<String, Gap> open = new LinkedHashMap<>();
    private volatile int wikisOpen;
    private long reportedMs;

    /** @param lookBack asked to look back over a wiki since a time */
    GapFiller(Board board, RequestQueue requests, LongSupplier clock, ObjLongConsumer<String> lookBack) {
        this.board = board;
        this.requests = requests;
        this.clock = clock;
        this.lookBack = lookBack;
    }

    Map<String, Gap> open() { return open; }

    /** Any thread. */
    int wikisOpen() { return wikisOpen; }

    /** Goes on filling the gaps of the last run. */
    void resume(Map<String, Gap> saved) {
        reportedMs = clock.getAsLong();
        open.putAll(saved);
        wikisOpen = open.size();
        List.copyOf(saved.keySet()).forEach(this::plan);
    }

    void add(long from, long to) {
        reportedMs = clock.getAsLong();
        long since = Math.max(from - EARLIER_MS, reportedMs - Board.WINDOW_MS);
        Set<String> wikis = new LinkedHashSet<>(Languages.LARGE_WIKIS);
        wikis.addAll(board.wikis());
        for (String wiki : wikis) {
            Gap before = open.get(wiki);        // one still being filled grows instead of queueing twice
            open.put(wiki, new Gap(before == null ? since : Math.min(since, before.from), to + LATER_MS));
            wikisOpen = open.size();
            plan(wiki);
        }
    }

    private void plan(String wiki) {
        Gap gap = open.get(wiki);
        requests.removeGap(wiki);
        long now = clock.getAsLong();
        int rank = Languages.rank(wiki);
        boolean large = rank >= 0;
        if (large && gap.to - gap.from <= LIST_EDITS_MS) {
            requests.add(ApiRequest.gapEdits(now, Priority.GAP_EDITS + rank * Priority.LANGUAGE_STEP, wiki,
                    Languages.domain(wiki), gap));
            return;
        }
        if (large) lookBack.accept(wiki, gap.from);
        List<PageRef> known = board.known(wiki);
        for (int i = 0; i < known.size(); i += WikiApi.MAX_PAGES) {
            List<PageRef> some = known.subList(i, Math.min(known.size(), i + WikiApi.MAX_PAGES));
            double priority = i > 0 ? Priority.FURTHER_PAGES
                    : large ? Priority.GAP_LATEST + rank * Priority.LANGUAGE_STEP : Priority.GAP_SMALL_WIKI;
            requests.add(ApiRequest.gapLatest(now, priority, wiki, some.getFirst().domain(),
                    some.stream().map(PageRef::pageId).toList(), gap, i + WikiApi.MAX_PAGES >= known.size()));
        }
        if (known.isEmpty()) done(wiki, gap);
    }

    /** One answer to a {@link ApiRequest.Kind#GAP_EDITS} request has been dealt with. */
    void editsRead(ApiRequest r, String next) {
        if (open.get(r.wiki) != r.gap) return;          // it has grown meanwhile and is being read again
        if (next == null) done(r.wiki, r.gap);
        else requests.add(r.continued(clock.getAsLong(), r.priority, next));
    }

    /** Reports how long it took once the last gap is filled. */
    void done(String wiki, Gap gap) {
        if (open.get(wiki) != gap) return;
        open.remove(wiki);
        wikisOpen = open.size();
        if (open.isEmpty()) LiveEngine.log("gap filled in " + (clock.getAsLong() - reportedMs) / 1000 + " s");
    }
}
