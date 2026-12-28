package editwar.radar;

import java.util.ArrayDeque;
import java.util.function.LongSupplier;

/**
 * Rolling per-minute request budget. Wikimedia allows anonymous clients 10 API requests a minute
 * (https://www.mediawiki.org/wiki/Wikimedia_APIs/Rate_limits), or 200 with contact details in the User-Agent.
 */
final class RateBudget {
    private static final long WINDOW_MS = 61_000;
    private final ArrayDeque<Long> used = new ArrayDeque<>();
    private final LongSupplier clock;
    private int perMinute;
    private long blockedUntil;

    RateBudget(int perMinute, LongSupplier clock) {
        this.perMinute = perMinute;
        this.clock = clock;
    }

    synchronized void setPerMinute(int n) {
        perMinute = n;
    }

    /** Milliseconds until a request is allowed that must leave {@code reserve} of the budget unused; 0 = now. */
    synchronized long waitMs(int reserve) {
        long now = clock.getAsLong();
        while (!used.isEmpty() && used.peekFirst() <= now - WINDOW_MS) used.removeFirst();
        long wait = Math.max(0, blockedUntil - now);
        if (used.size() >= perMinute - reserve) wait = Math.max(wait, used.peekFirst() + WINDOW_MS - now);
        return wait;
    }

    synchronized void take() {
        used.addLast(clock.getAsLong());
    }

    synchronized void blockFor(long ms) {
        blockedUntil = Math.max(blockedUntil, clock.getAsLong() + ms);
    }
}
