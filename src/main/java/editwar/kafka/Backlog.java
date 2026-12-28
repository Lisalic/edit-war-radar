package editwar.kafka;

import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.ListOffsetsResult.ListOffsetsResultInfo;
import org.apache.kafka.clients.admin.OffsetSpec;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.TopicPartition;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** How many records the detector and the sink still have to read, as the broker sees it. */
final class Backlog implements AutoCloseable {
    private static final long TIMEOUT_S = 20;
    /** Kafka Streams' own topics between the steps of a topology: {@code <application id>-...-repartition}. */
    private static final String INTERNAL_SUFFIX = "-repartition";

    private final Admin admin;
    private final String detectorGroup;
    private final List<String> detectorTopics;
    private final String sinkGroup;
    private final List<String> sinkTopics;

    Backlog(String bootstrap, String detectorGroup, List<String> detectorTopics, String sinkGroup, List<String> sinkTopics) {
        admin = Admin.create(KafkaSupport.adminProps(bootstrap));
        this.detectorGroup = detectorGroup;
        this.detectorTopics = detectorTopics;
        this.sinkGroup = sinkGroup;
        this.sinkTopics = sinkTopics;
    }

    /** The detector writes its results before it commits what it read, so zero means that nothing is on its way either. */
    long records() throws InterruptedException {
        try {
            List<String> internal = admin.listTopics().names().get(TIMEOUT_S, TimeUnit.SECONDS).stream()
                    .filter(topic -> topic.startsWith(detectorGroup + "-") && topic.endsWith(INTERNAL_SUFFIX)).toList();
            return behind(detectorGroup, detectorTopics) + behind(detectorGroup, internal) + behind(sinkGroup, sinkTopics);
        } catch (ExecutionException | TimeoutException e) {
            throw new IllegalStateException("cannot ask the broker what is left to process", e);
        }
    }

    private long behind(String group, Collection<String> topics) throws ExecutionException, InterruptedException, TimeoutException {
        Map<TopicPartition, OffsetSpec> first = new HashMap<>(), next = new HashMap<>();
        admin.describeTopics(topics).allTopicNames().get(TIMEOUT_S, TimeUnit.SECONDS).forEach((topic, description) ->
                description.partitions().forEach(p -> {
                    first.put(new TopicPartition(topic, p.partition()), OffsetSpec.earliest());
                    next.put(new TopicPartition(topic, p.partition()), OffsetSpec.latest());
                }));
        Map<TopicPartition, ListOffsetsResultInfo> starts = admin.listOffsets(first).all().get(TIMEOUT_S, TimeUnit.SECONDS);
        // Committed positions before the ends: records arriving in between are then counted, not missed.
        Map<TopicPartition, OffsetAndMetadata> committed = admin.listConsumerGroupOffsets(group)
                .partitionsToOffsetAndMetadata().get(TIMEOUT_S, TimeUnit.SECONDS);
        Map<TopicPartition, ListOffsetsResultInfo> ends = admin.listOffsets(next).all().get(TIMEOUT_S, TimeUnit.SECONDS);
        return ends.entrySet().stream().mapToLong(end -> {
            OffsetAndMetadata read = committed.get(end.getKey());
            return Math.max(0, end.getValue().offset() - (read == null ? starts.get(end.getKey()).offset() : read.offset()));
        }).sum();
    }

    @Override
    public void close() { admin.close(); }
}
