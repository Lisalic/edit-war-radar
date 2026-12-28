package editwar.radar;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.PriorityQueue;

/**
 * API requests waiting for their turn, handed out by priority and within the {@link RateBudget}. Safe for use by the
 * engine thread, which adds, and the API thread, which takes.
 */
final class RequestQueue {
    private static final int MAX_WAITING = 600;
    /** After this many urgent requests in a row, one other waiting request goes first. */
    private static final int URGENT_RUN = 4;
    /** Requests a minute kept free for articles that are heating up right now. */
    private static final int RESERVE = 2;
    private static final long FORGET_SINGLE_UNDO_MS = 20 * 60_000;
    private static final Comparator<ApiRequest> ORDER =
            Comparator.<ApiRequest>comparingDouble(r -> r.priority).thenComparingLong(r -> r.createdMs);

    private final PriorityQueue<ApiRequest> waiting = new PriorityQueue<>(ORDER);
    private final RateBudget budget;
    private int urgentRun;

    RequestQueue(RateBudget budget) { this.budget = budget; }

    synchronized int size() { return waiting.size(); }

    synchronized void add(ApiRequest r) {
        waiting.add(r);
        notifyAll();
    }

    /**
     * Adds a request for an article's history, or moves the one already waiting forward.
     *
     * @param asked whether the history has been asked for and not arrived; if it is not waiting here, it is on its way
     */
    synchronized void addHistory(ApiRequest r, boolean asked) {
        ApiRequest old = waiting.stream().filter(w -> r.page.equals(w.page)).findFirst().orElse(null);
        if (old == null ? asked : old.priority <= r.priority) return;
        waiting.remove(old);
        add(r);
    }

    synchronized void removeLookBack(String wiki) {
        waiting.removeIf(r -> r.page == null && r.gap == null && r.wiki.equals(wiki));
    }

    synchronized void removeGap(String wiki) {
        waiting.removeIf(r -> r.gap != null && r.wiki.equals(wiki));
    }

    /** Waits for a request whose turn has come. */
    synchronized ApiRequest take() throws InterruptedException {
        for (long wait; (wait = waitMs()) > 0; ) wait(Math.clamp(wait, 20, 1_000));
        return remove();
    }

    /** The request whose turn it is now, or null. */
    synchronized ApiRequest poll() { return waitMs() > 0 ? null : remove(); }

    /**
     * The most urgent one, except that look-back and gap filling get a turn after {@link #URGENT_RUN} urgent ones,
     * so that a busy day cannot starve them.
     */
    private ApiRequest next() {
        ApiRequest head = waiting.peek();
        if (head == null || !head.urgent() || urgentRun < URGENT_RUN) return head;
        return waiting.stream().filter(r -> !r.urgent()).min(ORDER).orElse(head);
    }

    /** Until the next request may be sent; 0 = now. */
    private long waitMs() {
        ApiRequest next = next();
        if (next == null) return Long.MAX_VALUE;
        // A request whose turn has come after a run of urgent ones may use the reserve too, or it would never go out
        // while they keep the rest busy.
        boolean mayUseReserve = next.priority < 1 || next != waiting.peek();
        return budget.waitMs(mayUseReserve ? 0 : RESERVE);
    }

    private ApiRequest remove() {
        ApiRequest r = next();
        waiting.remove(r);
        urgentRun = r.urgent() ? urgentRun + 1 : 0;
        return r;
    }

    /** Forgets single undos that have waited too long, and the least important histories of an overlong queue. */
    synchronized List<PageRef> prune(long now) {
        List<ApiRequest> dropped = new ArrayList<>(waiting.stream()
                .filter(r -> r.page != null && r.priority >= ApiRequest.Priority.SINGLE_UNDO && r.createdMs < now - FORGET_SINGLE_UNDO_MS)
                .toList());
        waiting.removeAll(dropped);
        if (waiting.size() > MAX_WAITING) {
            List<ApiRequest> worst = waiting.stream().filter(r -> r.page != null)
                    .sorted(Comparator.comparingDouble((ApiRequest r) -> r.priority).reversed())
                    .limit(waiting.size() - MAX_WAITING).toList();
            waiting.removeAll(worst);
            dropped.addAll(worst);
        }
        return dropped.stream().map(r -> r.page).toList();
    }
}
