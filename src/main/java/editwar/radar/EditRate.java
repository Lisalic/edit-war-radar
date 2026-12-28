package editwar.radar;

/** Edits per second over the last ten seconds, in one bucket a second. */
final class EditRate {
    private static final int SECONDS = 10;
    private final long[] buckets = new long[SECONDS];
    private long newest;

    void count(long ms) {
        long second = ms / 1000;
        if (second > newest) {
            for (long s = Math.max(newest + 1, second - SECONDS + 1); s <= second; s++) buckets[(int) (s % SECONDS)] = 0;
            newest = second;
        }
        buckets[(int) (second % SECONDS)]++;
    }

    double perSecond(long now, long startedMs) {
        long second = now / 1000;
        long sum = 0;
        for (long s = Math.max(0, second - SECONDS + 1); s <= Math.min(newest, second); s++) sum += buckets[(int) (s % SECONDS)];
        return sum / Math.clamp((now - startedMs) / 1000.0, 1.0, SECONDS);
    }
}
