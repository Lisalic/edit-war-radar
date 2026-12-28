package editwar.radar;

import editwar.detect.EventParser;
import editwar.detect.LocalRunner;
import editwar.ingest.StreamFiles;
import editwar.model.RevEvent;

import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.List;

/** Plays a recording through the same detector into its own {@link Board}; never touches live data. */
public final class Replay implements Radar {
    private final Thread worker;
    private volatile boolean stop;
    private volatile Snapshot snapshot;

    public Replay(Path file, String label, Settings settings) {
        long started = System.currentTimeMillis();
        snapshot = snap(Link.RECORDING, label, 0, started, 0, 0, 0, List.of(), List.of());
        worker = new Thread(() -> run(file, label, settings, started), "radar-replay");
        worker.setDaemon(true);
        worker.start();
    }

    private static Snapshot snap(Link link, String detail, long now, long started, long events, long edits, long reverts,
                                 List<Board.Card> cards, List<Feed> feed) {
        return new Snapshot(link, detail, now, started, events, edits, 0, reverts, 0, now, 0, 0, 0, 0, 0, cards, feed);
    }

    private void run(Path file, String label, Settings settings, long started) {
        long events = 0, edits = 0, last = 0;
        long[] reverts = {0};
        Board board = new Board(settings.detector());
        ArrayDeque<Feed> feed = new ArrayDeque<>();
        try (LocalRunner runner = new LocalRunner(settings.detector()).maxRetainedAlerts(1, null);
             StreamFiles.Reader in = StreamFiles.read(StreamFiles.expand(List.of(file)))) {
            runner.onRevert(r -> {
                if (!board.addRevert(r)) return;
                reverts[0]++;
                feed.addFirst(new Feed(r.pageKey(), r.domain(), r.title(), r.ns(), r.revId(), r.ts(), r.reverter(), r.reverted()));
                if (feed.size() > 40) feed.removeLast();
            }).onAlert(board::addAlert);
            long next = 0;
            while (!stop && in.hasNext()) {
                StreamFiles.Line l = in.next();
                events++;
                runner.feed(l.ingestMs(), l.json());
                runner.drain();
                RevEvent e = EventParser.parseRevision(l.json());
                if (e != null) {
                    if (!e.tagChange()) edits++;
                    last = Math.max(last, e.ts());
                    if (e.comment() != null) board.addSummary(e.pageKey(), e.revId(), e.comment());
                }
                if (System.currentTimeMillis() >= next) {
                    snapshot = snap(Link.RECORDING, label, last, started, events, edits, reverts[0], board.cards(), List.copyOf(feed));
                    next = System.currentTimeMillis() + 300;
                }
            }
            snapshot = snap(Link.FINISHED, label, last, started, events, edits, reverts[0], board.cards(), List.copyOf(feed));
        } catch (Exception e) {
            snapshot = snap(Link.FAILED, "Could not read this recording: " + e.getMessage(), last, started, events, edits,
                    reverts[0], board.cards(), List.of());
        }
    }

    @Override
    public Snapshot snapshot() { return snapshot; }

    @Override
    public void close() {
        stop = true;
        worker.interrupt();
    }
}
