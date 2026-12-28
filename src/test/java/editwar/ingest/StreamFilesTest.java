package editwar.ingest;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class StreamFilesTest {
    @TempDir Path temp;

    @Test
    void gzipMembersRoundTripAndEarlyCloseEndsIteration() throws Exception {
        Path file = temp.resolve("events.jsonl.gz");
        try (var w = StreamFiles.writer(file)) { w.write("123\t{\"a\":1}\n"); }
        try (var w = StreamFiles.writer(file)) { w.write("{\"a\":2}\n"); }
        try (var reader = StreamFiles.read(List.of(file))) {
            assertEquals(new StreamFiles.Line(123, "{\"a\":1}"), reader.next());
            assertEquals(new StreamFiles.Line(0, "{\"a\":2}"), reader.next());
            assertFalse(reader.hasNext());
        }
        try (var reader = StreamFiles.read(List.of(file))) {
            assertTrue(reader.hasNext());
            reader.close();
            assertFalse(reader.hasNext());
        }
    }
}
