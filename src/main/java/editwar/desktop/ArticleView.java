package editwar.desktop;

import editwar.radar.Board.Act;
import editwar.radar.Board.Card;
import editwar.radar.Board.Status;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Pane;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.text.Text;
import javafx.scene.text.TextFlow;

import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static editwar.desktop.Ui.label;

/** The article picked in the list: what happened, between whom, when, and every undo. */
final class ArticleView extends VBox {
    private static final int MAX_BARS = 6;
    private static final int MAX_UNDOS = 40;
    /** Revision numbers in an editor's summary are set in the figures' typeface. */
    private static final Pattern REVISION = Pattern.compile("\\d{6,}");

    interface Actions {
        void browse(String url);
        void follow(Card c);
        void hide(Card c);
    }

    private final Actions actions;
    private UndoChart chart;

    ArticleView(Actions actions) {
        super(12);
        this.actions = actions;
    }

    void clear() { getChildren().clear(); }

    /** The parts are made anew each time; a control in use keeps the keyboard. */
    void show(Card c, long now, boolean recording, boolean followed) {
        Node focused = getScene() == null ? null : getScene().getFocusOwner();
        String focusedId = focused != null && contains(focused) ? focused.getId() : null;
        if (chart != null) chart.hideTip();
        chart = new UndoChart(c, now, !recording);
        getChildren().setAll(head(c, now, recording), buttons(c, recording, followed), participants(c),
                panel("Timeline", chart), undos(c, recording));
        if (focusedId != null && lookup("#" + focusedId) instanceof Node again) again.requestFocus();
    }

    private boolean contains(Node n) {
        while (n != null && n != this) n = n.getParent();
        return n != null;
    }

    private static Node head(Card c, long now, boolean recording) {
        boolean heating = c.status() == Status.HEATING;
        String state = recording ? heating ? "Heating up in the recording" : "Edit war in the recording"
                : heating ? "Heating up" : Sections.active(c, now) ? "Edit war happening now" : "Edit war earlier today";
        HBox status = new HBox(0, label(state, "state", heating ? "warm" : "cool"),
                label("  ·  " + Words.language(c.domain()) + " Wikipedia", "small", "muted"));
        status.setAlignment(Pos.BASELINE_LEFT);
        return new VBox(4, Ui.paragraph(c.title(), "title"), status, Ui.paragraph(Words.sentence(c), "sentence"));
    }

    private Node buttons(Card c, boolean recording, boolean followed) {
        FlowPane row = new FlowPane(6, 6,
                named("open", Ui.primary("Read", () -> actions.browse(Words.pageUrl(c)))),
                named("history", Ui.button("History", () -> actions.browse(Words.historyUrl(c)))),
                named("talk", Ui.button("Discussion page", () -> actions.browse(Words.talkUrl(c)))));
        if (!recording) {
            Button follow = named("follow", Ui.button(followed ? "Stop following" : "Follow", () -> actions.follow(c)));
            follow.setTooltip(new Tooltip("F"));
            Button hide = named("hide", Ui.button("Hide", () -> actions.hide(c)));
            hide.setTooltip(new Tooltip("H"));
            row.getChildren().addAll(follow, hide);
        }
        VBox.setMargin(row, new Insets(0, 0, 4, 0));
        return row;
    }

    private static Button named(String id, Button b) {
        b.setId(id);
        return b;
    }

    private static VBox panel(String heading, Node... content) {
        VBox p = new VBox(10, label(heading, "heading"));
        p.getChildren().addAll(content);
        p.getStyleClass().add("panel");
        return p;
    }

    // ------------------------------------------------------------------ who undid whom how often

    private static Node participants(Card c) {
        VBox p = panel("Participants");
        if (c.mutual()) {
            int max = Math.max(c.aToB(), c.bToA());
            p.getChildren().addAll(bar(c.userA(), c.userB(), c.aToB(), max, "a"), bar(c.userB(), c.userA(), c.bToA(), max, "b"));
            return p;
        }
        Map<String, Integer> undone = new HashMap<>();
        for (Act a : c.acts()) {
            if (a.reverter().equals(c.userA())) for (String editor : a.reverted()) undone.merge(editor, 1, Integer::sum);
        }
        List<Map.Entry<String, Integer>> most = undone.entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey())).toList();
        for (Map.Entry<String, Integer> e : most.subList(0, Math.min(MAX_BARS, most.size()))) {
            p.getChildren().add(bar(c.userA(), e.getKey(), e.getValue(), most.getFirst().getValue(), "a"));
        }
        if (most.size() > MAX_BARS) p.getChildren().add(label("and " + (most.size() - MAX_BARS) + " more editors", "muted"));
        return p;
    }

    private static Node bar(String from, String to, int undos, int max, String side) {
        Label who = label(from, "side-" + side);
        who.setMaxWidth(170);
        Label target = label("undid " + Words.directed(to), "second");
        target.setMinWidth(0);
        HBox names = new HBox(5, who, target);
        names.setPrefWidth(300);
        names.setMinWidth(190);
        names.setMaxWidth(300);

        Region fill = Ui.region("bar-" + side);
        Pane track = new Pane(fill) {
            @Override
            protected void layoutChildren() { fill.resizeRelocate(0, 0, Math.max(8, getWidth() * undos / Math.max(1, max)), 8); }
        };
        track.getStyleClass().add("bar-track");
        track.setMinSize(40, 8);
        track.setMaxHeight(8);
        HBox.setHgrow(track, Priority.ALWAYS);

        Label count = label(Words.times(undos), "mono", "small");
        count.setMinWidth(62);
        count.setAlignment(Pos.CENTER_RIGHT);
        HBox row = new HBox(12, names, track, count);
        row.setAlignment(Pos.CENTER_LEFT);
        return row;
    }

    // ------------------------------------------------------------------ every undo, newest first

    private Node undos(Card c, boolean recording) {
        Label heading = label("Undos", "heading");
        heading.setPadding(new Insets(0, 0, 10, 0));
        VBox p = new VBox(heading);
        p.getStyleClass().addAll("panel", "log");
        c.acts().reversed().stream().limit(MAX_UNDOS).forEach(a -> p.getChildren().add(undo(c, a)));
        if (!recording && !c.historyChecked()) p.getChildren().add(note("Loading earlier edits…"));
        int older = c.acts().size() - MAX_UNDOS;
        if (older > 0) p.getChildren().add(note(older + " older undos not shown"));
        return p;
    }

    private Node undo(Card c, Act a) {
        Label time = label(Words.clock(a.ts()), "mono", "small", "muted");
        time.setMinWidth(44);
        time.setPadding(new Insets(1, 0, 0, 0));

        VBox text = new VBox(3, names(c, a));
        text.setMinWidth(0);
        HBox.setHgrow(text, Priority.ALWAYS);
        String summary = Words.summary(a.summary());
        if (!summary.isEmpty()) text.getChildren().add(summary(summary));

        Button diff = named("diff-" + a.revId(), Ui.ghost("View", () -> actions.browse(Words.diffUrl(c.domain(), a.revId()))));
        HBox.setMargin(diff, new Insets(-4, -8, -4, 0));     // its words, not its box, line up with the row
        HBox row = new HBox(12, time, text, diff);
        row.getStyleClass().add("act");
        return row;
    }

    /** "Ann undid Bob and Carol", or "Ann undid Bob and 3 others". */
    private static HBox names(Card c, Act a) {
        HBox names = new HBox(5, editor(c, a.reverter(), 190), Ui.keepWidth(label("undid", "second")));
        List<String> undone = a.reverted().stream()
                .sorted(Comparator.comparing(editor -> side(c, editor).equals("strong"))).toList();     // the two sides first
        names.getChildren().add(editor(c, undone.getFirst(), 260));
        if (undone.size() == 2) names.getChildren().addAll(label("and", "second"), editor(c, undone.get(1), 260));
        if (undone.size() > 2) names.getChildren().add(label("and " + (undone.size() - 1) + " others", "second"));
        return names;
    }

    private static Label editor(Card c, String name, double maxWidth) {
        Label l = label(name, side(c, name));
        l.setMaxWidth(maxWidth);
        return l;
    }

    /** An editor's colour, the same in all three panels. */
    private static String side(Card c, String editor) {
        return editor.equals(c.userA()) ? "side-a" : editor.equals(c.userB()) ? "side-b" : "strong";
    }

    private static Label note(String text) {
        Label l = label(text, "meta");
        l.setPadding(new Insets(6, 0, 12, 0));
        return l;
    }

    private static Node summary(String text) {
        String s = Words.directed(text);
        TextFlow flow = new TextFlow();
        Matcher m = REVISION.matcher(s);
        int at = 0;
        while (m.find()) {
            flow.getChildren().addAll(text(s.substring(at, m.start()), "log-text"), text(m.group(), "log-rev"));
            at = m.end();
        }
        flow.getChildren().add(text(s.substring(at), "log-text"));
        return flow;
    }

    private static Text text(String s, String css) {
        Text t = new Text(s);
        t.getStyleClass().addAll("text", css);
        Ui.oneFont(t, s);
        return t;
    }
}
