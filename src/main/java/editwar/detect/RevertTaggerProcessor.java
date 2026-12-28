package editwar.detect;

import editwar.model.RevEvent;
import editwar.model.RevertEvent;
import org.apache.kafka.streams.KeyValue;
import org.apache.kafka.streams.processor.PunctuationType;
import org.apache.kafka.streams.processor.api.Processor;
import org.apache.kafka.streams.processor.api.ProcessorContext;
import org.apache.kafka.streams.processor.api.Record;
import org.apache.kafka.streams.state.KeyValueIterator;
import org.apache.kafka.streams.state.KeyValueStore;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/** Stage 1: per-page revision history in a state store; emits a RevertEvent per (revert, reverted user). */
public class RevertTaggerProcessor implements Processor<String, RevEvent, String, RevertEvent> {
    public static final String STORE = "page-history";

    private final long maxAgeMs;
    private ProcessorContext<String, RevertEvent> ctx;
    private KeyValueStore<String, PageHistory> store;
    private long streamTime;

    public RevertTaggerProcessor(Duration maxAge) {
        this.maxAgeMs = maxAge.toMillis();
    }

    @Override
    public void init(ProcessorContext<String, RevertEvent> context) {
        this.ctx = context;
        this.store = context.getStateStore(STORE);
        if (maxAgeMs > 0) {
            // Purge pages and revisions older than maxAge using stream time; scale cadence for short windows.
            long intervalMs = Math.max(1_000L, Math.min(Duration.ofMinutes(30).toMillis(), maxAgeMs / 2));
            context.schedule(Duration.ofMillis(intervalMs), PunctuationType.STREAM_TIME, this::sweep);
        }
    }

    @Override
    public void process(Record<String, RevEvent> rec) {
        RevEvent e = rec.value();
        if (e == null) return;
        streamTime = Math.max(streamTime, rec.timestamp());
        String key = e.pageKey();
        PageHistory h = store.get(key);
        if (h == null) h = new PageHistory();
        List<RevertEvent> out = h.apply(e, System.currentTimeMillis());
        store.put(key, h);
        for (RevertEvent r : out) {
            ctx.forward(new Record<>(key, r, r.ts()));
        }
    }

    private void sweep(long now) {
        List<String> dead = new ArrayList<>();
        List<KeyValue<String, PageHistory>> trimmed = new ArrayList<>();
        try (KeyValueIterator<String, PageHistory> it = store.all()) {
            while (it.hasNext()) {
                KeyValue<String, PageHistory> kv = it.next();
                PageHistory h = kv.value;
                if (h == null || h.lastTs < now - maxAgeMs) {
                    dead.add(kv.key);
                    continue;
                }
                int before = h.revs.size();
                if (h.expire(now, maxAgeMs)) {
                    dead.add(kv.key);
                } else if (h.revs.size() != before) {
                    trimmed.add(KeyValue.pair(kv.key, h));
                }
            }
        }
        for (KeyValue<String, PageHistory> kv : trimmed) store.put(kv.key, kv.value);
        for (String k : dead) store.delete(k);
    }
}
