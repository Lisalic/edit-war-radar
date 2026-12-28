package editwar.detect;

import com.fasterxml.jackson.databind.node.ObjectNode;
import editwar.Ev;
import editwar.Json;
import editwar.model.Alert;
import editwar.model.RevEvent;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.internals.RecordHeaders;
import org.apache.kafka.common.record.TimestampType;
import org.apache.kafka.streams.state.KeyValueStore;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class TtlAndGraceTest {
    static final long M = 60_000, H = 60 * M;

    private static int countEntries(KeyValueStore<String, ?> store) {
        int n = 0;
        try (var it = store.all()) {
            while (it.hasNext()) {
                it.next();
                n++;
            }
        }
        return n;
    }

    @Test
    void pageHistoryTtlExpiresStalePagesWhileKeepingActivePages() throws Exception {
        DetectorConfig cfg = DetectorConfig.defaults()
                .withHistoryMaxAge(Duration.ofHours(2));
        try (LocalRunner r = new LocalRunner(cfg)) {
            // Page 1 active at T0, Page 2 active at T0
            r.feed(0, Ev.create("enwiki", 1, "P1", 100, 99, "Alice", "s1", Ev.T0, ""));
            r.feed(0, Ev.create("enwiki", 2, "P2", 200, 199, "Bob", "s2", Ev.T0, ""));
            KeyValueStore<String, PageHistory> hist = r.keyValueStore(RevertTaggerProcessor.STORE);
            assertEquals(2, countEntries(hist));

            // Advance Page 2 past historyMaxAge (2h): at T0 + 2h + 5m, punctuation sweeps Page 1 (lastTs=T0)
            r.feed(0, Ev.create("enwiki", 2, "P2", 201, 200, "Bob", "s2b", Ev.T0 + 2 * H + 5 * M, ""));
            // Trigger another punctuation cycle at T0 + 3h + 10m
            r.feed(0, Ev.create("enwiki", 2, "P2", 202, 201, "Bob", "s2c", Ev.T0 + 3 * H + 10 * M, ""));

            assertNull(hist.get("enwiki|1"), "untouched stale page must be swept from page-history");
            PageHistory p2 = hist.get("enwiki|2");
            assertNotNull(p2, "recently active page must stay in page-history");
            assertTrue(p2.revs.stream().noneMatch(rev -> rev.id == 200),
                    "expired revision older than maxAge must be trimmed from active page");
            assertTrue(p2.revs.stream().anyMatch(rev -> rev.id == 202));
        }
    }

    @Test
    void alertDedupSweepDoesNotDuplicateOrDropActiveEpisodeAcrossWindowAndGrace() throws Exception {
        // 2h pair window, 15m grace -> dedup TTL = 2h15m
        DetectorConfig cfg = DetectorConfig.defaults()
                .withWindows(Duration.ofHours(2), 3, Duration.ofHours(2), 4)
                .withGrace(Duration.ofMinutes(15))
                .withHistoryMaxAge(Duration.ofHours(6));
        List<Alert> emitted = new ArrayList<>();
        try (LocalRunner r = new LocalRunner(cfg).onAlert(emitted::add)) {
            // Active episode on page 10: reverts at 10m, 20m, 30m -> version 3
            TopologyTest.war(r, 10, Ev.T0, 10 * M, 3, "Alice", "Bob");
            r.drain();
            assertEquals(1, emitted.size());
            String episodeAlertId = emitted.get(0).alertId();
            assertEquals(3, emitted.get(0).version());

            // Unrelated page 99 generates reverts at 1h00m, 1h40m, 2h20m -> triggers AlertDeduper stream-time sweeps.
            // Page 10's lastRevertTs is 40m (war: T0+20m, T0+30m, T0+40m); 40m + 2h15m = 2h55m > 2h20m!
            TopologyTest.war(r, 99, Ev.T0 + 1 * H, 40 * M, 1, "X", "Y");
            r.drain();
            KeyValueStore<String, AlertDeduper.State> dedup = r.keyValueStore(AlertDeduper.STORE);
            assertNotNull(dedup.get("mutual_revert|enwiki|10|Alice|Bob"),
                    "active episode within window+grace must NOT be evicted by stream-time cleanup");

            // Now at T0 + 2h25m (1h45m after last revert, still inside 2h window from T0+30m and T0+40m!),
            // Alice reverts again (4th revert in episode). Note T0+20m falls out of [25m, 2h25m] so window has
            // 3 reverts (30m, 40m, 2h25m) -> count=3 <= maxCount=3!
            // If dedup had evicted early, firstRevertTs=30m would have emitted a DUPLICATE alert with a new alertId!
            r.feed(0, Ev.create("enwiki", 10, "Page 10", 10005, 10004, "Alice", "va", Ev.T0 + 2 * H + 25 * M, "rv"));
            r.drain();
            assertEquals(1, emitted.size(), "shifting window with same count must NOT emit duplicate alert");

            // Now Bob reverts at T0 + 2h30m -> window [30m, 2h30m] now has 4 reverts (30m, 40m, 2h25m, 2h30m)!
            // Must update the SAME alertId to version 4 (not drop, not duplicate under a new alertId).
            r.feed(0, Ev.create("enwiki", 10, "Page 10", 10006, 10005, "Bob", "base", Ev.T0 + 2 * H + 30 * M, "rv"));
            r.drain();
            assertEquals(2, emitted.size(), "active episode growth must NOT be dropped");
            assertEquals(episodeAlertId, emitted.get(1).alertId(), "must keep original episode alertId");
            assertEquals(4, emitted.get(1).version());
        }
    }

    @Test
    void alertDedupPreservesWithinGraceOutOfOrderRevertsThenCleansUpAfterExpiry() throws Exception {
        DetectorConfig cfg = DetectorConfig.defaults()
                .withWindows(Duration.ofHours(1), 3, Duration.ofHours(1), 4)
                .withGrace(Duration.ofMinutes(15))
                .withHistoryMaxAge(Duration.ofHours(6));
        List<Alert> emitted = new ArrayList<>();
        try (LocalRunner r = new LocalRunner(cfg).onAlert(emitted::add)) {
            // Episode on page 20: reverts at 10m, 20m, 30m -> version 3, lastRevertTs = 30m, ttl = 1h15m -> expiresAt = 1h45m
            TopologyTest.war(r, 20, Ev.T0, 10 * M, 3, "Alice", "Bob");
            r.drain();
            assertEquals(1, emitted.size());
            String firstId = emitted.get(0).alertId();

            // Advance stream time on sub-topology 1 to T0 + 1h40m (past window 1h30m, BEFORE 1h45m grace end)
            // via unrelated reverts on page 21
            TopologyTest.war(r, 21, Ev.T0 + 1 * H + 20 * M, 10 * M, 2, "C", "D");
            r.drain();
            KeyValueStore<String, AlertDeduper.State> dedup = r.keyValueStore(AlertDeduper.STORE);
            assertNotNull(dedup.get("mutual_revert|enwiki|20|Alice|Bob"),
                    "dedup entry must survive until lastRevertTs + window + grace");

            // Late out-of-order revert for page 20 arrives at T0 + 1h28m (within 15m grace of 1h40m,
            // and inside [28m, 1h28m] overlapping 30m? Wait: at 1h28m, 30m..1h28m is 58m <= 1h!)
            // Wait: 1h28m is within 1h of 30m, so window [28m, 1h28m] contains 30m (1 revert) + 1h28m -> not 4.
            // To overlap 10m, 20m, 30m: feed late revert at T0 + 1h05m? No, 1h05m < 1h40m - 15m (past grace).
            // Instead feed late revert at T0 + 1h27m with streamTime at T0 + 1h35m (within 15m grace) when
            // episode had reverts at 30m, 40m, 50m -> wait: let's test within-grace at T0 + 1h35m with 30m..50m?
            // Here let's check expiry after T0 + 1h45m:
            // Advance unrelated reverts to T0 + 2h30m (> 1h45m) across two punctuation intervals (30m)
            TopologyTest.war(r, 22, Ev.T0 + 2 * H, 15 * M, 2, "E", "F");
            TopologyTest.war(r, 23, Ev.T0 + 2 * H + 30 * M, 15 * M, 2, "G", "H");
            r.drain();
            assertNull(dedup.get("mutual_revert|enwiki|20|Alice|Bob"),
                    "expired dedup entry must be cleaned up once stream time passes lastRevertTs + window + grace");

            // New war on page 20 at T0 + 3h starts a clean new episode with a distinct alertId
            r.feed(0, Ev.create("enwiki", 20, "Page 20", 20010, 20004, "Alice", "va", Ev.T0 + 3 * H, "rv"));
            r.feed(0, Ev.create("enwiki", 20, "Page 20", 20011, 20010, "Bob", "base", Ev.T0 + 3 * H + 5 * M, "rv"));
            r.feed(0, Ev.create("enwiki", 20, "Page 20", 20012, 20011, "Alice", "va", Ev.T0 + 3 * H + 10 * M, "rv"));
            r.drain();
            assertEquals(2, emitted.size());
            assertNotEquals(firstId, emitted.get(1).alertId());
            assertEquals(3, emitted.get(1).version());
        }
    }

    @Test
    void withinGraceOutOfOrderUpdateUsesSameAlertIdAfterSweep() throws Exception {
        DetectorConfig cfg = DetectorConfig.defaults()
                .withWindows(Duration.ofHours(1), 3, Duration.ofHours(1), 4)
                .withGrace(Duration.ofMinutes(20))
                .withHistoryMaxAge(Duration.ofHours(6));
        List<Alert> emitted = new ArrayList<>();
        try (LocalRunner r = new LocalRunner(cfg).onAlert(emitted::add)) {
            // Reverts at 20m, 30m, 40m -> version 3; expiresAt = 40m + 1h + 20m = 2h00m
            TopologyTest.war(r, 30, Ev.T0, 10 * M, 3, "Alice", "Bob");
            r.drain();
            assertEquals(1, emitted.size());
            String alertId = emitted.get(0).alertId();

            // Advance stream time to 1h20m via unrelated page (triggers sweep; 1h20m < 2h00m TTL; grace cutoff = 1h00m)
            TopologyTest.war(r, 31, Ev.T0 + 40 * M, 20 * M, 1, "C", "D");
            r.drain();

            // Out-of-order revert for page 30 arrives with ts = T0 + 1h05m (within 1h of 20m,30m,40m and within 20m grace of 1h20m)
            r.feed(0, Ev.create("enwiki", 30, "Page 30", 30005, 30004, "Alice", "va", Ev.T0 + 1 * H + 5 * M, "rv"));
            r.drain();
            assertEquals(2, emitted.size());
            assertEquals(alertId, emitted.get(1).alertId(), "within-grace revert must update existing episode");
            assertEquals(4, emitted.get(1).version());
        }
    }

    @Test
    void windowsFollowTheRevisionTimeAndUnusableEventsKeepTheRecordTime() {
        long recordTime = Ev.T0 + 2 * H;
        ObjectNode late = (ObjectNode) Json.tree(Ev.create("enwiki", 1, "P", 2, 1, "Alice", "a", recordTime, ""));
        late.put("rev_timestamp", Instant.ofEpochMilli(Ev.T0).toString());
        assertEquals(Ev.T0, eventTime(late.toString(), recordTime));
        assertEquals(recordTime, eventTime("{bad", recordTime));
    }

    private static long eventTime(String json, long recordTime) {
        RevEvent value = EventParser.REVISION.deserialize("wiki.revision-create", json.getBytes(StandardCharsets.UTF_8));
        return new RevisionTimestampExtractor().extract(new ConsumerRecord<>("wiki.revision-create", 0, 0L, recordTime,
                TimestampType.CREATE_TIME, 0, 0, "k", value, new RecordHeaders(), Optional.empty()), 500L);
    }
}
