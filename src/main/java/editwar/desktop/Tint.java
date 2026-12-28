package editwar.desktop;

import javafx.animation.Interpolator;
import javafx.animation.Transition;
import javafx.beans.InvalidationListener;
import javafx.beans.WeakInvalidationListener;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.scene.Node;
import javafx.scene.paint.Color;
import javafx.util.Duration;

import java.util.Locale;

/**
 * Fades a control's background between its resting, hovered and pressed or selected colours. JavaFX 21 has no CSS
 * transitions, so this moves the looked-up colour {@code -fill} that radar.css paints with.
 */
final class Tint extends Transition {
    /** The window's theme; every tint follows it at once, without a fade. */
    static final BooleanProperty DARK = new SimpleBooleanProperty();

    enum Role {
        CONTROL("#ffffff", "#f4f4f5", "#e4e4e7", "#161618", "#1f1f22", "#27272a"),
        PRIMARY("#18181b", "#3f3f46", "#52525b", "#fafafa", "#e4e4e7", "#d4d4d8"),
        GHOST("#00000000", "#0000000d", "#0000001a", "#ffffff00", "#ffffff14", "#ffffff24"),
        ROW("#f4f4f500", "#ececee", "#ffffff", "#11111300", "#18181b", "#1f1f22");

        private final Color[] colors;

        Role(String... c) { colors = java.util.Arrays.stream(c).map(Color::web).toArray(Color[]::new); }

        private Color at(int state) { return colors[state + (DARK.get() ? 3 : 0)]; }
    }

    private final Node node;
    private final Role role;
    private final InvalidationListener theme = o -> jump();     // held here, so that a dropped control can go
    private Color from, to, now;
    private boolean selected;

    private Tint(Node node, Role role) {
        this.node = node;
        this.role = role;
        setCycleDuration(Duration.millis(130));
        setInterpolator(Interpolator.EASE_BOTH);
        node.hoverProperty().addListener(o -> fade());
        node.pressedProperty().addListener(o -> fade());
        DARK.addListener(new WeakInvalidationListener(theme));
        jump();
    }

    static Tint on(Node node, Role role) { return new Tint(node, role); }

    /** {@code jump}: the row now shows something else, so there is nothing to fade from. */
    void selected(boolean on, boolean jump) {
        selected = on;
        if (jump) jump();
        else fade();
    }

    private void jump() {
        stop();
        to = target();
        paint(to);
    }

    private Color target() { return role.at(selected || node.isPressed() ? 2 : node.isHover() ? 1 : 0); }

    private void fade() {
        Color t = target();
        if (t.equals(to)) return;
        stop();
        from = now;
        to = t;
        playFromStart();
    }

    @Override
    protected void interpolate(double f) { paint(from.interpolate(to, f)); }

    private void paint(Color c) {
        now = c;
        node.setStyle(String.format(Locale.ROOT, "-fill:rgba(%d,%d,%d,%.3f);", Math.round(c.getRed() * 255),
                Math.round(c.getGreen() * 255), Math.round(c.getBlue() * 255), c.getOpacity()));
    }
}
