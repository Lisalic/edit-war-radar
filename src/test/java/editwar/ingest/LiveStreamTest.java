package editwar.ingest;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Drives the real HTTP client against a local server that misbehaves the way Wikimedia's stream can. */
class LiveStreamTest {
    private final List<String> resumeIds = new CopyOnWriteArrayList<>();
    private final List<String> got = new CopyOnWriteArrayList<>();
    private final List<Long> gaps = new CopyOnWriteArrayList<>();
    private HttpServer server;
    private LiveStream stream;

    interface Behaviour { void serve(int connection, java.io.OutputStream out) throws Exception; }

    private URI serve(int firstStatus, Behaviour b) throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r);
            t.setDaemon(true);
            return t;
        }));
        server.createContext("/s", x -> {
            String id = x.getRequestHeaders().getFirst("Last-Event-ID");
            resumeIds.add(id == null ? "-" : id);
            int n = resumeIds.size();
            int status = n == 1 ? firstStatus : 200;
            x.sendResponseHeaders(status, 0);
            try (var out = x.getResponseBody()) {
                if (status == 200) b.serve(n, out);
            } catch (Exception ignored) { }
        });
        server.start();
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/s");
    }

    private static void event(java.io.OutputStream out, int n) throws Exception {
        out.write((":\n\nid: id" + n + "\ndata: {\"n\":" + n + "}\n\n").getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    private LiveStream open(URI uri, String lastId, long lastMs, long stall) {
        stream = new LiveStream(uri, lastId, lastMs, new LiveStream.Listener() {
            @Override public void onEvent(String id, String json) { got.add(id); }
            @Override public void onGap(long from, long to) { gaps.add(from); }
        }, stall, LiveStream.MAX_LATE_MS, LiveStream.PROGRESS_MS);
        stream.start();
        return stream;
    }

    private static void await(BooleanSupplier ok) throws Exception {
        long end = System.currentTimeMillis() + 15_000;
        while (!ok.getAsBoolean()) {
            assertTrue(System.currentTimeMillis() < end, "timed out");
            Thread.sleep(20);
        }
    }

    @AfterEach
    void stop() {
        if (stream != null) stream.close();
        if (server != null) server.stop(0);
    }

    @Test
    void resumesFromTheLastEventAfterTheServerClosesTheConnection() throws Exception {
        open(serve(200, (n, out) -> {
            event(out, n);
            if (n >= 2) Thread.sleep(10_000);
        }), null, 0, 25_000);
        await(() -> got.size() == 2);
        assertEquals(List.of("-", "id1"), resumeIds);
        assertEquals(List.of("id1", "id2"), got);
        assertTrue(gaps.isEmpty());
        assertEquals(LiveStream.State.LIVE, stream.state());
    }

    @Test
    void aSilentConnectionIsDroppedAndResumed() throws Exception {
        open(serve(200, (n, out) -> {
            event(out, n);
            Thread.sleep(10_000);
        }), null, 0, 600);
        await(() -> got.size() >= 2);
        assertEquals("id1", resumeIds.get(1));
        assertTrue(stream.stats().faultReconnects() >= 1);
    }

    @Test
    void retriesAfterAnErrorResponse() throws Exception {
        open(serve(503, (n, out) -> {
            event(out, n);
            Thread.sleep(10_000);
        }), null, 0, 25_000);
        await(() -> got.size() == 1);
        assertEquals(2, resumeIds.size());
    }

    @Test
    void aLongAbsenceStartsAtNowAndReportsTheGap() throws Exception {
        long away = System.currentTimeMillis() - LiveStream.MAX_RESUME_MS - 60_000;
        open(serve(200, (n, out) -> {
            event(out, n);
            Thread.sleep(10_000);
        }), "old", away, 25_000);
        await(() -> got.size() == 1);
        assertEquals(List.of("-"), resumeIds);
        assertEquals(List.of(away), gaps);
    }

    @Test
    void aShortAbsenceResumesWithTheSavedPosition() throws Exception {
        open(serve(200, (n, out) -> {
            event(out, n);
            Thread.sleep(10_000);
        }), "saved", System.currentTimeMillis() - 60_000, 25_000);
        await(() -> got.size() == 1);
        assertEquals(List.of("saved"), resumeIds);
        assertTrue(gaps.isEmpty());
    }

    private record Arrival(long published, long received) {
        long late() { return received - published; }
    }
    private record Gap(long from, long to, long lastBefore) {}
    private final List<Arrival> arrivals = new CopyOnWriteArrayList<>();
    private final List<Gap> skipped = new CopyOnWriteArrayList<>();

    private LiveStream open(SlowFeed feed, String lastId, long lastMs) { return open(feed, lastId, lastMs, 300); }

    /** Late means more than 1 s here instead of 5 minutes, and progress is judged several times a second. */
    private LiveStream open(SlowFeed feed, String lastId, long lastMs, long progressMs) {
        stream = new LiveStream(feed.uri, lastId, lastMs, new LiveStream.Listener() {
            @Override public void onEvent(String id, String json) {
                arrivals.add(new Arrival(SlowFeed.published(json), System.currentTimeMillis()));
            }
            @Override public void onGap(long from, long to) {
                skipped.add(new Gap(from, to, arrivals.isEmpty() ? 0 : arrivals.get(arrivals.size() - 1).published()));
            }
        }, 25_000, 1_000, progressMs);
        stream.start();
        return stream;
    }

    @Test
    void aConnectionSlowerThanTheFeedStaysCloseToNowAndReportsEveryGap() throws Exception {
        try (SlowFeed feed = new SlowFeed(1, 20, 80, 0)) {
            long t0 = System.currentTimeMillis();
            open(feed, null, 0);
            await(() -> stream.stats().skips() >= 3 && skipped.size() >= 3);
            stream.close();
            long ran = System.currentTimeMillis() - t0;
            long worst = arrivals.stream().mapToLong(Arrival::late).max().orElseThrow();
            assertTrue(worst > 1_000, "the link was not slow: " + worst);
            assertTrue(worst < 2_200, "delay not bounded: " + worst + " ms");
            assertTrue(ran * 3 / 4 > 2_800, "too short to tell bounded from growing: " + ran);
            for (Gap g : skipped) {
                assertTrue(Math.abs(g.from() - g.lastBefore()) <= 1, "gap must start at the last edit read: " + g);
                Arrival next = arrivals.stream().filter(a -> a.received() >= g.to()).findFirst().orElse(null);
                if (next != null) assertTrue(Math.abs(next.published() - g.to()) < 400, "not at now: " + next + g);
            }
            assertEquals(0, stream.stats().faultReconnects());
            assertTrue(feed.resumeIds.stream().allMatch("-"::equals));
        }
    }

    @Test
    void aBacklogThatIsBeingWorkedOffIsReadToTheEnd() throws Exception {
        try (SlowFeed feed = new SlowFeed(2, 100, 2, 0)) {      // many times as fast as both topics together
            long away = System.currentTimeMillis() - 30_000;
            open(feed, SlowFeed.idAt(2, away), away, 1_000);
            await(() -> arrivals.size() > 600 && arrivals.get(arrivals.size() - 1).late() < 300);
            Thread.sleep(1_500);
            long first = arrivals.get(0).received();
            assertTrue(arrivals.stream().anyMatch(a -> a.received() > first + 1_000 && a.late() > 1_000), "never judged");
            assertEquals(0, stream.stats().skips());
            assertTrue(skipped.isEmpty());
            long expected = (arrivals.get(arrivals.size() - 1).published() - away) / 100 * 2;
            assertTrue(Math.abs(arrivals.size() - expected) <= 4, arrivals.size() + " of " + expected);
        }
    }

    @Test
    void aTopicStillWaitingToBeReplayedCountsAsLate() throws Exception {
        // Fast enough for the first topic only: its events look current while the second is never read.
        try (SlowFeed feed = new SlowFeed(2, 20, 19, 0)) {
            long away = System.currentTimeMillis() - 900;
            open(feed, SlowFeed.idAt(2, away), away);
            await(() -> !skipped.isEmpty());
            assertTrue(Math.abs(skipped.get(0).from() - away) <= 20, "must cover the unread topic: " + skipped);
        }
    }

    @Test
    void aFeedThatIsItselfLateIsNotSkippedAgainAndAgain() throws Exception {
        try (SlowFeed feed = new SlowFeed(1, 20, 1, 3_000)) {   // or a local clock that is three seconds fast
            long away = System.currentTimeMillis() - 3_000;
            open(feed, SlowFeed.idAt(1, away), away);
            await(() -> stream.stats().skips() == 1);
            Thread.sleep(2_500);
            assertEquals(1, stream.stats().skips());
        }
    }
}
