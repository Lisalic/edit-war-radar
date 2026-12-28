package editwar;

import editwar.detect.DetectorConfig;
import editwar.detect.LocalRunner;
import editwar.ingest.EventRecorder;
import editwar.ingest.StreamFiles;
import editwar.kafka.AlertSink;
import editwar.kafka.KafkaIngestor;
import editwar.kafka.KafkaPipeline;
import editwar.kafka.KafkaSupport;
import editwar.kafka.LiveDetector;
import editwar.model.Alert;
import editwar.radar.LiveEngine;
import editwar.radar.Store;
import editwar.report.BoundedJsonlWriter;
import editwar.report.HtmlReport;
import editwar.report.ProtectionEvaluator;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/** The command line: live watching, recording and replay without a broker, and the Kafka pipeline. */
public final class App {
    private static final int MAX_REPLAY_ALERTS = 5_000;
    private static final long MAX_FILE_BYTES = 10L * 1024 * 1024;
    private static final int MAX_FILES = 5;
    private static final Duration DEFAULT_LIVE_DURATION = Duration.ofSeconds(30);

    private static final String HELP = """
            Wikimedia edit-war detector
              watch --state-dir DIR [--minutes N] [--every S] [--drop-every MIN] [--endpoint URL]
                  Watch every Wikipedia live without a window (same engine as the desktop app).
              record OUTPUT.jsonl[.gz] SECONDS
                  Record a finite public EventStreams sample (1..3600 s).
              replay INPUT... [--out DIR] [--limit N] [--max-alerts N]
                  Replay files/directories through Kafka Streams without a broker.
                  Streams reverts.jsonl and bounds retained alert episodes (default: 5000).
              ingest --bootstrap HOST:PORT [--input FILE... | --sse] [--duration S]
                     [--max-events N] [--checkpoint FILE] [--endpoint URL] [--partitions N] [--replication N]
                  Produce recorded files or a bounded live SSE stream to Kafka.
              detect --bootstrap HOST:PORT [--app-id ID] [--state-dir DIR] [--duration S]
                     [--threads N] [--partitions N] [--replication N]
                  Run the broker-backed Kafka Streams topology with persistent RocksDB state.
              sink --bootstrap HOST:PORT --out DIR [--group ID] [--duration S] [--idle-seconds S]
                   [--max-alerts N] [--max-file-bytes B] [--max-files N] [--max-report-alerts N]
                   [--include-reverts]
                  Consume alerts (and optional reverts) to bounded rotating JSONL + HTML report.
              serve --bootstrap HOST:PORT --out DIR [--input FILE... | --sse] [--duration S]
                    [--max-events N] [--state-dir DIR] [--app-id ID] [--group ID]
                    [--checkpoint FILE] [--endpoint URL] [--partitions N] [--replication N] [--threads N]
                    [--max-file-bytes B] [--max-files N] [--max-report-alerts N]
                    [--include-reverts] [--drain-idle-seconds S]
                  All of the above in one process: ensure topics -> detector -> sink -> bounded ingest.
              evaluate --alerts FILE --streams INPUT... [--horizon-h H] [--out FILE]
                  Correlate emitted alerts with page-protection log events in recorded streams.
            Parameters: EW_PAIR_WINDOW_H=24 EW_PAIR_MIN=3 EW_RR_WINDOW_H=24 EW_RR_MIN=4
                        EW_GRACE_MIN=10 EW_HISTORY_MAX_AGE_H=72 EW_ALERT_DEDUP_TTL_H=0
            """;

    private App() {}

    public static void main(String[] args) throws Exception {
        try {
            run(args);
        } catch (IllegalArgumentException e) {
            System.err.println(e.getMessage() + "\nRun with --help for the commands and their options.");
            System.exit(2);
        }
    }

    static void run(String... args) throws Exception {
        switch (args.length == 0 ? "--help" : args[0]) {
            case "--help", "help" -> System.out.println(HELP);
            case "watch" -> watch(args);
            case "record" -> record(args);
            case "replay" -> replay(args);
            case "ingest" -> ingest(args);
            case "detect" -> detect(args);
            case "sink" -> sink(args);
            case "serve" -> serve(args);
            case "evaluate" -> evaluate(args);
            default -> throw new IllegalArgumentException("Unknown command: " + args[0]);
        }
    }

    /** The desktop app's live engine without a window; prints one JSON status line per interval. */
    private static void watch(String[] argv) throws Exception {
        Args args = new Args(argv, "--minutes --every --state-dir --drop-every --endpoint", "");
        args.refusePlain();
        long minutes = args.number("--minutes", 0);
        long everyMs = Math.max(1, args.number("--every", 60)) * 1000;
        long dropEveryMs = args.number("--drop-every", 0) * 60_000;
        Path state = args.path("--state-dir", null);
        if (state == null) {
            throw new IllegalArgumentException("watch needs --state-dir DIR: without it, it would share the desktop app's saved state");
        }
        Store store = new Store(state);
        if (!store.tryLock()) throw new IllegalStateException("another copy is using " + state);
        LiveEngine engine = new LiveEngine(store, store.loadSettings(), args.uri("--endpoint", Wikimedia.EVENT_STREAM)).start();
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            engine.close();
            System.out.println(Json.write(engine.stats()));
            store.close();
        }));
        long end = minutes == 0 ? Long.MAX_VALUE : System.currentTimeMillis() + minutes * 60_000;
        long nextDrop = dropEveryMs == 0 ? Long.MAX_VALUE : System.currentTimeMillis() + dropEveryMs;
        while (System.currentTimeMillis() < end) {
            Thread.sleep(Math.min(everyMs, Math.max(1, end - System.currentTimeMillis())));
            System.out.println(Json.write(engine.stats()));
            if (System.currentTimeMillis() >= nextDrop) {
                System.out.println("forcing a connection drop");
                engine.dropConnection();
                nextDrop += dropEveryMs;
            }
        }
        System.exit(0);
    }

    private static void record(String[] argv) throws Exception {
        List<String> plain = new Args(argv, "", "").plain();
        if (plain.size() != 2) throw new IllegalArgumentException("record needs OUTPUT and SECONDS");
        long seconds;
        try {
            seconds = Long.parseLong(plain.get(1));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("SECONDS cannot be \"" + plain.get(1) + "\"", e);
        }
        System.out.println(Json.write(EventRecorder.record(Path.of(plain.get(0)), Duration.ofSeconds(seconds))));
    }

    private static void replay(String[] argv) throws Exception {
        Args args = new Args(argv, "--out --limit --max-alerts", "");
        List<Path> inputs = args.files("");
        if (inputs.isEmpty()) throw new IllegalArgumentException("replay needs at least one input");
        Path out = args.path("--out", Path.of("results"));
        Path alertsFile = out.resolve("alerts.jsonl");
        Path revertsFile = out.resolve("reverts.jsonl");
        Files.createDirectories(out);
        Files.deleteIfExists(alertsFile);
        Files.deleteIfExists(revertsFile);
        try (BoundedJsonlWriter reverts = BoundedJsonlWriter.unbounded(revertsFile);
             BoundedJsonlWriter alerts = BoundedJsonlWriter.unbounded(alertsFile);
             LocalRunner runner = new LocalRunner(DetectorConfig.fromEnv())
                     .onRevert(reverts::writeValue)
                     .maxRetainedAlerts(args.count("--max-alerts", MAX_REPLAY_ALERTS), alerts::writeValue);
             StreamFiles.Reader lines = StreamFiles.read(StreamFiles.expand(inputs))) {
            Map<String, Object> stats = runner.run(lines, args.number("--limit", 0)).toMap();
            List<Alert> retained = runner.alerts();
            retained.forEach(alerts::writeValue);
            AtomicFiles.write(out.resolve("stats.json"), Json.write(stats) + "\n");
            Path report = out.resolve("report.html");
            HtmlReport.write(report, stats, retained, runner.stats.alertEpisodes, HtmlReport.DEFAULT_MAX_ROWS,
                    "Offline report. JSON evidence: alerts.jsonl and reverts.jsonl. "
                            + "Performance measures in-process replay, not distributed Kafka throughput.");
            System.out.println(Json.write(stats));
            System.out.println("Report: " + report.toAbsolutePath());
        }
    }

    private static void ingest(String[] argv) throws Exception {
        Args args = new Args(argv, "--bootstrap --input --endpoint --checkpoint --duration --max-events "
                + "--partitions --replication", "--sse");
        DetectorConfig cfg = DetectorConfig.fromEnv();
        KafkaIngestor.Source source = source(args);
        KafkaSupport.Cluster cluster = cluster(args);
        KafkaSupport.ensureTopics(cluster, cfg);
        KafkaIngestor.Stats stats = new KafkaIngestor(cfg).ingest(cluster.bootstrap(), source, stopOnShutdown());
        System.out.println(Json.write(stats.toMap()));
    }

    private static void detect(String[] argv) throws Exception {
        Args args = new Args(argv, "--bootstrap --app-id --state-dir --duration --threads --partitions --replication", "");
        args.refusePlain();
        DetectorConfig cfg = DetectorConfig.fromEnv();
        KafkaSupport.Cluster cluster = cluster(args);
        KafkaSupport.ensureTopics(cluster, cfg);
        try (LiveDetector detector = new LiveDetector(cfg, cluster, streams(args))) {
            Runtime.getRuntime().addShutdownHook(new Thread(detector::close, "editwar-detect-shutdown"));
            detector.startAndWait(Duration.ofSeconds(30));
            detector.awaitStop(seconds(args, "--duration"));
            detector.throwIfFailed();
        }
    }

    private static void sink(String[] argv) throws Exception {
        Args args = new Args(argv, "--bootstrap --out --group --duration --idle-seconds --max-alerts "
                + "--max-file-bytes --max-files --max-report-alerts", "--include-reverts");
        args.refusePlain();
        AlertSink sink = new AlertSink(DetectorConfig.fromEnv(), output(args));
        System.out.println(Json.write(sink.run(bootstrap(args), group(args), seconds(args, "--duration"),
                args.number("--max-alerts", 0), seconds(args, "--idle-seconds"), stopOnShutdown())));
    }

    private static void serve(String[] argv) throws Exception {
        Args args = new Args(argv, "--bootstrap --app-id --group --state-dir --out --input --endpoint --checkpoint "
                + "--duration --max-events --partitions --replication --threads --max-file-bytes --max-files "
                + "--max-report-alerts --drain-idle-seconds", "--sse --include-reverts");
        KafkaPipeline pipeline = new KafkaPipeline(DetectorConfig.fromEnv(), cluster(args), streams(args),
                group(args), source(args), output(args), Duration.ofSeconds(args.number("--drain-idle-seconds", 3)));
        System.out.println(Json.write(pipeline.run()));
    }

    private static void evaluate(String[] argv) throws Exception {
        Args args = new Args(argv, "--alerts --streams --horizon-h --out", "");
        Path alertsFile = args.path("--alerts", null);
        List<Path> streams = args.files("--streams");
        if (alertsFile == null || streams.isEmpty()) {
            throw new IllegalArgumentException("evaluate needs --alerts FILE and --streams INPUT...");
        }
        List<Alert> alerts;
        try (var lines = Files.lines(alertsFile)) {
            alerts = lines.filter(line -> !line.isBlank()).map(line -> Json.read(line, Alert.class)).toList();
        }
        String json = Json.write(ProtectionEvaluator.evaluate(alerts, ProtectionEvaluator.extractProtections(streams),
                Duration.ofHours(Math.max(1, args.number("--horizon-h", 24))).toMillis()).toMap());
        Path out = args.path("--out", null);
        if (out != null) AtomicFiles.write(out, json);
        System.out.println(json);
    }

    // ------------------------------------------------------------------ options shared by the Kafka commands

    private static String bootstrap(Args args) {
        return args.text("--bootstrap", Env.text("EW_BOOTSTRAP_SERVERS", "localhost:9092"));
    }

    private static String group(Args args) {
        return args.text("--group", Env.text("EW_SINK_GROUP", "wiki-editwar-sink"));
    }

    private static KafkaSupport.Cluster cluster(Args args) {
        return new KafkaSupport.Cluster(bootstrap(args), args.count("--partitions", 1), args.count("--replication", 1));
    }

    private static LiveDetector.Options streams(Args args) {
        return new LiveDetector.Options(args.text("--app-id", Env.text("EW_APP_ID", "wiki-editwar")),
                args.path("--state-dir", Path.of(Env.text("EW_STATE_DIR", "state/kafka-streams"))),
                args.count("--threads", 1));
    }

    private static KafkaIngestor.Source source(Args args) {
        boolean live = args.has("--sse");
        Duration duration = seconds(args, "--duration");
        return new KafkaIngestor.Source(live ? args.uri("--endpoint", Wikimedia.EVENT_STREAM) : null,
                args.files("--input"), args.path("--checkpoint", null),
                live && duration.isZero() ? DEFAULT_LIVE_DURATION : duration, args.number("--max-events", 0));
    }

    private static AlertSink.Output output(Args args) {
        return new AlertSink.Output(args.path("--out", Path.of("results/live")),
                args.number("--max-file-bytes", MAX_FILE_BYTES), args.count("--max-files", MAX_FILES),
                args.count("--max-report-alerts", HtmlReport.DEFAULT_MAX_ROWS), args.has("--include-reverts"));
    }

    /** Zero means without a limit. */
    private static Duration seconds(Args args, String name) { return Duration.ofSeconds(args.number(name, 0)); }

    private static AtomicBoolean stopOnShutdown() {
        AtomicBoolean stop = new AtomicBoolean();
        Runtime.getRuntime().addShutdownHook(new Thread(() -> stop.set(true), "editwar-stop"));
        return stop;
    }
}
