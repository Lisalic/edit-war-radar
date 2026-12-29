package editwar.radar;

import com.fasterxml.jackson.databind.JsonNode;
import editwar.Json;
import editwar.Wikimedia;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.function.LongSupplier;
import java.util.stream.Collectors;
import java.util.zip.GZIPInputStream;

/** Read-only, keyless MediaWiki API client. One request at a time, within {@link RateBudget}. */
public class WikiApi {
    /** Thrown when the server asks us to slow down; the caller should retry the same task later. */
    public static final class RateLimited extends IOException {
        RateLimited(String m) { super(m); }
    }

    /** Wikimedia was reached but gave no answer, so asking again may not help. */
    public static final class Refused extends IOException {
        Refused(String m) { super(m); }
    }

    public record Page(List<RevRow> rows, String next) {}

    static final int ANONYMOUS_PER_MINUTE = 9;
    static final int IDENTIFIED_PER_MINUTE = 60;

    /** As many articles as one request may ask about. */
    static final int MAX_PAGES = 50;
    private static final String CHANGES = "action=query&list=recentchanges&rctype=edit%7Cnew&rclimit=500"
            + "&rcprop=title%7Cids%7Cuser%7Ctimestamp%7Ctags%7Csha1%7Ccomment%7Cflags";
    private static final String REVISIONS = "action=query&prop=revisions"
            + "&rvprop=ids%7Ctimestamp%7Cuser%7Ccomment%7Ctags%7Csha1";

    final RateBudget budget;
    private volatile String userAgent = Wikimedia.USER_AGENT;
    private volatile HttpClient client;
    volatile long requests;
    volatile long rateLimited;

    public WikiApi() { this(System::currentTimeMillis); }

    /** With a simulated clock, for tests. */
    WikiApi(LongSupplier clock) { budget = new RateBudget(ANONYMOUS_PER_MINUTE, clock); }

    /** Optional contact the user typed in; Wikimedia grants a larger budget to identified clients. */
    public void setContact(String contact) {
        boolean has = contact != null && !contact.isBlank();
        userAgent = Wikimedia.userAgent(contact);
        budget.setPerMinute(has ? IDENTIFIED_PER_MINUTE : ANONYMOUS_PER_MINUTE);
    }

    /**
     * Edits since {@code sinceMs} that were later undone (MediaWiki's {@code mw-reverted} tag), newest first.
     * In an edit war every revert but the last is itself undone, so one request per wiki finds them.
     */
    public Page undoneEdits(String wiki, String domain, long sinceMs, String cont) throws Exception {
        return changes(wiki, domain, "&rctag=mw-reverted&rcend=" + iso(sinceMs), cont);
    }

    private Page changes(String wiki, String domain, String which, String cont) throws Exception {
        JsonNode d = get(domain, CHANGES + which + (cont == null ? "" : "&rccontinue=" + enc(cont)));
        List<RevRow> rows = new ArrayList<>();
        for (JsonNode r : d.path("query").path("recentchanges")) {
            rows.add(row(wiki, domain, r.path("pageid").asLong(), r.path("title").asText(), r.path("ns").asInt(),
                    r, r.path("old_revid").asLong(0)));
        }
        return new Page(rows, Json.text(d, "continue", "rccontinue"));
    }

    /** Every edit between two times, oldest first, 500 to a request: what the stream would have delivered. */
    public Page edits(String wiki, String domain, long fromMs, long toMs, String cont) throws Exception {
        return changes(wiki, domain, "&rcdir=newer&rcstart=" + iso(fromMs) + "&rcend=" + iso(toMs), cont);
    }

    /** The latest 50 revisions of one page, newest first, or up to 500 older ones from where an answer ended. */
    public Page history(String wiki, String domain, long pageId, String cont) throws Exception {
        JsonNode d = get(domain, REVISIONS + "&pageids=" + pageId
                + (cont == null ? "&rvlimit=50" : "&rvlimit=500&rvcontinue=" + enc(cont)));
        List<RevRow> rows = new ArrayList<>();
        JsonNode p = d.path("query").path("pages").path(0);
        for (JsonNode r : p.path("revisions")) {
            rows.add(row(wiki, domain, pageId, p.path("title").asText(), p.path("ns").asInt(), r,
                    r.path("parentid").asLong(0)));
        }
        return new Page(rows, Json.text(d, "continue", "rvcontinue"));
    }

    /** The newest revision of up to {@link #MAX_PAGES} pages in one request. */
    public List<RevRow> latest(String wiki, String domain, List<Long> pageIds) throws Exception {
        String ids = pageIds.stream().limit(MAX_PAGES).map(String::valueOf).collect(Collectors.joining("%7C"));
        JsonNode d = get(domain, REVISIONS + "&pageids=" + ids);
        List<RevRow> rows = new ArrayList<>();
        for (JsonNode p : d.path("query").path("pages")) {
            for (JsonNode r : p.path("revisions")) {
                rows.add(row(wiki, domain, p.path("pageid").asLong(), p.path("title").asText(), p.path("ns").asInt(), r,
                        r.path("parentid").asLong(0)));
            }
        }
        return rows;
    }

    private static RevRow row(String wiki, String domain, long pageId, String title, int ns, JsonNode r, long parent) {
        List<String> tags = new ArrayList<>();
        for (JsonNode t : r.path("tags")) tags.add(t.asText());
        return new RevRow(wiki, domain, pageId, title, ns, r.path("revid").asLong(), parent, Json.text(r, "user"),
                r.path("bot").asBoolean(false), RevRow.base36(Json.text(r, "sha1")),
                Instant.parse(r.path("timestamp").asText()).toEpochMilli(), r.path("comment").asText(""), tags);
    }

    protected JsonNode get(String domain, String query) throws Exception {
        budget.take();
        requests++;
        HttpRequest req = HttpRequest.newBuilder(URI.create("https://" + domain + "/w/api.php?" + query
                        + "&format=json&formatversion=2"))
                .header("User-Agent", userAgent).header("Accept", "application/json")
                .header("Accept-Encoding", "gzip")
                .timeout(Duration.ofSeconds(25)).build();
        HttpClient c = client;
        if (c == null) {
            client = c = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();
        }
        HttpResponse<byte[]> res;
        try {
            res = c.send(req, HttpResponse.BodyHandlers.ofByteArray());
        } catch (IOException e) {
            client = null;      // never reuse a pooled connection that may have died during sleep
            c.shutdownNow();
            throw e;
        }
        if (res.statusCode() == 429 || res.statusCode() == 503) {
            rateLimited++;
            long s = res.headers().firstValue("retry-after").map(WikiApi::seconds).orElse(30L);
            budget.blockFor(Math.min(600, Math.max(5, s) + 1) * 1000);
            throw new RateLimited("HTTP " + res.statusCode() + ", retry after " + s + " s");
        }
        if (res.statusCode() != 200) throw new Refused("MediaWiki API HTTP " + res.statusCode());
        byte[] body = res.body();
        if ("gzip".equalsIgnoreCase(res.headers().firstValue("content-encoding").orElse(""))) {
            try (var in = new GZIPInputStream(new ByteArrayInputStream(body))) {
                body = in.readAllBytes();
            }
        }
        JsonNode d = Json.tree(new String(body, StandardCharsets.UTF_8));
        if (d == null || d.has("error")) throw new Refused("MediaWiki API: " + Json.text(d, "error", "code"));
        return d;
    }

    private static long seconds(String v) {
        try { return Long.parseLong(v.trim()); } catch (NumberFormatException e) { return 30; }
    }

    private static String iso(long ms) {
        return Instant.ofEpochMilli(ms).truncatedTo(ChronoUnit.SECONDS).toString();
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    void close() {
        HttpClient c = client;
        if (c != null) c.shutdownNow();
    }
}
