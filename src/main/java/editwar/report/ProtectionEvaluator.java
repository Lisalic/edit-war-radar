package editwar.report;

import com.fasterxml.jackson.databind.JsonNode;
import editwar.Json;
import editwar.detect.EventParser;
import editwar.ingest.StreamFiles;
import editwar.model.Alert;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Evaluates edit-war alerts against page-protection log events ({@code recentchange} type {@code log},
 * {@code log_type == "protect"}) present in recorded Wikimedia streams or supplied label files.
 */
public final class ProtectionEvaluator {
    private ProtectionEvaluator() {}

    public record ProtectionEvent(
            String wiki,
            long pageId,
            String title,
            long ts,
            String action,
            String user,
            String comment) {
        public String pageKey() {
            return pageId > 0 ? wiki + "|" + pageId : wiki + "|title:" + title;
        }
    }

    public record AlertMatch(
            String alertId,
            String wiki,
            long pageId,
            String title,
            String rule,
            int revertCount,
            long triggerTs,
            long protectionTs,
            long leadTimeMs,
            String protectionAction) {}

    public record EvaluationReport(
            int totalAlerts,
            int totalProtections,
            int uniquePagesProtected,
            int matchedAlerts,
            int protectedAfterAlert,
            double matchRate,
            long medianLeadTimeMs,
            long p90LeadTimeMs,
            Map<String, Integer> matchesByRule,
            Map<String, Integer> matchesByWiki,
            List<AlertMatch> matches) {

        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("total_alerts", totalAlerts);
            m.put("total_protections", totalProtections);
            m.put("unique_pages_protected", uniquePagesProtected);
            m.put("matched_alerts", matchedAlerts);
            m.put("protected_after_alert", protectedAfterAlert);
            m.put("match_rate", Math.round(matchRate * 10000.0) / 10000.0);
            m.put("median_lead_time_s", medianLeadTimeMs >= 0 ? medianLeadTimeMs / 1000.0 : null);
            m.put("p90_lead_time_s", p90LeadTimeMs >= 0 ? p90LeadTimeMs / 1000.0 : null);
            m.put("matches_by_rule", matchesByRule);
            m.put("matches_by_wiki", matchesByWiki);
            m.put("matches", matches);
            return m;
        }
    }

    /** Parses a raw Wikimedia JSON event into a {@link ProtectionEvent} if it is a page-protection log action. */
    public static ProtectionEvent parseProtection(JsonNode root) {
        if (root == null || !root.isObject()) return null;
        String type = root.path("type").asText("");
        String logType = root.path("log_type").asText("");
        if (!"log".equals(type) || !"protect".equals(logType)) return null;
        String wiki = root.path("wiki").asText("");
        if (wiki.isEmpty()) return null;
        long pageId = root.path("page_id").asLong(0);
        String title = root.path("title").asText("");
        if (pageId <= 0 && title.isEmpty()) return null;
        long ts = parseTimestampMs(root);
        if (ts <= 0) return null;
        return new ProtectionEvent(
                wiki,
                pageId,
                title,
                ts,
                root.path("log_action").asText("protect"),
                root.path("user").asText(""),
                root.path("comment").asText(""));
    }

    public static List<ProtectionEvent> extractProtections(List<Path> inputs) throws IOException {
        List<ProtectionEvent> out = new ArrayList<>();
        try (StreamFiles.Reader reader = StreamFiles.read(StreamFiles.expand(inputs))) {
            while (reader.hasNext()) {
                StreamFiles.Line line = reader.next();
                JsonNode node = Json.tree(line.json());
                ProtectionEvent pe = parseProtection(node);
                if (pe != null) out.add(pe);
            }
        }
        return out;
    }

    /**
     * Correlates {@code alerts} against {@code protections}. An alert matches if a protection
     * occurred on the same wiki/page (or wiki/title when pageId is absent) at or after
     * {@code alert.firstRevertTs()} and within {@code maxHorizonMs} after {@code alert.triggerTs()}.
     */
    public static EvaluationReport evaluate(List<Alert> alerts, List<ProtectionEvent> protections, long maxHorizonMs) {
        Map<String, List<ProtectionEvent>> byPageId = new LinkedHashMap<>();
        Map<String, List<ProtectionEvent>> byTitle = new LinkedHashMap<>();
        Set<String> pagesProtected = new HashSet<>();
        for (ProtectionEvent pe : protections) {
            pagesProtected.add(pe.pageKey());
            if (pe.pageId() > 0) {
                byPageId.computeIfAbsent(pe.wiki() + "|" + pe.pageId(), k -> new ArrayList<>()).add(pe);
            }
            if (!pe.title().isEmpty()) {
                byTitle.computeIfAbsent(pe.wiki() + "|title:" + pe.title(), k -> new ArrayList<>()).add(pe);
            }
        }
        for (List<ProtectionEvent> list : byPageId.values()) list.sort(Comparator.comparingLong(ProtectionEvent::ts));
        for (List<ProtectionEvent> list : byTitle.values()) list.sort(Comparator.comparingLong(ProtectionEvent::ts));

        List<AlertMatch> matches = new ArrayList<>();
        Map<String, Integer> byRule = new LinkedHashMap<>();
        Map<String, Integer> byWiki = new LinkedHashMap<>();
        int afterAlert = 0;

        for (Alert alert : alerts) {
            List<ProtectionEvent> candidates = alert.pageId() > 0
                    ? byPageId.get(alert.wiki() + "|" + alert.pageId())
                    : null;
            if (candidates == null && alert.title() != null) {
                candidates = byTitle.get(alert.wiki() + "|title:" + alert.title());
            }
            if (candidates == null || candidates.isEmpty()) continue;

            ProtectionEvent best = null;
            for (ProtectionEvent pe : candidates) {
                if (pe.ts() < alert.firstRevertTs()) continue;
                if (maxHorizonMs > 0 && pe.ts() > alert.triggerTs() + maxHorizonMs) continue;
                best = pe;
                break;
            }
            if (best != null) {
                long lead = best.ts() - alert.triggerTs();
                if (lead >= 0) afterAlert++;
                matches.add(new AlertMatch(
                        alert.alertId(),
                        alert.wiki(),
                        alert.pageId(),
                        alert.title(),
                        alert.rule(),
                        alert.revertCount(),
                        alert.triggerTs(),
                        best.ts(),
                        lead,
                        best.action()));
                byRule.merge(alert.rule(), 1, Integer::sum);
                byWiki.merge(alert.wiki(), 1, Integer::sum);
            }
        }

        List<Long> leads = matches.stream()
                .map(AlertMatch::leadTimeMs)
                .filter(v -> v >= 0)
                .sorted()
                .toList();
        long median = percentile(leads, 0.50);
        long p90 = percentile(leads, 0.90);
        double rate = alerts.isEmpty() ? 0.0 : (double) matches.size() / alerts.size();
        return new EvaluationReport(
                alerts.size(),
                protections.size(),
                pagesProtected.size(),
                matches.size(),
                afterAlert,
                rate,
                median,
                p90,
                byRule,
                byWiki,
                matches);
    }

    private static long percentile(List<Long> sorted, double p) {
        if (sorted.isEmpty()) return -1L;
        int idx = (int) Math.min(sorted.size() - 1, Math.max(0, Math.floor((sorted.size() - 1) * p)));
        return sorted.get(idx);
    }

    private static long parseTimestampMs(JsonNode root) {
        JsonNode ts = root.path("timestamp");
        if (ts.isNumber()) return ts.asLong() * 1000L;
        long published = EventParser.parseTs(Json.text(root, "meta", "dt"));
        return published > 0 ? published : -1L;
    }
}
