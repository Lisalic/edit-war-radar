package editwar.model;

import java.util.List;

/**
 * A revision as seen on either mediawiki.revision-create or mediawiki.revision-tags-change,
 * normalised. {@code newTags} holds only the tags added by this event (tags minus prior_state.tags).
 */
public record RevEvent(
        boolean tagChange,    // tags of an existing revision changed, rather than a new revision
        String wiki,          // database name, e.g. enwiki
        String domain,        // e.g. en.wikipedia.org
        long pageId,
        String title,         // spaces, not underscores
        int ns,
        long revId,
        long parentId,
        String user,
        boolean bot,
        String sha1,
        long ts,              // revision time (rev_timestamp, fallback meta.dt), epoch ms
        String comment,
        List<String> newTags,
        long ingestMs) {

    public String pageKey() {
        return wiki + "|" + pageId;
    }
}
