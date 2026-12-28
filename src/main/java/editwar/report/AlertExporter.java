package editwar.report;

import editwar.detect.DetectorConfig;
import editwar.model.Alert;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.stream.Collectors;

/** Exports alerts with where they came from and the rules that found them. */
public final class AlertExporter {
    private AlertExporter() {}

    /**
     * Writes a CSV file that a person opens in a spreadsheet: it starts with a byte-order mark so that Excel
     * reads it as UTF-8, the first line is one quoted cell, and text that a spreadsheet would run as a formula (any
     * Wikipedia editor chooses names and titles) is prefixed with an apostrophe.
     */
    public static void writeSpreadsheet(Path out, List<Alert> alerts, DetectorConfig cfg, String sourceLabel)
            throws IOException {
        if (out.getParent() != null) Files.createDirectories(out.getParent());
        try (BufferedWriter w = Files.newBufferedWriter(out, StandardCharsets.UTF_8)) {
            w.write('\uFEFF');
            String comment = "# source=" + safeComment(sourceLabel)
                    + ", exported_at=" + Instant.now()
                    + ", pair_window_h=" + cfg.pairWindow().toHours()
                    + ", pair_min=" + cfg.pairMinReverts()
                    + ", rr_window_h=" + cfg.rrWindow().toHours()
                    + ", rr_min=" + cfg.rrMinReverts()
                    + ", exclude_bots=" + cfg.excludeBots();
            w.write(csv(wellFormed(comment)));
            w.write('\n');
            w.write("alert_id,version,rule,wiki,page_id,title,users,revert_count,a_to_b,b_to_a,"
                    + "first_revert_iso,trigger_iso,duration_min,involves_anon,methods,page_url");
            w.write('\n');
            for (Alert a : alerts) {
                long durMin = Math.max(0L, (a.triggerTs() - a.firstRevertTs()) / 60000L);
                String users = a.users() == null ? "" : String.join(" | ", a.users());
                String methods = a.methods() == null ? "" : a.methods().entrySet().stream()
                        .map(e -> e.getKey() + ":" + e.getValue())
                        .collect(Collectors.joining(";"));
                w.write(String.join(",",
                        text(a.alertId()),
                        Long.toString(a.version()),
                        text(a.rule()),
                        text(a.wiki()),
                        Long.toString(a.pageId()),
                        text(a.title()),
                        text(users),
                        Integer.toString(a.revertCount()),
                        Integer.toString(a.aToB()),
                        Integer.toString(a.bToA()),
                        csv(Instant.ofEpochMilli(a.firstRevertTs()).toString()),
                        csv(Instant.ofEpochMilli(a.triggerTs()).toString()),
                        Long.toString(durMin),
                        Boolean.toString(a.involvesAnon()),
                        text(methods),
                        text(a.pageUrl())));
                w.write('\n');
            }
        }
    }

    private static String safeComment(String s) {
        return s == null ? "" : s.replace('\n', ' ').replace('\r', ' ');
    }

    /** Text somebody else chose. */
    private static String text(String s) {
        if (s == null || s.isEmpty()) return "";
        String t = wellFormed(s);
        return csv("=+-@\t\r\uFF1D\uFF0B\uFF0D\uFF20".indexOf(t.charAt(0)) >= 0 ? "'" + t : t);
    }

    /** Half of a surrogate pair cannot be written as UTF-8 and would stop the whole file; it becomes "?". */
    private static String wellFormed(String s) {
        return new String(s.getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8);
    }

    private static String csv(String s) {
        if (s == null) return "";
        if (s.contains(",") || s.contains("\"") || s.contains("\n") || s.contains("\r")) {
            return "\"" + s.replace("\"", "\"\"") + "\"";
        }
        return s;
    }
}
