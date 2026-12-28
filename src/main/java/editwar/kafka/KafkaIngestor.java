package editwar.kafka;

import editwar.Json;
import editwar.detect.DetectorConfig;
import editwar.detect.EventParser;
import editwar.ingest.LiveStream;
import editwar.ingest.StreamFiles;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.Producer;
import org.apache.kafka.clients.producer.ProducerRecord;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/** Sends recorded files or the live feed to the page-keyed Kafka topics the detector reads. */
public final class KafkaIngestor {
    private static final int CHECKPOINT_EVERY = 100;

    /**
     * Either recorded files or a live stream.
     *
     * @param endpoint   the live stream, or null to read {@code files}
     * @param checkpoint where a live run saves its position and resumes from; may be null
     * @param duration   stop after this time; zero for no limit
     * @param maxEvents  stop after this many events were sent; 0 for no limit
     */
    public record Source(URI endpoint, List<Path> files, Path checkpoint, Duration duration, long maxEvents) {
        public Source {
            if (endpoint == null && files.isEmpty()) throw new IllegalArgumentException("needs either --sse or --input FILE...");
            if (endpoint != null && !files.isEmpty()) throw new IllegalArgumentException("takes --sse or --input, not both");
        }

        private boolean full(long sent) { return maxEvents > 0 && sent >= maxEvents; }

        private long deadline() {
            return duration.isZero() ? Long.MAX_VALUE : System.currentTimeMillis() + duration.toMillis();
        }
    }

    public static final class Stats {
        // Written by the thread that reads the source; the live one has ended before anybody else looks.
        long linesRead;
        long revisions;
        long tagChanges;
        long skipped;
        String lastEventId;
        private long elapsedNanos;
        private final AtomicLong sendErrors = new AtomicLong();

        long sent() { return revisions + tagChanges; }

        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("lines_read", linesRead);
            m.put("events_sent", sent());
            m.put("rev_events_sent", revisions);
            m.put("tags_events_sent", tagChanges);
            m.put("skipped", skipped);
            m.put("ack_errors", sendErrors.get());
            m.put("elapsed_s", elapsedNanos / 1e9);
            if (lastEventId != null) m.put("last_event_id", lastEventId);
            return m;
        }
    }

    private final DetectorConfig cfg;

    public KafkaIngestor(DetectorConfig cfg) { this.cfg = cfg; }

    /** Sends the source until it ends, a limit is reached or {@code stop} is set, and waits for the broker. */
    public Stats ingest(String bootstrap, Source source, AtomicBoolean stop) throws Exception {
        try (Producer<String, String> producer = new KafkaProducer<>(
                KafkaSupport.producerProps(bootstrap, source.endpoint() == null ? "editwar-files" : "editwar-live"))) {
            return ingest(producer, source, stop);
        }
    }

    Stats ingest(Producer<String, String> producer, Source source, AtomicBoolean stop) throws Exception {
        Stats stats = new Stats();
        long started = System.nanoTime();
        if (source.endpoint() == null) sendFiles(producer, source, stop, stats);
        else sendLive(producer, source, stop, stats);
        producer.flush();
        stats.elapsedNanos = System.nanoTime() - started;
        if (stats.sendErrors.get() > 0) {
            throw new IllegalStateException("Kafka did not take " + stats.sendErrors.get() + " event(s)");
        }
        return stats;
    }

    private void sendFiles(Producer<String, String> producer, Source source, AtomicBoolean stop, Stats stats) throws IOException {
        long deadline = source.deadline();
        try (StreamFiles.Reader lines = StreamFiles.read(StreamFiles.expand(source.files()))) {
            while (!stop.get() && !source.full(stats.sent()) && System.currentTimeMillis() < deadline && lines.hasNext()) {
                StreamFiles.Line line = lines.next();
                send(producer, line.ingestMs(), line.json(), stats);
            }
        }
    }

    private void sendLive(Producer<String, String> producer, Source source, AtomicBoolean stop, Stats stats) throws Exception {
        SseCheckpoint before = SseCheckpoint.load(source.checkpoint());
        stats.lastEventId = before.lastEventId();
        CountDownLatch full = new CountDownLatch(1);
        // Wikimedia ends every connection after about 15 minutes; LiveStream reconnects and resumes.
        try (LiveStream stream = new LiveStream(source.endpoint(), before.lastEventId(), before.updatedAtMs(), new LiveStream.Listener() {
            @Override
            public void onEvent(String id, String json) {
                if (source.full(stats.sent())) return;
                boolean sent = send(producer, System.currentTimeMillis(), json, stats);
                if (id != null && !id.isBlank()) stats.lastEventId = id;
                if (sent && stats.sent() % CHECKPOINT_EVERY == 0) {
                    try {
                        checkpoint(producer, source, before, stats);
                    } catch (IOException e) {
                        throw new UncheckedIOException(e);
                    }
                }
                if (source.full(stats.sent())) full.countDown();
            }

            @Override
            public void onGap(long fromMs, long toMs) {
                System.err.println("stream gap of " + (toMs - fromMs) / 1000 + " s was not ingested");
            }
        })) {
            long deadline = source.deadline();
            stream.start();
            while (!stop.get() && System.currentTimeMillis() < deadline) {
                if (full.await(200, TimeUnit.MILLISECONDS)) break;
            }
        }
        checkpoint(producer, source, before, stats);
    }

    /** Only what the broker has acknowledged counts as done. */
    private static void checkpoint(Producer<String, String> producer, Source source, SseCheckpoint before, Stats stats)
            throws IOException {
        if (source.checkpoint() == null || stats.lastEventId == null) return;
        producer.flush();
        new SseCheckpoint(stats.lastEventId, before.eventsIngested() + stats.sent(), System.currentTimeMillis())
                .save(source.checkpoint());
    }

    private boolean send(Producer<String, String> producer, long ingestMs, String json, Stats stats) {
        stats.linesRead++;
        EventParser.Route route = EventParser.route(Json.tree(json));
        if (route == null) {
            stats.skipped++;
            return false;
        }
        long receivedMs = ingestMs > 0 ? ingestMs : System.currentTimeMillis();
        if (route.tagChange()) stats.tagChanges++;
        else stats.revisions++;
        producer.send(new ProducerRecord<>(route.tagChange() ? cfg.tagsTopic() : cfg.revTopic(), null,
                        route.ts() > 0 ? route.ts() : receivedMs, route.key(), EventParser.withIngestMs(json, receivedMs)),
                (meta, error) -> {
                    if (error != null) stats.sendErrors.incrementAndGet();
                });
        return true;
    }
}
