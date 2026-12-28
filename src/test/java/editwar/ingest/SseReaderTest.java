package editwar.ingest;

import editwar.ingest.SseReader.Message;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SseReaderTest {
    private int lines;

    private List<Message> read(String sse) throws IOException {
        List<Message> out = new ArrayList<>();
        try (SseReader in = new SseReader(new ByteArrayInputStream(sse.getBytes(StandardCharsets.UTF_8)), () -> lines++)) {
            for (Message m; (m = in.next()) != null; ) out.add(m);
        }
        return out;
    }

    @Test
    void joinsMultilineDataAndSkipsHeartbeatsOtherEventsAndACutOffEnd() throws Exception {
        assertEquals(List.of(new Message(null, "{\n\"a\":1}")),
                read(":heartbeat\n\nevent: message\ndata: {\ndata: \"a\":1}\n\nevent: error\ndata: no\n\ndata: partial"));
        assertEquals(10, lines, "a heartbeat counts as a sign of life");
    }

    @Test
    void anIdHoldsUntilTheNextOne() throws Exception {
        String id = "[{\"topic\":\"eqiad.mediawiki.revision-create\",\"partition\":0,\"offset\":42}]";
        assertEquals(List.of(new Message(id, "1"), new Message(id, "2"), new Message("x", "3")),
                read("id: " + id + "\nevent: message\ndata: 1\n\ndata: 2\n\nid: x\ndata:3\n\n"));
    }
}
