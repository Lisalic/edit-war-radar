package editwar.desktop;

import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.MenuItem;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.shape.SVGPath;

import java.util.Objects;

/** The building blocks shared by the parts of the window. */
final class Ui {
    private Ui() {}

    static Label label(String text, String... classes) {
        Label l = new Label(text);
        l.getStyleClass().addAll(classes);
        return l;
    }

    /** A label over as many lines as its text needs. */
    static Label paragraph(String text, String... classes) {
        Label l = label(text, classes);
        l.setWrapText(true);
        l.setMinHeight(Region.USE_PREF_SIZE);
        return l;
    }

    static Button button(String text, Runnable action) {
        return button(new Button(text), Tint.Role.CONTROL, action);
    }

    static Button primary(String text, Runnable action) {
        Button b = new Button(text);
        b.getStyleClass().add("primary");
        return button(b, Tint.Role.PRIMARY, action);
    }

    /** A button without a frame. */
    static Button ghost(String text, Runnable action) {
        Button b = new Button(text);
        b.getStyleClass().add("ghost");
        return button(b, Tint.Role.GHOST, action);
    }

    private static Button button(Button b, Tint.Role role, Runnable action) {
        keepWidth(b);
        Tint.on(b, role);
        b.setOnAction(e -> action.run());
        return b;
    }

    static MenuItem item(String text, Runnable action) {
        MenuItem m = new MenuItem(text);
        m.setOnAction(e -> action.run());
        return m;
    }

    static Region region(String css) {
        Region r = new Region();
        r.getStyleClass().add(css);
        return r;
    }

    /** Takes up the room its neighbours leave. */
    static Region spacer() {
        Region r = new Region();
        HBox.setHgrow(r, Priority.ALWAYS);
        return r;
    }

    static SVGPath icon(String path) {
        SVGPath p = new SVGPath();
        p.setContent(path);
        p.getStyleClass().add("icon");
        return p;
    }

    /** Never narrower than its content. */
    static <T extends Region> T keepWidth(T r) {
        r.setMinWidth(Region.USE_PREF_SIZE);
        return r;
    }

    static void show(Node n, boolean on) {
        n.setVisible(on);
        n.setManaged(on);
    }

    static String resource(String name) {
        return Objects.requireNonNull(Ui.class.getResource(name), name).toExternalForm();
    }
}
