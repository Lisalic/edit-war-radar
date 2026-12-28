package editwar.kafka;

import editwar.AtomicFiles;
import editwar.Json;
import editwar.detect.DetectorConfig;
import editwar.model.Alert;
import editwar.report.BoundedJsonlWriter;
import editwar.report.HtmlReport;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.KafkaConsumer;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Consumes {@code wiki.alerts} (and optionally {@code wiki.reverts}) into rotating JSONL files of limited size, with
 * {@code stats.json} and {@code report.html} beside them. Offsets are committed once a batch is on disk.
 */
public final class AlertSink {
    private static final Duration POLL = Duration.ofMillis(300);
    private static final long REPORT_EVERY_MS = 2_000;

    /** @param maxReportAlerts alert episodes kept in memory and shown in the report */
    public record Output(Path dir, long maxFileBytes, int maxFiles, int maxReportAlerts, boolean includeReverts) {
        public Output {
            maxReportAlerts = Math.max(1, maxReportAlerts);
        }
    }

    private final DetectorConfig cfg;
    private final Output output;
    private final Path alertsFile;
    /** Newest version of each episode, the least recently updated first. */
    private final Map<String, Alert> episodes = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Alert> eldest) { return size() > output.maxReportAlerts(); }
    };
    private long startedMs;
    // Written by the thread in run(), read by any.
    private volatile long alertRecords;
    private volatile long revertRecords;

    public AlertSink(DetectorConfig cfg, Output output) {
        this.cfg = cfg;
        this.output = output;
        alertsFile = output.dir().resolve("alerts.jsonl");
    }

    public long recordsConsumed() { return alertRecords + revertRecords; }

    /**
     * @param limit     stop after this time; zero for no limit
     * @param maxAlerts stop after this many alert records; 0 for no limit
     * @param idle      stop when nothing has arrived for this long; zero for no limit
     */
    public Map<String, Object> run(String bootstrap, String group, Duration limit, long maxAlerts, Duration idle,
                                   AtomicBoolean stop) throws IOException {
        Files.createDirectories(output.dir());
        loadEarlierAlerts();
        startedMs = System.currentTimeMillis();
        long lastRecordMs = startedMs;
        long nextReportMs = 0;
        boolean dirty = false;
        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(KafkaSupport.consumerProps(bootstrap, group));
             BoundedJsonlWriter alerts = writer(alertsFile);
             BoundedJsonlWriter reverts = output.includeReverts() ? writer(output.dir().resolve("reverts.jsonl")) : null) {
            consumer.subscribe(reverts == null ? List.of(cfg.alertsTopic()) : List.of(cfg.alertsTopic(), cfg.revertsTopic()));
            while (!stop.get() && (maxAlerts <= 0 || alertRecords < maxAlerts)) {
                long now = System.currentTimeMillis();
                if (!limit.isZero() && now - startedMs >= limit.toMillis()) break;
                if (!idle.isZero() && now - lastRecordMs >= idle.toMillis()) break;

                ConsumerRecords<String, String> batch = consumer.poll(POLL);
                if (!batch.isEmpty()) {
                    for (ConsumerRecord<String, String> rec : batch) write(rec, alerts, reverts);
                    alerts.flush();
                    if (reverts != null) reverts.flush();
                    consumer.commitSync();
                    lastRecordMs = System.currentTimeMillis();
                    dirty = true;
                }
                if (dirty && System.currentTimeMillis() >= nextReportMs) {
                    writeReport();
                    dirty = false;
                    nextReportMs = System.currentTimeMillis() + REPORT_EVERY_MS;
                }
            }
            writeReport();
        }
        return stats();
    }

    private BoundedJsonlWriter writer(Path file) throws IOException {
        return new BoundedJsonlWriter(file, output.maxFileBytes(), output.maxFiles());
    }

    private void write(ConsumerRecord<String, String> rec, BoundedJsonlWriter alerts, BoundedJsonlWriter reverts) {
        if (rec.value() == null) return;
        if (rec.topic().equals(cfg.alertsTopic())) {
            Alert alert = parse(rec.value());
            if (alert == null) return;
            alerts.writeValue(alert);
            keep(alert);
            alertRecords++;
        } else {
            reverts.writeLine(rec.value());
            revertRecords++;
        }
    }

    private void keep(Alert alert) { episodes.merge(alert.alertId(), alert, Alert::newer); }

    private Map<String, Object> stats() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("alert_records_consumed", alertRecords);
        m.put("revert_records_consumed", revertRecords);
        m.put("retained_alert_episodes", episodes.size());
        m.put("elapsed_s", (System.currentTimeMillis() - startedMs) / 1000.0);
        return m;
    }

    private void writeReport() throws IOException {
        Map<String, Object> stats = stats();
        AtomicFiles.write(output.dir().resolve("stats.json"), Json.write(stats) + "\n");
        List<Alert> alerts = new ArrayList<>(episodes.values());
        HtmlReport.write(output.dir().resolve("report.html"), stats, alerts, alerts.size(), output.maxReportAlerts(),
                "Broker-backed live sink report. Output JSONL files are size/count bounded; consumer offsets are committed per batch.");
    }

    /** The report of a restarted sink still shows the alerts written before. */
    private void loadEarlierAlerts() {
        if (!Files.exists(alertsFile)) return;
        try (BufferedReader reader = Files.newBufferedReader(alertsFile)) {
            for (String line; (line = reader.readLine()) != null; ) {
                Alert alert = parse(line);
                if (alert != null) keep(alert);
            }
        } catch (IOException e) {
            System.err.println("earlier alerts are missing from the report: " + e.getMessage());
        }
    }

    private static Alert parse(String json) {
        try {
            Alert alert = Json.read(json, Alert.class);
            return alert == null || alert.alertId() == null ? null : alert;
        } catch (UncheckedIOException e) {
            return null;
        }
    }
}
