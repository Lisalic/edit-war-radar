package editwar.detect;

import com.fasterxml.jackson.databind.node.ObjectNode;
import editwar.Ev;
import editwar.Json;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;

class EventParserTest {
    @Test
    void delayedPublicationUsesOriginalRevisionTimeForBothRoutesAndWindows() {
        ObjectNode n = (ObjectNode) Json.tree(Ev.create("enwiki", 1, "P", 2, 1, "Alice", "a", Ev.T0, ""));
        n.put("rev_timestamp", Instant.ofEpochMilli(Ev.T0 - 3600000).toString());
        assertEquals(Ev.T0 - 3600000, EventParser.route(n).ts());
        assertEquals(Ev.T0 - 3600000, EventParser.parseRevision(n).ts());
    }

    @Test
    void canariesAndMalformedJsonCannotReachTheDetector() {
        ObjectNode n = (ObjectNode) Json.tree(Ev.create("enwiki", 1, "P", 2, 1, "Alice", "a", Ev.T0, ""));
        ((ObjectNode) n.path("meta")).put("domain", "canary");
        assertNull(EventParser.route(n));
        assertNull(EventParser.parseRevision(n));
        assertNull(EventParser.parseRevision("{broken"));
    }
}
