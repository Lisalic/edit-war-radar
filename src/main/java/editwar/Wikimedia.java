package editwar;

import java.net.URI;

/** What this program asks of Wikimedia's public, keyless services, and how it introduces itself there. */
public final class Wikimedia {
    /** Every new revision and every change of revision tags, on all wikis. */
    public static final URI EVENT_STREAM = URI.create(
            "https://stream.wikimedia.org/v2/stream/revision-create,mediawiki.revision-tags-change");

    private static final String PRODUCT = "edit-war-radar/1.0";
    public static final String USER_AGENT = PRODUCT + " (https://github.com/Lisalic/edit-war-radar)";

    private Wikimedia() {}

    /** The user agent with an address where the operator can be reached, if there is one. */
    public static String userAgent(String contact) {
        return contact == null || contact.isBlank() ? USER_AGENT
                : PRODUCT + " (" + contact.replaceAll("[^\\x20-\\x7e]|[()]", "").trim() + ")";
    }
}
