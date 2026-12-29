package editwar.desktop;

import editwar.AppFolders;
import editwar.model.Alert;
import editwar.radar.Board.Status;
import editwar.radar.Radar.Link;
import editwar.radar.Radar.Snapshot;
import javafx.animation.Timeline;
import javafx.application.Platform;
import javafx.scene.SnapshotParameters;
import javafx.scene.control.ButtonBase;
import javafx.scene.image.PixelReader;
import javafx.scene.image.WritableImage;
import javafx.scene.transform.Transform;
import javafx.util.Duration;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * The real window driving itself, for builds and packages: {@code --smoke}, and {@code --screenshots DIR}. It prints
 * one line with the verdict and ends the process, with exit code 0 only if all went well. It never reads or writes
 * the user's saved data, and it always ends, even if the window's thread is stuck.
 */
abstract sealed class SelfCheck {
    private static final long DEADLINE_MS = 52_000;
    private static final int FAILED = 2;

    final EditWarApp app;
    private final String name;
    private final Duration interval;
    private Timeline steps;
    private volatile boolean done;

    private SelfCheck(EditWarApp app, String name, Duration interval) {
        this.app = app;
        this.name = name;
        this.interval = interval;
        Thread.ofPlatform().daemon().name("check-deadline").start(() -> {
            try {
                Thread.sleep(DEADLINE_MS);
            } catch (InterruptedException e) {
                return;
            }
            if (!done) System.out.println(name + "_FAILED reason=did not finish within " + DEADLINE_MS / 1000 + " s");
            System.out.flush();
            Runtime.getRuntime().halt(FAILED);
        });
    }

    /** The check asked for on the command line, or null. */
    static SelfCheck requested(List<String> args, EditWarApp app) {
        int screenshots = args.indexOf("--screenshots");
        if (screenshots >= 0) return new Screenshots(app, Path.of(args.get(screenshots + 1)).toAbsolutePath());
        return args.contains("--smoke") ? new Smoke(app) : null;
    }

    Path stateDir() throws IOException { return Files.createTempDirectory("editwar-check"); }

    abstract boolean needsLiveFeed();

    /** Called at regular intervals; returns what to report once finished, null until then. */
    abstract String step() throws Exception;

    void start() {
        steps = EditWarApp.every(interval, () -> {
            try {
                String report = step();
                if (report == null) return;
                steps.stop();
                done = true;
                System.out.println(name + "_OK " + report);
                Platform.exit();
            } catch (Throwable e) {
                steps.stop();
                done = true;
                System.out.println(name + "_FAILED reason=" + e);
                System.out.flush();
                System.exit(FAILED);
            }
        });
    }

    boolean finishedReplay() { return app.replay() != null && app.replay().snapshot().link() == Link.FINISHED; }

    /**
     * Saves the window's own rendering (never the screen) of the example recording, without the live feed.
     */
    private static final class Screenshots extends SelfCheck {
        private final Path dir;
        private int step;

        Screenshots(EditWarApp app, Path dir) {
            super(app, "DESKTOP_SCREENSHOTS", Duration.seconds(1));
            this.dir = dir;
        }

        @Override boolean needsLiveFeed() { return false; }

        @Override
        String step() throws Exception {
            if (step == 0) app.openRecording(Recordings.example(), "made-up example", result -> { });
            else if (!finishedReplay()) return null;
            switch (step++) {
                case 0 -> Files.createDirectories(dir);
                case 1 -> app.refresh();
                case 2 -> {
                    save("main-window.png");
                    app.scrollArticle(1);
                }
                case 3 -> {
                    save("every-undo.png");
                    app.scrollArticle(0);
                    ((ButtonBase) app.scene().lookup("#theme")).fire();
                }
                default -> {
                    save("dark.png");
                    if (AppFolders.WINDOWS && !app.titleBarPainted()) throw new IllegalStateException("title bar not dark");
                    return "dir=" + dir;
                }
            }
            return null;
        }

        private void save(String file) throws IOException {
            SnapshotParameters p = new SnapshotParameters();
            p.setTransform(Transform.scale(2, 2));
            p.setFill(app.scene().getFill());
            WritableImage image = app.scene().getRoot().snapshot(p, null);
            int w = (int) image.getWidth(), h = (int) image.getHeight();
            PixelReader pixels = image.getPixelReader();
            BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
            for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) out.setRGB(x, y, pixels.getArgb(x, y));
            ImageIO.write(out, "png", dir.resolve(file).toFile());
        }
    }

    /**
     * The window must receive live edits, open a small recording (which must still raise its one alert), save that
     * list and read it back, and return to live.
     */
    private static final class Smoke extends SelfCheck {
        private static final long TIMEOUT_MS = 45_000;
        private final long started = System.currentTimeMillis();
        private Path dir;
        private long liveAfterMs;
        private Recordings.Check opened;
        private String figures;
        private long editsBefore;

        Smoke(EditWarApp app) { super(app, "DESKTOP_SMOKE", Duration.millis(250)); }

        @Override boolean needsLiveFeed() { return true; }

        @Override
        String step() throws Exception {
            Snapshot live = app.liveSnapshot();
            long ms = System.currentTimeMillis() - started;
            if (ms > TIMEOUT_MS) {
                throw new IllegalStateException("timed out, " + (dir == null ? "not live"
                        : figures == null ? "recording not finished" : "not back to live")
                        + " link=" + live.link() + " detail=" + live.detail() + " edits=" + live.edits());
            }
            if (dir == null) {
                if (live.link() == Link.LIVE && live.edits() > 20) {
                    liveAfterMs = ms;
                    dir = Files.createTempDirectory("editwar-smoke-files");
                    app.openRecording(Files.copy(Recordings.example(), dir.resolve("small.jsonl")), "made-up example",
                            result -> opened = result);
                }
            } else if (figures == null) {
                if (opened == null) return null;
                require(opened.ok() && opened.message().isEmpty(), opened.message());
                if (!finishedReplay()) return null;
                app.refresh();
                long wars = app.shown().cards().stream().filter(c -> c.status() == Status.WAR).count();
                require(wars == 1, "example_wars=" + wars);
                figures = "example_wars=" + wars + " export_rows=" + export(dir.resolve("list.csv")) + " opened_edits=" + opened.edits();
                editsBefore = live.edits();
                app.backToLive();
            } else if (app.replay() == null && live.edits() > editsBefore) {
                Files.delete(dir.resolve("small.jsonl"));
                Files.delete(dir.resolve("list.csv"));
                Files.delete(dir);
                return "live_ms=" + liveAfterMs + " live_edits=" + live.edits() + " " + figures
                        + " back_to_live_edits=" + (live.edits() - editsBefore);
            }
            return null;
        }

        /** Saves the list shown and reads the file back; returns the number of rows. */
        private int export(Path file) throws Exception {
            List<Alert> expected = app.listedAlerts();
            ListExport.Outcome result = app.exportTo(file);
            require(result.ok(), result.message());
            List<List<String>> rows = Csv.parse(Files.readString(file));
            require(!expected.isEmpty() && rows.size() == expected.size() + 2,
                    "export rows=" + rows.size() + " alerts=" + expected.size());
            for (int i = 0; i < expected.size(); i++) {
                Alert a = expected.get(i);
                List<String> row = rows.get(i + 2);
                require(row.get(0).equals(a.alertId()) && row.get(5).equals(a.title())
                        && row.get(7).equals(Integer.toString(a.revertCount())), "export row " + i + " differs: " + row);
            }
            return expected.size();
        }

        private static void require(boolean ok, String otherwise) {
            if (!ok) throw new IllegalStateException(otherwise);
        }
    }
}
