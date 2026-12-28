package editwar.desktop;

import javafx.animation.FadeTransition;
import javafx.geometry.Orientation;
import javafx.scene.Node;
import javafx.scene.control.ScrollBar;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.util.Duration;

/**
 * A 6 px scroll bar that floats over a list or scroll pane and shows only while the pointer is there. It moves the
 * control's own bar, which radar.css gives no width.
 */
final class Slim extends StackPane {
    private static final double WIDTH = 6, EDGE = 2, SHORTEST = 32;

    private final Node content;
    private final Region thumb = new Region();
    private final FadeTransition fade = new FadeTransition(Duration.millis(130), thumb);
    private ScrollBar bar;
    private double grabbed;

    Slim(Region content) {
        super(content);
        this.content = content;
        getStyleClass().add("slim");
        setMinSize(0, 0);
        thumb.getStyleClass().add("slim-thumb");
        thumb.setManaged(false);
        thumb.setOpacity(0);
        getChildren().add(thumb);
        hoverProperty().addListener(o -> appear());
        thumb.pressedProperty().addListener(o -> appear());
        thumb.setOnMousePressed(e -> grabbed = e.getY());
        thumb.setOnMouseDragged(e -> {
            double room = getHeight() - 2 * EDGE - thumb.getHeight();
            if (room > 0) move((sceneToLocal(e.getSceneX(), e.getSceneY()).getY() - EDGE - grabbed) / room);
        });
        thumb.setOnScroll(e -> {
            double hidden = getHeight() / shown() - getHeight();
            if (hidden > 0) move(at() - e.getDeltaY() / hidden);
        });
    }

    private void appear() {
        place();
        fade.stop();
        fade.setToValue(isHover() || thumb.isPressed() ? 1 : 0);
        fade.play();
    }

    private double range() { return bar.getMax() - bar.getMin(); }

    private double shown() { return bar == null || range() <= 0 ? 1 : Math.min(1, bar.getVisibleAmount() / range()); }

    private double at() { return (bar.getValue() - bar.getMin()) / range(); }

    private void move(double to) {
        if (bar != null) bar.setValue(bar.getMin() + Math.max(0, Math.min(1, to)) * range());
    }

    @Override
    protected void layoutChildren() {
        super.layoutChildren();
        place();
    }

    private void place() {
        if (bar == null) {
            for (Node n : content.lookupAll(".scroll-bar")) if (n instanceof ScrollBar b && b.getOrientation() == Orientation.VERTICAL) bar = b;
            if (bar == null) return;
            bar.valueProperty().addListener(o -> place());
            bar.visibleAmountProperty().addListener(o -> place());
            bar.maxProperty().addListener(o -> place());
            bar.visibleProperty().addListener(o -> place());
        }
        double shown = shown();
        thumb.setVisible(bar.isVisible() && shown < 1);
        if (!thumb.isVisible()) return;
        double height = getHeight() - 2 * EDGE, tall = Math.max(SHORTEST, height * shown);
        thumb.resizeRelocate(getWidth() - WIDTH - EDGE, EDGE + (height - tall) * at(), WIDTH, tall);
    }
}
