package editwar.desktop;

import editwar.AppFolders;
import editwar.Json;
import editwar.model.Alert;
import editwar.radar.Board.Card;
import editwar.radar.LiveEngine;
import editwar.radar.Radar.Link;
import editwar.radar.Radar.Snapshot;
import editwar.radar.Replay;
import editwar.radar.Settings;
import editwar.radar.Store;
import javafx.animation.Animation;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.css.PseudoClass;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.geometry.Rectangle2D;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Alert.AlertType;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ComboBoxBase;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.MenuButton;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextInputControl;
import javafx.scene.control.skin.VirtualFlow;
import javafx.scene.image.Image;
import javafx.scene.input.InputEvent;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.text.Font;
import javafx.stage.FileChooser;
import javafx.stage.Screen;
import javafx.stage.Stage;
import javafx.util.Duration;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** The desktop window. It opens straight into the live view; recordings are a separate, labelled mode. */
public class EditWarApp extends Application {
    private static final double WIDTH = 1220, HEIGHT = 800;
    /** Room for what the system draws around the window. */
    private static final double TITLE_BAR = 40, BORDER = 8;
    private static final double SIDEBAR = 320, COLUMN = 780;
    private static final int LIGHT_FRAME = 0xf4f4f5, DARK_FRAME = 0x111113;
    /** How long a newly opened view goes on showing the most current article by itself. */
    private static final long FOLLOW_START_MS = 90_000, FOLLOW_SWITCH_MS = 5_000;
    private static final long UNATTENDED_MS = 5 * 60_000;
    /** "3 min ago" is brought up to date this often, even if nothing happens. */
    private static final long LIST_AGES_MS = 15_000, ARTICLE_AGES_MS = 30_000;

    private Stage stage;
    private Store store;
    private Settings settings;
    private LiveEngine live;
    private Replay replay;              // null while the live view is shown
    private Snapshot snap;

    private Toolbar toolbar;
    private final Label bannerText = Ui.paragraph("");
    private final HBox banner = new HBox(14);
    private final ListView<Object> list = new ListView<>();
    private final Label placeholder = Ui.paragraph("", "muted");
    private final ArticleView article = new ArticleView(new ArticleView.Actions() {
        @Override public void browse(String url) { EditWarApp.this.browse(url); }
        @Override public void follow(Card c) { EditWarApp.this.follow(c); }
        @Override public void hide(Card c) { EditWarApp.this.hide(c); }
    });
    private final ScrollPane articleScroll = new ScrollPane();

    private String selectedKey;
    private long followTopUntil;        // until the user picks something, show the most current article
    private long lastInput = System.currentTimeMillis();
    private Card shownCard;
    private long shownAt;
    private boolean updating;           // the selection is being set by the program, not the user
    private long listRefreshedMs;
    private int openRequest;            // a newer request or "Back to live" makes an older one stale
    private String opening;             // shown while a recording is being looked through
    private String recordingName;
    private long seenSkips;
    private boolean skipping;
    private long refreshes;
    private boolean titleBarPainted;

    @Override
    public void start(Stage primary) throws Exception {
        stage = primary;
        SelfCheck check = SelfCheck.requested(getParameters().getRaw(), this);
        Path folder = check == null ? stateDir() : check.stateDir();
        boolean alone;
        try {
            store = new Store(folder);
            alone = store.tryLock();
        } catch (IOException e) {
            if (check != null) throw e;
            System.err.println("Data folder cannot be used: " + e);
            message(AlertType.ERROR, "Edit-War Radar cannot start, because it cannot write to its folder:\n" + folder).showAndWait();
            Platform.exit();
            return;
        }
        if (!alone) {
            message(AlertType.INFORMATION, "Edit-War Radar is already open.").showAndWait();
            Platform.exit();
            return;
        }
        if (check == null) Launcher.startLog();
        // The rules are ours, not a setting: only the person's own choices are kept from the saved file.
        Settings saved = store.loadSettings();
        settings = new Settings();
        settings.dark = saved.dark;
        settings.language = saved.language;
        settings.followed = saved.followed;
        settings.hidden = saved.hidden;
        live = new LiveEngine(store, settings);
        if (startsLive() && (check == null || check.needsLiveFeed())) live.start();
        snap = liveSnapshot();

        for (String font : List.of("Inter", "InterMedium", "InterSemiBold", "JetBrainsMono", "RadarHebrewArabic")) {
            Font.loadFont(Ui.resource("/fonts/" + font + ".ttf"), 13);
        }
        Rectangle2D free = Screen.getPrimary().getVisualBounds();
        Scene scene = new Scene(frame(), Math.min(WIDTH, free.getWidth() - 2 * BORDER), Math.min(HEIGHT, free.getHeight() - TITLE_BAR - BORDER));
        scene.addEventFilter(InputEvent.ANY, e -> lastInput = System.currentTimeMillis());
        scene.addEventFilter(KeyEvent.KEY_PRESSED, this::key);
        stage.setTitle("Edit-War Radar");
        stage.getIcons().add(new Image(Ui.resource("/app.png")));
        stage.setMinWidth(Math.min(900, free.getWidth()));
        stage.setMinHeight(Math.min(560, free.getHeight()));
        stage.setScene(scene);
        applyTheme();
        stage.show();
        paintTitleBar();
        stage.toFront();
        list.requestFocus();
        followTopUntil = System.currentTimeMillis() + FOLLOW_START_MS;
        refresh();
        every(Duration.minutes(1), () -> System.out.println(Json.write(live.stats())));
        every(Duration.millis(500), this::refresh);
        if (check != null) check.start();
    }

    // The window check in src/test replaces these, so that it needs neither Wikipedia nor anybody's saved data.
    Path stateDir() throws Exception { return Store.defaultDir(); }
    boolean startsLive() { return true; }
    Snapshot liveSnapshot() { return live.snapshot(); }
    Map<String, Object> liveStats() { return live.stats(); }
    void browse(String url) { getHostServices().showDocument(url); }

    /** Calls again and again on the window's thread. */
    static Timeline every(Duration interval, Runnable action) {
        Timeline t = new Timeline(new KeyFrame(interval, e -> action.run()));
        t.setCycleCount(Animation.INDEFINITE);
        t.play();
        return t;
    }

    @Override
    public void stop() {
        if (replay != null) replay.close();
        if (live != null) live.close();
        if (store != null) store.close();
    }

    // ------------------------------------------------------------------ frame

    private BorderPane frame() {
        toolbar = new Toolbar(settings, () -> Sections.listable(snap, settings, replay != null), new Toolbar.Actions() {
            @Override public void retry() { live.retryNow(); }
            @Override public void filterChanged() { refreshList(true); }
            @Override public void languagePicked(String code) {
                settings.language = code;
                settingsChanged();
            }
            @Override public void showHidden() {
                settings.hidden.clear();
                settingsChanged();
            }
            @Override public void exportList() { EditWarApp.this.exportList(); }
            @Override public void openRecording() { pickRecording(); }
            @Override public void switchTheme() {
                settings.dark = !settings.dark;
                savePreferences();
                applyTheme();
                paintTitleBar();
            }
        });
        Button back = Ui.primary("Back to live", this::backToLive);
        banner.getChildren().setAll(bannerText, Ui.spacer(), back);
        banner.setAlignment(Pos.CENTER_LEFT);
        banner.getStyleClass().add("banner");
        Ui.show(banner, false);

        BorderPane root = new BorderPane();
        root.setTop(new VBox(toolbar, banner));
        root.setLeft(sidebar());
        root.setCenter(articlePane());
        return root;
    }

    private Node sidebar() {
        placeholder.setPadding(new Insets(24));
        list.setPlaceholder(placeholder);
        list.setCellFactory(v -> new ArticleCell(() -> snap.now(), () -> replay != null));
        list.getSelectionModel().selectedItemProperty().addListener((o, was, is) -> {
            if (updating) return;
            followTopUntil = 0;
            if (is instanceof Card c) {
                selectedKey = c.key();
                show(c);
                articleScroll.setVvalue(0);
            }
        });
        Slim scroll = new Slim(list);
        VBox.setVgrow(scroll, Priority.ALWAYS);
        VBox side = new VBox(scroll);
        side.getStyleClass().add("side");
        side.setPrefWidth(SIDEBAR);
        side.setMinWidth(SIDEBAR);
        side.setMaxWidth(SIDEBAR);
        return side;
    }

    private Node articlePane() {
        article.setMaxWidth(COLUMN);
        StackPane canvas = new StackPane(article);
        canvas.getStyleClass().add("canvas");
        canvas.setAlignment(Pos.TOP_CENTER);
        PseudoClass narrow = PseudoClass.getPseudoClass("narrow");
        canvas.widthProperty().addListener((o, was, is) -> canvas.pseudoClassStateChanged(narrow, is.doubleValue() < 640));
        articleScroll.setContent(canvas);
        articleScroll.setFitToWidth(true);
        return new Slim(articleScroll);
    }

    /** Swaps the colour tokens under radar.css; menus, tooltips and dialogs take the window's style sheets when they open. */
    private void applyTheme() {
        String base = Ui.resource("/radar.css");
        int rgb = frameColour();
        Scene scene = stage.getScene();
        scene.setFill(Color.rgb(rgb >> 16, rgb >> 8 & 255, rgb & 255));
        scene.getStylesheets().setAll(settings.dark ? List.of(base, Ui.resource("/dark.css")) : List.of(base));
        Tint.DARK.set(settings.dark);
    }

    private void paintTitleBar() {
        if (AppFolders.WINDOWS) titleBarPainted = WindowsTitleBar.paint(settings.dark, frameColour());
        else titleBarPainted = MacWindow.paint(settings.dark, frameColour());
    }

    private int frameColour() { return settings.dark ? DARK_FRAME : LIGHT_FRAME; }

    // ------------------------------------------------------------------ refresh

    void refresh() {
        snap = replay != null ? replay.snapshot() : liveSnapshot();
        showStatus();
        refreshList(false);
    }

    private void showStatus() {
        boolean recording = replay != null;
        Ui.show(banner, recording);
        long skips = liveStats().get("skips_to_now") instanceof Number n ? n.longValue() : 0;
        skipping = Words.skipping(skipping, skips > seenSkips, liveSnapshot().link());
        seenSkips = skips;
        Words.Status status = Words.status(snap, !recording && skipping);
        toolbar.showStatus(status, opening != null ? opening : status.note(), snap.link() == Link.RECONNECTING);
        if (++refreshes % 5 == 0 && status.tone().equals("live") && !stage.isIconified()) toolbar.pulse();
        placeholder.setText(Words.placeholder(snap, recording, !toolbar.query().isBlank() || !settings.language.isEmpty()));
    }

    private void refreshList(boolean force) {
        List<Object> rows = Sections.arrange(snap, settings, toolbar.query(), replay != null);
        List<Card> cards = Sections.cards(rows);
        long now = System.currentTimeMillis();
        updating = true;
        try {
            if (force || !sameRows(rows, list.getItems())) {
                list.getItems().setAll(rows);
                listRefreshedMs = now;
            } else if (now - listRefreshedMs > LIST_AGES_MS) {
                list.refresh();
                listRefreshedMs = now;
            }
            // An untouched window keeps showing the most current article; a picked one is never replaced.
            boolean unattended = followTopUntil != 0 && now - lastInput > UNATTENDED_MS;
            if (!cards.isEmpty() && (selectedKey == null || now < followTopUntil || unattended)) selectedKey = cards.getFirst().key();
            int selected = indexOf(cards, selectedKey);
            if (selected < 0) {
                list.getSelectionModel().clearSelection();
                return;
            }
            Card c = cards.get(selected);
            if (list.getSelectionModel().getSelectedItem() != c) list.getSelectionModel().select(c);
            if (shownCard != c || now - shownAt > ARTICLE_AGES_MS) show(c);
        } finally {
            updating = false;
        }
    }

    /** An unchanged article keeps its card, so comparing by identity is enough. */
    private static boolean sameRows(List<Object> a, List<Object> b) {
        if (a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) {
            if (a.get(i) != b.get(i) && !(a.get(i) instanceof Sections.Heading h && h.equals(b.get(i)))) return false;
        }
        return true;
    }

    private static int indexOf(List<Card> cards, String key) {
        for (int i = 0; i < cards.size(); i++) if (cards.get(i).key().equals(key)) return i;
        return -1;
    }

    private void show(Card c) {
        boolean another = shownCard == null || !shownCard.key().equals(c.key());
        shownCard = c;
        shownAt = System.currentTimeMillis();
        double scrolled = articleScroll.getVvalue();
        article.show(c, snap.now(), replay != null, settings.followed.contains(c.key()));
        if (!another) Platform.runLater(() -> articleScroll.setVvalue(scrolled));
    }

    /** Shows nothing until the next refresh, and then the most current article. */
    private void startOver() {
        selectedKey = null;
        shownCard = null;
        article.clear();
        followTopUntil = System.currentTimeMillis() + FOLLOW_SWITCH_MS;
        refresh();
        refreshList(true);
    }

    // ------------------------------------------------------------------ keyboard

    /** Up and down move between articles from anywhere, F follows and H hides the one shown. */
    private void key(KeyEvent e) {
        if (e.isShortcutDown() && e.getCode() == KeyCode.K) {
            toolbar.search().requestFocus();
            toolbar.search().selectAll();
            e.consume();
            return;
        }
        if (e.isShortcutDown() || e.isAltDown() || e.isControlDown() || e.isShiftDown()) return;
        Node focused = stage.getScene().getFocusOwner();
        boolean menu = focused instanceof ComboBoxBase || focused instanceof MenuButton;     // they use the arrows themselves
        boolean canAct = !(focused instanceof TextInputControl) && replay == null && shownCard != null;
        boolean used = switch (e.getCode()) {
            case ESCAPE -> focused == toolbar.search() && leaveSearch();
            case UP -> !menu && move(-1);
            case DOWN -> !menu && move(1);
            case F -> canAct && follow(shownCard);
            case H -> canAct && hide(shownCard);
            default -> false;
        };
        if (used) e.consume();
    }

    // Each returns true: the key was used.

    private boolean leaveSearch() {
        toolbar.search().clear();
        list.requestFocus();
        return true;
    }

    private boolean move(int step) {
        List<Card> cards = Sections.cards(list.getItems());
        if (cards.isEmpty()) return true;
        int at = indexOf(cards, selectedKey);
        list.getSelectionModel().select(cards.get(at < 0 ? 0 : Math.clamp(at + step, 0, cards.size() - 1)));
        // Scroll only as far as needed; the first article brings its section's heading along.
        int row = list.getSelectionModel().getSelectedIndex();
        if (row >= 0 && list.lookup(".virtual-flow") instanceof VirtualFlow<?> flow) flow.scrollTo(row == 1 ? 0 : row);
        list.requestFocus();
        return true;
    }

    private boolean follow(Card c) {
        followTopUntil = 0;
        if (!settings.followed.remove(c.key())) settings.followed.add(c.key());
        settingsChanged();
        show(c);
        return true;
    }

    /** Hides an article and goes on to the next one in the list. */
    private boolean hide(Card c) {
        List<Card> cards = Sections.cards(list.getItems());
        int at = indexOf(cards, c.key());
        int next = at + 1 < cards.size() ? at + 1 : at - 1;
        selectedKey = at < 0 || next < 0 ? null : cards.get(next).key();
        followTopUntil = 0;
        shownCard = null;
        article.clear();
        settings.hidden.add(c.key());
        settings.followed.remove(c.key());
        settingsChanged();
        articleScroll.setVvalue(0);
        if (stage.getScene().getFocusOwner() == null) list.requestFocus();
        return true;
    }

    // ------------------------------------------------------------------ actions

    private void settingsChanged() {
        savePreferences();
        refreshList(true);
    }

    private void savePreferences() {
        try {
            store.saveSettings(settings);
        } catch (IOException e) {
            System.err.println("Saving settings failed: " + e);
        }
    }

    private void pickRecording() {
        FileChooser chooser = new FileChooser();
        File examples = Recordings.examples().toFile();
        if (examples.isDirectory()) chooser.setInitialDirectory(examples);
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("Stream recordings", "*.jsonl", "*.gz"));
        File picked = chooser.showOpenDialog(stage);
        if (picked == null) return;
        openRecording(picked.toPath(), picked.getName(), result -> {
            if (!result.ok()) message(AlertType.ERROR, result.message()).show();
        });
    }

    /**
     * Looks through the file away from the window's thread and switches to it only if it holds a recording; until
     * then, and if it does not, what was on screen stays. {@code then} is called on the window's thread.
     */
    void openRecording(Path file, String name, Consumer<Recordings.Check> then) {
        int request = ++openRequest;
        opening = "Opening " + name + "…";
        showStatus();
        Thread.ofPlatform().daemon().name("open-recording").start(() -> {
            Recordings.Check result = Recordings.check(file);
            Platform.runLater(() -> {
                if (request != openRequest) return;
                opening = null;
                if (result.ok()) play(file, name, result.message());
                else refresh();
                then.accept(result);
            });
        });
    }

    private void play(Path file, String name, String problem) {
        if (replay != null) replay.close();
        replay = new Replay(file, name, settings);
        recordingName = name;
        bannerText.setText("Recording: " + name + (problem.isEmpty() ? "" : "  ·  " + problem));
        startOver();
    }

    void backToLive() {
        openRequest++;
        opening = null;
        if (replay != null) replay.close();
        replay = null;
        startOver();
    }

    private void exportList() {
        FileChooser chooser = new FileChooser();
        chooser.setInitialFileName(replay == null ? "edit-wars-live.csv" : "edit-wars-recording.csv");
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("CSV files", "*.csv"));
        File picked = chooser.showSaveDialog(stage);
        if (picked == null) return;
        Path file = ListExport.named(picked.toPath());
        // The save window asked about the name as typed, not about the one with the ending.
        if (!file.equals(picked.toPath()) && Files.exists(file) && message(AlertType.CONFIRMATION,
                "“" + file.getFileName() + "” already exists. Replace it?").showAndWait().orElse(null) != ButtonType.OK) return;
        ListExport.Outcome result = exportTo(file);
        message(result.ok() ? AlertType.INFORMATION : AlertType.ERROR, result.message()).show();
    }

    /** Saves the alerts of the articles now listed. */
    ListExport.Outcome exportTo(Path file) {
        return ListExport.save(file, listedAlerts(), settings.detector(), replay == null ? "live" : "recording: " + recordingName);
    }

    List<Alert> listedAlerts() {
        return Sections.cards(list.getItems()).stream().flatMap(c -> c.alerts().stream()).toList();
    }

    private javafx.scene.control.Alert message(AlertType type, String text) {
        javafx.scene.control.Alert dialog = new javafx.scene.control.Alert(type, text);
        dialog.setHeaderText(null);
        dialog.setGraphic(null);
        if (stage.getScene() == null) return dialog;        // before the window exists
        dialog.initOwner(stage);
        dialog.getDialogPane().getStylesheets().setAll(stage.getScene().getStylesheets());
        dialog.setOnShown(e -> {
            dialog.getDialogPane().lookupAll(".button").forEach(n -> {
                if (n instanceof Button b) Tint.on(b, b.isDefaultButton() ? Tint.Role.PRIMARY : Tint.Role.CONTROL);
            });
            if (AppFolders.WINDOWS) paintTitleBar();
        });
        return dialog;
    }

    // ------------------------------------------------------------------ for SelfCheck

    Snapshot shown() { return snap; }

    /** The recording being shown, or null. */
    Replay replay() { return replay; }

    Scene scene() { return stage.getScene(); }

    boolean titleBarPainted() { return titleBarPainted; }

    void scrollArticle(double to) { articleScroll.setVvalue(to); }
}
