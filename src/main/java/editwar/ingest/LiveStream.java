package editwar.ingest;

import editwar.Wikimedia;

import java.io.IOException;
import java.io.InputStream;
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.channels.UnresolvedAddressException;
import java.time.Duration;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Endless Wikimedia EventStreams connection. The server closes every connection after about 15 minutes
 * and laptops sleep, so reconnecting is the normal case: it resumes with {@code Last-Event-ID} when the
 * gap is short, and otherwise restarts at "now" and reports the gap so it can be filled from the API.
 * It does the same when the connection is slower than the feed: too far behind and not catching up.
 */
public final class LiveStream implements AutoCloseable {
    /** Longest outage replayed from the stream itself; longer gaps are filled from the API. */
    static final long MAX_RESUME_MS = Duration.ofMinutes(10).toMillis();
    /** Silence for this long means the connection is dead; Wikimedia sends a heartbeat every few seconds. */
    static final long STALL_MS = 25_000;
    /** Later than this and not catching up: skip to "now". */
    public static final long MAX_LATE_MS = Duration.ofMinutes(5).toMillis();
    /** Progress is judged once per this time; catching up must be on course to finish within ten times as long. */
    public static final long PROGRESS_MS = 60_000;
    private static final long NEVER = Long.MAX_VALUE;

    public enum State { CONNECTING, LIVE, RECONNECTING, CLOSED }

    public interface Listener {
        /** Called on the stream thread for every message, in order. */
        void onEvent(String id, String json) throws InterruptedException;

        /** The stream restarted at "now"; edits published between the two times were not all received. */
        void onGap(long fromMs, long toMs);
    }

    private final URI endpoint;
    private final Listener listener;
    private final long stallMs;
    private final long maxLateMs;
    private final long progressMs;
    private final Thread reader;
    private final Thread watchdog;
    private volatile boolean closed;
    private volatile boolean dropped;
    private volatile InputStream body;
    private volatile State state = State.CONNECTING;
    private volatile String problem;
    private volatile long lastByteMs;
    private volatile String lastId;
    private volatile long lastEventMs;
    private volatile String userAgent = Wikimedia.USER_AGENT;
    // --- reader thread only ---
    private final StreamPosition position;
    private boolean skip;
    private long received;
    /** Smallest lateness since the last start at "now": a wrong local clock or a late feed, which skipping can't cure. */
    private long usualLateMs;
    private long judgeAt;
    private long judgedAverageMs;
    // --- counters; each is written by one thread only ---
    private volatile long connects;
    private volatile long routineReconnects;
    private volatile long faultReconnects;
    private volatile long wakeups;
    private volatile long gaps;
    private volatile long skips;

    /** How often the connection was opened, renewed, lost and resumed so far. */
    public record Stats(long connects, long routineReconnects, long faultReconnects, long wakeups, long gaps, long skips) {}

    /** Never skips on a slow connection: for listeners that cannot fill a gap. */
    public LiveStream(URI endpoint, String lastId, long lastEventMs, Listener listener) {
        this(endpoint, lastId, lastEventMs, listener, STALL_MS, NEVER, PROGRESS_MS);
    }

    /** Skips to "now" when more than {@code maxLateMs} late and, judged every {@code progressMs}, not catching up. */
    public LiveStream(URI endpoint, String lastId, long lastEventMs, Listener listener, long maxLateMs, long progressMs) {
        this(endpoint, lastId, lastEventMs, listener, STALL_MS, maxLateMs, progressMs);
    }

    LiveStream(URI endpoint, String lastId, long lastEventMs, Listener listener, long stallMs, long maxLateMs,
               long progressMs) {
        this.endpoint = endpoint;
        this.lastId = lastId;
        this.lastEventMs = lastEventMs;
        this.listener = listener;
        this.stallMs = stallMs;
        this.maxLateMs = maxLateMs;
        this.progressMs = progressMs;
        position = new StreamPosition(lastEventMs);
        reader = new Thread(this::run, "wikimedia-stream");
        reader.setDaemon(true);
        watchdog = new Thread(this::watch, "wikimedia-stream-watchdog");
        watchdog.setDaemon(true);
    }

    /** Names the operator in the user agent from the next connection on. */
    public void setContact(String contact) { userAgent = Wikimedia.userAgent(contact); }

    public void start() {
        reader.start();
        watchdog.start();
    }

    public State state() { return state; }
    public String problem() { return problem; }
    public Stats stats() { return new Stats(connects, routineReconnects, faultReconnects, wakeups, gaps, skips); }

    private void run() {
        int failures = 0;
        while (!closed) {
            boolean routine = false;
            long openedAt = System.currentTimeMillis();
            long before = received;
            try {
                if (connects == 0) state = State.CONNECTING;
                readOnce();
                routine = !closed;
                problem = null;
            } catch (InterruptedException e) {
                if (closed) break;
                problem = "Interrupted";
            } catch (Exception e) {
                if (closed) break;
                problem = describe(e);
                // Wikimedia's own time limit resets a connection that was delivering until a moment ago.
                routine = !dropped && System.currentTimeMillis() - lastByteMs < 5_000;
            }
            if (closed) break;
            if (skip) {
                skips++;
                failures = 0;
                problem = null;
                continue;                 // at most once per progressMs, so no back-off is needed
            }
            boolean progressed = received > before;
            if (progressed) failures = 0;
            if (routine && progressed && System.currentTimeMillis() - openedAt > 60_000) {
                routineReconnects++;
                problem = null;
                continue;                 // reconnect at once; the state stays LIVE unless that fails
            }
            faultReconnects++;
            state = State.RECONNECTING;
            long wait = Math.min(60_000, 1_000L << Math.min(6, failures++)) + ThreadLocalRandom.current().nextLong(500);
            try {
                Thread.sleep(wait);
            } catch (InterruptedException e) {
                // close() or a retry-now request
            }
        }
        state = State.CLOSED;
    }

    private void readOnce() throws Exception {
        long now = System.currentTimeMillis();
        lastByteMs = now;
        dropped = false;
        long readTo = maxLateMs == NEVER ? lastEventMs
                : position.completeTo() + (usualLateMs == Long.MAX_VALUE ? 0 : usualLateMs);
        if (skip || lastEventMs > 0 && now - readTo > MAX_RESUME_MS) {
            lastId = null;
        }
        skip = false;
        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();
        try {
            HttpRequest.Builder req = HttpRequest.newBuilder(endpoint).header("Accept", "text/event-stream")
                    .header("User-Agent", userAgent).timeout(Duration.ofSeconds(20));
            if (lastId != null) req.header("Last-Event-ID", lastId);
            HttpResponse<InputStream> res = client.send(req.build(), HttpResponse.BodyHandlers.ofInputStream());
            body = res.body();
            if (res.statusCode() != 200) {
                if (res.statusCode() == 400) lastId = null;     // unusable resume point: start at "now"
                throw new IOException("Wikimedia answered HTTP " + res.statusCode());
            }
            connects++;
            long opened = System.currentTimeMillis();
            lastByteMs = opened;
            if (lastId == null) {
                if (lastEventMs > 0) {
                    gaps++;
                    listener.onGap(Math.min(lastEventMs, position.completeTo()), opened);
                }
                position.restart(opened);
                usualLateMs = Long.MAX_VALUE;         // measured from the first events
                lastEventMs = opened;                 // a failure before the first event must not report the gap again
            }
            judgeAt = opened + progressMs;
            judgedAverageMs = opened - position.average();
            state = State.LIVE;
            problem = null;
            try (SseReader in = new SseReader(body, () -> lastByteMs = System.currentTimeMillis())) {
                read(in);
            }
        } finally {
            body = null;
            client.shutdownNow();
        }
    }

    private void read(SseReader in) throws IOException, InterruptedException {
        for (SseReader.Message m; !closed && (m = in.next()) != null; ) {
            listener.onEvent(m.id(), m.data());
            if (m.id() != null) lastId = m.id();
            lastEventMs = System.currentTimeMillis();
            received++;
            position.advance(m.id(), lastEventMs);
            if (tooLate(lastEventMs)) {
                skip = true;
                return;
            }
        }
    }

    private boolean tooLate(long now) {
        long late = now - position.completeTo();
        usualLateMs = Math.min(usualLateMs, late);
        if (maxLateMs == NEVER || now < judgeAt) return false;
        long average = now - position.average();
        long gained = judgedAverageMs - average;
        boolean pause = now > judgeAt + progressMs / 2;       // the computer slept or the feed stalled: judge afresh
        judgeAt = now + progressMs;
        judgedAverageMs = average;
        return !pause && late - usualLateMs > maxLateMs && gained * 10 < average - usualLateMs;
    }

    /** Half-open sockets never error by themselves, so silence and clock jumps close the connection. */
    private void watch() {
        long tick = System.currentTimeMillis();
        long every = Math.min(5_000, stallMs / 3);
        while (!closed) {
            try {
                Thread.sleep(every);
            } catch (InterruptedException e) {
                return;
            }
            long now = System.currentTimeMillis();
            boolean woke = now - tick > every + 20_000;
            tick = now;
            if (woke) {
                wakeups++;
                if (state == State.RECONNECTING) reader.interrupt();   // don't sit out a back-off after waking
            }
            if (woke || now - lastByteMs > stallMs) dropConnection();
        }
    }

    /** Closes the current connection as if the network had failed; the reader then resumes. */
    public void dropConnection() {
        InputStream b = body;
        if (b != null) {
            dropped = true;
            try { b.close(); } catch (IOException ignored) { }
        }
    }

    public void retryNow() {
        if (state == State.RECONNECTING) reader.interrupt();
    }

    private static String describe(Exception e) {
        if (e instanceof ConnectException || e.getCause() instanceof UnresolvedAddressException
                || e instanceof HttpTimeoutException) return "No connection to Wikimedia";
        String m = e.getMessage();
        if (m == null || "closed".equals(m)) return "Connection lost";
        return m.startsWith("Wikimedia") ? m : "Connection lost (" + m + ")";
    }

    @Override
    public void close() {
        closed = true;
        dropConnection();
        reader.interrupt();
        watchdog.interrupt();
        try {
            reader.join(3_000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        state = State.CLOSED;
    }
}
