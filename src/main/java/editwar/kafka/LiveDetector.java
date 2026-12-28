package editwar.kafka;

import editwar.detect.DetectorConfig;
import editwar.detect.EditWarTopology;
import org.apache.kafka.streams.KafkaStreams;
import org.apache.kafka.streams.KafkaStreams.State;
import org.apache.kafka.streams.errors.StreamsUncaughtExceptionHandler.StreamThreadExceptionResponse;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Runs {@link EditWarTopology} against a broker, with RocksDB stores so that offsets and state survive restarts. */
public final class LiveDetector implements AutoCloseable {
    /** @param threads stream threads, at most {@value KafkaSupport#MAX_STREAM_THREADS} */
    public record Options(String appId, Path stateDir, int threads) {}

    private final KafkaStreams streams;
    private final CountDownLatch started = new CountDownLatch(1);
    private final CountDownLatch stopped = new CountDownLatch(1);
    private final AtomicReference<Throwable> failure = new AtomicReference<>();

    public LiveDetector(DetectorConfig cfg, KafkaSupport.Cluster cluster, Options options) throws IOException {
        Files.createDirectories(options.stateDir());
        streams = new KafkaStreams(EditWarTopology.build(cfg.withInMemoryStores(false)),
                KafkaSupport.streamsProps(cluster, options));
        streams.setStateListener((now, before) -> {
            if (now == State.RUNNING) started.countDown();
            else if (now == State.NOT_RUNNING || now == State.ERROR) releaseAll();
        });
        streams.setUncaughtExceptionHandler(e -> {
            failure.compareAndSet(null, e);
            releaseAll();
            return StreamThreadExceptionResponse.SHUTDOWN_APPLICATION;
        });
    }

    private void releaseAll() {
        started.countDown();
        stopped.countDown();
    }

    public void startAndWait(Duration timeout) throws InterruptedException {
        streams.start();
        boolean inTime = started.await(timeout.toMillis(), TimeUnit.MILLISECONDS);
        State state = streams.state();
        if (inTime && !failed() && state == State.RUNNING) return;
        close();
        throwIfFailed();
        throw new IllegalStateException("Kafka Streams did not start running (state=" + state + ")");
    }

    /** Waits until the detector has stopped, or for the given time if it is not zero. */
    public void awaitStop(Duration limit) throws InterruptedException {
        if (limit.isZero()) stopped.await();
        else stopped.await(limit.toMillis(), TimeUnit.MILLISECONDS);
    }

    public boolean failed() { return failure.get() != null; }

    public void throwIfFailed() {
        if (failed()) throw new IllegalStateException("Kafka Streams failed", failure.get());
    }

    @Override
    public void close() {
        streams.close(Duration.ofSeconds(10));
        stopped.countDown();
    }
}
