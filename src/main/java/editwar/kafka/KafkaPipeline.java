package editwar.kafka;

import editwar.detect.DetectorConfig;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The whole broker-backed application in one process: topics, a persistent {@link LiveDetector}, an
 * {@link AlertSink}, and a {@link KafkaIngestor} that feeds them until its source ends.
 *
 * @param drainIdle once everything sent has been processed, wait this long for stragglers
 */
public record KafkaPipeline(DetectorConfig detector, KafkaSupport.Cluster cluster, LiveDetector.Options streams,
                            String sinkGroup, KafkaIngestor.Source source, AlertSink.Output output, Duration drainIdle) {
    private static final Duration STARTUP = Duration.ofSeconds(45);
    private static final Duration STALLED = Duration.ofSeconds(60);
    private static final long DRAIN_CHECK_MS = 250;

    /** Runs until the source ends or the process is asked to stop; returns a summary for the command line. */
    public Map<String, Object> run() throws Exception {
        KafkaSupport.ensureTopics(cluster, detector);
        AtomicBoolean stop = new AtomicBoolean();
        Runtime.getRuntime().addShutdownHook(new Thread(() -> stop.set(true), "editwar-shutdown"));

        try (LiveDetector running = new LiveDetector(detector, cluster, streams)) {
            running.startAndWait(STARTUP);
            AlertSink sink = new AlertSink(detector, output);
            CompletableFuture<Map<String, Object>> sinkResult = CompletableFuture.supplyAsync(() -> {
                try {
                    return sink.run(cluster.bootstrap(), sinkGroup, Duration.ZERO, 0, Duration.ZERO, stop);
                } catch (Exception e) {
                    throw new CompletionException(e);
                }
            }, task -> new Thread(task, "editwar-alert-sink").start());

            KafkaIngestor.Stats ingested;
            try {
                ingested = new KafkaIngestor(detector).ingest(cluster.bootstrap(), source, stop);
                drain(running, sink, stop);
            } finally {
                stop.set(true);
            }
            Map<String, Object> consumed = sinkResult.get(10, TimeUnit.SECONDS);
            running.throwIfFailed();

            Map<String, Object> summary = new LinkedHashMap<>();
            summary.put("bootstrap_servers", cluster.bootstrap());
            summary.put("app_id", streams.appId());
            summary.put("group_id", sinkGroup);
            summary.put("state_dir", streams.stateDir().toString());
            summary.put("out_dir", output.dir().toString());
            summary.put("ingest", ingested.toMap());
            summary.put("sink", consumed);
            return summary;
        }
    }

    /** Lets the detector and the sink finish what is still on its way, however long they need while they get on with it. */
    private void drain(LiveDetector running, AlertSink sink, AtomicBoolean stop) throws InterruptedException {
        List<String> results = output.includeReverts() ? List.of(detector.alertsTopic(), detector.revertsTopic())
                : List.of(detector.alertsTopic());
        try (Backlog backlog = new Backlog(cluster.bootstrap(), streams.appId(),
                List.of(detector.revTopic(), detector.tagsTopic()), sinkGroup, results)) {
            long left = -1, consumed = -1, changedMs = 0;
            while (!stop.get() && !running.failed()) {
                long leftNow = backlog.records(), consumedNow = sink.recordsConsumed();
                if (leftNow != left || consumedNow != consumed) changedMs = System.currentTimeMillis();
                left = leftNow;
                consumed = consumedNow;
                long quietMs = System.currentTimeMillis() - changedMs;
                if (left == 0 && quietMs >= drainIdle.toMillis()) return;
                if (quietMs >= STALLED.toMillis()) {
                    System.err.println("stopping with " + left + " records unprocessed: no progress for " + STALLED.toSeconds() + " s");
                    return;
                }
                Thread.sleep(DRAIN_CHECK_MS);
            }
        }
    }
}
