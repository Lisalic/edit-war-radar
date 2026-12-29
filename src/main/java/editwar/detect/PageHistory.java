package editwar.detect;

import com.fasterxml.jackson.annotation.JsonIgnore;
import editwar.model.RevEvent;
import editwar.model.RevertEvent;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Per-page state: the most recent revisions seen on a page. Pure logic, no Kafka; the Kafka Streams
 * processor persists one of these per page in a state store.
 *
 * <p>A revision R is a revert when any of these hold (checked in this order):
 * <ol>
 *   <li><b>sha1 identity</b>: R's content SHA1 equals that of an earlier revision P within the last
 *       {@link #IDENTITY_RADIUS} revisions (P not R's parent, and R's parent differs from R). This is the
 *       same rule MediaWiki uses for mw-manual-revert. Reverted = authors of revisions after P up to R's parent.</li>
 *   <li><b>MediaWiki revert tag</b> (mw-rollback, mw-undo, mw-manual-revert) from revision-tags-change.</li>
 *   <li><b>edit summary</b> of a rollback/undo ("Reverted edits by …", "Undid revision N by …").</li>
 * </ol>
 * For (2) and (3) the reverted user comes from the summary's Special:Contributions link, the undone
 * revision, or the parent revision's author.
 */
public class PageHistory {
    /** MediaWiki's default $wgManualRevertSearchRadius. */
    public static final int IDENTITY_RADIUS = 15;
    public static final int MAX_REVS = 24;

    public static final Set<String> REVERT_TAGS = Set.of("mw-rollback", "mw-undo", "mw-manual-revert");

    private static final Pattern UNDO = Pattern.compile(
            "(?i)\\b(?:undid|undo|undoing|undone)\\s+(?:revision|edit)s?\\s*(?:\\[\\[(?:Special:Diff/)?)?(\\d+)");
    private static final Pattern ROLLBACK = Pattern.compile(
            "(?i)^(?:\\[\\[[^\\]]*\\]\\]:?\\s*)?(?:reverted (?:\\d+ )?edits? by|reverted edits by|reverting (?:possible )?vandalism by|revert(?:ed)? to (?:the )?(?:last|previous) (?:revision|version))");
    private static final Pattern CONTRIB_USER = Pattern.compile(
            "\\[\\[(?:[^:\\]|]+):(?:Contributions|Contribs|Contribuciones|Contributions|Beiträge|Bijdragen|Contributi|Contribuições|Вклад|Wkład)/([^|\\]]+)[|\\]]",
            Pattern.CASE_INSENSITIVE);
    /** "Restored revision 123 by X": the link that follows names the author of the version kept, not who was undone. */
    private static final Pattern RESTORES = Pattern.compile(
            "(?i)\\b(?:restor(?:ed?|ing)|revert(?:ed|ing)? (?:back )?to)\\b.{0,80}\\b(?:revision|version)\\b"
            + "\\s*(?:\\d+|\\[\\[[^\\]]*\\]\\]|(?:as of|dated|from)\\b[^\\[]{0,40})?\\s*\\bby\\s*$");
    private static final Pattern IPV4 = Pattern.compile("^\\d{1,3}(\\.\\d{1,3}){3}$");
    private static final Pattern BOTNAME = Pattern.compile("(?i)(bot\\b|bot$|^bot|^automodera)");

    public static class Rev {
        public long id;
        public long parent;
        public String user;
        public boolean bot;
        public String sha1;
        public long ts;
        public boolean revert;    // already identified (and emitted) as a revert

        public Rev() {}

        Rev(RevEvent e) {
            id = e.revId();
            parent = e.parentId();
            user = e.user();
            bot = e.bot();
            sha1 = e.sha1();
            ts = e.ts();
        }
    }

    /** Ascending by revision id. */
    public List<Rev> revs = new ArrayList<>();
    public long lastTs;

    /**
     * Applies one revision event and returns the revert events it reveals (possibly empty).
     * {@code nowMs} is the wall clock used to stamp detection time.
     */
    public List<RevertEvent> apply(RevEvent e, long nowMs) {
        lastTs = Math.max(lastTs, e.ts());
        Rev existing = find(e.revId());
        String tagMethod = tagMethod(e.newTags());
        if (existing != null) {
            // already seen (create + tags for the same revision): only a newly added revert tag matters
            if (existing.revert || tagMethod == null) return List.of();
            return detect(existing, e, tagMethod, nowMs, false);
        }
        Rev r = new Rev(e);
        insert(r);
        return detect(r, e, tagMethod, nowMs, true);
    }

    /** Adds a revision as context for later ones; it is never reported as a revert itself. Oldest first. */
    public void addContext(long id, long parent, String user, String sha1, long ts) {
        Rev r = new Rev();
        r.id = id;
        r.parent = parent;
        r.user = user;
        r.sha1 = sha1;
        r.ts = ts;
        r.revert = true;
        insert(r);
        lastTs = ts;
    }

    private List<RevertEvent> detect(Rev r, RevEvent e, String tagMethod, long nowMs, boolean tryIdentity) {
        String comment = e.comment() == null ? "" : e.comment();
        String commentMethod = commentMethod(comment);
        Rev parent = find(r.parent);

        Set<String> reverted = new LinkedHashSet<>();
        String source = null;
        boolean exact = false;

        if (tryIdentity && r.sha1 != null && (parent == null || !r.sha1.equals(parent.sha1))) {
            Rev target = null;
            int seen = 0;
            for (int i = revs.size() - 1; i >= 0 && seen < IDENTITY_RADIUS; i--) {
                Rev p = revs.get(i);
                if (p.id >= r.id) continue;
                seen++;
                if (p.id == r.parent) continue;
                if (r.sha1.equals(p.sha1)) {
                    target = p;
                    break;
                }
            }
            if (target != null) {
                source = "sha1";
                exact = true;
                for (Rev p : revs) {
                    if (p.id > target.id && p.id < r.id && p.user != null && !sameTextAsParent(p)) reverted.add(p.user);
                }
            }
        }
        if (source == null && (tagMethod != null || commentMethod != null)) {
            source = tagMethod != null ? "tag" : "comment";
        }
        if (source == null) return List.of();

        if (reverted.isEmpty()) {
            String u = undoneUser(comment);
            if (u != null) reverted.add(u);
            else if (parent != null && parent.user != null) reverted.add(parent.user);
        }
        r.revert = true;   // even if it turns out to be a self-revert, don't re-emit on a later tag
        String method = tagMethod != null ? tagMethod : (commentMethod != null ? commentMethod : "manual");

        List<RevertEvent> out = new ArrayList<>();
        for (String v : reverted) {
            if (v.equals(r.user)) continue;   // self-revert
            out.add(new RevertEvent(e.wiki(), e.domain(), e.pageId(), e.title(), e.ns(), r.id, r.ts,
                    r.user, r.bot || isBotName(r.user), isAnon(r.user),
                    v, userIsBot(v), isAnon(v),
                    method, source, exact, e.ingestMs(), nowMs));
        }
        return out;
    }

    /** Protecting or moving a page leaves a revision that changes nothing, so there is nothing of it to undo. */
    private boolean sameTextAsParent(Rev r) {
        Rev parent = find(r.parent);
        return parent != null && r.sha1 != null && r.sha1.equals(parent.sha1);
    }

    String undoneUser(String comment) {
        Matcher m = UNDO.matcher(comment);
        if (m.find()) {
            Rev undone = find(Long.parseLong(m.group(1)));
            if (undone != null && undone.user != null) return undone.user;
        }
        Matcher c = CONTRIB_USER.matcher(comment);
        if (c.find() && !RESTORES.matcher(comment.substring(0, c.start())).find()) return c.group(1).replace('_', ' ').trim();
        return null;
    }

    private boolean userIsBot(String user) {
        for (Rev p : revs) if (user.equals(p.user) && p.bot) return true;
        return isBotName(user);
    }

    public static String tagMethod(List<String> tags) {
        if (tags == null || tags.isEmpty()) return null;
        if (tags.contains("mw-rollback")) return "rollback";
        if (tags.contains("mw-undo")) return "undo";
        if (tags.contains("mw-manual-revert")) return "manual";
        return null;
    }

    public static String commentMethod(String comment) {
        if (UNDO.matcher(comment).find()) return "undo";
        if (ROLLBACK.matcher(comment).find()) return "rollback";
        return null;
    }

    public static boolean isAnon(String user) {
        if (user == null) return true;
        // IPv4, IPv6, or a temporary account (~2026-12345-67)
        return user.startsWith("~") || IPV4.matcher(user).matches() || (user.indexOf(':') >= 0 && user.matches("(?i)^[0-9a-f:]+$"));
    }

    public static boolean isBotName(String user) {
        return user != null && BOTNAME.matcher(user).find();
    }

    private Rev find(long id) {
        for (int i = revs.size() - 1; i >= 0; i--) if (revs.get(i).id == id) return revs.get(i);
        return null;
    }

    private void insert(Rev r) {
        int i = revs.size();
        while (i > 0 && revs.get(i - 1).id > r.id) i--;
        revs.add(i, r);
        while (revs.size() > MAX_REVS) revs.remove(0);
    }

    /** Drops revisions older than maxAgeMs before the newest one. Returns true when the page is empty. */
    @JsonIgnore
    public boolean expire(long streamTimeMs, long maxAgeMs) {
        revs.removeIf(r -> r.ts < streamTimeMs - maxAgeMs);
        return revs.isEmpty();
    }
}
