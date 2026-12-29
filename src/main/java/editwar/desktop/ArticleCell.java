package editwar.desktop;

import editwar.radar.Board.Card;
import editwar.radar.Board.Status;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.control.ListCell;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;

import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

import static editwar.desktop.Ui.label;

/** One row of the list: a section heading or an article. */
final class ArticleCell extends ListCell<Object> {
    private static final long NEW_MS = 10 * 60_000;

    private final LongSupplier now;
    private final BooleanSupplier recording;
    private final Tint tint = Tint.on(this, Tint.Role.ROW);
    private String key;
    private boolean fresh;      // just given another article: its colour must not fade from the last one's

    ArticleCell(LongSupplier now, BooleanSupplier recording) {
        this.now = now;
        this.recording = recording;
        setPrefWidth(0);        // as wide as the list, never wider
        selectedProperty().addListener((o, was, is) -> tint.selected(is, fresh));
    }

    @Override
    protected void updateItem(Object item, boolean empty) {
        super.updateItem(item, empty);
        setText(null);
        setDisable(!(item instanceof Card));
        String newKey = item instanceof Card c ? c.key() : null;
        if (!Objects.equals(newKey, key)) {
            key = newKey;
            fresh = true;
            Platform.runLater(() -> fresh = false);
            tint.selected(isSelected() && newKey != null, true);
        }
        if (getGraphic() instanceof Region old) old.prefWidthProperty().unbind();
        if (empty || item == null) {
            setGraphic(null);
            setAccessibleText(null);
            return;
        }
        setAccessibleText(item instanceof Card c ? c.title() : ((Sections.Heading) item).title());
        Region row = item instanceof Card c ? article(c) : heading((Sections.Heading) item);
        row.prefWidthProperty().bind(widthProperty());
        setGraphic(row);
    }

    private static Region heading(Sections.Heading heading) {
        HBox h = new HBox(8, label(heading.title(), "section-title", heading.tone()));
        h.setAlignment(Pos.BASELINE_LEFT);
        h.getStyleClass().add("section");
        return h;
    }

    private Region article(Card c) {
        boolean current = c.status() == Status.HEATING || Sections.active(c, now.getAsLong());
        VBox number = new VBox(-1, label(Integer.toString(c.count()), "count", current ? "now" : "cool"), label("undos", "unit"));
        number.setAlignment(Pos.TOP_CENTER);
        number.setMinWidth(34);

        HBox title = new HBox(7, label(c.title(), "card-title"));
        ((Region) title.getChildren().getFirst()).setMinWidth(0);
        title.setAlignment(Pos.CENTER_LEFT);
        if (justFound(c)) title.getChildren().add(Ui.keepWidth(label("NEW", "badge")));

        String when = recording.getAsBoolean() ? Words.clock(c.lastTs()) : Words.ago(now.getAsLong() - c.lastTs());
        HBox where = new HBox(0, label(Words.language(c.domain()) + ", ", "meta"), label(when, "mono", "meta"));
        where.setAlignment(Pos.BASELINE_LEFT);

        VBox text = new VBox(2, title, label(Words.who(c), "small", "second"), where);
        text.setMinWidth(0);
        HBox.setHgrow(text, Priority.ALWAYS);
        HBox row = new HBox(12, number, text);
        row.getStyleClass().add("card");
        Region mark = Ui.region("tickmark");
        StackPane.setAlignment(mark, Pos.CENTER_LEFT);
        return new StackPane(row, mark);
    }

    private boolean justFound(Card c) {
        return !recording.getAsBoolean() && c.found() != null && c.found().live()
                && now.getAsLong() - c.found().foundMs() < NEW_MS;
    }
}
