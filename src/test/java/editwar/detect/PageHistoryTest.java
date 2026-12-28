package editwar.detect;

import editwar.Ev;
import editwar.model.RevertEvent;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class PageHistoryTest {
    static final long M = 60_000;

    List<RevertEvent> apply(PageHistory h, String json) {
        return h.apply(EventParser.parseRevision(json), 0L);
    }

    @Test
    void sha1IdentityRevertAttributesRevertedUsers() {
        PageHistory h = new PageHistory();
        assertTrue(apply(h, Ev.create("enwiki", 1, "P", 10, 9, "Alice", "s1", Ev.T0, "")).isEmpty());
        assertTrue(apply(h, Ev.create("enwiki", 1, "P", 11, 10, "Bob", "s2", Ev.T0 + M, "x")).isEmpty());
        assertTrue(apply(h, Ev.create("enwiki", 1, "P", 12, 11, "Carol", "s3", Ev.T0 + 2 * M, "y")).isEmpty());
        // Alice restores her version: reverts both Bob and Carol
        List<RevertEvent> out = apply(h, Ev.create("enwiki", 1, "P", 13, 12, "Alice", "s1", Ev.T0 + 3 * M, "restore"));
        assertEquals(2, out.size());
        assertEquals("Bob", out.get(0).reverted());
        assertEquals("Carol", out.get(1).reverted());
        assertEquals("manual", out.get(0).method());
        assertEquals("sha1", out.get(0).source());
        assertTrue(out.get(0).exact());
    }

    @Test
    void selfRevertIsIgnored() {
        PageHistory h = new PageHistory();
        apply(h, Ev.create("enwiki", 1, "P", 10, 9, "Alice", "s1", Ev.T0, ""));
        apply(h, Ev.create("enwiki", 1, "P", 11, 10, "Alice", "s2", Ev.T0 + M, ""));
        assertTrue(apply(h, Ev.create("enwiki", 1, "P", 12, 11, "Alice", "s1", Ev.T0 + 2 * M, "oops")).isEmpty());
    }

    @Test
    void rollbackSummaryWithoutKnownHistory() {
        PageHistory h = new PageHistory();
        List<RevertEvent> out = apply(h, Ev.create("enwiki", 1, "P", 20, 19, "Patroller", "zz", Ev.T0,
                "Reverted edits by [[Special:Contributions/Vandal99|Vandal99]] ([[User talk:Vandal99|talk]]) to last version by X"));
        assertEquals(1, out.size());
        assertEquals("Vandal99", out.get(0).reverted());
        assertEquals("rollback", out.get(0).method());
        assertEquals("comment", out.get(0).source());
    }

    @Test
    void undoSummaryUsesUndoneRevisionAuthor() {
        PageHistory h = new PageHistory();
        apply(h, Ev.create("enwiki", 1, "P", 30, 29, "Alice", "a", Ev.T0, ""));
        apply(h, Ev.create("enwiki", 1, "P", 31, 30, "Bob", "b", Ev.T0 + M, ""));
        apply(h, Ev.create("enwiki", 1, "P", 32, 31, "Carol", "c", Ev.T0 + 2 * M, ""));
        // non-exact undo of Bob's edit (content differs from every earlier revision)
        List<RevertEvent> out = apply(h, Ev.create("enwiki", 1, "P", 33, 32, "Dave", "d", Ev.T0 + 3 * M,
                "Undid revision [[Special:Diff/31|31]] by [[Special:Contributions/Bob|Bob]] ([[User talk:Bob|talk]])"));
        assertEquals(1, out.size());
        assertEquals("Bob", out.get(0).reverted());
        assertEquals("undo", out.get(0).method());
        assertFalse(out.get(0).exact());
    }

    @Test
    void tagOnlyRevertArrivingAfterCreate() {
        PageHistory h = new PageHistory();
        apply(h, Ev.create("frwiki", 1, "P", 40, 39, "Alice", "a", Ev.T0, ""));
        // localized summary that no regex knows, non-exact content
        assertTrue(apply(h, Ev.create("frwiki", 1, "P", 41, 40, "Bob", "b", Ev.T0 + M, "annulation")).isEmpty());
        List<RevertEvent> out = apply(h, Ev.tags("frwiki", 1, "P", 41, 40, "Bob", "b", Ev.T0 + M + 500,
                "annulation", List.of("mw-undo"), List.of()));
        assertEquals(1, out.size());
        assertEquals("Alice", out.get(0).reverted());
        assertEquals("tag", out.get(0).source());
        // the same tag event again (tags-change fires again when other tags are added) is not re-emitted
        assertTrue(apply(h, Ev.tags("frwiki", 1, "P", 41, 40, "Bob", "b", Ev.T0 + M + 900,
                "annulation", List.of("mw-undo", "wikieditor"), List.of("mw-undo"))).isEmpty());
    }

    @Test
    void tagsBeforeCreateEmitOnce() {
        PageHistory h = new PageHistory();
        apply(h, Ev.create("enwiki", 1, "P", 50, 49, "Alice", "a", Ev.T0, ""));
        apply(h, Ev.create("enwiki", 1, "P", 51, 50, "Bob", "b", Ev.T0 + M, ""));
        List<RevertEvent> out = apply(h, Ev.tags("enwiki", 1, "P", 52, 51, "Alice", "a", Ev.T0 + 2 * M, "",
                List.of("mw-manual-revert"), List.of()));
        assertEquals(1, out.size());
        assertEquals("manual", out.get(0).method());
        assertEquals("sha1", out.get(0).source());
        assertTrue(apply(h, Ev.create("enwiki", 1, "P", 52, 51, "Alice", "a", Ev.T0 + 2 * M, "")).isEmpty());
    }

    @Test
    void identitySearchRadiusMatchesMediaWiki() {
        PageHistory h = new PageHistory();
        apply(h, Ev.create("enwiki", 1, "P", 100, 99, "Alice", "old", Ev.T0, ""));
        for (int i = 1; i <= PageHistory.IDENTITY_RADIUS; i++) {
            apply(h, Ev.create("enwiki", 1, "P", 100 + i, 99 + i, "U" + i, "x" + i, Ev.T0 + i * M, ""));
        }
        // 16 revisions back: outside the radius, not a revert
        assertTrue(apply(h, Ev.create("enwiki", 1, "P", 200, 100 + PageHistory.IDENTITY_RADIUS, "Alice", "old",
                Ev.T0 + 100 * M, "")).isEmpty());
    }

    @Test
    void theEditorNamedAfterTheVersionRestoredIsTheOneUndone() {
        assertEquals("Vandal", new PageHistory().undoneUser(
                "Reverting to the last good version to remove vandalism by [[Special:Contributions/Vandal|Vandal]]"));
    }

    @Test
    void anonymousAndBotNames() {
        assertTrue(PageHistory.isAnon("~2026-12345-67"));
        assertTrue(PageHistory.isAnon("192.168.0.1"));
        assertTrue(PageHistory.isAnon("2001:db8::1"));
        assertFalse(PageHistory.isAnon("Alice"));
        assertTrue(PageHistory.isBotName("ClueBot NG"));
        assertTrue(PageHistory.isBotName("FenaBot"));
        assertFalse(PageHistory.isBotName("Abbott"));
    }
}
