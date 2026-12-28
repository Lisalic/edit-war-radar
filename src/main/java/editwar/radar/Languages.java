package editwar.radar;

import java.util.List;

/** The Wikipedias that are looked back over, and how a Wikipedia's database name relates to its address. */
final class Languages {
    /** Largest Wikipedias by reverts, checked for earlier activity at start. */
    static final List<String> LARGE = List.of("en", "es", "fr", "de", "ru", "it", "pt", "ja", "zh", "fa",
            "ar", "tr", "pl", "uk", "he", "nl", "id", "vi", "ko", "sv", "cs");
    static final List<String> LARGE_WIKIS = LARGE.stream().map(language -> language + "wiki").toList();

    private Languages() {}

    /** Position among the large Wikipedias, or -1. */
    static int rank(String wiki) { return LARGE_WIKIS.indexOf(wiki); }

    /** {@code zh-yue.wikipedia.org} for {@code zh_yuewiki}; null for the database of another project. */
    static String domain(String wiki) {
        return !wiki.endsWith("wiki") || wiki.equals("wiki") ? null
                : wiki.substring(0, wiki.length() - 4).replace('_', '-') + ".wikipedia.org";
    }
}
