package editwar.ingest;

import com.fasterxml.jackson.databind.JsonNode;
import editwar.Json;
import editwar.Wikimedia;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Records the live feed to a file for a limited time. */
public final class EventRecorder {
    private static final Duration LONGEST = Duration.ofHours(1);

    private EventRecorder() {}

    public static Map<String, Object> record(Path output, Duration duration) throws Exception {
        if (duration.toSeconds() < 1 || duration.compareTo(LONGEST) > 0) {
            throw new IllegalArgumentException("seconds must be 1.." + LONGEST.toSeconds());
        }
        long started = System.nanoTime();
        CompletableFuture<Void> failure = new CompletableFuture<>();
        try (BufferedWriter writer = StreamFiles.writer(output)) {
            Recording recording = new Recording(writer, failure);
            LiveStream stream = new LiveStream(Wikimedia.EVENT_STREAM, null, 0, recording);
            try {
                stream.start();
                failure.get(duration.toMillis(), TimeUnit.MILLISECONDS);
            } catch (TimeoutException done) {
                // the expected end
            } catch (ExecutionException e) {
                throw new IOException("Recording to " + output + " failed", e.getCause());
            } finally {
                stream.close();
            }
            if (recording.events == 0) throw new IOException("Nothing recorded: " + stream.problem());
            Map<String, Object> stats = new LinkedHashMap<>();
            stats.put("endpoint", Wikimedia.EVENT_STREAM.toString());
            stats.put("events_recorded", recording.events);
            stats.put("elapsed_s", (System.nanoTime() - started) / 1e9);
            stats.put("output", output.toString());
            return stats;
        }
    }

    private static final class Recording implements LiveStream.Listener {
        private final BufferedWriter writer;
        private final CompletableFuture<Void> failure;
        private volatile long events;

        Recording(BufferedWriter writer, CompletableFuture<Void> failure) {
            this.writer = writer;
            this.failure = failure;
        }

        @Override
        public void onEvent(String id, String json) {
            JsonNode event = Json.tree(json);       // an event may span lines, a recording has one per line
            if (event == null || failure.isDone()) return;
            try {
                writer.write(System.currentTimeMillis() + "\t" + Json.write(event));
                writer.write('\n');
                events++;
            } catch (IOException e) {
                failure.completeExceptionally(e);
            }
        }

        @Override
        public void onGap(long fromMs, long toMs) {
            System.err.println("the recording misses " + (toMs - fromMs) / 1000 + " s");
        }
    }
}
