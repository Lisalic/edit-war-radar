package editwar.radar;

import com.fasterxml.jackson.databind.JsonNode;
import editwar.Json;
import editwar.Wikimedia;
import editwar.detect.DetectorConfig;
import editwar.detect.EventParser;
import editwar.detect.LocalRunner;
import editwar.detect.PageHistory;
import editwar.detect.RevertTaggerProcessor;
import editwar.ingest.LiveStream;
import editwar.ingest.StreamPosition;
import editwar.model.Alert;
import editwar.model.RevEvent;
import editwar.model.RevertEvent;
import editwar.radar.ApiRequest.Priority;
import org.apache.kafka.streams.state.KeyValueStore;

import java.net.URI;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/**
 * Watches every Wikipedia live. Three threads: the stream reader, one API worker, and the engine thread, which
 * alone owns the detector and the {@link Board}.
 *
 * <p>Only revisions of articles that have shown at least one revert reach the detector; everything else sits
 * briefly in a bounded cache, so memory depends on the number of contested articles, not on the length of the
 * session. Missing history comes from the MediaWiki API: first the edits of the last 24 hours that were undone,
 * then the full recent history of contested articles.
 */
public final class LiveEngine implements Radar {
    private static final int RECENT_PAGES = 60_000;
    private static final int RECENT_REVS = 6;
    private static final int LOOK_BACK_REQUESTS = 6;
    private static final long SAVE_EVERY_MS = 60_000;
    private static final int HELD_EVENTS = 100;
    private static final int LATEST_REVERTS = 40;
    private static final int MAX_LAGS = 10_000;
    private static final int MAX_FAILURES = 4;
    private static final long OFFLINE_PAUSE_MS = 10_000;

    /** One event; those read back from the API have no id, and no time of receipt unless the stream had shown them. */
    private record StreamItem(String id, long receivedMs, String json) {}

    /** An article whose history was asked for, and what the stream brought since. */
    private record Awaited(PageRef page, List<StreamItem> held) {}

    private final Store store;
    private final WikiApi api;
    private final URI endpoint;
    private final long maxLateMs;
    private final long progressMs;
    private final BlockingQueue<Object> queue = new ArrayBlockingQueue<>(20_000);
    private final RequestQueue requests;
    private final Thread engineThread = new Thread(this::engineLoop, "radar-engine");
    private final Thread apiThread = new Thread(this::apiLoop, "radar-api");
    /** Wall-clock time, or a simulated one in tests. */
    private final LongSupplier clock;
    private final long startedMs;
    private volatile LiveStream stream;
    private volatile boolean closing;
    private volatile Snapshot snapshot;

    // --- engine thread only ---
    private Settings settings;
    private LocalRunner runner;
    private final Board board;
    private final GapFiller gaps;
    private final Map<String, Long> tracked = new HashMap<>();                 // page key -> last revert signal
    private final Map<String, Awaited> awaiting = new HashMap<>();             // page key -> history on its way
    /**
     * page key -> revision -> its time, for every sign of an undo, whether or not anybody can be named for it yet:
     * a live undo, or a stretch of edits found already undone at start. Two of them make an article urgent.
     */
    private final Map<String, Map<Long, Long>> signals = new HashMap<>();
    private final Set<String> lookedUp = new HashSet<>();                      // pages whose history has arrived
    private final Map<String, Long> wikisOwed = new LinkedHashMap<>();
    private final Set<String> wikisSeen = new HashSet<>();
    private final Map<String, ArrayDeque<RevRow>> recent = lru(RECENT_PAGES);
    private final Map<String, Long> liveSeen = lru(20_000);                    // wiki|rev -> received ms
    private final Map<String, Alert> newAlerts = new LinkedHashMap<>();
    private final ArrayDeque<Feed> feed = new ArrayDeque<>();
    private boolean rebuilding;
    /** While an article's history is being read: whom each revision undid. */
    private Map<Long, List<RevertEvent>> fromHistory;
    private long nextSnap;
    private long nextPrune;
    private long nextSave;
    private StreamPosition position;
    private String processedId;
    private long processedMs;
    private long lastEventMs;
    private double behindMs;
    private long historySinceMs;
    private final EditRate editRate = new EditRate();

    // --- counters, written by the engine thread ---
    private volatile long events;
    private volatile long edits;
    private volatile long reverts;
    private volatile long alertsLive;
    private volatile long alertsCaughtUp;
    private volatile long errors;
    private volatile long gapEdits;
    private volatile long gapReverts;
    private final List<Long> lags = Collections.synchronizedList(new ArrayList<>());

    public LiveEngine(Store store, Settings settings) {
        this(store, settings, new WikiApi(), Wikimedia.EVENT_STREAM);
    }

    /** Another address for the event stream, to try the engine against a slow or faulty server. */
    public LiveEngine(Store store, Settings settings, URI endpoint) {
        this(store, settings, new WikiApi(), endpoint);
    }

    LiveEngine(Store store, Settings settings, WikiApi api, URI endpoint) {
        this(store, settings, api, endpoint, LiveStream.MAX_LATE_MS, LiveStream.PROGRESS_MS);
    }

    LiveEngine(Store store, Settings settings, WikiApi api, URI endpoint, long maxLateMs, long progressMs) {
        this(store, settings, api, endpoint, maxLateMs, progressMs, System::currentTimeMillis);
    }

    LiveEngine(Store store, Settings settings, WikiApi api, URI endpoint, long maxLateMs, long progressMs, LongSupplier clock) {
        this.clock = clock;
        this.startedMs = clock.getAsLong();
        this.maxLateMs = maxLateMs;
        this.progressMs = progressMs;
        this.store = store;
        this.settings = settings;
        this.api = api;
        this.endpoint = endpoint;
        board = new Board(settings.detector());
        requests = new RequestQueue(api.budget);
        gaps = new GapFiller(board, requests, clock, this::lookBack);
        api.setContact(settings.contact);
        engineThread.setDaemon(true);
        apiThread.setDaemon(true);
        publishIdle();
    }

    public LiveEngine start() {
        engineThread.start();
        return this;
    }

    // ------------------------------------------------------------------ engine thread

    /** Loads the saved state. False if not even a fresh detector could be started. */
    boolean open() {
        try {
            restore();
        } catch (Exception e) {
            log("start-up from saved state failed, starting fresh: " + e);
            errors++;
            try {
                freshRunner();
                lookBackEverywhere(startedMs - Board.WINDOW_MS);
            } catch (Exception fatal) {
                log("detector failed to start: " + fatal);
                return false;
            }
        }
        position = new StreamPosition(processedMs > 0 ? processedMs : startedMs);
        nextPrune = clock.getAsLong() + 60_000;
        nextSave = clock.getAsLong() + SAVE_EVERY_MS;
        return true;
    }

    private void engineLoop() {
        if (!open()) return;
        LiveStream s = new LiveStream(endpoint, processedId, processedMs, new LiveStream.Listener() {
            @Override public void onEvent(String id, String json) throws InterruptedException {
                queue.put(new StreamItem(id, clock.getAsLong(), json));
            }
            @Override public void onGap(long from, long to) {
                reportGap(from, to);
            }
        }, maxLateMs, progressMs);
        s.setContact(settings.contact);
        stream = s;
        if (closing) return;
        s.start();
        apiThread.start();
        int streak = 0;
        while (!closing || !queue.isEmpty()) {
            try {
                Object o = queue.poll(200, TimeUnit.MILLISECONDS);
                if (o instanceof StreamItem i) onStream(i);
                else if (o instanceof Runnable r) r.run();
                streak = 0;
                housekeeping();
            } catch (InterruptedException e) {
                break;
            } catch (Throwable e) {
                errors++;
                log("engine error: " + e);
                if (errors <= 3) e.printStackTrace();
                if (++streak >= 3) {
                    streak = 0;
                    try {
                        rebuild();
                    } catch (Exception again) {
                        log("detector rebuild failed: " + again);
                    }
                }
            }
        }
        shut();
    }

    /** Saves and closes the detector. */
    void shut() {
        save();
        runner.close();
    }

    private void housekeeping() {
        long now = clock.getAsLong();
        if (now >= nextSnap) {
            publish(now);
            nextSnap = now + 500;
        }
        if (now >= nextPrune) {
            prune(now);
            nextPrune = now + 60_000;
        }
        if (now >= nextSave) {
            save();
            nextSave = clock.getAsLong() + SAVE_EVERY_MS;
        }
    }

    // Without threads, for a simulated day: open(), then offer() and apiStep() in any order, then shut().

    /** One stream event, then everything the API thread has handed over, on the calling thread. */
    void offer(String id, long receivedMs, String json) {
        onStream(new StreamItem(id, receivedMs, json));
        runCommands();
        housekeeping();
    }

    private void runCommands() {
        for (Object o; (o = queue.poll()) != null; ) if (o instanceof Runnable r) r.run();
    }

    private void restore() throws Exception {
        Store.State s = store.load();
        freshRunner();
        long now = clock.getAsLong();
        long since = now - Board.WINDOW_MS;
        if (s == null || s.lastEventMs < since || s.lastEventMs > now) {
            lookBackEverywhere(since);
            return;
        }
        board.found.putAll(s.found);
        rebuilding = true;
        try {
            putHistories(s.histories);
            s.reverts.sort(Comparator.comparingLong(RevertEvent::ts).thenComparingLong(RevertEvent::revId));
            for (RevertEvent r : s.reverts) {
                if (r.ts() < since) continue;
                board.addRevert(r);
                tracked.merge(r.pageKey(), r.ts(), Math::max);
                signalled(r.pageKey(), r.revId(), r.ts());
                runner.restoreRevert(r);
            }
        } finally {
            rebuilding = false;
        }
        settle(now);
        s.summaries.forEach((k, m) -> m.forEach((rev, c) -> board.addSummary(k, rev, c)));
        s.historyChecked.forEach(k -> board.setHistoryChecked(k, true));
        board.keys().forEach(board::touch);
        historySinceMs = Math.max(since, s.historySinceMs);
        processedId = s.lastEventId;
        processedMs = s.lastEventMs;
        // Wikis not finished last time are still owed; a long absence is reported by the stream as a gap.
        s.wikisOwed.forEach(this::lookBack);
        s.pagesOwed.forEach(p -> fetchHistory(p, Priority.POSSIBLE_WAR));
        gaps.resume(s.gapsOwed);
        log("restored " + board.size() + " articles, away " + (now - s.lastEventMs) / 1000 + " s");
    }

    private void freshRunner() throws Exception {
        DetectorConfig cfg = settings.detector();
        board.setConfig(cfg);
        LocalRunner old = runner;
        runner = new LocalRunner(cfg).onRevert(this::onRevert).onAlert(this::onAlert).maxRetainedAlerts(1, null);
        if (old != null) old.close();
    }

    /** New detector with the same articles, after a settings change or an internal failure. */
    private void rebuild() throws Exception {
        Map<String, Board.Found> before = new HashMap<>(board.found);
        Map<String, PageHistory> histories = histories();
        freshRunner();
        putHistories(histories);
        board.found.putAll(before);
        rebuilding = true;
        try {
            for (RevertEvent r : board.allReverts()) runner.restoreRevert(r);
        } finally {
            rebuilding = false;
        }
        settle(clock.getAsLong());
    }

    private Map<String, PageHistory> histories() {
        Map<String, PageHistory> out = new HashMap<>();
        KeyValueStore<String, PageHistory> kv = runner.keyValueStore(RevertTaggerProcessor.STORE);
        for (String k : tracked.keySet()) {
            PageHistory h = kv.get(k);
            if (h != null) out.put(k, h);
        }
        return out;
    }

    private void putHistories(Map<String, PageHistory> hs) {
        KeyValueStore<String, PageHistory> kv = runner.keyValueStore(RevertTaggerProcessor.STORE);
        hs.forEach(kv::put);
    }

    private void onStream(StreamItem i) {
        events++;
        if (i.id() != null) processedId = i.id();
        position.advance(i.id(), i.receivedMs());
        long late = i.receivedMs() - position.completeTo();
        processedMs = Math.min(i.receivedMs(), position.completeTo());
        JsonNode n = Json.tree(i.json());
        if (n == null) return;
        long published = EventParser.parseTs(Json.text(n, "meta", "dt"));
        if (published > 0) {
            lastEventMs = Math.max(lastEventMs, published);
            // While a backlog is replayed the newest event says little: what counts is the topic furthest behind.
            long delay = Math.max(late > 10_000 ? late : 0, i.receivedMs() - published);
            behindMs += 0.1 * (Math.max(0, delay) - behindMs);
        }
        String domain = Json.text(n, "meta", "domain");
        if (domain == null || !domain.endsWith(".wikipedia.org") || domain.startsWith("test")) return;
        RevEvent e = EventParser.parseRevision(n);
        if (e == null || e.user() == null) return;
        if (!e.tagChange()) {
            edits++;
            editRate.count(i.receivedMs());
        }
        // Tags are sometimes changed on revisions that are years old; those say nothing about today.
        if (e.ts() < i.receivedMs() - Board.WINDOW_MS) return;
        accept(e, i);
    }

    /** One edit, from the stream or read back from the API to fill a gap (then without a time of receipt). */
    private void accept(RevEvent e, StreamItem i) {
        String key = e.pageKey();
        boolean signal = PageHistory.tagMethod(e.newTags()) != null
                || (e.comment() != null && PageHistory.commentMethod(e.comment()) != null);
        Awaited awaited = awaiting.get(key);
        if (awaited != null && awaited.held().size() < HELD_EVENTS) awaited.held().add(i);
        if (!signal && !tracked.containsKey(key)) {
            remember(e);
            return;
        }
        if (signal) {
            if (i.receivedMs() > 0) liveSeen.putIfAbsent(e.wiki() + "|" + e.revId(), i.receivedMs());
            if (tracked.put(key, e.ts()) == null) {
                ArrayDeque<RevRow> earlier = recent.remove(key);
                if (earlier != null) for (RevRow r : earlier) runner.feed(0, r.toEventJson());
            }
        }
        runner.feed(i.receivedMs(), i.json());
        runner.drain();
        settle(clock.getAsLong());
        if (!signal) return;
        board.addSummary(key, e.revId(), e.comment());
        signalled(key, e.revId(), e.ts());
        if (!board.historyChecked(key)) {
            fetchHistory(new PageRef(e.wiki(), e.domain(), e.pageId()), historyPriority(e, i.receivedMs() > 0));
            // The API can lag behind the stream: replay this very event after the history if it is missing there.
            awaited = awaiting.get(key);
            if (awaited != null && awaited.held().isEmpty()) awaited.held().add(i);
        }
        if (!wikisSeen.contains(e.wiki())) lookBack(e.wiki(), startedMs - Board.WINDOW_MS);
    }

    /** How soon an article with a new undo needs its history. */
    private double historyPriority(RevEvent e, boolean live) {
        boolean article = e.ns() == 0;
        int undos = board.revertCount(e.pageKey());
        // Without the history an undo may name nobody, so two signs of one are enough to look, once.
        boolean hot = article && live && signals.get(e.pageKey()).size() >= 2 && !lookedUp.contains(e.pageKey());
        if (undos >= 2 || hot) return Priority.URGENT;
        return (undos == 0 ? Priority.UNNAMED_UNDO : Priority.SINGLE_UNDO) + (article ? 0 : Priority.NOT_AN_ARTICLE);
    }

    private void signalled(String key, long revId, long ts) {
        signals.computeIfAbsent(key, k -> new HashMap<>(2)).put(revId, ts);
    }

    private void remember(RevEvent e) {
        ArrayDeque<RevRow> q = recent.computeIfAbsent(e.pageKey(), k -> new ArrayDeque<>(2));
        for (RevRow r : q) if (r.revId() == e.revId()) return;
        q.addLast(new RevRow(e.wiki(), e.domain(), e.pageId(), e.title(), e.ns(), e.revId(), e.parentId(), e.user(),
                e.bot(), e.sha1(), e.ts(), "", List.of()));
        if (q.size() > RECENT_REVS) q.removeFirst();
    }

    private void onRevert(RevertEvent r) {
        if (r.ts() < clock.getAsLong() - Board.WINDOW_MS) return;
        if (fromHistory != null) fromHistory.computeIfAbsent(r.revId(), k -> new ArrayList<>()).add(r);
        if (!board.addRevert(r)) return;
        reverts++;
        if (r.ingestMs() > 0) {
            feed.addFirst(new Feed(r.pageKey(), r.domain(), r.title(), r.ns(), r.revId(), r.ts(), r.reverter(), r.reverted()));
            if (feed.size() > LATEST_REVERTS) feed.removeLast();
        }
    }

    private void onAlert(Alert a) {
        board.addAlert(a);
        if (!board.found.containsKey(a.alertId())) newAlerts.put(a.alertId(), a);
    }

    /** Decides, once a batch is complete, whether each new alert crossed its threshold while we were watching. */
    private void settle(long now) {
        if (rebuilding || newAlerts.isEmpty()) return;
        for (Alert a : newAlerts.values()) {
            RevertEvent c = board.crossing(a);
            boolean live = c != null && c.ingestMs() > 0 && c.ts() >= startedMs;
            long lag = live ? Math.max(0, now - c.ts()) : 0;
            board.found.put(a.alertId(), new Board.Found(now, live, lag));
            board.touch(a.wiki() + "|" + a.pageId());
            if (live) {
                alertsLive++;
                if (lags.size() < MAX_LAGS) lags.add(lag);
                log("ALERT live " + a.rule() + " " + a.wiki() + " \"" + a.title() + "\" n=" + a.revertCount()
                        + " lag_s=" + lag / 1000.0 + " crossing_rev=" + c.revId());
            } else {
                alertsCaughtUp++;
            }
        }
        newAlerts.clear();
    }

    /** The edits of one wiki that were undone: every article with more than ordinary clean-up is a candidate. */
    private void applyUndone(ApiRequest r, WikiApi.Page answer) {
        wikisSeen.add(r.wiki);
        Map<String, List<RevRow>> byPage = new LinkedHashMap<>();
        for (RevRow row : answer.rows().reversed()) {       // oldest first
            if (row.pageId() > 0 && row.user() != null) byPage.computeIfAbsent(row.pageKey(), k -> new ArrayList<>()).add(row);
        }
        List<Long> candidates = new ArrayList<>();
        byPage.forEach((key, undone) -> {
            if (considerUndone(key, undone)) candidates.add(undone.getFirst().pageId());
        });
        long now = clock.getAsLong();
        settle(now);
        // The last undo of a war has not been undone itself, so it is missing above; usually it is the newest revision.
        for (int i = 0; i < candidates.size(); i += WikiApi.MAX_PAGES) {
            requests.add(ApiRequest.latest(now, r.priority + 0.01, r.wiki, r.domain,
                    List.copyOf(candidates.subList(i, Math.min(candidates.size(), i + WikiApi.MAX_PAGES)))));
        }
        if (answer.next() != null && r.depth + 1 < LOOK_BACK_REQUESTS) {
            requests.add(r.continued(now, Priority.FURTHER_PAGES, answer.next()));
        } else {
            wikisOwed.remove(r.wiki);
            if (Languages.LARGE_WIKIS.stream().noneMatch(wikisOwed::containsKey)) {
                log("earlier edits checked: " + board.size() + " articles, " + alertsCaughtUp + " earlier alerts");
            }
        }
    }

    /** True if the undone edits of one article, oldest first, look like a dispute that is not known yet. */
    private boolean considerUndone(String key, List<RevRow> undone) {
        long since = clock.getAsLong() - Board.WINDOW_MS;
        int undoneUndos = 0;
        int stretches = 0;           // of undone edits, i.e. at least this many separate undos
        long previous = -1;
        for (RevRow row : undone) {
            if (row.isRevert()) undoneUndos++;
            if (row.parentId() != previous) {
                stretches++;
                if (row.ts() >= since && row.ts() < startedMs) signalled(key, row.revId(), row.ts());
            }
            previous = row.revId();
        }
        if (undoneUndos == 0 && stretches < 4) return false;      // ordinary clean-up
        tracked.merge(key, undone.getLast().ts(), Math::max);
        if (board.historyChecked(key)) return false;
        feedRows(undone, since);
        RevRow first = undone.getFirst();
        fetchHistory(first.page(), (undoneUndos >= 2 || stretches >= 4 ? Priority.LIKELY_WAR : Priority.POSSIBLE_WAR)
                + (first.ns() == 0 ? 0 : Priority.NOT_AN_ARTICLE));
        return true;
    }

    private void applyLatest(List<RevRow> rows) {
        feedRows(rows.stream().filter(r -> r.user() != null && r.isRevert() && !board.historyChecked(r.pageKey())).toList(),
                clock.getAsLong() - Board.WINDOW_MS);
        settle(clock.getAsLong());
    }

    private void applyHistory(ApiRequest r, WikiApi.Page answer) {
        List<RevRow> rows = new ArrayList<>(r.newer);
        rows.addAll(answer.rows());
        // A busy article: go on to the start of the window, and a little further to know what its first undos restored.
        long since = clock.getAsLong() - Board.WINDOW_MS;
        boolean enough = rows.stream().filter(row -> row.ts() < since).count() >= PageHistory.IDENTITY_RADIUS;
        if (answer.next() != null && !enough) requests.addHistory(r.older(rows, answer.next()), false);
        else applyHistory(r.page, rows, true);
    }

    /** {@code complete}: whether these are all the edits of the last 24 hours. */
    private void applyHistory(PageRef page, List<RevRow> newestFirst, boolean complete) {
        String key = page.key();
        Awaited awaited = awaiting.remove(key);
        lookedUp.add(key);
        if (newestFirst.isEmpty()) return;       // deleted meanwhile
        long since = clock.getAsLong() - Board.WINDOW_MS;
        PageHistory before = new PageHistory();
        List<RevRow> recentRows = new ArrayList<>();
        for (RevRow r : newestFirst.reversed()) {
            if (r.user() == null) continue;
            // Older than the window: context for later reverts, never counted itself.
            if (r.ts() < since) before.addContext(r.revId(), r.parentId(), r.user(), r.sha1(), r.ts());
            else recentRows.add(r);
        }
        runner.keyValueStore(RevertTaggerProcessor.STORE).put(key, before);
        Map<Long, List<RevertEvent>> found = new HashMap<>();
        fromHistory = found;
        try {
            feedRows(recentRows, since);
        } finally {
            fromHistory = null;
        }
        if (complete) correct(key, recentRows, found);
        if (awaited != null) for (StreamItem i : awaited.held()) runner.feed(i.receivedMs(), i.json());
        runner.drain();
        if (complete) board.setHistoryChecked(key, true);
        settle(clock.getAsLong());
    }

    /** Before the history was known, an undo may have been taken for undoing more people than it did. */
    private void correct(String key, List<RevRow> rows, Map<Long, List<RevertEvent>> found) {
        boolean changed = false;
        for (RevRow r : rows) changed |= board.correct(key, r.revId(), found.getOrDefault(r.revId(), List.of()));
        if (!changed) return;
        runner.forgetReverts(key);
        newAlerts.values().removeIf(a -> key.equals(a.wiki() + "|" + a.pageId()));
        for (RevertEvent r : board.reverts(key)) runner.restoreRevert(r);
    }

    private void feedRows(List<RevRow> oldestFirst, long since) {
        for (RevRow r : oldestFirst) {
            if (r.ts() < since) continue;
            runner.feed(receivedMs(r), r.toEventJson());
            runner.drain();
            if (r.isRevert()) board.addSummary(r.pageKey(), r.revId(), r.comment());
        }
    }

    /** When the stream had shown this revision; 0 if it did not. */
    private long receivedMs(RevRow r) { return liveSeen.getOrDefault(r.wiki() + "|" + r.revId(), 0L); }

    /** Any thread: the stream has skipped what was published between these times. */
    void reportGap(long from, long to) {
        command(() -> {
            log("gap of " + (to - from) / 1000 + " s since " + Instant.ofEpochMilli(from) + ", checking edits from that time");
            position.restart(to);
            behindMs = 0;
            gaps.add(from, to);
        });
    }

    private void applyGapEdits(ApiRequest r, WikiApi.Page answer) {
        long since = clock.getAsLong() - Board.WINDOW_MS;
        Map<String, PageRef> changed = new LinkedHashMap<>();
        for (RevRow row : answer.rows()) {
            if (row.pageId() <= 0 || row.user() == null || row.ts() < since) continue;
            String json = row.toEventJson();
            RevEvent e = EventParser.parseRevision(json);
            if (e == null) continue;
            gapEdits++;
            if (row.isRevert()) gapReverts++;
            accept(e, new StreamItem(null, receivedMs(row), json));
            changed.put(e.pageKey(), row.page());
            r.gap.from = Math.max(r.gap.from, row.ts());
        }
        settle(clock.getAsLong());
        // Later undos may have arrived before the edits they undo: settle disputes from the full history.
        changed.forEach((key, page) -> {
            if (board.disputed(key)) fetchHistory(page, Priority.LIKELY_WAR);
        });
        gaps.editsRead(r, answer.next());
    }

    /** Newest revision of known articles: only those edited since the gap began need their history again. */
    private void applyGapLatest(ApiRequest r, List<RevRow> rows) {
        for (RevRow row : rows) {
            if (row.ts() < r.gap.from) continue;
            fetchHistory(row.page(), board.disputed(row.pageKey()) ? Priority.LIKELY_WAR : Priority.POSSIBLE_WAR);
        }
        if (r.lastOfGap) gaps.done(r.wiki, r.gap);
    }

    private void lookBackEverywhere(long since) {
        if (historySinceMs == 0) historySinceMs = since;
        Languages.LARGE_WIKIS.forEach(wiki -> lookBack(wiki, since));
    }

    /** Asks for a wiki's undone edits since a time, or since the earlier one it still owes. */
    private void lookBack(String wiki, long since) {
        wikisSeen.add(wiki);
        String domain = Languages.domain(wiki);
        if (domain == null) return;
        long from = wikisOwed.merge(wiki, since, Math::min);
        int rank = Languages.rank(wiki);
        requests.removeLookBack(wiki);
        requests.add(ApiRequest.undoneEdits(clock.getAsLong(),
                rank < 0 ? Priority.LOOK_BACK_SMALL_WIKI : Priority.LOOK_BACK + rank * Priority.LANGUAGE_STEP,
                wiki, domain, from));
    }

    private void fetchHistory(PageRef page, double priority) {
        boolean asked = awaiting.putIfAbsent(page.key(), new Awaited(page, new ArrayList<>())) != null;
        requests.addHistory(ApiRequest.history(clock.getAsLong(), priority, page), asked);
    }

    private void prune(long now) {
        signals.values().removeIf(m -> {
            m.values().removeIf(ts -> ts < now - Board.WINDOW_MS);
            return m.isEmpty();
        });
        lookedUp.retainAll(signals.keySet());
        KeyValueStore<String, PageHistory> kv = runner.keyValueStore(RevertTaggerProcessor.STORE);
        for (String k : board.prune(now)) {
            tracked.remove(k);
            kv.delete(k);
        }
        tracked.entrySet().removeIf(e -> {
            boolean old = e.getValue() < now - Board.WINDOW_MS;
            if (old && board.revertCount(e.getKey()) == 0) {
                kv.delete(e.getKey());
                return true;
            }
            return false;
        });
        for (PageRef dropped : requests.prune(now)) awaiting.remove(dropped.key());
        historySinceMs = Math.max(historySinceMs, now - Board.WINDOW_MS);
    }

    private void save() {
        Store.State s = new Store.State();
        s.savedMs = clock.getAsLong();
        s.lastEventId = processedId;
        s.lastEventMs = processedMs;
        s.historySinceMs = historySinceMs;
        s.reverts = board.allReverts();
        s.histories = histories();
        for (String k : board.keys()) {
            if (!board.summaries(k).isEmpty()) s.summaries.put(k, board.summaries(k));
            if (board.historyChecked(k)) s.historyChecked.add(k);
        }
        s.found.putAll(board.found);
        s.wikisOwed.putAll(wikisOwed);
        awaiting.values().forEach(a -> s.pagesOwed.add(a.page()));
        s.gapsOwed.putAll(gaps.open());
        try {
            store.save(s);
        } catch (Exception e) {
            errors++;
            log("saving state failed: " + e);
        }
    }

    private void publish(long now) {
        LiveStream s = stream;
        Link link = Link.CONNECTING;
        String detail = null;
        if (s != null) {
            link = switch (s.state()) {
                case CONNECTING -> Link.CONNECTING;
                case LIVE -> behindMs > 60_000 ? Link.CATCHING_UP : Link.LIVE;
                default -> Link.RECONNECTING;
            };
            if (link == Link.LIVE && events == 0) link = Link.CONNECTING;
            detail = s.problem();
        }
        int owed = (int) Languages.LARGE_WIKIS.stream()
                .filter(wiki -> wikisOwed.containsKey(wiki) || gaps.open().containsKey(wiki)).count();
        LiveStream.Stats connection = s == null ? null : s.stats();
        snapshot = new Snapshot(link, detail, now, startedMs, events, edits, editRate.perSecond(now, startedMs), reverts,
                (long) behindMs, lastEventMs, Languages.LARGE.size() - owed, Languages.LARGE.size(), historySinceMs, alertsLive,
                connection == null ? 0 : connection.routineReconnects() + connection.faultReconnects(),
                board.cards(), List.copyOf(feed));
    }

    private void publishIdle() {
        snapshot = new Snapshot(Link.CONNECTING, null, startedMs, startedMs, 0, 0, 0, 0, 0, 0, 0,
                Languages.LARGE.size(), 0, 0, 0, List.of(), List.of());
    }

    // ------------------------------------------------------------------ API thread

    private void apiLoop() {
        try {
            while (!closing) send(requests.take());
        } catch (InterruptedException e) {
            // closing
        }
    }

    /** One API request and its result, on the calling thread. False if none is waiting or allowed yet. */
    boolean apiStep() {
        ApiRequest r = requests.poll();
        if (r == null) return false;
        try {
            send(r);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
        runCommands();
        return true;
    }

    private void send(ApiRequest r) throws InterruptedException {
        try {
            Runnable result = answer(r);
            command(result);
        } catch (InterruptedException e) {
            throw e;
        } catch (WikiApi.RateLimited e) {
            requests.add(r);
        } catch (Exception e) {
            if (closing) return;
            log("API " + r + ": " + e.getMessage());
            if (e instanceof WikiApi.Refused) r.failures++;
            else api.budget.blockFor(OFFLINE_PAUSE_MS);
            if (r.failures < MAX_FAILURES) requests.add(r);
            else command(() -> giveUp(r));
        }
    }

    /** Sends the request; what is returned applies the answer on the engine thread. */
    private Runnable answer(ApiRequest r) throws Exception {
        switch (r.kind) {
            case HISTORY -> {
                WikiApi.Page answer = api.history(r.wiki, r.domain, r.page.pageId(), r.next);
                return () -> applyHistory(r, answer);
            }
            case UNDONE_EDITS -> {
                WikiApi.Page page = api.undoneEdits(r.wiki, r.domain, r.sinceMs, r.next);
                return () -> applyUndone(r, page);
            }
            case GAP_EDITS -> {
                WikiApi.Page page = api.edits(r.wiki, r.domain, r.sinceMs, r.gap.to, r.next);
                return () -> applyGapEdits(r, page);
            }
            case LATEST -> {
                List<RevRow> rows = api.latest(r.wiki, r.domain, r.pageIds);
                return () -> applyLatest(rows);
            }
            case GAP_LATEST -> {
                List<RevRow> rows = api.latest(r.wiki, r.domain, r.pageIds);
                return () -> applyGapLatest(r, rows);
            }
        }
        throw new AssertionError(r.kind);
    }

    /** Wikimedia refuses to answer this one: live without it. */
    private void giveUp(ApiRequest r) {
        switch (r.kind) {
            case HISTORY -> {
                if (r.newer.isEmpty()) awaiting.remove(r.page.key());
                else applyHistory(r.page, r.newer, false);
            }
            case UNDONE_EDITS -> wikisOwed.remove(r.wiki);
            case GAP_EDITS, GAP_LATEST -> gaps.done(r.wiki, r.gap);
            case LATEST -> { }
        }
    }

    // ------------------------------------------------------------------ any thread

    private void command(Runnable r) {
        try {
            queue.put(r);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Applies changed settings; the detector is rebuilt from the reverts already known. */
    public void apply(Settings s) {
        api.setContact(s.contact);
        LiveStream ls = stream;
        if (ls != null) ls.setContact(s.contact);
        command(() -> {
            settings = s;
            try {
                rebuild();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
    }

    public void retryNow() {
        LiveStream s = stream;
        if (s != null) s.retryNow();
    }

    /** Simulates a network failure (soak tests). */
    public void dropConnection() {
        LiveStream s = stream;
        if (s != null) s.dropConnection();
    }

    @Override
    public Snapshot snapshot() { return snapshot; }

    /** Operational numbers for the headless soak run and the app log. */
    public Map<String, Object> stats() {
        Snapshot s = snapshot;
        LiveStream ls = stream;
        Runtime rt = Runtime.getRuntime();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("t", Instant.now().toString());
        m.put("up_s", (clock.getAsLong() - startedMs) / 1000);
        m.put("link", s.link().toString());
        m.put("events", events);
        m.put("wikipedia_edits", edits);
        m.put("reverts", reverts);
        m.put("wars", s.cards().stream().filter(c -> c.status() == Board.Status.WAR).count());
        m.put("heating", s.cards().stream().filter(c -> c.status() == Board.Status.HEATING).count());
        m.put("alerts_live", alertsLive);
        m.put("alerts_caught_up", alertsCaughtUp);
        m.put("behind_ms", s.behindMs());
        List<Long> l;
        synchronized (lags) { l = new ArrayList<>(lags); }
        l.sort(null);
        if (!l.isEmpty()) {
            m.put("lag_p50_ms", l.get(l.size() / 2));
            m.put("lag_p90_ms", l.get((int) (l.size() * 0.9)));
            m.put("lag_max_ms", l.get(l.size() - 1));
        }
        if (ls != null) {
            LiveStream.Stats connection = ls.stats();
            m.put("connects", connection.connects());
            m.put("routine_reconnects", connection.routineReconnects());
            m.put("fault_reconnects", connection.faultReconnects());
            m.put("gaps", connection.gaps());
            m.put("skips_to_now", connection.skips());
            m.put("wakeups", connection.wakeups());
        }
        m.put("gap_wikis_open", gaps.wikisOpen());
        m.put("gap_edits", gapEdits);
        m.put("gap_undos", gapReverts);
        m.put("api_requests", api.requests);
        m.put("api_429", api.rateLimited);
        m.put("api_waiting", requests.size());
        m.put("wikis_checked", s.checked());
        m.put("queue", queue.size());
        m.put("errors", errors);
        m.put("heap_mb", (rt.totalMemory() - rt.freeMemory()) >> 20);
        return m;
    }

    @Override
    public void close() {
        if (closing) return;
        LiveStream s = stream;
        if (s != null) s.close();
        closing = true;
        apiThread.interrupt();
        api.close();
        try {
            engineThread.join(10_000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    static void log(String m) {
        System.out.println(LocalDateTime.now().withNano(0) + " " + m);
    }

    private static <V> Map<String, V> lru(int max) {
        return new LinkedHashMap<>(1024, 0.75f, true) {
            @Override protected boolean removeEldestEntry(Map.Entry<String, V> e) { return size() > max; }
        };
    }
}
