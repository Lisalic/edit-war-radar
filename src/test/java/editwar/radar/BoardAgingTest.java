package editwar.radar;

import editwar.detect.LocalRunner;
import editwar.model.RevertEvent;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * As a war ages past 24 h the running app and a restarted one must agree. A restart rebuilds from the reverts of
 * the last 24 h only; found by the 96 h simulated day, where one war of 143 vanished on restart.
 */
class BoardAgingTest {
    private static final long H = 3_600_000L;
    private static final long T = 1_797_000_000_000L;

    private static RevertEvent revert(long rev, long ts, String by, String undone) {
        return new RevertEvent("enwiki", "en.wikipedia.org", 1, "Page", 0, rev, ts, by, false, false, undone, false,
                false, "undo", "tag", false, 0, 0);
    }

    private static final class App implements AutoCloseable {
        final Board board = new Board(new Settings().detector());
        final LocalRunner runner;

        App() throws Exception {
            runner = new LocalRunner(new Settings().detector()).onAlert(board::addAlert);
        }

        void see(RevertEvent r) {
            board.addRevert(r);
            runner.restoreRevert(r);
        }

        List<Board.Status> shown() {
            return board.cards().stream().map(Board.Card::status).toList();
        }

        @Override public void close() { runner.close(); }
    }

    @Test
    void aWarAgesTheSameWayWithAndWithoutARestart() throws Exception {
        RevertEvent r1 = revert(1, T, "Ann", "Bob"), r2 = revert(2, T + H, "Bob", "Ann"),
                r3 = revert(3, T + 2 * H, "Ann", "Bob"), r4 = revert(4, T + 24 * H + H * 3 / 4, "Bob", "Ann");
        try (App running = new App(); App restarted = new App()) {
            running.see(r1);
            running.see(r2);
            running.see(r3);
            assertEquals(List.of(Board.Status.WAR), running.shown());

            running.board.prune(T + 24 * H + H / 2);              // the first undo is now more than 24 h old
            restarted.see(r2);
            restarted.see(r3);
            assertEquals(restarted.shown(), running.shown());

            running.see(r4);                                      // a third one within 24 h again
            restarted.see(r4);
            assertEquals(List.of(Board.Status.WAR), restarted.shown());
            assertEquals(restarted.shown(), running.shown());
        }
    }
}
