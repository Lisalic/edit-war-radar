package editwar.radar;

import editwar.Ev;
import editwar.detect.EventParser;
import editwar.detect.PageHistory;
import editwar.model.RevertEvent;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** A summary that restores a version names its author, who is not the editor being undone. */
class RestoreSummaryTest {
    private static List<String> undone(String by, String parentBy, String comment) {
        PageHistory h = new PageHistory();
        h.apply(EventParser.parseRevision(Ev.create("enwiki", 1, "P", 19, 18, parentBy, "a", Ev.T0, "")), Ev.T0);
        return h.apply(EventParser.parseRevision(Ev.tags("enwiki", 1, "P", 20, 19, by, "b", Ev.T0 + 1, comment,
                        List.of("mw-undo"), List.of())), Ev.T0).stream().map(RevertEvent::reverted).toList();
    }

    private static String link(String user) {
        return "[[Special:Contributions/" + user + "|" + user + "]] ([[User talk:" + user + "|talk]])";
    }

    @Test
    void restoringOnesOwnVersionUndoesTheEditorBefore() {
        assertEquals(List.of("Carl"),
                undone("Ann", "Carl", "Restored revision 17 by " + link("Ann") + ": Rv"));
    }

    @Test
    void theAuthorOfTheRestoredVersionIsNotReportedAsUndone() {
        assertEquals(List.of("Vandal"), undone("Bob", "Vandal", "Reverted to revision 17 by " + link("Ann")));
    }

    @Test
    void summariesThatNameTheUndoneEditorStillCount() {
        assertEquals(List.of("Ann"), undone("Bob", "Carl", "Undid revision 17 by " + link("Ann")));
        assertEquals(List.of("Ann"), undone("Bob", "Carl", "Reverted 1 edit by " + link("Ann") + " to last revision by Dee"));
        assertEquals(List.of(), undone("Bob", "Bob", "Undid revision 17 by " + link("Bob")));
    }
}
