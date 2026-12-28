package editwar.ingest;

import com.fasterxml.jackson.databind.JsonNode;
import editwar.Json;

import java.util.HashMap;
import java.util.Map;

/**
 * How far the feed has been read, in the time its events were published. Wikimedia replays a backlog one topic
 * after the other, so the newest event can be seconds old while a whole topic is still minutes behind. Every event
 * id lists all topics: with a timestamp once read, or with only an offset while still waiting to be replayed.
 */
public final class StreamPosition {
    private final Map<String, Long> readTo = new HashMap<>();     // topic without its data centre -> published ms
    private long start;

    public StreamPosition(long start) { this.start = start; }

    /** Everything published before {@code start} is known or given up. */
    public void restart(long start) {
        readTo.clear();
        this.start = start;
    }

    public void advance(String id, long receivedMs) {
        JsonNode topics = id != null && id.startsWith("[") ? Json.tree(id) : null;
        boolean known = false;
        if (topics != null) {
            for (JsonNode t : topics) {
                String topic = t.path("topic").asText("");
                topic = topic.substring(topic.indexOf('.') + 1);      // "eqiad." and "codfw." take turns
                long ts = t.path("timestamp").asLong(0);
                if (ts > 0) {
                    readTo.merge(topic, ts, Math::max);
                    known = true;
                } else if (t.path("offset").asLong(-1) >= 0) {
                    readTo.putIfAbsent(topic, start);
                }
            }
        }
        if (!known) readTo.put("", receivedMs);
    }

    /** Everything published before this time has been read. */
    public long completeTo() {
        long min = Long.MAX_VALUE;
        for (long t : readTo.values()) min = Math.min(min, t);
        return readTo.isEmpty() ? start : min;
    }

    /** Average over the topics: moves forward whichever topic is being replayed. */
    long average() {
        if (readTo.isEmpty()) return start;
        double sum = 0;
        for (long t : readTo.values()) sum += t;
        return (long) (sum / readTo.size());
    }
}
