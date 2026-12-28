package editwar.detect;

import editwar.model.Alert;
import org.apache.kafka.streams.KeyValue;
import org.apache.kafka.streams.processor.PunctuationType;
import org.apache.kafka.streams.processor.api.Processor;
import org.apache.kafka.streams.processor.api.ProcessorContext;
import org.apache.kafka.streams.processor.api.Record;
import org.apache.kafka.streams.state.KeyValueIterator;
import org.apache.kafka.streams.state.KeyValueStore;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

/**
 * Sliding windows re-emit an aggregate for every window a revert falls into; this turns those into
 * one alert per war "episode", re-emitted (same alertId, higher version) only when the count grows.
 * An episode ends when a qualifying window no longer overlaps the previous episode's reverts.
 *
 * <p>Stream-time TTL cleanup removes dedup entries only after {@code lastRevertTs + window + grace}
 * (or any larger configured TTL) has elapsed, so active or within-grace windows are never dropped
 * or re-issued as duplicate episodes.
 */
public class AlertDeduper implements Processor<String, Alert, String, Alert> {
    public static final String STORE = "alert-dedup";

    public static class State {
        public String alertId;
        public long episodeStart;
        public long lastRevertTs;
        public int maxCount;
        public long expiresAt;
    }

    private final long pairTtlMs;
    private final long rrTtlMs;
    private ProcessorContext<String, Alert> ctx;
    private KeyValueStore<String, State> store;

    public AlertDeduper(Duration pairTtl, Duration rrTtl) {
        this.pairTtlMs = Math.max(0L, pairTtl.toMillis());
        this.rrTtlMs = Math.max(0L, rrTtl.toMillis());
    }

    @Override
    public void init(ProcessorContext<String, Alert> context) {
        ctx = context;
        store = context.getStateStore(STORE);
        long minTtl = Math.min(pairTtlMs, rrTtlMs);
        if (minTtl > 0) {
            long intervalMs = Math.max(1_000L, Math.min(Duration.ofMinutes(30).toMillis(), minTtl / 2));
            context.schedule(Duration.ofMillis(intervalMs), PunctuationType.STREAM_TIME, this::sweep);
        }
    }

    @Override
    public void process(Record<String, Alert> rec) {
        Alert a = rec.value();
        if (a == null) return;
        State s = store.get(rec.key());
        boolean emit;
        if (s == null || a.firstRevertTs() > s.lastRevertTs) {
            s = new State();
            s.episodeStart = a.firstRevertTs();
            s.alertId = id(rec.key() + "|" + s.episodeStart);
            s.maxCount = a.revertCount();
            s.lastRevertTs = a.lastRevertTs();
            emit = true;
        } else {
            emit = a.revertCount() > s.maxCount;
            s.maxCount = Math.max(s.maxCount, a.revertCount());
            s.lastRevertTs = Math.max(s.lastRevertTs, a.lastRevertTs());
        }
        s.expiresAt = s.lastRevertTs + ttlForKey(rec.key());
        store.put(rec.key(), s);
        if (emit) {
            Alert out = new Alert(s.alertId, a.revertCount(), a.rule(), a.wiki(), a.domain(), a.pageId(), a.title(),
                    a.ns(), a.users(), a.revertCount(), a.aToB(), a.bToA(), a.windowStart(), a.windowEnd(),
                    a.firstRevertTs(), a.lastRevertTs(), a.triggerRevId(), a.triggerTs(), a.triggerIngestMs(),
                    System.currentTimeMillis(), a.involvesAnon(), a.methods(), a.revIds(), a.pageUrl());
            ctx.forward(new Record<>(s.alertId, out, rec.timestamp()));
        }
    }

    private long ttlForKey(String key) {
        return key != null && key.startsWith(Alert.THREE_REVERT + "|") ? rrTtlMs : pairTtlMs;
    }

    private void sweep(long now) {
        List<String> dead = new ArrayList<>();
        try (KeyValueIterator<String, State> it = store.all()) {
            while (it.hasNext()) {
                KeyValue<String, State> kv = it.next();
                State s = kv.value;
                if (s == null) {
                    dead.add(kv.key);
                    continue;
                }
                long exp = s.expiresAt > 0 ? s.expiresAt : s.lastRevertTs + ttlForKey(kv.key);
                if (exp < now) dead.add(kv.key);
            }
        }
        for (String k : dead) store.delete(k);
    }

    static String id(String s) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-1").digest(s.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(d, 0, 8);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
