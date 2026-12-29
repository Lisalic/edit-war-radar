package editwar.radar;

import editwar.Ev;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** An article that has seen two undos is looked up before routine work, also while nobody can be named for them. */
class UrgentArticleTest {
    @TempDir Path dir;
    private final AtomicLong now = new AtomicLong(1_800_000_000_000L);
    private final Api api = new Api();
    private Store store;
    private LiveEngine engine;
    private int sent;

    /** Canned answers; remembers which page histories were asked for, in order. */
    private final class Api extends WikiApi {
        final Map<Long, List<RevRow>> history = new HashMap<>();
        final List<RevRow> undone = new ArrayList<>();
        final List<Long> asked = new ArrayList<>();

        Api() { super(now::get); }
        @Override public void setContact(String c) { }
        @Override public Page undoneEdits(String wiki, String domain, long since, String cont) {
            budget.take();
            return new Page(wiki.equals("enwiki") ? undone : List.of(), null);
        }
        @Override public List<RevRow> latest(String wiki, String domain, List<Long> ids) {
            budget.take();
            return List.of();
        }
        @Override public Page history(String wiki, String domain, long id, String cont) {
            budget.take();
            asked.add(id);
            return new Page(history.getOrDefault(id, List.of()), null);
        }
    }

    @BeforeEach
    void open() throws Exception {
        store = new Store(dir);
        engine = new LiveEngine(store, new Settings(), api, URI.create("http://127.0.0.1:1/"), 1_000, 1_000, now::get);
        assertTrue(engine.open());
    }

    @AfterEach
    void shut() {
        engine.shut();
        store.close();
    }

    private void offer(String json) {
        engine.offer("" + ++sent, now.addAndGet(100), json);
    }

    /** An undo that names nobody, of an edit never seen: it counts as a signal but yields no revert. */
    private String nameless(long page, long rev) {
        return Ev.tags("enwiki", page, "Page " + page, rev, rev - 1, "Bob", "s" + rev, now.get(), "",
                List.of("mw-manual-revert"), List.of());
    }

    private String named(long page, long rev) {
        return Ev.tags("enwiki", page, "Page " + page, rev, rev - 1, "Bob", "s" + rev, now.get(),
                "Undid revision " + (rev - 1) + " by [[Special:Contributions/Ann|Ann]]", List.of("mw-undo"), List.of());
    }

    /** Lets the start-up look-back finish, then queues 30 articles with one undo each. */
    private void busy() {
        for (int i = 0; i < 40; i++) step();
        for (int p = 100; p < 130; p++) offer(nameless(p, p * 10));
    }

    /** The next request, waiting for the allowance; false if nothing is queued. */
    private boolean step() {
        for (int s = 0; s < 130; s++) {
            if (engine.apiStep()) return true;
            now.addAndGet(1_000);
        }
        return false;
    }

    /** How many requests go out until this page's history is asked for. */
    private int requestsUntil(long page) {
        for (int n = 1; n <= 200; n++) {
            step();
            if (api.asked.contains(page)) return n;
        }
        throw new AssertionError("never asked for page " + page);
    }

    @Test
    void twoUndosNobodyCanBeNamedForPutAnArticleFirst() {
        busy();
        offer(nameless(1, 20));
        offer(nameless(1, 22));
        assertEquals(1, requestsUntil(1));
    }

    @Test
    void oneRecordedAndOneUnnamedUndoPutAnArticleFirst() {
        busy();
        offer(nameless(1, 20));
        offer(named(1, 22));
        assertEquals(1, requestsUntil(1));
    }

    @Test
    void anUndoOnAnArticleWithEarlierUndoneEditsPutsItFirst() {
        // Two edits undone before the start: too few to be looked up then, and neither is an undo itself.
        for (long rev : new long[] {12, 14}) {
            api.undone.add(0, new RevRow("enwiki", "en.wikipedia.org", 1, "Page 1", 0, rev, rev - 1, "Ann", false,
                    "s" + rev, now.get() - 3_600_000 + rev, "", List.of("mw-reverted")));
        }
        busy();
        assertTrue(api.asked.isEmpty() || !api.asked.contains(1L), "not looked up at start");
        offer(named(1, 22));
        assertEquals(1, requestsUntil(1));
    }

    @Test
    void urgentArticlesDoNotStarveOtherRequests() {
        busy();
        for (int p = 500; p < 540; p++) {
            offer(named(p, p * 10));
            offer(named(p, p * 10 + 2));
        }
        for (int i = 0; i < 10; i++) step();
        assertEquals(2, api.asked.stream().filter(p -> p < 500).count(), "one turn in five for the others");
    }

    @Test
    void oneUndoSeenTwiceIsStillOneUndo() {
        busy();
        offer(Ev.create("enwiki", 1, "Page 1", 20, 19, "Bob", "s20", now.get(), "Undid revision 19 by somebody"));
        offer(nameless(1, 20));
        assertTrue(requestsUntil(1) > 20, "waits its turn");
    }

    @Test
    void anArticleAlreadyLookedUpDoesNotJumpTheQueueAgain() {
        busy();
        offer(nameless(1, 20));
        offer(nameless(1, 22));
        requestsUntil(1);
        api.asked.clear();
        for (int p = 200; p < 230; p++) offer(nameless(p, p * 10));
        offer(nameless(1, 24));       // the history answered nothing, so nothing is recorded for the page
        assertTrue(requestsUntil(1) > 20, "waits its turn");
    }

    @Test
    void anUndoRecordedBeforeARestartStillCounts() throws Exception {
        for (int i = 0; i < 40; i++) step();
        offer(named(1, 22));
        shut();
        now.addAndGet(60_000);
        open();
        for (int p = 100; p < 130; p++) offer(nameless(p, p * 10));
        assertTrue(!api.asked.contains(1L), "not looked up yet");
        offer(nameless(1, 24));
        assertEquals(1, requestsUntil(1));
    }
}
