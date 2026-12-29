package editwar.desktop;

import editwar.radar.Board;
import editwar.radar.Board.Act;
import editwar.radar.Board.Card;
import editwar.radar.Radar.Feed;
import editwar.radar.Radar.Link;
import editwar.radar.Radar.Snapshot;
import javafx.animation.PauseTransition;
import javafx.application.Application;
import javafx.event.Event;
import javafx.scene.AccessibleAttribute;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.SnapshotParameters;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.MenuButton;
import javafx.scene.control.TextField;
import javafx.scene.image.WritableImage;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.Region;
import javafx.scene.transform.Transform;
import javafx.stage.Screen;
import javafx.stage.Stage;
import javafx.stage.Window;
import javafx.util.Duration;

import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Drives the real window with invented live articles: sizes, keys, buttons, tooltip, fades and focus. No network and
 * no saved data. Run with {@code python3 scripts/desktop.py --window-check DIR}; pictures go to DIR.
 */
public class WindowCheck extends EditWarApp {
    private static final long NOW = System.currentTimeMillis(), MIN = 60_000;
    private static Path out;
    private final List<String> opened = new ArrayList<>();
    private final ArrayDeque<Runnable> steps = new ArrayDeque<>();
    private int passed;
    private boolean checked;
    private Stage stage;
    private Scene scene;
    private Snapshot shot;
    private Path state;
    private Object before;

    public static void main(String[] args) {
        out = Path.of(args[0]);
        Application.launch(WindowCheck.class);
    }

    @Override Path stateDir() throws Exception { return state = Files.createTempDirectory("editwar-window-check"); }
    @Override boolean startsLive() { return false; }
    @Override Snapshot liveSnapshot() { return shot == null ? shot = snapshot(day(false)) : shot; }
    @Override Map<String, Object> liveStats() { return Map.of("gap_wikis_open", 25, "gaps", 1); }
    @Override void browse(String url) { opened.add(url); }

    // ------------------------------------------------------------------ invented articles

    private static Snapshot snapshot(List<Card> cards) {
        return new Snapshot(Link.LIVE, null, NOW, NOW - 47 * MIN, 900, 57, 6.2, 9, 300, NOW, 21, 21, NOW - 24 * 60 * MIN, 0, 0, cards,
                List.of(new Feed("k", "en.wikipedia.org", "Paper Moon Festival", 0, 77, NOW - 4000, "Festival Fan", "Quiet Archivist")));
    }

    private static Act act(long rev, long minAgo, String by, String summary, String... undone) {
        return new Act(rev, NOW - minAgo * MIN, by, false, false, List.of(undone), false, "undo", summary, true);
    }

    private static Card pair(int id, String title, String lang, Board.Status st, String a, String b, boolean done, Act... acts) {
        int ab = (int) java.util.Arrays.stream(acts).filter(x -> x.reverter().equals(a) && x.reverted().contains(b)).count();
        int ba = (int) java.util.Arrays.stream(acts).filter(x -> x.reverter().equals(b) && x.reverted().contains(a)).count();
        return card(id, title, lang, st, a, b, ab, ba, ab + ba, List.of(), done, acts);
    }

    private static Card card(int id, String title, String lang, Board.Status st, String a, String b, int ab, int ba, int n,
                             List<String> others, boolean done, Act... acts) {
        return new Card(lang + "wiki|" + id, lang + "wiki", lang + ".wikipedia.org", id, title, 0, st, a, b, ab, ba, n, others,
                List.of(acts), List.of(), null, acts[0].ts(), acts[acts.length - 1].ts(), false, done);
    }

    private static List<Card> day(boolean more) {
        List<Card> l = new ArrayList<>(List.of(
                pair(1, "Lantern Bridge", "en", Board.Status.HEATING, "10lanternsocket", "Fkeorlebdkqoöwk", false,
                        act(1393689701, 27, "Fkeorlebdkqoöwk", "Better before", "10lanternsocket"),
                        act(1393689702, 22, "Passer By", "typo war, please stop", "Somebody Else"),
                        act(1393689703, 21, "10lanternsocket", "Undid revision [[Special:Diff/1393689701|1393689701]] by [[Special:Contributions/Fkeorlebdkqoöwk|Fkeorlebdkqoöwk]]", "Fkeorlebdkqoöwk")),
                pair(2, "Economy of the United Harbour Towns and Their Outlying Islands", "en", Board.Status.HEATING, "Old Timetable", "Signal Box 9", true,
                        act(21, 90, "Old Timetable", "", "Signal Box 9"), act(22, 50, "Signal Box 9", "Back to 1964", "Old Timetable")),
                card(3, "Маяк на мысе", "ru", Board.Status.WAR, "Смотритель", null, 0, 0, 4, List.of("Гость", "Ветер", "~2026-4411"), true,
                        act(31, 50, "Смотритель", "отмена правки 148820011", "Гость"), act(32, 40, "Смотритель", "", "Ветер"),
                        act(33, 30, "Смотритель", "", "Гость"), act(34, 12, "Смотритель", "источник?", "~2026-4411")),
                pair(4, "紙の月まつり", "ja", Board.Status.HEATING, "静かな書庫", "祭り好き", true,
                        act(41, 200, "静かな書庫", "出典が必要", "祭り好き"), act(42, 170, "祭り好き", "", "静かな書庫"))));
        for (int i = 5; i < (more ? 40 : 12); i++) {
            l.add(pair(i, "Quiet Station " + i, "de", Board.Status.HEATING, "Kartenfreund", "Uferweg", true,
                    act(i * 10, 200 + i, "Kartenfreund", "", "Uferweg"), act(i * 10 + 1, 100 + i, "Uferweg", "", "Kartenfreund")));
        }
        return l;
    }

    // ------------------------------------------------------------------ steps

    @Override
    public void start(Stage s) throws Exception {
        super.start(s);
        stage = s;
        scene = s.getScene();
        Files.createDirectories(out);
        script();
        Thread end = new Thread(() -> {
            try { Thread.sleep(50_000); } catch (InterruptedException e) { return; }
            System.out.println("WINDOW_CHECK_FAILED reason=did not finish");
            Runtime.getRuntime().halt(2);
        });
        end.setDaemon(true);
        end.start();
        next();
    }

    private void next() {
        PauseTransition p = new PauseTransition(Duration.millis(350));
        p.setOnFinished(e -> {
            try {
                Runnable r = steps.poll();
                if (r == null) {
                    System.out.println("WINDOW_CHECK_OK checks=" + passed);
                    System.out.flush();
                    Runtime.getRuntime().halt(0);
                }
                r.run();
                next();
            } catch (Throwable x) {
                x.printStackTrace(System.out);
                System.out.println("WINDOW_CHECK_FAILED reason=" + x.getMessage());
                System.out.flush();
                Runtime.getRuntime().halt(2);
            }
        });
        p.play();
    }

    private void is(Object want, Object got, String what) {
        if (!java.util.Objects.equals(want, got)) throw new AssertionError(what + ": wanted " + want + ", got " + got);
        passed++;
    }

    private void yes(boolean ok, String what) { is(true, ok, what); }

    private void press(KeyCode k) {
        Node n = scene.getFocusOwner();
        Event.fireEvent(n == null ? scene.getRoot() : n, new KeyEvent(KeyEvent.KEY_PRESSED, "", "", k, false, false, false, false));
    }

    private String title() { return ((Label) scene.lookup(".title")).getText(); }

    @SuppressWarnings("unchecked")
    private ListView<Object> list() { return (ListView<Object>) scene.lookup(".side .list-view"); }

    private Region region(String css) { return (Region) scene.lookup(css); }

    private Button button(String id) { return (Button) scene.lookup("#" + id); }

    /** The names Windows reads out: JavaFX takes them from the text of a row, and from the label of a field or menu. */
    private static Object spoken(Node n) {
        Object label = n.queryAccessibleAttribute(AccessibleAttribute.LABELED_BY);
        return (label instanceof Node l ? l : n).queryAccessibleAttribute(AccessibleAttribute.TEXT);
    }

    @SuppressWarnings("unchecked")
    private ComboBox<String> languages() { return (ComboBox<String>) scene.lookup(".top .combo-box-base"); }

    private String languageShown() {
        return languages().lookupAll(".list-cell").stream().map(n -> ((ListCell<?>) n).getText()).filter(java.util.Objects::nonNull)
                .findFirst().orElse("");
    }

    private void script() {
        steps.add(() -> {
            var free = Screen.getPrimary().getVisualBounds();
            yes(stage.getY() >= free.getMinY() && stage.getY() + stage.getHeight() <= free.getMaxY() + 1
                    && stage.getX() >= free.getMinX() && stage.getX() + stage.getWidth() <= free.getMaxX() + 1,
                    "the window fits the screen: " + stage.getY() + " + " + stage.getHeight() + " in " + free);
            is("Find an article or editor", spoken(scene.lookup(".top .text-field")), "name of the search field");
            is("Language", spoken(languages()), "name of the language menu");
            yes(list().lookupAll(".list-cell").stream().anyMatch(n -> "Маяк на мысе".equals(spoken(n))), "rows have names");
            is("Маяк на мысе", title(), "the war comes first");
            is(320.0, region(".side").getWidth(), "sidebar width");
            is(44.0, region(".top").getHeight(), "toolbar height");
            for (String c : List.of(".search", ".top .combo-box-base", ".top .menu-button", "#theme")) is(28.0, region(c).getHeight(), c);
            for (String id : List.of("open", "history", "talk", "follow", "hide")) is(28.0, button(id).getHeight(), id);
            for (Node n : scene.getRoot().lookupAll(".label")) {
                String t = n instanceof Label l ? l.getText() : "";
                yes(!t.matches(".*(judgement|Latest undo|Missed edits|Earlier undos|Last 24 hours|watched since|behind|One undo short|Grey:|no account|before launch|Spotted).*"), "removed text: " + t);
            }
            is(28.0, region("#theme").getWidth(), "theme button width");
            is(210.0, region(".search").getWidth(), "search width");
            System.out.println("language_width=" + region(".top .combo-box-base").getWidth() + " menu_width=" + region(".menu-button").getWidth());
            is(8.0, region(".bar-a").getHeight(), "bar height");
            is("6 edits/s · 57 total", ((Label) scene.lookup(".top .meta")).getText(), "throughput");
            for (String f : List.of(".app-name:Inter Medium", ".title:Georgia", ".card-title:Georgia", ".count:JetBrains Mono", ".second:Inter")) {
                String[] p = f.split(":");
                is(p[1], ((Label) scene.lookup(p[0])).getFont().getFamily(), p[0] + " font");
            }
            picture("1-one-sided");
            press(KeyCode.DOWN);
        });
        steps.add(() -> {
            is("Lantern Bridge", title(), "down");
            is(1L, scene.getRoot().lookupAll(".list-cell").stream().filter(n -> n.getPseudoClassStates().toString().contains("selected"))
                    .filter(n -> n.getStyle().contains("255,255,255,1.000")).count(), "one selected row, faded to white");
            picture("2-two-sided");
            press(KeyCode.UP);
            is("Маяк на мысе", title(), "up");
            press(KeyCode.UP);
            is("Маяк на мысе", title(), "up at the top stays");
            press(KeyCode.DOWN);
        });
        steps.add(() -> {
            UndoChart c = (UndoChart) scene.lookup(".axis").getParent();
            Region t = region(".tick-a"), b = region(".tick-b");
            yes(t.getLayoutY() < region(".axis").getLayoutY() && b.getLayoutY() > region(".axis").getLayoutY(), "sides above and below");
            hoverChart(c, t.getLayoutX());
            yes(c.tipText().matches("\\d\\d:\\d\\d:\\d\\d 10lanternsocket undid Fkeorlebdkqoöwk"), "tooltip: " + c.tipText());
            picture("tooltip", Window.getWindows().get(Window.getWindows().size() - 1).getScene().getRoot());
            is(List.of("side-a", "side-b"), scene.getRoot().lookupAll(".act").stream().skip(0).findFirst().map(n -> n.lookupAll(".label").stream()
                    .flatMap(l -> l.getStyleClass().stream()).filter(x -> x.startsWith("side-")).toList()).orElseThrow(), "names in the log have their side's colour");
            hoverChart(c, t.getLayoutX() - 60);
            is("", c.tipText(), "tooltip gone");
            for (String id : List.of("open", "history", "talk")) button(id).fire();
            is(List.of("https://en.wikipedia.org/w/index.php?curid=1", "https://en.wikipedia.org/w/index.php?curid=1&action=history",
                    "https://en.wikipedia.org/w/index.php?title=Talk%3ALantern+Bridge"), opened, "article links");
            opened.clear();
            button("diff-1393689703").fire();
            is(List.of("https://en.wikipedia.org/w/index.php?diff=1393689703&oldid=prev"), opened, "View opens the edit");
            button("follow").requestFocus();
            press(KeyCode.F);
            is("Stop following", button("follow").getText(), "F follows");
            yes(scene.getFocusOwner() == button("follow"), "focus stays on the button");
        });
        steps.add(() -> {
            is("Following", ((Label) scene.lookup(".section-title")).getText(), "following section");
            press(KeyCode.F);
            is("Follow", button("follow").getText(), "F again stops");
            TextField f = (TextField) scene.lookup(".top .text-field");
            f.requestFocus();
            press(KeyCode.F);
            press(KeyCode.H);
            is("Follow", button("follow").getText(), "typing F does not follow");
            is("Lantern Bridge", title(), "typing H does not hide");
            f.setText("timetable");
        });
        steps.add(() -> {
            is(2, list().getItems().size(), "search leaves one article");
            picture("3-search");
            press(KeyCode.DOWN);
            yes(title().startsWith("Economy"), "down from the search field");
            yes(scene.getFocusOwner() == list(), "and into the list");
            ((TextField) scene.lookup(".top .text-field")).clear();
            is("Lantern Bridge", ((Card) list().getItems().get(3)).title(), "list is whole again");
            press(KeyCode.UP);
            is("Lantern Bridge", title(), "back up");
            press(KeyCode.H);
            yes(title().startsWith("Economy"), "H hides and goes on to the next: " + title());
            yes(list().getItems().stream().noneMatch(o -> o instanceof Card c && c.title().equals("Lantern Bridge")), "hidden");
            ((MenuButton) scene.lookup(".menu-button")).getItems().stream().filter(i -> "Show hidden articles".equals(i.getText()))
                    .findFirst().orElseThrow().fire();
            yes(list().getItems().stream().anyMatch(o -> o instanceof Card c && c.title().equals("Lantern Bridge")), "shown again");
            hover(button("history"), true);
        });
        steps.add(() -> {
            yes(button("history").getStyle().contains("244,244,245"), "hover colour: " + button("history").getStyle());
            hover(button("history"), false);
            long t0 = System.nanoTime();
            var watch = new javafx.animation.AnimationTimer() {
                boolean between;
                @Override public void handle(long now) {
                    String st = button("history").getStyle();
                    if (st.contains("255,255,255")) {
                        long ms = (System.nanoTime() - t0) / 1_000_000;
                        System.out.println("fade_ms=" + ms + " in_between=" + between);
                        checked = between && ms < 260;
                        stop();
                    } else if (!st.contains("244,244,245")) between = true;
                }
            };
            watch.start();
        });
        steps.add(() -> {
            yes(checked, "hover fades out");
            stage.setWidth(900);
            stage.setHeight(600);
        });
        steps.add(() -> {
            is(button("open").getLayoutY(), button("hide").getLayoutY(), "one row of buttons in the smallest window");
            picture("4-smallest-window");
            for (int i = 0; i < 12; i++) press(KeyCode.DOWN);
            is("Quiet Station 11", title(), "to the end");
        });
        steps.add(() -> {
            yes(list().lookupAll(".card-title").stream().anyMatch(n -> ((Label) n).getText().equals("Quiet Station 11")
                    && n.localToScene(n.getBoundsInLocal()).getMaxY() < scene.getHeight()), "last row scrolled into view");
            stage.setWidth(1800);
            stage.setHeight(1000);
            shot = snapshot(day(true));
            for (int i = 0; i < 40; i++) press(KeyCode.UP);
        });
        steps.add(() -> {
            yes(region(".panel").getWidth() <= 780, "column width " + region(".panel").getWidth());
            picture("5-wide-window");
            stage.setWidth(1220);
            stage.setHeight(800);
            press(KeyCode.DOWN);
            press(KeyCode.TAB);
        });
        steps.add(() -> {
            System.out.println("focus_after_tab=" + scene.getFocusOwner());
            Event.fireEvent(scene.getFocusOwner(), new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.TAB, false, false, false, false));
            Event.fireEvent(scene.getFocusOwner(), new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.TAB, false, false, false, false));
        });
        steps.add(() -> {
            // The ring needs macOS to give this window the keyboard, which a check must not demand: show it by hand.
            for (Node n : List.of(button("open"), button("talk"), list(), scene.lookup(".menu-button"), scene.lookup(".top .combo-box-base"),
                    button("diff-1393689703"))) n.pseudoClassStateChanged(javafx.css.PseudoClass.getPseudoClass("focus-visible"), true);
            scene.lookup(".search").pseudoClassStateChanged(javafx.css.PseudoClass.getPseudoClass("focus-within"), true);
        });
        steps.add(() -> {
            picture("6-keyboard-focus");
            ((MenuButton) scene.lookup(".menu-button")).show();
        });
        steps.add(() -> {
            is(List.of("Export list…", "Open recording…"), ((MenuButton) scene.lookup(".menu-button")).getItems().stream()
                    .filter(i -> i.isVisible()).map(i -> i.getText()).toList(), "menu");
            picture("7-menu", Window.getWindows().get(Window.getWindows().size() - 1).getScene().getRoot());
            ((MenuButton) scene.lookup(".menu-button")).hide();
        });
        steps.add(() -> {
            for (Node n : List.of(button("open"), button("talk"), list(), scene.lookup(".menu-button"), scene.lookup(".top .combo-box-base"),
                    button("diff-1393689703"))) n.pseudoClassStateChanged(javafx.css.PseudoClass.getPseudoClass("focus-visible"), false);
            scene.lookup(".search").pseudoClassStateChanged(javafx.css.PseudoClass.getPseudoClass("focus-within"), false);
            list().requestFocus();
            Event.fireEvent(list(), new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.K, false, false, false, true));
            TextField f = (TextField) scene.lookup(".search .text-field");
            yes(scene.getFocusOwner() == f, "command-K goes to the search field");
            f.setText("harbour");
            press(KeyCode.ESCAPE);
            is("", f.getText(), "escape clears it");
            yes(scene.getFocusOwner() == list(), "and goes back to the list");
            hover(scene.lookup(".side .slim"), true);
        });
        steps.add(() -> {
            Region thumb = region(".side .slim-thumb");
            is(6.0, thumb.getWidth(), "scroll bar width");
            is(1.0, thumb.getOpacity(), "scroll bar shows on hover");
            is(list().getWidth(), region(".side .list-cell").getWidth(), "rows use the whole sidebar");
            hover(scene.lookup(".side .slim"), false);
            before = List.of(scene.lookup("#open").localToScene(0, 0), scene.lookup(".axis").localToScene(0, 0));
            button("theme").fire();
            shade(0x111113, ".top", "dark toolbar at once");
        });
        steps.add(() -> {
            is(0.0, region(".side .slim-thumb").getOpacity(), "scroll bar gone again");
            is(before, List.of(scene.lookup("#open").localToScene(0, 0), scene.lookup(".axis").localToScene(0, 0)), "nothing moved");
            shade(0x09090b, ".canvas", "dark canvas");
            shade(0x111113, ".side", "dark sidebar");
            shade(0x161618, ".panel", "dark card");
            shade(0x1c1c1f, ".search", "dark search box");
            shade(0xfafafa, "#open", "light main button");
            shade(0x3b82f6, ".bar-a", "side a");
            shade(0xf97316, ".tick-b", "side b");
            try {
                yes(Files.readString(state.resolve("settings.json")).contains("\"dark\":true"), "choice saved");
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
            picture("8-dark");
            screen("9-dark-real-window");
            ((MenuButton) scene.lookup(".menu-button")).show();
        });
        steps.add(() -> {
            picture("10-dark-menu", Window.getWindows().get(Window.getWindows().size() - 1).getScene().getRoot());
            ((MenuButton) scene.lookup(".menu-button")).hide();
            button("theme").fire();
            shade(0xfafafa, ".canvas", "light again");
        });
        steps.add(() -> screen("11-light-real-window"));
        steps.add(() -> {
            is(List.of("All languages", "English", "German", "Japanese", "Russian"), List.copyOf(languages().getItems()), "languages listed");
            languages().setValue("German");
        });
        steps.add(() -> {
            is("German", languageShown(), "language picked");
            List<Card> more = new ArrayList<>(day(false));
            more.add(pair(50, "פריז (סרט)", "he", Board.Status.HEATING, "כותב (א)", "Reader", true,
                    act(501, 20, "כותב (א)", "ביטול גרסה 44372944 של Reader (שיחה)", "Reader"),
                    act(502, 10, "Reader", "back (again)", "כותב (א)")));
            more.add(pair(51, "باريس (فيلم)", "ar", Board.Status.HEATING, "قارئ", "كاتب", true,
                    act(511, 20, "قارئ", "", "كاتب"), act(512, 9, "كاتب", "", "قارئ")));
            shot = snapshot(more);
        });
        steps.add(() -> languages().show());
        steps.add(() -> languages().hide());
        steps.add(() -> {
            is("German", languageShown(), "still shown after the menu was opened and closed");
            is(7, languages().getItems().size(), "new languages listed");
            languages().show();
        });
        steps.add(() -> languages().hide());
        steps.add(() -> {
            is("German", languageShown(), "and once more, with nothing new");
            languages().setValue("Hebrew");
        });
        steps.add(() -> {
            list().getSelectionModel().select(1);
        });
        steps.add(() -> {
            picture("12-right-to-left");
            languages().setValue("Arabic");
        });
        steps.add(() -> {
            list().getSelectionModel().select(1);
        });
        steps.add(() -> {
            picture("13-arabic");
        });
    }

    /** The colour a part of the window is filled with. */
    private void shade(int rgb, String css, String what) {
        scene.getRoot().applyCss();
        var c = (javafx.scene.paint.Color) region(css).getBackground().getFills().get(0).getFill();
        is(String.format("%06x", rgb), c.toString().substring(2, 8), what);
    }

    /** This app's own window as macOS draws it, title bar included; nothing else on the screen. */
    private void screen(String name) {
        try {
            MacWindow.ObjC c = new MacWindow.ObjC();
            Object windows = c.send(c.send(c.cls("NSApplication"), "sharedApplication"), "windows");
            for (long i = 0; i < c.number(c.send(windows, "count")); i++) {
                Object w = c.send(windows, "objectAtIndex:", i);
                if ((c.number(c.send(w, "styleMask")) & 1) == 0) continue;
                yes(c.number(c.send(w, "titlebarAppearsTransparent")) % 256 == 1, "title bar takes the toolbar's colour");
                Object image = new MacWindow.ObjC("/System/Library/Frameworks/CoreGraphics.framework/CoreGraphics").call("CGWindowListCreateImage",
                        Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY, 0.0, 0.0, 8L, c.number(c.send(w, "windowNumber")), 1L);
                if (c.number(image) == 0) {
                    System.out.println("no picture of the real window");
                    return;
                }
                Object rep = c.send(c.send(c.cls("NSBitmapImageRep"), "alloc"), "initWithCGImage:", image);
                Object png = c.send(rep, "representationUsingType:properties:", 4L, c.send(c.cls("NSDictionary"), "dictionary"));
                c.send(png, "writeToFile:atomically:", c.string(out.resolve(name + ".png").toString()), 1L);
            }
        } catch (AssertionError e) {
            throw e;
        } catch (Throwable e) {
            System.out.println("no picture of the real window: " + e);
        }
    }

    private void hoverChart(UndoChart c, double x) {
        var at = c.localToScene(x, 20);
        Event.fireEvent(c, new MouseEvent(MouseEvent.MOUSE_MOVED, at.getX(), at.getY(), 0, 0, MouseButton.NONE, 0, false, false, false, false, false, false,
                false, true, false, false, null));
    }

    private static void hover(Node n, boolean on) {
        try {
            var m = Node.class.getDeclaredMethod("setHover", boolean.class);
            m.setAccessible(true);
            m.invoke(n, on);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private void picture(String name) { picture(name, scene.getRoot()); }

    private static void picture(String name, Parent root) {
        SnapshotParameters p = new SnapshotParameters();
        p.setTransform(Transform.scale(2, 2));
        WritableImage img = root.snapshot(p, null);
        int w = (int) img.getWidth(), h = (int) img.getHeight();
        BufferedImage o = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) o.setRGB(x, y, img.getPixelReader().getArgb(x, y));
        try {
            javax.imageio.ImageIO.write(o, "png", out.resolve(name + ".png").toFile());
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }
}
