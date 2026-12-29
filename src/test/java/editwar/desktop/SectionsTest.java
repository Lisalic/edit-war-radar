package editwar.desktop;

import editwar.radar.Board.Act;
import editwar.radar.Board.Card;
import editwar.radar.Board.Status;
import editwar.radar.Radar.Link;
import editwar.radar.Radar.Snapshot;
import editwar.radar.Settings;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SectionsTest {
    private static final long NOW = 1_800_000_000_000L, HOUR = 3_600_000;

    private static Card card(int id, String lang, int ns, Status status, long hoursAgo) {
        long ts = NOW - hoursAgo * HOUR;
        List<Act> acts = List.of(new Act(1, ts, "Ann", false, false, List.of("Bob"), false, "undo", "", true),
                new Act(2, ts, "Passer By", false, false, List.of("Zoë", "Carl"), false, "undo", "", true));
        return new Card(lang + "wiki|" + id, lang + "wiki", lang + ".wikipedia.org", id, "Page " + id, ns, status, "Ann", "Bob", 1, 1, 2,
                List.of(), acts, List.of(), null, ts, ts, false, true);
    }

    private static Snapshot snapshot(Card... cards) {
        return new Snapshot(Link.LIVE, null, NOW, NOW, 0, 0, 0, 0, 0, NOW, 0, 0, 0, 0, 0, List.of(cards), List.of());
    }

    @Test
    void everyEditorShownUnderUndosIsFound() {
        Snapshot s = snapshot(card(1, "en", 0, Status.WAR, 0));
        for (String query : List.of("page 1", "ann", "BOB", "passer", "zoë", "carl")) {
            assertEquals(1, Sections.cards(Sections.arrange(s, new Settings(), query, false)).size(), query);
        }
        for (String query : List.of("dora", "null")) assertEquals(List.of(), Sections.arrange(s, new Settings(), query, false), query);
    }

    @Test
    void onlyArticlesTheListShowsCount() {
        Settings settings = new Settings();
        settings.hidden.add("dewiki|4");
        settings.followed.add("frwiki|5");
        Snapshot s = snapshot(card(1, "en", 0, Status.WAR, 10), card(2, "he", 4, Status.WAR, 0), card(3, "zh", 0, Status.HEATING, 7),
                card(4, "de", 0, Status.WAR, 0), card(5, "fr", 4, Status.HEATING, 9), card(6, "it", 0, Status.HEATING, 5));
        assertEquals(List.of("en", "fr", "it"), Sections.listable(s, settings, false).stream().map(Card::language).toList());
        assertEquals(List.of("en", "it"), Sections.listable(s, settings, true).stream().map(Card::language).toList());
    }
}
