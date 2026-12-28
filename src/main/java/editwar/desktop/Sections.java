package editwar.desktop;

import editwar.radar.Board.Card;
import editwar.radar.Board.Status;
import editwar.radar.Radar.Snapshot;
import editwar.radar.Settings;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Decides which articles the list shows and under which heading. No JavaFX. */
final class Sections {
    private static final long ACTIVE_MS = 60 * 60_000L;
    private static final long WARM_MS = 6 * ACTIVE_MS;

    record Heading(String title, String tone) {}

    private Sections() {}

    /** Whether the last undo was so recent that the dispute is probably still going on. */
    static boolean active(Card c, long now) { return now - c.lastTs() <= ACTIVE_MS; }

    /** Headings, each followed by its articles. A recording knows no followed articles. */
    static List<Object> arrange(Snapshot s, Settings settings, String query, boolean recording) {
        String wanted = query.trim().toLowerCase(Locale.ROOT);
        List<Card> followed = new ArrayList<>(), now = new ArrayList<>(), warm = new ArrayList<>(), earlier = new ArrayList<>();
        for (Card c : s.cards()) {
            boolean follow = !recording && settings.followed.contains(c.key());
            if (settings.hidden.contains(c.key()) || !follow && c.ns() != 0) continue;
            if (!settings.language.isEmpty() && !c.language().equals(settings.language)) continue;
            if (!wanted.isEmpty() && !searchable(c).contains(wanted)) continue;
            if (follow) followed.add(c);
            else if (c.status() == Status.WAR) (active(c, s.now()) ? now : earlier).add(c);
            else if (s.now() - c.lastTs() <= WARM_MS) warm.add(c);
        }
        List<Object> out = new ArrayList<>();
        add(out, new Heading("Following", "cool"), followed);
        add(out, new Heading(recording ? "Still going when the recording ended" : "Happening now", "hot"), now);
        add(out, new Heading("Heating up", "warm"), warm);
        add(out, new Heading(recording ? "Earlier in the recording" : "Earlier in the last 24 hours", "cool"), earlier);
        return out;
    }

    static List<Card> cards(List<Object> rows) {
        return rows.stream().filter(Card.class::isInstance).map(Card.class::cast).toList();
    }

    private static String searchable(Card c) {
        return (c.title() + " " + c.userA() + " " + c.userB() + " " + String.join(" ", c.others())).toLowerCase(Locale.ROOT);
    }

    private static void add(List<Object> out, Heading heading, List<Card> cards) {
        if (cards.isEmpty()) return;
        out.add(heading);
        out.addAll(cards);
    }
}
