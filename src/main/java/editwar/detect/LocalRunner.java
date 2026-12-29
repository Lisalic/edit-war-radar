package editwar.detect;

import com.fasterxml.jackson.databind.JsonNode;
import editwar.Json;
import editwar.ingest.StreamFiles;
import editwar.model.Alert;
import editwar.model.RevertEvent;
import org.apache.kafka.common.serialization.Serdes;
import org.apache.kafka.common.serialization.StringSerializer;
import org.apache.kafka.streams.KeyValue;
import org.apache.kafka.streams.StreamsConfig;
import org.apache.kafka.streams.TestInputTopic;
import org.apache.kafka.streams.TestOutputTopic;
import org.apache.kafka.streams.TopologyTestDriver;
import org.apache.kafka.streams.kstream.Windowed;
import org.apache.kafka.streams.state.KeyValueStore;
import org.apache.kafka.streams.state.ValueAndTimestamp;
import org.apache.kafka.streams.state.WindowStore;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.function.Consumer;

/**
 * Runs the real Kafka Streams topology in-process (TopologyTestDriver, no broker) over recorded
 * stream files, synthetic events or the live feed. The desktop app, replay and the tests all use it.
 */
public final class LocalRunner implements AutoCloseable {
    public static final class Stats {
        public long linesRead;
        public long revisionEvents;
        public long reverts;
        public long alertsEmitted;
        public long alertEpisodes;
        public long elapsedNanos;
        public long firstEventTs = Long.MAX_VALUE;
        public long lastEventTs;

        public double eventsPerSec() {
            return linesRead / (elapsedNanos / 1e9);
        }

        public double revisionEventsPerSec() {
            return revisionEvents / (elapsedNanos / 1e9);
        }

        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("lines_read", linesRead);
            m.put("revision_events", revisionEvents);
            m.put("reverts", reverts);
            m.put("alert_records", alertsEmitted);
            m.put("alert_episodes", alertEpisodes);
            m.put("elapsed_s", elapsedNanos / 1e9);
            m.put("all_events_per_s", Math.round(eventsPerSec()));
            m.put("revision_events_per_s", Math.round(revisionEventsPerSec()));
            if (lastEventTs > 0) {
                m.put("event_time_from", Instant.ofEpochMilli(firstEventTs).toString());
                m.put("event_time_to", Instant.ofEpochMilli(lastEventTs).toString());
            }
            return m;
        }
    }

    private static final String RESTORE_TOPIC = "wiki.reverts-restore";

    private final DetectorConfig cfg;
    private final TestInputTopic<String, RevertEvent> restoreIn;
    /** Repartition topics: already forwarded internally, but the driver keeps a copy until it is read. */
    private final Map<String, TestOutputTopic<byte[], byte[]>> internalOut = new LinkedHashMap<>();
    private final TopologyTestDriver driver;
    private final TestInputTopic<String, String> revIn;
    private final TestInputTopic<String, String> tagsIn;
    private final TestOutputTopic<String, Alert> alertsOut;
    private final TestOutputTopic<String, RevertEvent> revertsOut;
    private final Path stateDir;
    public final Stats stats = new Stats();
    // Access-ordered so bounded retention evicts the least-recently-updated alert episode first.
    private final LinkedHashMap<String, Alert> latestAlerts = new LinkedHashMap<>(16, 0.75f, true);
    private final List<RevertEvent> revertLog = new ArrayList<>();
    private boolean keepReverts;
    private int maxRetainedAlerts;
    private Consumer<RevertEvent> revertSink;
    private Consumer<Alert> alertSink;
    private Consumer<Alert> alertEvictSink;

    public LocalRunner(DetectorConfig cfg) throws IOException {
        this.cfg = cfg.withInMemoryStores(true);
        stateDir = Files.createTempDirectory("editwar-local");
        Properties p = new Properties();
        p.put(StreamsConfig.APPLICATION_ID_CONFIG, "editwar-local");
        p.put(StreamsConfig.BOOTSTRAP_SERVERS_CONFIG, "dummy:9092");
        p.put(StreamsConfig.STATE_DIR_CONFIG, stateDir.toString());
        p.put(StreamsConfig.STATESTORE_CACHE_MAX_BYTES_CONFIG, 0);
        p.put(StreamsConfig.PROCESSING_EXCEPTION_HANDLER_GLOBAL_ENABLED_CONFIG, true);
        driver = new TopologyTestDriver(EditWarTopology.build(this.cfg, RESTORE_TOPIC), p);
        StringSerializer ss = new StringSerializer();
        revIn = driver.createInputTopic(this.cfg.revTopic(), ss, ss);
        tagsIn = driver.createInputTopic(this.cfg.tagsTopic(), ss, ss);
        restoreIn = driver.createInputTopic(RESTORE_TOPIC, ss, EditWarTopology.REVERT.serializer());
        alertsOut = driver.createOutputTopic(this.cfg.alertsTopic(), Serdes.String().deserializer(),
                EditWarTopology.ALERT.deserializer());
        revertsOut = driver.createOutputTopic(this.cfg.revertsTopic(), Serdes.String().deserializer(),
                EditWarTopology.REVERT.deserializer());
    }

    public LocalRunner keepReverts(boolean b) {
        keepReverts = b;
        return this;
    }

    public LocalRunner onRevert(Consumer<RevertEvent> sink) {
        this.revertSink = sink;
        return this;
    }

    public LocalRunner onAlert(Consumer<Alert> sink) {
        this.alertSink = sink;
        return this;
    }

    public LocalRunner maxRetainedAlerts(int max, Consumer<Alert> onEvict) {
        if (max < 0) throw new IllegalArgumentException("maxRetainedAlerts must be >= 0");
        this.maxRetainedAlerts = max;
        this.alertEvictSink = onEvict;
        return this;
    }

    public <V> KeyValueStore<String, V> keyValueStore(String name) {
        return driver.getKeyValueStore(name);
    }

    /** Feed one raw event (as recorded). Non-revision events are counted and skipped. */
    public void feed(long ingestMs, String json) {
        stats.linesRead++;
        JsonNode n = Json.tree(json);
        EventParser.Route r = EventParser.route(n);
        if (r == null) return;
        stats.revisionEvents++;
        stats.firstEventTs = Math.min(stats.firstEventTs, r.ts());
        stats.lastEventTs = Math.max(stats.lastEventTs, r.ts());
        String v = ingestMs > 0 ? EventParser.withIngestMs(json, ingestMs) : json;
        (r.tagChange() ? tagsIn : revIn).pipeInput(r.key(), v, r.ts());
        if ((stats.revisionEvents & 1023) == 0) drain();
    }

    /** Feeds an already identified revert straight into the window rules (restart / settings change). */
    public void restoreRevert(RevertEvent r) {
        restoreIn.pipeInput(r.pageKey(), r, r.ts());
        drain();
    }

    /** Takes everything the window rules have counted for one page out again. */
    public void forgetReverts(String pageKey) {
        for (String name : List.of(EditWarTopology.PAIR_WINDOWS, EditWarTopology.REVERTER_WINDOWS)) {
            WindowStore<String, ValueAndTimestamp<WindowAgg>> windows = driver.getTimestampedWindowStore(name);
            List<Windowed<String>> old = new ArrayList<>();
            try (var all = windows.all()) {
                all.forEachRemaining(e -> {
                    if (e.key.key().startsWith(pageKey + "|")) old.add(e.key);
                });
            }
            for (Windowed<String> w : old) windows.put(w.key(), null, w.window().start());
        }
        KeyValueStore<String, AlertDeduper.State> episodes = driver.getKeyValueStore(AlertDeduper.STORE);
        List<String> old = new ArrayList<>();
        try (var all = episodes.all()) {
            all.forEachRemaining(e -> {
                if (e.key.substring(e.key.indexOf('|') + 1).startsWith(pageKey + "|")) old.add(e.key);
            });
        }
        old.forEach(episodes::delete);
    }

    public Stats run(Iterator<StreamFiles.Line> lines, long limit) {
        long t0 = System.nanoTime();
        while (lines.hasNext() && (limit <= 0 || stats.linesRead < limit)) {
            StreamFiles.Line l = lines.next();
            feed(l.ingestMs(), l.json());
        }
        drain();
        stats.elapsedNanos += System.nanoTime() - t0;
        return stats;
    }

    public void drain() {
        for (String topic : driver.producedTopicNames()) {
            if (topic.equals(cfg.alertsTopic()) || topic.equals(cfg.revertsTopic())) continue;
            TestOutputTopic<byte[], byte[]> t = internalOut.computeIfAbsent(topic, k -> driver.createOutputTopic(
                    k, Serdes.ByteArray().deserializer(), Serdes.ByteArray().deserializer()));
            if (!t.isEmpty()) t.readRecordsToList();
        }
        for (KeyValue<String, RevertEvent> kv : revertsOut.readKeyValuesToList()) {
            stats.reverts++;
            if (revertSink != null) revertSink.accept(kv.value);
            if (keepReverts) revertLog.add(kv.value);
        }
        for (KeyValue<String, Alert> kv : alertsOut.readKeyValuesToList()) {
            stats.alertsEmitted++;
            Alert next = kv.value;
            if (alertSink != null) alertSink.accept(next);
            boolean existed = latestAlerts.containsKey(next.alertId());
            latestAlerts.merge(next.alertId(), next, Alert::newer);
            if (!existed) stats.alertEpisodes++;
            if (maxRetainedAlerts > 0 && latestAlerts.size() > maxRetainedAlerts) {
                Alert evicted = latestAlerts.pollFirstEntry().getValue();
                if (alertEvictSink != null) alertEvictSink.accept(evicted);
            }
        }
    }

    public List<Alert> alerts() {
        drain();
        return new ArrayList<>(latestAlerts.values());
    }

    public List<RevertEvent> reverts() {
        drain();
        return revertLog;
    }

    @Override
    public void close() {
        driver.close();
        try (var s = Files.walk(stateDir)) {
            s.sorted(Comparator.reverseOrder()).forEach(f -> f.toFile().delete());
        } catch (IOException ignored) {
            // a temporary folder; the system clears what is left
        }
    }
}
