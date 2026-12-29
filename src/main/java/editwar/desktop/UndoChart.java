package editwar.desktop;

import editwar.radar.Board.Act;
import editwar.radar.Board.Card;
import javafx.geometry.Bounds;
import javafx.scene.control.ContentDisplay;
import javafx.scene.control.Label;
import javafx.scene.control.Tooltip;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Pane;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/** Every undo as a tick on a time axis: one side above the line, the other below, everybody else across it. */
final class UndoChart extends Pane {
    private static final DateTimeFormatter HMS = DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.systemDefault());
    private static final double AXIS = 32, TICK = 24, WIDTH = 3, REACH = 10;

    private record Mark(Act act, Region tick, String side) {}

    private final List<Mark> marks = new ArrayList<>();
    private final Region axis = new Region();
    private final Label from, to;
    private final Tooltip tip = new Tooltip();
    private final long start, end;
    private final double foot;
    private Mark near;

    UndoChart(Card c, long now, boolean live) {
        end = now;
        long first = Math.min(c.firstTs(), end - 30 * 60_000);
        start = first - (end - first) / 40;
        from = label(Words.clock(start));
        to = label(live ? "now" : Words.clock(end));
        axis.getStyleClass().add("axis");
        getChildren().addAll(axis, from, to);
        for (Act a : c.acts()) {
            String side = !Words.belongs(c, a) ? "x" : a.reverter().equals(c.userA()) ? "a" : "b";
            Region t = new Region();
            t.getStyleClass().addAll("tick", "tick-" + side);
            marks.add(new Mark(a, t, side));
            getChildren().add(t);
        }
        tip.setContentDisplay(ContentDisplay.GRAPHIC_ONLY);
        setOnMouseMoved(this::point);
        setOnMouseExited(e -> hideTip());
        setMinWidth(0);
        foot = marks.stream().anyMatch(m -> m.side.equals("b")) ? 66 : 48;     // nothing below the line: no empty space
        setPrefHeight(foot + 16);
        setMinHeight(foot + 16);
    }

    private static Label label(String s) {
        Label l = new Label(s);
        l.getStyleClass().addAll("mono", "meta");
        return l;
    }

    private double x(Act a) {
        double at = Math.max(0, Math.min(1, (a.ts() - start) / (double) (end - start)));
        return WIDTH / 2 + at * (getWidth() - WIDTH);
    }

    @Override
    protected void layoutChildren() {
        double w = getWidth();
        axis.resizeRelocate(0, AXIS, w, 1);
        for (Mark m : marks) {
            double y = m.side.equals("a") ? AXIS - TICK : m.side.equals("b") ? AXIS + 1 : AXIS - 6;
            m.tick.resizeRelocate(Math.round(x(m.act) - WIDTH / 2), y, WIDTH, m.side.equals("x") ? 13 : TICK);
        }
        from.autosize();
        to.autosize();
        from.relocate(0, foot);
        to.relocate(w - to.getWidth(), foot);
    }

    private void point(MouseEvent e) {
        Mark best = null;
        double d = REACH;
        for (Mark m : marks) {
            double dx = Math.abs(x(m.act) - e.getX());
            if (dx <= d) {
                d = dx;
                best = m;
            }
        }
        if (best == near) return;
        hideTip();
        near = best;
        if (best == null) return;
        VBox lines = new VBox(3);
        for (Mark m : marks) {
            if (Math.abs(x(m.act) - x(best.act)) > WIDTH) continue;
            m.tick.getStyleClass().add("near");
            if (lines.getChildren().size() == 6) continue;
            Label time = new Label(HMS.format(Instant.ofEpochMilli(m.act.ts())));
            time.getStyleClass().add("mono");
            lines.getChildren().add(new HBox(8, time, Ui.label(Words.leftToRight(Words.directed(m.act.reverter()) + " undid "
                    + m.act.reverted().stream().map(Words::directed).collect(Collectors.joining(", "))))));
        }
        tip.setGraphic(lines);
        Bounds b = localToScreen(getBoundsInLocal());
        if (b != null) tip.show(this, b.getMinX() + x(best.act) + 8, b.getMinY() + AXIS - TICK - 26);
    }

    void hideTip() {
        near = null;
        tip.hide();
        for (Mark m : marks) m.tick.getStyleClass().remove("near");
    }

    /** What the pointer is on now, for the window check. */
    String tipText() {
        if (!tip.isShowing()) return "";
        StringBuilder s = new StringBuilder();
        for (var line : ((VBox) tip.getGraphic()).getChildren()) {
            for (var l : ((HBox) line).getChildren()) s.append(((Label) l).getText()).append(' ');
        }
        return s.toString().trim();
    }
}
