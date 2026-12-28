package editwar;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.time.Instant;
import java.util.List;

/** Builds synthetic EventStreams JSON for tests. */
public final class Ev {
    public static final long T0 = Instant.parse("2026-12-01T00:00:00Z").toEpochMilli();

    private Ev() {}

    public static String create(String wiki, long pageId, String title, long rev, long parent, String user,
                                String sha1, long ts, String comment) {
        return base("mediawiki.revision-create", wiki, pageId, title, rev, parent, user, sha1, ts, comment).toString();
    }

    public static String tags(String wiki, long pageId, String title, long rev, long parent, String user,
                              String sha1, long ts, String comment, List<String> tags, List<String> prior) {
        ObjectNode n = base("mediawiki.revision-tags-change", wiki, pageId, title, rev, parent, user, sha1, ts, comment);
        ArrayNode t = n.putArray("tags");
        tags.forEach(t::add);
        ArrayNode p = n.putObject("prior_state").putArray("tags");
        prior.forEach(p::add);
        return n.toString();
    }

    private static ObjectNode base(String stream, String wiki, long pageId, String title, long rev, long parent,
                                   String user, String sha1, long ts, String comment) {
        ObjectNode n = Json.MAPPER.createObjectNode();
        ObjectNode meta = n.putObject("meta");
        meta.put("stream", stream);
        meta.put("domain", "en.wikipedia.org");
        meta.put("dt", Instant.ofEpochMilli(ts).toString());
        n.put("database", wiki);
        n.put("page_id", pageId);
        n.put("page_title", title.replace(' ', '_'));
        n.put("page_namespace", 0);
        n.put("rev_id", rev);
        n.put("rev_parent_id", parent);
        n.put("rev_sha1", sha1);
        n.put("comment", comment);
        ObjectNode perf = n.putObject("performer");
        perf.put("user_text", user);
        perf.put("user_is_bot", user.toLowerCase().endsWith("bot"));
        return n;
    }
}
