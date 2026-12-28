package editwar.kafka;

import editwar.Ev;
import editwar.detect.DetectorConfig;
import org.apache.kafka.clients.producer.MockProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

class KafkaIngestorTest {
    @TempDir Path temp;

    @Test
    void sseCheckpointRoundTripsAtomically() throws Exception {
        Path cpPath = temp.resolve("sub/sse.checkpoint.json");
        assertEquals(SseCheckpoint.NONE, SseCheckpoint.load(cpPath));
        SseCheckpoint cp = new SseCheckpoint("id-123", 55L, 1_700_000_000_000L);
        cp.save(cpPath);
        SseCheckpoint loaded = SseCheckpoint.load(cpPath);
        assertEquals(cp, loaded);
    }

    @Test
    void kafkaIngestorRoutesCreatesAndTagsWithPageKeysAndSkipsCanaries() throws Exception {
        Path input = temp.resolve("sample.jsonl");
        String canary = "{\"meta\":{\"stream\":\"mediawiki.revision-create\",\"domain\":\"canary\",\"dt\":\"2026-12-01T00:00:00Z\"},\"database\":\"enwiki\",\"page_id\":1}";
        Files.write(input, List.of(
                "1700000000000\t" + Ev.create("enwiki", 42, "Test Page", 10, 9, "Alice", "s1", Ev.T0, "edit"),
                "1700000001000\t" + Ev.tags("enwiki", 42, "Test Page", 10, 9, "Alice", "s1", Ev.T0 + 500, "edit", List.of("mw-undo"), List.of()),
                canary,
                "{invalid-json"
        ));

        DetectorConfig cfg = DetectorConfig.defaults();
        KafkaIngestor ingestor = new KafkaIngestor(cfg);
        MockProducer<String, String> producer = new MockProducer<>(true, null, new StringSerializer(), new StringSerializer());
        KafkaIngestor.Source files = new KafkaIngestor.Source(null, List.of(input), null, Duration.ZERO, 0);
        KafkaIngestor.Stats stats = ingestor.ingest(producer, files, new AtomicBoolean());
        assertEquals(4, stats.linesRead);
        assertEquals(2, stats.sent());
        assertEquals(1, stats.revisions);
        assertEquals(1, stats.tagChanges);
        assertEquals(2, stats.skipped);
        List<ProducerRecord<String, String>> history = producer.history();
        assertEquals(2, history.size());
        assertEquals(cfg.revTopic(), history.get(0).topic());
        assertEquals(cfg.tagsTopic(), history.get(1).topic());
        assertEquals("enwiki|42", history.get(0).key());
        assertEquals("enwiki|42", history.get(1).key());
        assertEquals(Ev.T0, history.get(0).timestamp());
        assertTrue(history.get(0).value().contains("\"_ingest_ms\":1700000000000"));
    }

    @Test
    void aSourceIsEitherLiveOrFiles() {
        assertThrows(IllegalArgumentException.class, () -> new KafkaIngestor.Source(null, List.of(), null, Duration.ZERO, 0));
        assertThrows(IllegalArgumentException.class, () -> new KafkaIngestor.Source(
                java.net.URI.create("http://127.0.0.1:1/"), List.of(Path.of("a.jsonl")), null, Duration.ZERO, 0));
    }

    @Test
    void stopsAfterTheEventsAskedFor() throws Exception {
        Path input = temp.resolve("many.jsonl");
        Files.write(input, java.util.stream.IntStream.range(0, 20)
                .mapToObj(i -> Ev.create("enwiki", 1, "P", 10 + i, 9 + i, "Alice", "s" + i, Ev.T0 + i, "")).toList());
        MockProducer<String, String> producer = new MockProducer<>(true, null, new StringSerializer(), new StringSerializer());
        new KafkaIngestor(DetectorConfig.defaults()).ingest(producer,
                new KafkaIngestor.Source(null, List.of(input), null, Duration.ZERO, 7), new AtomicBoolean());
        assertEquals(7, producer.history().size());
    }
}
