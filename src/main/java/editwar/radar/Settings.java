package editwar.radar;

import editwar.detect.DetectorConfig;

import java.time.Duration;
import java.util.Set;
import java.util.TreeSet;

/** User preferences, kept separately from the detector state. */
public final class Settings {
    public int pairMin = 3;
    public int soloMin = 4;
    public int windowHours = 24;
    public boolean dark;
    public String language = "";
    public String contact = "";
    public Set<String> followed = new TreeSet<>();
    public Set<String> hidden = new TreeSet<>();

    /** Grace equals the window so page histories fetched late still count in event time. */
    public DetectorConfig detector() {
        int h = Math.clamp(windowHours, 1, 24);
        return DetectorConfig.defaults()
                .withWindows(Duration.ofHours(h), Math.max(2, pairMin), Duration.ofHours(h), Math.max(2, soloMin))
                .withGrace(Duration.ofHours(24)).withHistoryMaxAge(Duration.ofHours(48))
                .withInMemoryStores(true);
    }
}
