package editwar.detect;

import editwar.Json;
import editwar.model.Alert;
import editwar.model.RevEvent;
import editwar.model.RevertEvent;
import org.apache.kafka.common.serialization.Serde;
import org.apache.kafka.common.serialization.Serdes;
import org.apache.kafka.common.utils.Bytes;
import org.apache.kafka.streams.KeyValue;
import org.apache.kafka.streams.StreamsBuilder;
import org.apache.kafka.streams.Topology;
import org.apache.kafka.streams.kstream.Consumed;
import org.apache.kafka.streams.kstream.Grouped;
import org.apache.kafka.streams.kstream.KStream;
import org.apache.kafka.streams.kstream.Materialized;
import org.apache.kafka.streams.kstream.Produced;
import org.apache.kafka.streams.kstream.SlidingWindows;
import org.apache.kafka.streams.kstream.Windowed;
import org.apache.kafka.streams.state.KeyValueBytesStoreSupplier;
import org.apache.kafka.streams.state.KeyValueStore;
import org.apache.kafka.streams.state.StoreBuilder;
import org.apache.kafka.streams.state.Stores;
import org.apache.kafka.streams.state.WindowBytesStoreSupplier;
import org.apache.kafka.streams.state.WindowStore;

import java.time.Duration;

/**
 * revision-create ─┐
 *                  ├─ merge ─ parse ─ [page-history store] RevertTagger ─► wiki.reverts
 * revision-tags  ──┘                                          │
 *                         ┌──── re-key page|userA|userB ──────┤
 *                         │  SlidingWindows(pairWindow) agg   │  re-key page|reverter
 *                         │  filter both-ways & >= N          │  SlidingWindows(rrWindow) agg, filter >= 4
 *                         └──────────────► merge ─ AlertDeduper ─► wiki.alerts
 */
public final class EditWarTopology {
    static final String PAIR_WINDOWS = "pair-windows", REVERTER_WINDOWS = "rr-windows";
    public static final Serde<RevertEvent> REVERT = Json.serde(RevertEvent.class);
    private static final Serde<WindowAgg> AGG = Json.serde(WindowAgg.class);
    public static final Serde<Alert> ALERT = Json.serde(Alert.class);
    private static final Serde<PageHistory> HISTORY = Json.serde(PageHistory.class);
    private static final Serde<AlertDeduper.State> DEDUP = Json.serde(AlertDeduper.State.class);
    private static final Serde<String> S = Serdes.String();
    /** The input topics hold Wikimedia's own JSON; this side only ever reads them. */
    private static final Serde<RevEvent> RAW_REVISION = Serdes.serdeFrom((topic, revision) -> {
        throw new UnsupportedOperationException("raw events are written by the ingestor");
    }, EventParser.REVISION);

    private EditWarTopology() {}

    public static Topology build(DetectorConfig cfg) {
        return build(cfg, null);
    }

    /**
     * @param restoreTopic optional topic of already identified {@link RevertEvent}s that feed the window
     *                     rules directly, so an in-process runner can rebuild its windows after a restart.
     */
    public static Topology build(DetectorConfig cfg, String restoreTopic) {
        StreamsBuilder b = new StreamsBuilder();

        b.addStateStore(kvStore(RevertTaggerProcessor.STORE, HISTORY, cfg.inMemoryStores()));
        b.addStateStore(kvStore(AlertDeduper.STORE, DEDUP, cfg.inMemoryStores()));

        Consumed<String, RevEvent> revisions = Consumed.with(S, RAW_REVISION)
                .withTimestampExtractor(new RevisionTimestampExtractor());
        KStream<String, RevEvent> created = b.stream(cfg.revTopic(), revisions.withName("src-revision-create"));
        KStream<String, RevEvent> tagged = b.stream(cfg.tagsTopic(), revisions.withName("src-revision-tags"));

        KStream<String, RevertEvent> reverts = created.merge(tagged)
                .filter((k, v) -> v != null && v.user() != null)
                .process(() -> new RevertTaggerProcessor(cfg.historyMaxAge()), RevertTaggerProcessor.STORE);

        reverts.to(cfg.revertsTopic(), Produced.with(S, REVERT));

        KStream<String, RevertEvent> all = restoreTopic == null ? reverts : reverts.merge(
                b.stream(restoreTopic, Consumed.with(S, REVERT).withName("src-reverts-restore")));

        KStream<String, RevertEvent> human = all.filter((k, r) ->
                !cfg.excludeBots() || (!r.reverterBot() && !r.revertedBot()));

        KStream<String, Alert> pairAlerts = human
                .selectKey((k, r) -> r.pageKey() + "|" + r.firstOfPair() + "|" + r.secondOfPair())
                .groupByKey(Grouped.with("pair", S, REVERT))
                .windowedBy(SlidingWindows.ofTimeDifferenceAndGrace(cfg.pairWindow(), cfg.grace()))
                .aggregate(WindowAgg::new, (k, r, agg) -> agg.addPair(r),
                        windowAgg(PAIR_WINDOWS, cfg.pairWindow(), cfg))
                .toStream()
                .filter((wk, agg) -> agg != null && agg.isMutualWar(cfg.pairMinReverts()))
                .map((wk, agg) -> alert(Alert.MUTUAL_REVERT, wk, agg));

        KStream<String, Alert> rrAlerts = human
                .selectKey((k, r) -> r.pageKey() + "|" + r.reverter())
                .groupByKey(Grouped.with("reverter", S, REVERT))
                .windowedBy(SlidingWindows.ofTimeDifferenceAndGrace(cfg.rrWindow(), cfg.grace()))
                .aggregate(WindowAgg::new, (k, r, agg) -> agg.addReverter(r),
                        windowAgg(REVERTER_WINDOWS, cfg.rrWindow(), cfg))
                .toStream()
                .filter((wk, agg) -> agg != null && agg.count >= cfg.rrMinReverts())
                .map((wk, agg) -> alert(Alert.THREE_REVERT, wk, agg));

        pairAlerts.merge(rrAlerts)
                .process(() -> new AlertDeduper(cfg.pairDedupTtl(), cfg.rrDedupTtl()), AlertDeduper.STORE)
                .to(cfg.alertsTopic(), Produced.with(S, ALERT));

        return b.build();
    }

    private static KeyValue<String, Alert> alert(String rule, Windowed<String> key, WindowAgg agg) {
        return KeyValue.pair(rule + "|" + key.key(), agg.toAlert(rule, key.window()));
    }

    private static <V> StoreBuilder<KeyValueStore<String, V>> kvStore(String name, Serde<V> serde, boolean mem) {
        KeyValueBytesStoreSupplier sup = mem ? Stores.inMemoryKeyValueStore(name) : Stores.persistentKeyValueStore(name);
        StoreBuilder<KeyValueStore<String, V>> store = Stores.keyValueStoreBuilder(sup, S, serde).withCachingDisabled();
        return mem ? store.withLoggingDisabled() : store;
    }

    private static Materialized<String, WindowAgg, WindowStore<Bytes, byte[]>> windowAgg(
            String name, Duration window, DetectorConfig cfg) {
        Materialized<String, WindowAgg, WindowStore<Bytes, byte[]>> m =
                Materialized.<String, WindowAgg>as(windowStore(name, window, cfg))
                        .withKeySerde(S).withValueSerde(AGG).withCachingDisabled();
        // In-process stores have no broker to log to; the changelog would only pile up in memory.
        return cfg.inMemoryStores() ? m.withLoggingDisabled() : m;
    }

    private static WindowBytesStoreSupplier windowStore(String name, Duration window, DetectorConfig cfg) {
        Duration retention = window.plus(cfg.grace()).plus(window); // sliding windows need >= window+grace
        return cfg.inMemoryStores()
                ? Stores.inMemoryWindowStore(name, retention, window, false)
                : Stores.persistentTimestampedWindowStore(name, retention, window, false);
    }
}
