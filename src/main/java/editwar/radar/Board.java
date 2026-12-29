package editwar.radar;

import editwar.detect.DetectorConfig;
import editwar.model.Alert;
import editwar.model.RevertEvent;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

/**
 * Per-article view of the last 24 hours: every revert seen, the alerts the detector raised, and how close an
 * article without an alert is to raising one. Not thread-safe; owned by one engine thread.
 */
public final class Board {
    public static final long WINDOW_MS = 24 * 3_600_000L;
    private static final int MAX_SUMMARY = 300;

    /** One edit that undid somebody else's work. */
    public record Act(long revId, long ts, String reverter, boolean anon, boolean bot, List<String> reverted,
                      boolean revertedAnon, String method, String summary, boolean live) {}

    /** When an alert first appeared here. {@code lagMs} is edit-to-alert delay, only for alerts raised live. */
    public record Found(long foundMs, boolean live, long lagMs) {}

    public enum Status { WAR, HEATING, QUIET }

    /** Immutable article summary for the UI. A/B are the two sides; for a one-sided case B is null. */
    public record Card(String key, String wiki, String domain, long pageId, String title, int ns, Status status,
                       String userA, String userB, int aToB, int bToA, int undone, List<String> others,
                       List<Act> acts, List<Alert> alerts, Found found, long firstTs, long lastTs,
                       boolean onlyUnregisteredReverted, boolean historyChecked) {
        public String language() {
            return domain == null ? wiki : domain.replaceFirst("\\.wikipedia\\.org$", "");
        }
        public boolean mutual() { return userB != null; }
        /** Reverts between the two sides, or by the one editor. */
        public int count() { return undone; }
    }

    static final class Page {
        String wiki;
        String domain;
        long pageId;
        String title;
        int ns;
        boolean historyChecked;
        final TreeMap<Long, List<RevertEvent>> reverts = new TreeMap<>();
        final Map<Long, String> summaries = new HashMap<>();
        final Map<String, Alert> alerts = new HashMap<>();
        Card card;          // null when something has changed since it was made

        String key() { return wiki + "|" + pageId; }
    }

    /** Disputes first, wars before the rest; within each the most recently active. */
    private static final Comparator<Card> ORDER =
            Comparator.comparing(Card::status).thenComparing(Comparator.comparingLong(Card::lastTs).reversed());
    private static final Comparator<RevertEvent> BY_TIME =
            Comparator.comparingLong(RevertEvent::ts).thenComparingLong(RevertEvent::revId);

    private DetectorConfig cfg;
    private final Map<String, Page> pages = new HashMap<>();
    final Map<String, Found> found = new HashMap<>();

    public Board(DetectorConfig cfg) {
        this.cfg = cfg;
    }

    void setConfig(DetectorConfig c) {
        cfg = c;
        pages.values().forEach(p -> {
            p.alerts.clear();
            p.card = null;
        });
        found.clear();
    }

    /** Records a revert; returns false if this exact (revision, reverted editor) pair was already known. */
    public boolean addRevert(RevertEvent r) {
        Page p = pages.computeIfAbsent(r.pageKey(), k -> new Page());
        p.wiki = r.wiki();
        p.domain = r.domain();
        p.pageId = r.pageId();
        p.title = r.title();
        p.ns = r.ns();
        List<RevertEvent> l = p.reverts.computeIfAbsent(r.revId(), k -> new ArrayList<>(1));
        for (RevertEvent e : l) if (e.reverted().equals(r.reverted())) return false;
        l.add(r);
        p.card = null;
        return true;
    }

    /**
     * What the full history says about one revision: whom it undid, or that it undid nobody. Returns false if nobody
     * is named here who is not in it; otherwise the page's alerts are gone too, and its reverts have to be counted anew.
     */
    boolean correct(String key, long revId, List<RevertEvent> right) {
        Page p = pages.get(key);
        List<RevertEvent> known = p == null ? null : p.reverts.get(revId);
        if (known == null || !known.removeIf(k -> right.stream().noneMatch(r -> r.reverted().equals(k.reverted())))) return false;
        if (known.isEmpty()) p.reverts.remove(revId);
        if (p.reverts.isEmpty()) pages.remove(key);
        p.alerts.clear();
        p.card = null;
        return true;
    }

    /** The reverts of one page in time order. */
    List<RevertEvent> reverts(String key) {
        Page p = pages.get(key);
        return p == null ? List.of() : p.reverts.values().stream().flatMap(List::stream).sorted(BY_TIME).toList();
    }

    public void addSummary(String key, long revId, String summary) {
        Page p = pages.get(key);
        if (p != null && summary != null && !summary.isBlank()) {
            p.summaries.put(revId, summary.length() > MAX_SUMMARY ? summary.substring(0, MAX_SUMMARY) + "…" : summary);
            p.card = null;
        }
    }

    public void addAlert(Alert a) {
        Page p = pages.get(a.wiki() + "|" + a.pageId());
        if (p == null) return;
        p.alerts.merge(a.alertId(), a, Alert::newer);
        p.card = null;
    }

    void setHistoryChecked(String key, boolean v) {
        Page p = pages.get(key);
        if (p != null && p.historyChecked != v) {
            p.historyChecked = v;
            p.card = null;
        }
    }

    boolean historyChecked(String key) {
        Page p = pages.get(key);
        return p != null && p.historyChecked;
    }

    Set<String> wikis() {
        Set<String> out = new HashSet<>();
        for (Page p : pages.values()) out.add(p.wiki);
        return out;
    }

    /** Known articles of one wiki: disputes first, then the most recently active. */
    List<PageRef> known(String wiki) {
        return pages.values().stream().filter(p -> wiki.equals(p.wiki)).map(this::card).sorted(ORDER)
                .map(c -> new PageRef(c.wiki(), c.domain(), c.pageId())).toList();
    }

    boolean disputed(String key) {
        Page p = pages.get(key);
        return p != null && card(p).status() != Status.QUIET;
    }

    public int revertCount(String key) {
        Page p = pages.get(key);
        return p == null ? 0 : p.reverts.size();
    }

    public int size() { return pages.size(); }

    Map<Long, String> summaries(String key) {
        Page p = pages.get(key);
        return p == null ? Map.of() : p.summaries;
    }

    Collection<String> keys() { return pages.keySet(); }

    /** All reverts in time order, for rebuilding the detector's windows. */
    List<RevertEvent> allReverts() {
        List<RevertEvent> out = new ArrayList<>();
        pages.values().forEach(p -> p.reverts.values().forEach(out::addAll));
        out.sort(BY_TIME);
        return out;
    }

    /** Drops everything older than 24 h. Returns the page keys that are now gone. */
    public List<String> prune(long now) {
        List<String> gone = new ArrayList<>();
        Set<String> liveAlerts = new HashSet<>();
        pages.entrySet().removeIf(e -> {
            Page p = e.getValue();
            int before = p.reverts.size() + p.alerts.size();
            p.reverts.values().removeIf(l -> l.get(0).ts() < now - WINDOW_MS);
            p.summaries.keySet().retainAll(p.reverts.keySet());
            p.alerts.values().removeIf(a -> a.lastRevertTs() < now - WINDOW_MS);
            if (p.reverts.size() + p.alerts.size() != before) p.card = null;
            if (p.reverts.isEmpty()) {
                gone.add(e.getKey());
                return true;
            }
            liveAlerts.addAll(p.alerts.keySet());
            return false;
        });
        found.keySet().retainAll(liveAlerts);
        return gone;
    }

    /** The revert that took this alert over its threshold, in event-time order. */
    RevertEvent crossing(Alert a) {
        Page p = pages.get(a.wiki() + "|" + a.pageId());
        if (p == null) return null;
        Set<Long> ids = new HashSet<>(a.revIds());
        List<RevertEvent> evs = new ArrayList<>();
        for (List<RevertEvent> l : p.reverts.values()) {
            if (!ids.contains(l.get(0).revId())) continue;
            RevertEvent pick = l.get(0);
            for (RevertEvent r : l) if (a.users().contains(r.reverted())) pick = r;
            evs.add(pick);
        }
        evs.sort(BY_TIME);
        boolean mutual = a.rule().equals(Alert.MUTUAL_REVERT);
        int min = mutual ? cfg.pairMinReverts() : cfg.rrMinReverts();
        Set<String> sides = new LinkedHashSet<>();
        for (int i = 0; i < evs.size(); i++) {
            sides.add(evs.get(i).reverter());
            if (i + 1 >= min && (!mutual || sides.size() > 1)) return evs.get(i);
        }
        return null;
    }

    /** Wars first, then articles one revert away from an alert; newest activity first within each. */
    public List<Card> cards() {
        return pages.values().stream().map(this::card).filter(c -> c.status() != Status.QUIET).sorted(ORDER).toList();
    }

    private Card card(Page p) {
        if (p.card == null) p.card = summarise(p);
        return p.card;
    }

    private Card summarise(Page p) {
        List<Act> acts = new ArrayList<>();
        Tally tally = new Tally();
        for (List<RevertEvent> undo : p.reverts.values()) {
            RevertEvent first = undo.getFirst();
            boolean allUnregistered = undo.stream().allMatch(RevertEvent::revertedAnon);
            acts.add(new Act(first.revId(), first.ts(), first.reverter(), first.reverterAnon(), first.reverterBot(),
                    undo.stream().map(RevertEvent::reverted).toList(), allUnregistered, first.method(),
                    p.summaries.getOrDefault(first.revId(), ""), undo.stream().anyMatch(r -> r.ingestMs() > 0)));
            List<RevertEvent> counted = undo.stream().filter(this::counts).toList();
            if (!counted.isEmpty()) tally.add(counted, allUnregistered);
        }
        acts.sort(Comparator.comparingLong(Act::ts).thenComparingLong(Act::revId));

        // An alert outlives its oldest reverts; it counts only while those left still meet its rule, as after a restart.
        List<Alert> alerts = p.alerts.values().stream()
                .filter(alert -> tally.supports(alert, cfg.pairMinReverts(), cfg.rrMinReverts()))
                .sorted(Comparator.comparingInt(Alert::revertCount).reversed()).toList();
        Tally.Pair pair = tally.strongestPair();
        String solo = tally.busiest();
        int soloCount = tally.undosBy(solo);
        boolean pairClose = pair != null && pair.total() >= cfg.pairMinReverts() - 1;
        Status status = !alerts.isEmpty() ? Status.WAR
                : pairClose || soloCount >= cfg.rrMinReverts() - 1 ? Status.HEATING : Status.QUIET;
        boolean showPair = alerts.isEmpty() ? pairClose
                : pair != null && alerts.stream().anyMatch(alert -> alert.rule().equals(Alert.MUTUAL_REVERT));
        if (!showPair) pair = new Tally.Pair(solo, null, soloCount, 0);
        Found first = alerts.stream().map(alert -> found.get(alert.alertId())).filter(Objects::nonNull)
                .min(Comparator.comparingLong(Found::foundMs)).orElse(null);
        return new Card(p.key(), p.wiki, p.domain, p.pageId, p.title, p.ns, status, pair.a(), pair.b(), pair.aToB(), pair.bToA(),
                pair.total(), showPair ? List.of() : tally.undoneBy(solo), List.copyOf(acts), alerts, first,
                acts.getFirst().ts(), acts.getLast().ts(), !showPair && tally.undidOnlyUnregistered(solo), p.historyChecked);
    }

    private boolean counts(RevertEvent r) { return !cfg.excludeBots() || !r.reverterBot() && !r.revertedBot(); }

    void touch(String key) {
        Page p = pages.get(key);
        if (p != null) p.card = null;
    }
}
