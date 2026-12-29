package editwar.desktop;

import editwar.detect.DetectorConfig;
import editwar.model.Alert;
import editwar.report.AlertExporter;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Locale;

/** Saves the list to a file the user has already picked, and says in words how that went. No JavaFX. */
final class ListExport {
    record Outcome(boolean ok, String message) {}

    private ListExport() {}

    /** The file picked, as a .csv file even if the name was typed without that. */
    static Path named(Path picked) {
        String name = picked.getFileName().toString();
        return name.toLowerCase(Locale.ROOT).endsWith(".csv") ? picked : picked.resolveSibling(name + ".csv");
    }

    static Outcome save(Path file, List<Alert> alerts, DetectorConfig cfg, String source) {
        String name = "“" + file.getFileName() + "”";
        Path parent = file.toAbsolutePath().getParent();
        if (Files.isDirectory(file)) return failed(name + " is a folder.");
        if (Files.exists(parent) && !Files.isDirectory(parent)) return failed("“" + parent.getFileName() + "” is not a folder.");
        if (Files.exists(file) && !Files.isWritable(file)) return failed("you do not have permission to change " + name + ".");
        Path temp = null;
        try {
            Path target = Files.exists(file) ? file.toRealPath() : file.toAbsolutePath();
            // Written beside the target and then moved over it, so that a failure leaves an earlier file as it was.
            temp = target.resolveSibling(".editwar-" + System.nanoTime() + ".tmp");
            AlertExporter.writeSpreadsheet(temp, alerts, cfg, source);
            if (Files.exists(target)) {        // a file only its owner may read stays that way
                try {
                    Files.setPosixFilePermissions(temp, Files.getPosixFilePermissions(target));
                } catch (IOException | UnsupportedOperationException ignored) {     // some external drives have none
                }
            }
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AccessDeniedException e) {
            return failed("you do not have permission to write in that folder.");
        } catch (FileSystemException e) {
            return failed((e.getReason() == null ? "the disk refused it" : e.getReason()) + ".");
        } catch (IOException | RuntimeException e) {
            return failed(e.getMessage() + ".");
        } finally {
            if (temp != null) {
                try {
                    Files.deleteIfExists(temp);
                } catch (IOException ignored) {
                }
            }
        }
        int n = alerts.size();
        return new Outcome(true, n == 0
                ? "No edit-war signals: " + name + " has only column names."
                : "Saved " + n + (n == 1 ? " edit-war signal" : " edit-war signals") + " to " + file.getFileName() + ".");
    }

    private static Outcome failed(String why) {
        return new Outcome(false, "The file could not be saved: " + why);
    }
}
