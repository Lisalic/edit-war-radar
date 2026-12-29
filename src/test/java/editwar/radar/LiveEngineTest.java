package editwar.radar;

import com.sun.net.httpserver.HttpServer;
import editwar.Ev;
import editwar.ingest.SlowFeed;
import editwar.model.Alert;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The whole live engine over a local event stream and a canned MediaWiki API. */
class LiveEngineTest {
    @TempDir Path dir;
    private final BlockingQueue<String> events = new LinkedBlockingQueue<>();
    private final FakeApi api = new FakeApi();
    private final java.util.concurrent.atomic.AtomicInteger connection = new java.util.concurrent.atomic.AtomicInteger();
    private HttpServer server;
    private Store store;
    private LiveEngine engine;
    private final long now = System.currentTimeMillis() / 1000 * 1000;

    static final class FakeApi extends WikiApi {
        final Map<String, List<RevRow>> undone = new java.util.concurrent.ConcurrentHashMap<>();
        final Map<Long, List<RevRow>> history = new java.util.concurrent.ConcurrentHashMap<>();
        final List<RevRow> everyEdit = new java.util.concurrent.CopyOnWriteArrayList<>();
        final java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        volatile int historyCalls;
        volatile java.util.concurrent.CountDownLatch beforeHistory;

        private void spend() {
            budget.take();
            calls.incrementAndGet();
        }
        /** From now on only this many requests, like the real allowance in the minutes between two skips. */
        void allow(int more) { budget.setPerMinute(calls.get() + more); }
        @Override public Page edits(String wiki, String domain, long from, long to, String cont) {
            spend();
            return new Page(everyEdit.stream().filter(r -> r.wiki().equals(wiki) && r.ts() >= from && r.ts() <= to)
                    .sorted(java.util.Comparator.comparingLong(RevRow::ts)).toList(), null);
        }

        FakeApi() { budget.setPerMinute(10_000); }
        @Override public void setContact(String c) { }
        @Override public Page undoneEdits(String wiki, String domain, long since, String cont) {
            spend();
            return new Page(undone.getOrDefault(wiki, List.of()).stream().filter(r -> r.ts() >= since).toList(), null);
        }
        @Override public List<RevRow> latest(String wiki, String domain, List<Long> ids) {
            spend();
            List<RevRow> out = new ArrayList<>();
            for (long id : ids) if (history.containsKey(id)) out.add(history.get(id).get(0));
            return out;
        }
        @Override public Page history(String wiki, String domain, long id, String cont) {
            spend();
            historyCalls++;
            try {
                if (beforeHistory != null) beforeHistory.await();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
            List<RevRow> all = history.getOrDefault(id, List.of());
            int from = cont == null ? 0 : Integer.parseInt(cont), to = Math.min(all.size(), from + (cont == null ? 50 : 500));
            return new Page(all.subList(from, to), to < all.size() ? "" + to : null);
        }
    }

    @BeforeEach
    void serve() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r);
            t.setDaemon(true);
            return t;
        }));
        server.createContext("/s", x -> {
            x.sendResponseHeaders(200, 0);
            int n = 0;
            int mine = connection.incrementAndGet();
            try (var out = x.getResponseBody()) {
                while (mine == connection.get()) {
                    String e = events.poll(100, TimeUnit.MILLISECONDS);
                    if (e == null) continue;
                    out.write(("id: " + ++n + "\ndata: " + e + "\n\n").getBytes(StandardCharsets.UTF_8));
                    out.flush();
                }
            } catch (Exception ignored) { }
        });
        server.start();
    }

    @AfterEach
    void stop() {
        if (engine != null) engine.close();
        if (store != null) store.close();
        server.stop(0);
    }

    private void start() throws Exception {
        store = new Store(dir);
        engine = new LiveEngine(store, new Settings(), api,
                URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/s")).start();
    }

    private Radar.Snapshot await(Predicate<Radar.Snapshot> p) throws Exception {
        long end = System.currentTimeMillis() + 15_000;
        while (!p.test(engine.snapshot())) {
            assertTrue(System.currentTimeMillis() < end, () -> "timed out: " + engine.stats() + engine.snapshot().cards());
            Thread.sleep(25);
        }
        return engine.snapshot();
    }

    private String undo(long page, long rev, long parent, String by, String target, long ts) {
        return Ev.tags("enwiki", page, "Page " + page, rev, parent, by, "s" + rev, ts,
                "Undid revision " + parent + " by [[Special:Contributions/" + target + "|" + target + "]]",
                List.of("mw-undo"), List.of());
    }

    private RevRow row(long page, long rev, long parent, String by, long ts, String... tags) {
        return new RevRow("enwiki", "en.wikipedia.org", page, "Page " + page, 0, rev, parent, by, false, "s" + rev, ts, "", List.of(tags));
    }

    @Test
    void liveUndosWarmUpThenRaiseALiveAlert() throws Exception {
        start();
        await(s -> s.checked() == s.toCheck());
        events.add(Ev.create("enwiki", 1, "Page 1", 10, 9, "Ann", "s10", now + 1000, "text"));
        events.add(undo(1, 11, 10, "Bob", "Ann", now + 2000));
        events.add(undo(1, 12, 11, "Ann", "Bob", now + 3000));
        Board.Card warm = await(s -> s.cards().size() == 1).cards().get(0);
        assertEquals(Board.Status.HEATING, warm.status());
        assertEquals(2, warm.count());
        events.add(undo(1, 13, 12, "Bob", "Ann", now + 4000));
        Radar.Snapshot s = await(x -> !x.cards().isEmpty() && x.cards().get(0).status() == Board.Status.WAR);
        Board.Card c = s.cards().get(0);
        assertEquals("Bob", c.userA());
        assertEquals("Ann", c.userB());
        assertEquals(2, c.aToB());
        assertEquals(1, c.bToA());
        assertTrue(c.found().live());
        assertEquals(1, s.alertsLive());
        assertEquals(3, c.acts().size());
    }

    @Test
    void warsAlreadyUnderWayAreFoundButNeverLabelledLive() throws Exception {
        long t = now - 3 * 3_600_000;
        RevRow r1 = row(2, 20, 19, "Ann", t, "mw-reverted");
        RevRow r2 = row(2, 21, 20, "Bob", t + 60_000, "mw-undo", "mw-reverted");
        RevRow r3 = row(2, 22, 21, "Ann", t + 120_000, "mw-undo", "mw-reverted");
        RevRow r4 = row(2, 23, 22, "Bob", t + 180_000, "mw-undo");
        api.undone.put("enwiki", List.of(r3, r2, r1));
        api.history.put(2L, List.of(r4, r3, r2, r1, row(2, 19, 18, "Zed", t - 90 * 86_400_000L)));
        start();
        Radar.Snapshot s = await(x -> !x.cards().isEmpty() && x.cards().get(0).historyChecked());
        Board.Card c = s.cards().get(0);
        assertEquals(Board.Status.WAR, c.status());
        assertEquals(3, c.count(), "history fetched later must not count the same undo twice");
        assertFalse(c.found().live());
        assertEquals(0, s.alertsLive());
    }

    @Test
    void restartKeepsArticlesAndDoesNotAnnounceThemAgain() throws Exception {
        liveUndosWarmUpThenRaiseALiveAlert();
        Alert before = engine.snapshot().cards().get(0).alerts().get(0);
        engine.close();
        store.close();
        connection.incrementAndGet();      // the server forgets the closed connection
        start();
        Radar.Snapshot s = await(x -> !x.cards().isEmpty());
        Board.Card c = s.cards().get(0);
        assertEquals(before.alertId(), c.alerts().get(0).alertId());
        assertEquals(0, s.alertsLive());
        assertTrue(c.found().live(), "keeps the original discovery");
        events.add(undo(1, 14, 13, "Ann", "Bob", now + 5000));
        c = await(x -> x.cards().get(0).count() == 4).cards().get(0);
        assertEquals(before.alertId(), c.alerts().get(0).alertId());
        assertEquals(4, c.alerts().get(0).revertCount());
    }

    @Test
    void changingSettingsReappliesTheRulesToKnownUndos() throws Exception {
        liveUndosWarmUpThenRaiseALiveAlert();
        Settings strict = new Settings();
        strict.pairMin = 4;
        engine.apply(strict);
        await(x -> !x.cards().isEmpty() && x.cards().get(0).status() == Board.Status.HEATING);
        engine.apply(new Settings());
        await(x -> !x.cards().isEmpty() && x.cards().get(0).status() == Board.Status.WAR);
    }

    @Test
    void damagedStateIsSetAsideAndOtherWikimediaSitesAreIgnored() throws Exception {
        Files.writeString(dir.resolve("state.json.gz"), "not gzip");
        start();
        events.add(Ev.create("wikidatawiki", 5, "Q1", 50, 0, "Ann", "x", now, "").replace("en.wikipedia.org", "www.wikidata.org"));
        Radar.Snapshot s = await(x -> x.events() == 1);
        assertEquals(0, s.edits());
        assertTrue(Files.exists(dir.resolve("state.json.gz.bad")));
    }

    @Test
    void onASlowConnectionTheDelayStaysBoundedAndTheGapIsFilledFromTheApi() throws Exception {
        try (SlowFeed feed = new SlowFeed(1, 20, 80, 0)) {
            store = new Store(dir);
            engine = new LiveEngine(store, new Settings(), api, feed.uri, 1_000, 300).start();
            await(s -> s.checked() == s.toCheck() && s.edits() > 0);
            // An edit war that the slow connection never delivers.
            long t = System.currentTimeMillis();
            RevRow r1 = row(3, 30, 29, "Ann", t, "mw-reverted");
            RevRow r2 = row(3, 31, 30, "Bob", t + 1, "mw-undo", "mw-reverted");
            RevRow r3 = row(3, 32, 31, "Ann", t + 2, "mw-undo", "mw-reverted");
            RevRow r4 = row(3, 33, 32, "Bob", t + 3, "mw-undo");
            api.history.put(3L, List.of(r4, r3, r2, r1));
            api.undone.put("enwiki", List.of(r3, r2, r1));
            api.everyEdit.addAll(List.of(r1, r2, r3, r4));
            assertTrue(engine.snapshot().cards().isEmpty());
            Board.Card c = await(s -> !s.cards().isEmpty() && s.cards().get(0).status() == Board.Status.WAR).cards().get(0);
            assertEquals(3, c.count());
            assertFalse(c.found().live(), "found by looking back, not seen live");
            long worst = 0, end = System.currentTimeMillis() + 15_000;
            while ((long) engine.stats().get("skips_to_now") < 3) {
                assertTrue(System.currentTimeMillis() < end, () -> "timed out: " + engine.stats());
                worst = Math.max(worst, engine.snapshot().behindMs());
                Thread.sleep(20);
            }
            assertTrue(worst > 100 && worst < 2_200, "delay shown: " + worst);
            assertEquals(1, engine.snapshot().cards().size());
            assertEquals(0L, engine.stats().get("errors"));
        }
    }

    private RevRow row(String lang, long page, long rev, String by, long ts, String... tags) {
        return new RevRow(lang + "wiki", lang + ".wikipedia.org", page, "Page " + page, 0, rev, rev - 1, by, false,
                "s" + rev, ts, "", List.of(tags));
    }

    /** Ann and Bob have undone each other twice on this article, one undo short of an alert. */
    private void dispute(Map<String, List<RevRow>> undone, String lang, long page, long ts) {
        long rev = page * 10;
        RevRow a = row(lang, page, rev, "Ann", ts, "mw-reverted");
        RevRow b = row(lang, page, rev + 1, "Bob", ts + 1_000, "mw-undo", "mw-reverted");
        RevRow c = row(lang, page, rev + 2, "Ann", ts + 2_000, "mw-undo", "mw-reverted");
        undone.computeIfAbsent(lang + "wiki", k -> new ArrayList<>()).addAll(0, List.of(c, b, a));
        api.history.put(page, List.of(c, b, a));
    }

    private void addThirdUndo(String lang, long page, long ts) {
        RevRow d = row(lang, page, page * 10 + 3, "Bob", ts, "mw-undo");
        List<RevRow> h = new ArrayList<>(List.of(d));
        h.addAll(api.history.get(page));
        api.history.put(page, h);
        api.everyEdit.add(d);
    }

    private static Board.Card card(Radar.Snapshot s, long page) {
        return s.cards().stream().filter(c -> c.pageId() == page).findFirst().orElse(null);
    }

    private static boolean war(Radar.Snapshot s, long page) {
        Board.Card c = card(s, page);
        return c != null && c.status() == Board.Status.WAR && c.count() == 3;
    }

    /** 200 known disputes; the ones that matter were active longest ago, so a recheck one by one reaches them last. */
    private void knownDisputes() {
        for (int i = 0; i < 200; i++) dispute(api.undone, "en", 1_000 + i, now - 7_200_000 + i * 10_000);
        dispute(api.undone, "en", 900, now - 9_000_000);
        dispute(api.undone, "de", 901, now - 9_000_000);
    }

    @Test
    void undosInAGapOnDisputedArticlesAreRecoveredWithinTheAllowance() throws Exception {
        try (SlowFeed feed = new SlowFeed(1, 20, 80, 0)) {
            knownDisputes();
            store = new Store(dir);
            engine = new LiveEngine(store, new Settings(), api, feed.uri, 3_000, 500).start();
            await(s -> s.cards().size() == 202 && s.cards().stream().allMatch(Board.Card::historyChecked));
            api.allow(45);          // about what seven minutes leave
            long t = System.currentTimeMillis();
            addThirdUndo("en", 900, t);
            addThirdUndo("de", 901, t);
            // Two people undoing each other on an article the engine had never seen.
            RevRow x = row("en", 902, 9_020, "Cat", t, "mw-reverted");
            RevRow y = row("en", 902, 9_021, "Dan", t + 1, "mw-undo", "mw-reverted");
            RevRow z = row("en", 902, 9_022, "Cat", t + 2, "mw-undo");
            api.everyEdit.addAll(List.of(x, y, z));
            List<RevRow> undone = new ArrayList<>(List.of(y, x));
            undone.addAll(api.undone.get("enwiki"));
            api.undone.put("enwiki", undone);
            api.history.put(902L, List.of(z, y, x));
            int before = api.calls.get();
            Radar.Snapshot s = await(x2 -> war(x2, 900) && war(x2, 901) && card(x2, 902) != null && card(x2, 902).count() == 2);
            assertEquals(0, s.alertsLive(), "read back, not seen live");
            assertTrue(api.calls.get() - before <= 45);
            await(x2 -> x2.checked() == x2.toCheck());
            assertEquals(202 + 1, engine.snapshot().cards().size());
        }
    }

    @Test
    void aLongGapRechecksKnownArticlesInBatches() throws Exception {
        knownDisputes();
        start();
        await(s -> s.cards().size() == 202 && s.cards().stream().allMatch(Board.Card::historyChecked));
        // A small Wikipedia, known only because a dispute there was seen live.
        String undo = undo(903, 9_031, 9_030, "Bob", "Ann", now).replace("enwiki", "srwiki").replace("en.wikipedia", "sr.wikipedia");
        dispute(new HashMap<>(), "sr", 903, now - 5_000_000);
        events.add(undo);
        await(s -> card(s, 903) != null && card(s, 903).historyChecked());
        for (long page : List.of(900L, 903L)) addThirdUndo(page == 903 ? "sr" : "en", page, now - 60_000);
        api.allow(60);
        int before = api.historyCalls;
        engine.reportGap(now - 40 * 60_000, now);
        await(s -> war(s, 900) && war(s, 903));
        await(s -> s.checked() == s.toCheck());
        assertEquals(2, api.historyCalls - before, "only changed articles need their history again");
    }

    private RevRow text(long rev, long parent, String by, String sha1, long ts, String... tags) {
        return new RevRow("enwiki", "en.wikipedia.org", 7, "Page 7", 0, rev, parent, by, false, sha1, ts, "", List.of(tags));
    }

    @Test
    void allUndosOfABusyDayAreReadNotOnlyThoseOfTheNewest50Edits() throws Exception {
        // 200 edits today: Ann undoes somebody else four times in the morning, then come ordinary edits.
        long t = now - 20 * 3_600_000L;
        List<RevRow> h = new ArrayList<>();
        for (int i = 0; i < 20; i++) h.addFirst(row(4, 1_000 + i, 999 + i, "Old " + i, t - 10 * 86_400_000L + i));
        for (int i = 0; i < 200; i++) {
            boolean undo = i % 2 == 1 && i < 8;
            h.addFirst(row(4, 1_020 + i, 1_019 + i, undo ? "Ann" : "Editor " + i, t + i * 60_000L,
                    undo ? new String[] {"mw-undo", "mw-reverted"} : new String[] {"mw-reverted"}));
        }
        api.history.put(4L, h);
        api.undone.put("enwiki", h.subList(0, 200));
        start();
        Board.Card c = await(s -> !s.cards().isEmpty() && s.cards().getFirst().historyChecked()).cards().getFirst();
        assertEquals(Board.Status.WAR, c.status());
        assertEquals("Ann", c.userA());
        assertEquals(4, c.count());
        assertEquals(2, api.historyCalls);
    }

    @Test
    void theFullHistoryTakesBackNamesOfEditorsWhoWereNotUndone() throws Exception {
        // Ann and Bob undo each other. Dan comes between two returns to the same text, the later of which is only in the history.
        long t = now - 3 * 3_600_000L;
        RevRow a = text(70, 69, "Ann", "good", t, "mw-reverted"), dan = text(71, 70, "Dan", "dan", t + 1_000, "mw-reverted"),
                back = text(72, 71, "Eve", "good", t + 2_000), b1 = text(73, 72, "Bob", "bad", t + 3_000, "mw-reverted"),
                a1 = text(74, 73, "Ann", "good", t + 4_000, "mw-undo", "mw-reverted"),
                b2 = text(75, 74, "Bob", "bad", t + 5_000, "mw-undo", "mw-reverted"), a2 = text(76, 75, "Ann", "good", t + 6_000, "mw-undo");
        api.undone.put("enwiki", List.of(b2, a1, b1, dan, a));
        java.util.concurrent.CountDownLatch asked = new java.util.concurrent.CountDownLatch(1);
        api.beforeHistory = asked;
        api.history.put(7L, List.of(a2, b2, a1, b1, back, dan, a));
        start();
        Board.Card first = await(s -> !s.cards().isEmpty() && s.cards().getFirst().acts().size() >= 2).cards().getFirst();
        assertEquals(List.of("Dan", "Bob"), first.acts().getFirst().reverted(), "from the undone edits alone it looks like both");
        asked.countDown();
        Board.Card c = await(s -> s.cards().getFirst().historyChecked()).cards().getFirst();
        assertEquals(List.of(List.of("Dan"), List.of("Bob"), List.of("Ann"), List.of("Bob")), c.acts().stream().map(Board.Act::reverted).toList());
        assertEquals(Board.Status.WAR, c.status());
        assertEquals(1, c.alerts().size());
        assertEquals(3, c.alerts().getFirst().revertCount());
        assertEquals(0, engine.snapshot().alertsLive());
        assertEquals(0L, engine.stats().get("errors"));
    }
}
