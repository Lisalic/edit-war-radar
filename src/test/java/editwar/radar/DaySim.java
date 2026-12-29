package editwar.radar;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import editwar.Json;
import editwar.detect.EventParser;
import editwar.detect.LocalRunner;
import editwar.detect.RevertTaggerProcessor;
import editwar.ingest.StreamFiles;
import org.apache.kafka.streams.TopologyTestDriver;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.lang.management.ManagementFactory;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * A simulated day: one recording repeated with shifted times and new identities, fed to the live engine without
 * threads or network, with a canned MediaWiki API that answers from the same recording.
 */
final class DaySim {
    static final long HOUR = 3_600_000L;
    private static final long BIG = 10_000_000_000L;
    private static final int K0 = 10;            // id offset, so that the repeats before the start stay positive
    private static final int EARLIER = 8;        // repeats the API knows from before the start (more than 24 h)
    static final int PERSISTENT_PERCENT = 20;    // pages that keep page id and title in every repeat

    /** Gives the recording's lines ({@code ingest\tlength\tjson}), in order. */
    interface Recording {
        void forEach(Consumer<String> line) throws IOException;
    }

    // ------------------------------------------------------------------ preparing the compact recording

    /** Keeps what the engine acts on. The original length is kept so that held events can be padded back. */
    static void prepare(List<Path> raw, Path out) throws IOException {
        long read = 0, kept = 0;
        Path tmp = out.resolveSibling(out.getFileName() + ".tmp");
        Files.createDirectories(out.getParent());
        try (BufferedWriter w = new BufferedWriter(new OutputStreamWriter(
                new GZIPOutputStream(Files.newOutputStream(tmp)), StandardCharsets.UTF_8))) {
            for (var it = StreamFiles.read(raw); it.hasNext(); ) {
                StreamFiles.Line l = it.next();
                read++;
                String c = compact(l.json());
                if (c == null) continue;
                kept++;
                w.write(l.ingestMs() + "\t" + l.json().length() + "\t" + c + "\n");
            }
        }
        Files.move(tmp, out, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        Files.writeString(out.resolveSibling(out.getFileName() + ".count"), read + " " + kept);
    }

    static String compact(String json) {
        JsonNode n = Json.tree(json);
        if (n == null) return null;
        String stream = Json.text(n, "meta", "stream");
        String domain = Json.text(n, "meta", "domain");
        if (!EventParser.STREAM_REV.equals(stream) && !EventParser.STREAM_TAGS.equals(stream)) return null;
        if (domain == null || !domain.endsWith(".wikipedia.org") || domain.startsWith("test")) return null;
        ObjectNode o = Json.MAPPER.createObjectNode();
        ObjectNode meta = o.putObject("meta");
        for (String f : new String[]{"stream", "domain", "dt"}) if (n.path("meta").has(f)) meta.set(f, n.path("meta").get(f));
        for (String f : new String[]{"database", "page_id", "page_title", "page_namespace", "rev_id", "rev_parent_id",
                "rev_sha1", "rev_timestamp", "rev_content_changed", "comment", "tags"}) {
            if (n.has(f)) o.set(f, n.get(f));
        }
        ObjectNode perf = o.putObject("performer");
        for (String f : new String[]{"user_text", "user_is_bot"}) if (n.path("performer").has(f)) perf.set(f, n.path("performer").get(f));
        if (n.path("prior_state").has("tags")) o.putObject("prior_state").set("tags", n.path("prior_state").get("tags"));
        return o.toString();
    }

    static Recording file(Path f) {
        return line -> {
            try (BufferedReader r = new BufferedReader(new InputStreamReader(
                    new GZIPInputStream(Files.newInputStream(f), 1 << 16), StandardCharsets.UTF_8), 1 << 16)) {
                for (String s; (s = r.readLine()) != null; ) line.accept(s);
            }
        };
    }

    // ------------------------------------------------------------------ new identities for one repeat

    private static final Pattern UNDONE_ID = Pattern.compile(
            "(?i)(\\b(?:undid|undo|undoing|undone)\\s+(?:revision|edit)s?\\s*(?:\\[\\[(?:Special:Diff/)?)?)(\\d{1,10})");
    private static final Pattern CONTRIB = Pattern.compile("(?i)Special:Contrib(?:ution)?s/([^|\\]]+)");

    static boolean persistent(String wiki, long pageId) {
        return Math.floorMod((wiki + "|" + pageId).hashCode() * 0x9E3779B9, 100) < PERSISTENT_PERCENT;
    }

    static long pageId(String wiki, long id, int k) { return persistent(wiki, id) ? id : id + (k + K0) * BIG; }

    static String title(String wiki, long id, String t, int k) {
        return t == null || k == 0 || persistent(wiki, id) ? t : t + " ~" + k;
    }

    static long rev(long id, int k) { return id == 0 ? 0 : id + (k + K0) * BIG; }

    static String sha1(String s, int k) {
        return s == null || s.length() < 4 ? s : String.format("r%03d", k + K0) + s.substring(4);
    }

    /** Other editors in every repeat. Addresses stay as they are, or they would no longer read as unregistered. */
    static String user(String u, int k) {
        if (u == null || k == 0 || u.matches("[0-9.]+") || u.matches("(?i)[0-9a-f]*:[0-9a-f:]+")) return u;
        return u + " " + k;
    }

    static String comment(String c, int k) {
        if (c == null) return null;
        Matcher m = UNDONE_ID.matcher(c);
        StringBuilder b = new StringBuilder();
        while (m.find()) m.appendReplacement(b, Matcher.quoteReplacement(m.group(1) + rev(Long.parseLong(m.group(2)), k)));
        m.appendTail(b);
        String out = b.toString();
        Matcher u = CONTRIB.matcher(out);
        if (u.find()) out = out.replace(u.group(1), user(u.group(1), k));
        return out;
    }

    // ------------------------------------------------------------------ what the API knows

    private static final class Rev {
        String page;
        long id, parent, ts, published;
        String user, sha1, comment = "";
        boolean bot;
        final Map<String, Long> tags = new LinkedHashMap<>();     // tag -> published
    }

    private static final class Page {
        String wiki, domain, title;
        long pageId;
        int ns;
        final TreeMap<Long, Rev> revs = new TreeMap<>();
    }

    private final Map<String, Page> index = new HashMap<>();
    private final Map<String, List<Rev>> undone = new HashMap<>();
    final long first;
    final long span;

    private final Recording recording;

    DaySim(Recording recording) throws IOException {
        this.recording = recording;
        long[] range = {Long.MAX_VALUE, 0};
        Map<String, String> strings = new HashMap<>();
        recording.forEach(line -> {
            String[] p = line.split("\t", 3);
            long ingest = Long.parseLong(p[0]);
            range[0] = Math.min(range[0], ingest);
            range[1] = Math.max(range[1], ingest);
            JsonNode n = Json.tree(p[2]);
            String wiki = strings.computeIfAbsent(Json.text(n, "database"), s -> s);
            long pid = n.path("page_id").asLong();
            Page page = index.computeIfAbsent(wiki + "|" + pid, x -> new Page());
            page.wiki = wiki;
            page.pageId = pid;
            page.domain = strings.computeIfAbsent(Json.text(n, "meta", "domain"), s -> s);
            page.title = Json.text(n, "page_title") == null ? "" : Json.text(n, "page_title").replace('_', ' ');
            page.ns = n.path("page_namespace").asInt();
            long id = n.path("rev_id").asLong();
            if (id == 0) return;
            Rev r = page.revs.computeIfAbsent(id, x -> new Rev());
            if (r.id == 0) {
                r.id = id;
                r.page = wiki + "|" + pid;
                r.parent = n.path("rev_parent_id").asLong(0);
                r.ts = EventParser.eventTimestamp(n);
                r.published = ingest;
                String u = n.path("performer").path("user_text").asText(null);
                r.user = u == null ? null : strings.computeIfAbsent(u, s -> s);
                r.bot = n.path("performer").path("user_is_bot").asBoolean(false);
                r.sha1 = Json.text(n, "rev_sha1");
                r.comment = n.path("comment").asText("");
            }
            for (JsonNode t : n.path("tags")) r.tags.putIfAbsent(strings.computeIfAbsent(t.asText(), s -> s), ingest);
        });
        first = range[0];
        span = range[1] - range[0] + 1000;
        for (Page p : index.values()) {
            for (Rev r : p.revs.values()) {
                if (r.tags.containsKey("mw-reverted")) undone.computeIfAbsent(p.wiki, x -> new ArrayList<>()).add(r);
            }
        }
    }

    private int repeatAt(long t) { return (int) Math.floorDiv(t - first, span); }

    private RevRow row(Page p, Rev r, int k, long now) {
        long shift = k * span;
        List<String> tags = new ArrayList<>();
        r.tags.forEach((t, published) -> { if (published + shift <= now) tags.add(t); });
        return new RevRow(p.wiki, p.domain, pageId(p.wiki, p.pageId, k), title(p.wiki, p.pageId, p.title, k), p.ns,
                rev(r.id, k), rev(r.parent, k), user(r.user, k), r.bot, sha1(r.sha1, k), r.ts + shift,
                comment(r.comment, k), tags);
    }

    /** Revisions of one page published by {@code now}, newest first. */
    private List<RevRow> revisions(String wiki, long id, long now, int max) {
        boolean stays = id < BIG;
        Page p = index.get(wiki + "|" + (stays ? id : id % BIG));
        List<RevRow> out = new ArrayList<>();
        if (p == null) return out;
        int from = stays ? repeatAt(now) : (int) (id / BIG) - K0;
        for (int k = from; out.size() < max && k >= (stays ? -EARLIER : from); k--) {
            for (Rev r : p.revs.descendingMap().values()) {
                if (out.size() < max && r.published + k * span <= now) out.add(row(p, r, k, now));
            }
        }
        out.sort(Comparator.comparingLong(RevRow::ts).thenComparingLong(RevRow::revId).reversed());
        return out;
    }

    /** The API of the recording: the engine's own request budget on the simulated clock, no network. */
    final class Api extends WikiApi {
        private final java.util.function.LongSupplier now;

        Api(java.util.function.LongSupplier now) {
            super(now);
            this.now = now;
        }

        private void spend() {
            budget.take();
            requests++;
        }

        @Override public Page undoneEdits(String wiki, String domain, long since, String cont) {
            spend();
            long t = now.getAsLong();
            List<RevRow> all = new ArrayList<>();
            for (int k = Math.max(-EARLIER, repeatAt(since) - 1); k <= repeatAt(t); k++) {
                for (Rev r : undone.getOrDefault(wiki, List.of())) {
                    if (r.ts + k * span >= since && r.tags.get("mw-reverted") + k * span <= t) {
                        all.add(row(index.get(r.page), r, k, t));
                    }
                }
            }
            all.sort(Comparator.comparingLong(RevRow::ts).thenComparingLong(RevRow::revId).reversed());
            int from = cont == null ? 0 : Integer.parseInt(cont);
            int to = Math.min(all.size(), from + 500);
            return new Page(new ArrayList<>(all.subList(Math.min(from, to), to)), to < all.size() ? "" + to : null);
        }

        @Override public Page edits(String wiki, String domain, long from, long to, String cont) {
            throw new AssertionError("a simulated day has no gap in the stream");
        }

        @Override public List<RevRow> latest(String wiki, String domain, List<Long> ids) {
            spend();
            List<RevRow> out = new ArrayList<>();
            for (long id : ids) out.addAll(revisions(wiki, id, now.getAsLong(), 1));
            return out;
        }

        @Override public Page history(String wiki, String domain, long id, String cont) {
            spend();
            long t = now.getAsLong();
            List<RevRow> out = revisions(wiki, id, t, 50);
            // A real article has older edits than the recording: fill up to 50, all older than the window.
            if (!out.isEmpty()) {
                RevRow o = out.get(out.size() - 1);
                long before = Math.min(o.ts(), t - Board.WINDOW_MS) - 60_000;
                for (int i = 1; out.size() < 50; i++) {
                    out.add(new RevRow(o.wiki(), o.domain(), o.pageId(), o.title(), o.ns(), Math.max(1, o.revId() - i), 0,
                            "Earlier editor " + i, false, String.format("e%030d", o.revId() - i), before - i * 600_000L,
                            "earlier edit", List.of()));
                }
            }
            return new Page(out, null);
        }
    }

    // ------------------------------------------------------------------ the run

    /** What was measured at the end of one simulated hour. */
    record Sample(int hour, double heapMb, int articles, int tracked, int apiWaiting, long stateBytes, long wars,
                  long heating, long reverts, long apiRequests, int awaiting, int recentPages, long histories,
                  long pairWindows, long soloWindows, long dedup, int found, long wallS, long wikipediaEdits) {
        static final String HEADER = "hour,heap_after_gc_mb,articles,tracked,api_waiting,state_bytes,wars,heating,"
                + "reverts,api_requests,awaiting,recent_pages,page_histories,pair_windows,reverter_windows,dedup,found,wall_s,wikipedia_edits";

        String csv() {
            return String.join(",", "" + hour, String.format(java.util.Locale.ROOT, "%.1f", heapMb), "" + articles,
                    "" + tracked, "" + apiWaiting, "" + stateBytes, "" + wars, "" + heating, "" + reverts,
                    "" + apiRequests, "" + awaiting, "" + recentPages, "" + histories, "" + pairWindows,
                    "" + soloWindows, "" + dedup, "" + found, "" + wallS, "" + wikipediaEdits);
        }
    }

    private long simNow;
    private long quantum = 1;
    private Api api;
    LiveEngine engine;
    Store store;
    private Path dir;
    private final long wallStart = System.nanoTime();

    private long engineClock() { return simNow - simNow % quantum; }

    private LiveEngine newEngine() {
        api = new Api(() -> simNow);
        return new LiveEngine(store, new Settings(), api, URI.create("http://127.0.0.1:9/none"), 120_000, 120_000,
                this::engineClock);
    }

    static double heapAfterGcMb() {
        System.gc();
        System.gc();
        return ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed() / 1048576.0;
    }

    @SuppressWarnings("unchecked")
    static <T> T field(Object o, String name) {
        try {
            var f = o.getClass().getDeclaredField(name);
            f.setAccessible(true);
            return (T) f.get(o);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    private long count(String store) {
        TopologyTestDriver d = field((LocalRunner) field(engine, "runner"), "driver");
        long n = 0;
        if (store.endsWith("windows")) {
            try (var it = d.getTimestampedWindowStore(store).all()) {
                while (it.hasNext()) { it.next(); n++; }
            }
        } else {
            try (var it = d.getKeyValueStore(store).all()) {
                while (it.hasNext()) { it.next(); n++; }
            }
        }
        return n;
    }

    private Sample sample(int hour) throws IOException {
        double heap = heapAfterGcMb();
        Board board = field(engine, "board");
        List<Board.Card> cards = engine.snapshot().cards();
        Path state = dir.resolve("state.json.gz");
        return new Sample(hour, heap, board.size(), DaySim.<Map<?, ?>>field(engine, "tracked").size(),
                ((Number) engine.stats().get("api_waiting")).intValue(),
                Files.exists(state) ? Files.size(state) : 0,
                cards.stream().filter(c -> c.status() == Board.Status.WAR).count(),
                cards.stream().filter(c -> c.status() == Board.Status.HEATING).count(),
                (Long) field(engine, "reverts"), api.requests, DaySim.<Map<?, ?>>field(engine, "awaiting").size(),
                DaySim.<Map<?, ?>>field(engine, "recent").size(), count(RevertTaggerProcessor.STORE),
                count("pair-windows"), count("rr-windows"), count("alert-dedup"), board.found.size(),
                (System.nanoTime() - wallStart) / 1_000_000_000, (Long) field(engine, "edits"));
    }

    /** One line of the recording as it happens in repeat {@code k}; returns when it was received. */
    private void feed(String line, int k, long end, List<Sample> out, long[] nextHour, long start,
                      Consumer<Sample> each) {
        String[] p = line.split("\t", 3);
        long at = Long.parseLong(p[0]) + k * span;
        if (at > end) return;
        try {
            while (at >= nextHour[0]) {
                simNow = nextHour[0];
                Sample s = sample((int) ((nextHour[0] - start) / HOUR));
                out.add(s);
                each.accept(s);
                nextHour[0] += HOUR;
            }
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        simNow = at;
        while (engine.apiStep()) { }
        engine.offer(null, at, shifted(p[2], Integer.parseInt(p[1]), k));
    }

    private String shifted(String json, int length, int k) {
        ObjectNode n = (ObjectNode) Json.tree(json);
        String wiki = Json.text(n, "database");
        long pid = n.path("page_id").asLong();
        long shift = k * span;
        ObjectNode meta = (ObjectNode) n.get("meta");
        for (var at : List.of(Map.entry(meta, "dt"), Map.entry(n, "rev_timestamp"))) {
            long ts = EventParser.parseTs(Json.text(at.getKey(), at.getValue()));
            if (ts > 0) at.getKey().put(at.getValue(), Instant.ofEpochMilli(ts + shift).toString());
        }
        n.put("page_id", pageId(wiki, pid, k));
        if (n.has("page_title")) n.put("page_title", title(wiki, pid, n.get("page_title").asText(), k));
        n.put("rev_id", rev(n.path("rev_id").asLong(), k));
        if (n.has("rev_parent_id")) n.put("rev_parent_id", rev(n.path("rev_parent_id").asLong(), k));
        if (n.has("rev_sha1")) n.put("rev_sha1", sha1(n.get("rev_sha1").asText(), k));
        if (n.has("comment")) n.put("comment", comment(n.get("comment").asText(), k));
        ObjectNode perf = (ObjectNode) n.get("performer");
        if (perf.has("user_text")) perf.put("user_text", user(perf.get("user_text").asText(), k));
        String s = n.toString();
        int pad = length - s.length() - 10;
        return pad > 0 ? s.substring(0, s.length() - 1) + ",\"_pad\":\"" + "x".repeat(pad) + "\"}" : s;
    }

    /**
     * Runs {@code hours} simulated hours from an empty state directory and returns one sample per hour.
     *
     * @param engineStepMs the engine's clock moves in steps of this size, so that publish, prune and save happen at
     *                     most once a step; the API budget always runs on the exact time.
     */
    List<Sample> run(Path dir, int hours, long engineStepMs, Consumer<Sample> each) throws Exception {
        this.dir = dir;
        this.quantum = engineStepMs;
        simNow = first;
        store = new Store(dir);
        engine = newEngine();
        if (!engine.open()) throw new AssertionError("engine did not open");
        List<Sample> out = new ArrayList<>();
        long end = first + hours * HOUR;
        long[] nextHour = {first + HOUR};
        for (int k = 0; first + k * span <= end; k++) {
            int repeat = k;
            recording.forEach(l -> feed(l, repeat, end, out, nextHour, first, each));
        }
        if (out.size() < hours) {
            simNow = end;
            Sample s = sample(hours);
            out.add(s);
            each.accept(s);
        }
        return out;
    }

    record Restart(long openMs, int articles, int articlesAfter, TreeSet<String> wars, TreeSet<String> warsAfter,
                   TreeSet<String> missing, TreeSet<String> added, long revertsAfterMoreEvents) {}

    /** Stops the engine, opens a new one from the saved state and gives it {@code more} further simulated time. */
    Restart restart(long moreMs) throws Exception {
        long end = simNow;
        quantum = 1;
        var prune = LiveEngine.class.getDeclaredMethod("prune", long.class);
        prune.setAccessible(true);
        prune.invoke(engine, end);
        Board before = field(engine, "board");
        TreeSet<String> articles = new TreeSet<>(before.keys());
        TreeSet<String> wars = wars(before);
        engine.shut();
        engine = null;
        long t0 = System.nanoTime();
        engine = newEngine();
        if (!engine.open()) throw new AssertionError("engine did not reopen");
        long openMs = (System.nanoTime() - t0) / 1_000_000;
        Board after = field(engine, "board");
        TreeSet<String> missing = new TreeSet<>(articles);
        missing.removeAll(after.keys());
        TreeSet<String> added = new TreeSet<>(after.keys());
        added.removeAll(articles);
        int articlesAfter = after.size();
        TreeSet<String> warsAfter = wars(after);
        List<String> next = new ArrayList<>();
        for (int k = (int) ((end - first) / span); k <= (end + moreMs - first) / span; k++) {
            int repeat = k;
            recording.forEach(l -> {
                long at = Long.parseLong(l.substring(0, l.indexOf('\t'))) + repeat * span;
                if (at > end && at <= end + moreMs) {
                    String[] p = l.split("\t", 3);
                    simNow = at;
                    while (engine.apiStep()) { }
                    engine.offer(null, at, shifted(p[2], Integer.parseInt(p[1]), repeat));
                }
            });
        }
        long reverts = (Long) field(engine, "reverts");
        return new Restart(openMs, articles.size(), articlesAfter, wars, warsAfter, missing, added, reverts);
    }

    private static TreeSet<String> wars(Board b) {
        TreeSet<String> out = new TreeSet<>();
        for (Board.Card c : b.cards()) if (c.status() == Board.Status.WAR) out.add(c.key());
        return out;
    }

    void close() {
        if (engine != null) engine.shut();
        if (store != null) store.close();
    }
}
