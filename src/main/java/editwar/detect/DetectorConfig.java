package editwar.detect;

import editwar.Env;

import java.time.Duration;

/** Detection parameters and topic names. {@link #fromEnv} reads them from EW_* variables. */
public record DetectorConfig(
        String revTopic,
        String tagsTopic,
        String revertsTopic,
        String alertsTopic,
        Duration pairWindow,      // sliding window for the mutual-revert rule
        int pairMinReverts,       // reverts between the pair (both directions >= 1)
        Duration rrWindow,        // sliding window for the three-revert rule (WP:3RR is 24h)
        int rrMinReverts,         // "more than three" = 4
        Duration grace,
        Duration historyMaxAge,
        Duration alertDedupTtl,   // remember alerts at least this long; see pairDedupTtl
        boolean excludeBots,
        boolean inMemoryStores) {

    public static DetectorConfig defaults() {
        return new DetectorConfig("wiki.revision-create", "wiki.revision-tags", "wiki.reverts", "wiki.alerts",
                Duration.ofHours(24), 3, Duration.ofHours(24), 4,
                Duration.ofMinutes(10), Duration.ofHours(72), Duration.ZERO, true, false);
    }

    public DetectorConfig withInMemoryStores(boolean b) {
        return new DetectorConfig(revTopic, tagsTopic, revertsTopic, alertsTopic, pairWindow, pairMinReverts,
                rrWindow, rrMinReverts, grace, historyMaxAge, alertDedupTtl, excludeBots, b);
    }

    public DetectorConfig withWindows(Duration pair, int pairMin, Duration rr, int rrMin) {
        return new DetectorConfig(revTopic, tagsTopic, revertsTopic, alertsTopic, pair, pairMin,
                rr, rrMin, grace, historyMaxAge, alertDedupTtl, excludeBots, inMemoryStores);
    }

    public DetectorConfig withGrace(Duration g) {
        return new DetectorConfig(revTopic, tagsTopic, revertsTopic, alertsTopic, pairWindow, pairMinReverts,
                rrWindow, rrMinReverts, g, historyMaxAge, alertDedupTtl, excludeBots, inMemoryStores);
    }

    public DetectorConfig withHistoryMaxAge(Duration maxAge) {
        return new DetectorConfig(revTopic, tagsTopic, revertsTopic, alertsTopic, pairWindow, pairMinReverts,
                rrWindow, rrMinReverts, grace, maxAge, alertDedupTtl, excludeBots, inMemoryStores);
    }

    public DetectorConfig withAlertDedupTtl(Duration ttl) {
        return new DetectorConfig(revTopic, tagsTopic, revertsTopic, alertsTopic, pairWindow, pairMinReverts,
                rrWindow, rrMinReverts, grace, historyMaxAge, ttl, excludeBots, inMemoryStores);
    }

    public DetectorConfig withTopics(String rev, String tags, String reverts, String alerts) {
        return new DetectorConfig(rev, tags, reverts, alerts, pairWindow, pairMinReverts,
                rrWindow, rrMinReverts, grace, historyMaxAge, alertDedupTtl, excludeBots, inMemoryStores);
    }

    /** How long an alert is remembered so that it is not raised twice: never less than its window and the grace. */
    public Duration pairDedupTtl() { return atLeast(pairWindow.plus(grace)); }

    public Duration rrDedupTtl() { return atLeast(rrWindow.plus(grace)); }

    private Duration atLeast(Duration safe) { return alertDedupTtl.compareTo(safe) > 0 ? alertDedupTtl : safe; }

    /** Reads EW_* parameters from env or -D properties. */
    public static DetectorConfig fromEnv() {
        DetectorConfig d = defaults();
        return d.withWindows(
                        Duration.ofMinutes((long) (60 * Env.number("EW_PAIR_WINDOW_H", 24))),
                        (int) Env.number("EW_PAIR_MIN", d.pairMinReverts()),
                        Duration.ofMinutes((long) (60 * Env.number("EW_RR_WINDOW_H", 24))),
                        (int) Env.number("EW_RR_MIN", d.rrMinReverts()))
                .withGrace(Duration.ofMinutes((long) Env.number("EW_GRACE_MIN", d.grace().toMinutes())))
                .withHistoryMaxAge(Duration.ofMinutes((long) (60 * Env.number("EW_HISTORY_MAX_AGE_H", 72))))
                .withAlertDedupTtl(Duration.ofMinutes((long) (60 * Env.number("EW_ALERT_DEDUP_TTL_H", 0))))
                .withTopics(
                        Env.text("EW_REV_TOPIC", d.revTopic()),
                        Env.text("EW_TAGS_TOPIC", d.tagsTopic()),
                        Env.text("EW_REVERTS_TOPIC", d.revertsTopic()),
                        Env.text("EW_ALERTS_TOPIC", d.alertsTopic()));
    }
}
