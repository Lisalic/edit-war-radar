package editwar.radar;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import editwar.Json;
import editwar.detect.EventParser;
import editwar.detect.PageHistory;

import java.math.BigInteger;
import java.time.Instant;
import java.util.List;

/** One revision as returned by the MediaWiki API, convertible to the EventStreams shape the detector reads. */
public record RevRow(String wiki, String domain, long pageId, String title, int ns, long revId, long parentId,
                     String user, boolean bot, String sha1, long ts, String comment, List<String> tags) {

    String pageKey() { return wiki + "|" + pageId; }

    PageRef page() { return new PageRef(wiki, domain, pageId); }

    boolean isRevert() { return PageHistory.tagMethod(tags) != null || PageHistory.commentMethod(comment) != null; }

    /** EventStreams JSON carrying the same facts, so API rows go through the ordinary detector. */
    public String toEventJson() {
        ObjectNode n = Json.MAPPER.createObjectNode();
        ObjectNode meta = n.putObject("meta");
        meta.put("stream", EventParser.STREAM_TAGS);
        meta.put("domain", domain);
        String iso = Instant.ofEpochMilli(ts).toString();
        meta.put("dt", iso);
        n.put("database", wiki);
        n.put("page_id", pageId);
        n.put("page_title", title);
        n.put("page_namespace", ns);
        n.put("rev_id", revId);
        n.put("rev_timestamp", iso);
        n.put("rev_parent_id", parentId);
        if (sha1 != null) n.put("rev_sha1", sha1);
        n.put("comment", comment);
        ObjectNode perf = n.putObject("performer");
        if (user != null) perf.put("user_text", user);
        perf.put("user_is_bot", bot);
        ArrayNode t = n.putArray("tags");
        tags.forEach(t::add);
        n.putObject("prior_state").putArray("tags");
        return n.toString();
    }

    /** The API reports SHA-1 in hex, EventStreams in base 36 padded to 31 digits. */
    static String base36(String hex) {
        if (hex == null || hex.isBlank()) return null;
        String s = new BigInteger(hex, 16).toString(36);
        return "0".repeat(Math.max(0, 31 - s.length())) + s;
    }
}
