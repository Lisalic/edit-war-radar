package editwar.desktop;

import editwar.AppFolders;
import editwar.AtomicFiles;
import javafx.application.Application;

import java.io.FileOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Starts the desktop app. It is not itself an {@link Application}, because Java refuses to start one from a class path.
 * The packaged app sets {@code editwar.installed}: it has no terminal, so its output goes to a file with the one of the
 * run before kept beside it, and it must not write into its own folder, which would break its signature.
 */
public final class Launcher {
    private Launcher() {}

    public static void main(String[] args) {
        if (Boolean.getBoolean("editwar.installed")) {
            System.setProperty("javafx.cachedir", AppFolders.cache().resolve("native").toString());
        }
        Application.launch(EditWarApp.class, args);
    }

    /** Called once this is known to be the only copy running: a second one must leave the log of the first alone. */
    static void startLog() {
        if (Boolean.getBoolean("editwar.installed")) logTo(AppFolders.logs().resolve("app.log"));
    }

    private static void logTo(Path file) {
        try {
            Files.createDirectories(file.getParent());
            if (Files.exists(file)) AtomicFiles.replace(file, file.resolveSibling("previous-" + file.getFileName()));
            PrintStream out = new PrintStream(new FileOutputStream(file.toFile()), true, StandardCharsets.UTF_8);
            System.setOut(out);
            System.setErr(out);
        } catch (IOException e) {
            System.err.println("no log file: " + e.getMessage());
        }
    }
}
