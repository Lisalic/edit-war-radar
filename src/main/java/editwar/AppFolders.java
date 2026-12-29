package editwar;

import java.nio.file.Path;

/** Where the installed desktop app keeps its files, by the custom of each system. */
public final class AppFolders {
    public static final boolean MAC = System.getProperty("os.name", "").startsWith("Mac");
    public static final boolean WINDOWS = System.getProperty("os.name", "").startsWith("Windows");
    public static final boolean LINUX = System.getProperty("os.name", "").startsWith("Linux");
    private static final String NAME = "Edit-War Radar", UNIX_NAME = "edit-war-radar";

    private AppFolders() {}

    /** What must survive: the saved state and the user's choices. */
    public static Path data() {
        if (MAC) return home("Library", "Application Support", NAME);
        return WINDOWS ? local("Data") : home(".local", "share", UNIX_NAME);
    }

    /** What the program can make again. */
    public static Path cache() {
        if (MAC) return home("Library", "Caches", NAME);
        return WINDOWS ? local("Cache") : home(".cache", UNIX_NAME);
    }

    public static Path logs() {
        if (MAC) return home("Library", "Logs", NAME);
        return WINDOWS ? local("Logs") : home(".local", "state", UNIX_NAME);
    }

    private static Path home(String... parts) { return Path.of(System.getProperty("user.home"), parts); }

    private static Path local(String kind) {
        String folder = System.getenv("LOCALAPPDATA");
        return (folder == null ? home("AppData", "Local") : Path.of(folder)).resolve(NAME).resolve(kind);
    }
}
