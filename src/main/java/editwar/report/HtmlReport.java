package editwar.report;

import editwar.AtomicFiles;
import editwar.model.Alert;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/** Static, self-contained dashboard; event text is escaped rather than interpreted as HTML. */
public final class HtmlReport {
    public static final int DEFAULT_MAX_ROWS = 500;

    private HtmlReport() {}

    public static void write(Path path, Map<String, Object> stats, List<Alert> alerts,
                             long totalEpisodes, int maxRows, String footerNote) throws IOException {
        int limit = maxRows > 0 ? maxRows : alerts.size();
        int startIdx = Math.max(0, alerts.size() - limit);
        List<Alert> shown = alerts.subList(startIdx, alerts.size());
        long displayedTotal = Math.max(totalEpisodes, alerts.size());
        StringBuilder html = new StringBuilder("""
                <!doctype html><html lang="en"><meta charset="utf-8">
                <meta name="viewport" content="width=device-width,initial-scale=1">
                <title>Wikipedia edit-war detector</title>
                <style>body{font:16px system-ui;margin:3rem auto;padding:0 1rem;max-width:1100px;background:#101b24;color:#e8f0f4}h1{font-size:2rem}table{border-collapse:collapse;width:100%;margin:2rem 0}td,th{text-align:left;padding:.8rem;border-bottom:1px solid #39515e}a{color:#7ddcc4}small{color:#b9cbd5}code{word-break:break-all}</style>
                <h1>Wikipedia edit-war detector</h1>
                <p>Review signals from mutual reverts and repeated reverting. Alerts need human review; these rules do not establish misconduct.</p>
                <h2>Metrics</h2><table><tbody>
                """);
        stats.forEach((k,v) -> html.append("<tr><th>").append(escape(k)).append("</th><td>").append(escape(String.valueOf(v))).append("</td></tr>"));
        html.append("</tbody></table><h2>Latest alert versions (").append(displayedTotal).append(")</h2>");
        if (shown.isEmpty()) html.append("<p>No rule thresholds were crossed in this sample.</p>");
        else {
            if (shown.size() < displayedTotal) {
                html.append("<p><small>Showing ").append(shown.size()).append(" most recently updated alert episodes out of ")
                        .append(displayedTotal).append(" total.</small></p>");
            }
            html.append("<table><thead><tr><th>Page</th><th>Rule</th><th>Users</th><th>Reverts</th><th>Trigger (UTC)</th></tr></thead><tbody>");
            for (Alert a : shown) {
                html.append("<tr><td>").append(escape(a.wiki())).append(": ").append(escape(a.title()))
                        .append("</td><td>").append(escape(a.rule())).append("</td><td>")
                        .append(escape(String.join(", ", a.users()))).append("</td><td>")
                        .append(a.revertCount()).append("</td><td>")
                        .append(Instant.ofEpochMilli(a.triggerTs())).append("</td></tr>");
            }
            html.append("</tbody></table>");
        }
        html.append("<small>").append(escape(footerNote)).append("</small></html>");
        AtomicFiles.write(path, html);
    }

    static String escape(String text) {
        return text == null ? "" : text.replace("&", "&amp;").replace("<", "&lt;")
                .replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;");
    }
}
