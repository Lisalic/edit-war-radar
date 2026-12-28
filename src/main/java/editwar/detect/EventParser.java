package editwar.detect;

import com.fasterxml.jackson.databind.JsonNode;
import editwar.Json;
import editwar.model.RevEvent;
import org.apache.kafka.common.serialization.Deserializer;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Turns raw EventStreams JSON into {@link RevEvent}s and routing info. */
public final class EventParser {
    public static final String STREAM_REV = "mediawiki.revision-create";
    public static final String STREAM_TAGS = "mediawiki.revision-tags-change";

    private EventParser() {}

    /** Where an event belongs: which of the two input topics, the page as its key, and its time. */
    public record Route(boolean tagChange, String key, long ts) {}

    /** Null for anything but a real revision or tag change. */
    public static Route route(JsonNode n) {
        if (!isRevisionEvent(n)) return null;
        return new Route(isTagChange(n), Json.text(n, "database") + "|" + n.path("page_id").asLong(), eventTimestamp(n));
    }

    /** Wikimedia mixes in artificial "canary" events to show that a quiet stream is alive. */
    private static boolean isRevisionEvent(JsonNode n) {
        String stream = Json.text(n, "meta", "stream");
        return (STREAM_REV.equals(stream) || STREAM_TAGS.equals(stream)) && !"canary".equals(Json.text(n, "meta", "domain"));
    }

    private static boolean isTagChange(JsonNode n) { return STREAM_TAGS.equals(Json.text(n, "meta", "stream")); }

    /** Window by revision time, not the (possibly delayed) event publication time. */
    public static long eventTimestamp(JsonNode n) {
        String revisionTime = Json.text(n, "rev_timestamp");
        return parseTs(revisionTime != null ? revisionTime : Json.text(n, "meta", "dt"));
    }

    public static long parseTs(String iso) {
        if (iso == null) return 0L;
        try {
            return Instant.parse(iso).toEpochMilli();
        } catch (DateTimeParseException e) {
            return 0L;
        }
    }

    /** Reads the raw events of the input topics; anything unusable becomes null, which the topology drops. */
    public static final Deserializer<RevEvent> REVISION = (topic, bytes) ->
            bytes == null ? null : parseRevision(new String(bytes, StandardCharsets.UTF_8));

    public static RevEvent parseRevision(String raw) {
        return parseRevision(Json.tree(raw));
    }

    /** Returns null for anything that is not a revision-create / tags-change event with a revision. */
    public static RevEvent parseRevision(JsonNode n) {
        if (!isRevisionEvent(n)) return null;
        long revId = n.path("rev_id").asLong(0);
        if (revId == 0) return null;
        // revision-create is not emitted for null edits, but guard anyway
        if (n.has("rev_content_changed") && !n.path("rev_content_changed").asBoolean(true)) return null;
        boolean tagChange = isTagChange(n);
        JsonNode perf = n.path("performer");
        String title = Json.text(n, "page_title");
        if (title != null) title = title.replace('_', ' ');
        return new RevEvent(tagChange,
                Json.text(n, "database"),
                Json.text(n, "meta", "domain"),
                n.path("page_id").asLong(),
                title,
                n.path("page_namespace").asInt(),
                revId,
                n.path("rev_parent_id").asLong(0),
                perf.path("user_text").asText(null),
                perf.path("user_is_bot").asBoolean(false),
                Json.text(n, "rev_sha1"),
                eventTimestamp(n),
                Json.text(n, "comment"),
                tagChange ? addedTags(n) : List.of(),
                n.path("_ingest_ms").asLong(0));
    }

    private static List<String> addedTags(JsonNode n) {
        Set<String> prior = new HashSet<>();
        for (JsonNode t : n.path("prior_state").path("tags")) prior.add(t.asText());
        List<String> added = new ArrayList<>();
        for (JsonNode t : n.path("tags")) if (!prior.contains(t.asText())) added.add(t.asText());
        return added;
    }

    /** Adds the time of receipt to the raw event, without re-serialising it, unless it already has one. */
    public static String withIngestMs(String rawJson, long ingestMs) {
        int i = rawJson.indexOf('{');
        if (i < 0 || rawJson.contains("\"_ingest_ms\"")) return rawJson;
        return "{\"_ingest_ms\":" + ingestMs + "," + rawJson.substring(i + 1);
    }
}
