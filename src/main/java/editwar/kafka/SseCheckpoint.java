package editwar.kafka;

import editwar.AtomicFiles;
import editwar.Json;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Where the live feed was left, so that a later run can resume there with {@code Last-Event-ID}. */
record SseCheckpoint(String lastEventId, long eventsIngested, long updatedAtMs) {
    static final SseCheckpoint NONE = new SseCheckpoint(null, 0, 0);

    /** {@link #NONE} if there is no usable checkpoint. */
    static SseCheckpoint load(Path file) {
        if (file == null || !Files.exists(file)) return NONE;
        try {
            SseCheckpoint saved = Json.MAPPER.readValue(Files.readString(file), SseCheckpoint.class);
            return saved == null || saved.lastEventId == null || saved.lastEventId.isBlank() ? NONE : saved;
        } catch (IOException e) {
            System.err.println("ignoring unreadable checkpoint " + file + ": " + e.getMessage());
            return NONE;
        }
    }

    void save(Path file) throws IOException { AtomicFiles.write(file, Json.write(this) + "\n"); }
}
