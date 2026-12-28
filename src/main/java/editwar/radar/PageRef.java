package editwar.radar;

/** Names one article for the MediaWiki API. */
public record PageRef(String wiki, String domain, long pageId) {
    String key() { return wiki + "|" + pageId; }
}
