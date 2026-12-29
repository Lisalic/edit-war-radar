package editwar.desktop;

import editwar.AppFolders;
import editwar.radar.Board.Card;
import editwar.radar.Settings;
import javafx.animation.FadeTransition;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.MenuButton;
import javafx.scene.control.MenuItem;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.shape.SVGPath;
import javafx.scene.text.Font;
import javafx.scene.text.Text;
import javafx.util.Duration;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Supplier;

/** The strip along the top: state of the connection, search, language, menu and light or dark. */
final class Toolbar extends HBox {
    private static final String ALL_LANGUAGES = "All languages";
    private static final String MAGNIFIER =
            "M6.2 1.5 A4.7 4.7 0 1 0 6.2 10.9 A4.7 4.7 0 1 0 6.2 1.5 M9.7 9.7 L12.8 12.8";
    private static final String SUN = "M7 4.2 A2.8 2.8 0 1 0 7 9.8 A2.8 2.8 0 1 0 7 4.2 M7 0.8 V1.6 M7 12.4 V13.2 "
            + "M0.8 7 H1.6 M12.4 7 H13.2 M2.6 2.6 L3.2 3.2 M10.8 10.8 L11.4 11.4 M2.6 11.4 L3.2 10.8 M10.8 3.2 L11.4 2.6";
    private static final String MOON = "M12.6 8.3 A5.8 5.8 0 1 1 5.7 1.4 A4.6 4.6 0 0 0 12.6 8.3 Z";

    interface Actions {
        void retry();
        /** The search text or the language has changed. */
        void filterChanged();
        void languagePicked(String code);
        void showHidden();
        void exportList();
        void openRecording();
        void switchTheme();
    }

    private final Settings settings;
    private final Actions actions;
    private final Supplier<List<Card>> cards;
    private final Region dot = Ui.region("dot");
    private final Label state = new Label();
    private final HBox pill = new HBox(6, dot, state);
    private final Label note = Ui.label("", "mono", "meta");
    private final Button retry;
    private final TextField search = new TextField();
    private final ComboBox<String> language = new ComboBox<>();
    private final Map<String, String> codes = new TreeMap<>();       // language name -> code
    private boolean filling;

    Toolbar(Settings settings, Supplier<List<Card>> cards, Actions actions) {
        super(12);
        this.settings = settings;
        this.cards = cards;
        this.actions = actions;
        retry = Ui.button("Try now", actions::retry);
        Ui.show(retry, false);
        pill.getStyleClass().add("pill");
        pill.setAlignment(Pos.CENTER_LEFT);
        Region rule = Ui.region("rule");
        note.textProperty().addListener((o, was, is) -> Ui.show(rule, !is.isEmpty()));
        Ui.show(rule, false);

        HBox left = new HBox(10, Ui.keepWidth(Ui.label("Edit-War Radar", "app-name")), Ui.keepWidth(pill), rule, note, retry);
        left.setAlignment(Pos.CENTER_LEFT);
        left.setMinWidth(0);
        HBox right = new HBox(6, searchBox(), languageBox(), menu(), themeButton());
        right.setAlignment(Pos.CENTER_RIGHT);
        getChildren().setAll(left, Ui.spacer(), Ui.keepWidth(right));
        setAlignment(Pos.CENTER_LEFT);
        getStyleClass().add("top");
    }

    String query() { return search.getText(); }

    TextField search() { return search; }

    void showStatus(Words.Status status, String text, boolean canRetry) {
        state.setText(status.pill());
        if (!pill.getStyleClass().contains(status.tone())) pill.getStyleClass().setAll("pill", status.tone());
        note.setText(text);
        Ui.show(retry, canRetry);
    }

    /** One soft blink of the dot: the feed is alive. */
    void pulse() {
        FadeTransition f = new FadeTransition(Duration.millis(450), dot);
        f.setFromValue(1);
        f.setToValue(0.35);
        f.setAutoReverse(true);
        f.setCycleCount(2);
        f.play();
    }

    private Node searchBox() {
        search.setPromptText("Find an article or editor");
        Ui.name(search, search.getPromptText());
        HBox.setHgrow(search, Priority.ALWAYS);
        Label hint = Ui.keepWidth(Ui.label(AppFolders.MAC ? "⌘K" : "Ctrl K", "hint"));
        hint.setMouseTransparent(true);
        Runnable showHint = () -> Ui.show(hint, !search.isFocused() && search.getText().isEmpty());
        search.focusedProperty().addListener(o -> showHint.run());
        search.textProperty().addListener(o -> {
            showHint.run();
            actions.filterChanged();
        });
        HBox box = new HBox(6, Ui.icon(MAGNIFIER), search, hint);
        box.setAlignment(Pos.CENTER_LEFT);
        box.getStyleClass().add("search");
        box.setOnMousePressed(e -> search.requestFocus());
        box.setMinWidth(210);
        box.setMaxWidth(210);
        return box;
    }

    private Node languageBox() {
        Tint.on(language, Tint.Role.CONTROL);
        Ui.name(language, "Language");
        language.valueProperty().addListener((o, was, is) -> fitLanguage());
        fillLanguages();
        language.setOnShowing(e -> fillLanguages());
        language.setOnAction(e -> {
            if (!filling) actions.languagePicked(codes.getOrDefault(language.getValue(), ""));
        });
        return Ui.keepWidth(language);
    }

    /** Only languages with something to show, and the one picked. */
    private void fillLanguages() {
        codes.clear();
        for (Card c : cards.get()) codes.put(Words.language(c.domain()), c.language());
        String picked = ALL_LANGUAGES;
        if (!settings.language.isEmpty()) {
            picked = Words.language(settings.language + ".wikipedia.org");
            codes.put(picked, settings.language);
        }
        List<String> names = new ArrayList<>(List.of(ALL_LANGUAGES));
        names.addAll(codes.keySet());
        filling = true;
        if (!names.equals(language.getItems())) {
            language.getItems().setAll(names);
            language.setValue(null);        // the box forgets its text with the old items, and shows it only for a new value
        }
        language.setValue(picked);
        filling = false;
    }

    /** As wide as the language shown, not as the longest one. */
    private void fitLanguage() {
        Text t = new Text(language.getValue());
        t.setFont(Font.font("Inter", 12.5));
        language.setPrefWidth(Math.ceil(t.getLayoutBounds().getWidth()) + 37);
    }

    private Node menu() {
        MenuItem hidden = Ui.item("Show hidden articles", actions::showHidden);
        hidden.setVisible(!settings.hidden.isEmpty());
        MenuButton menu = new MenuButton("More", null, hidden, Ui.item("Export list…", actions::exportList),
                Ui.item("Open recording…", actions::openRecording));
        menu.setOnShowing(e -> hidden.setVisible(!settings.hidden.isEmpty()));
        Tint.on(menu, Tint.Role.CONTROL);
        return Ui.keepWidth(menu);
    }

    /** Shows what a click gives. */
    private Node themeButton() {
        SVGPath sun = Ui.icon(SUN), moon = Ui.icon(MOON);
        Tooltip tip = new Tooltip();
        Button b = Ui.button("", () -> { });
        Runnable face = () -> {
            b.setGraphic(settings.dark ? sun : moon);
            tip.setText(settings.dark ? "Light mode" : "Dark mode");
            b.setAccessibleText(tip.getText());
        };
        face.run();
        b.setOnAction(e -> {
            actions.switchTheme();
            face.run();
        });
        b.setId("theme");
        b.getStyleClass().add("icon-only");
        b.setTooltip(tip);
        return b;
    }
}
