package editwar.desktop;

import editwar.radar.Board.Act;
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
        for (Card c : listable(s, settings, recording)) {
            boolean follow = !recording && settings.followed.contains(c.key());
            if (!settings.language.isEmpty() && !c.language().equals(settings.language)) continue;
            if (!wanted.isEmpty() && !searchable(c).contains(wanted)) continue;
            if (follow) followed.add(c);
            else if (c.status() == Status.WAR) (active(c, s.now()) ? now : earlier).add(c);
            else warm.add(c);
        }
        List<Object> out = new ArrayList<>();
        add(out, new Heading("Following", "cool"), followed);
        add(out, new Heading(recording ? "Still going when the recording ended" : "Happening now", "hot"), now);
        add(out, new Heading("Heating up", "warm"), warm);
        add(out, new Heading(recording ? "Earlier in the recording" : "Earlier in the last 24 hours", "cool"), earlier);
        return out;
    }

    /** The articles the list has a place for, in any language and before searching. */
    static List<Card> listable(Snapshot s, Settings settings, boolean recording) {
        return s.cards().stream().filter(c -> !settings.hidden.contains(c.key())).filter(c ->
                !recording && settings.followed.contains(c.key())
                || c.ns() == 0 && (c.status() == Status.WAR || s.now() - c.lastTs() <= WARM_MS)).toList();
    }

    static List<Card> cards(List<Object> rows) {
        return rows.stream().filter(Card.class::isInstance).map(Card.class::cast).toList();
    }

    /** The title and everybody who undid somebody or was undone. */
    private static String searchable(Card c) {
        StringBuilder s = new StringBuilder(c.title());
        for (Act a : c.acts()) s.append('\n').append(a.reverter()).append('\n').append(String.join("\n", a.reverted()));
        return s.toString().toLowerCase(Locale.ROOT);
    }

    private static void add(List<Object> out, Heading heading, List<Card> cards) {
        if (cards.isEmpty()) return;
        out.add(heading);
        out.addAll(cards);
    }
}
