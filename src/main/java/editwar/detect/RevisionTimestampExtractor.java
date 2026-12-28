package editwar.detect;

import editwar.model.RevEvent;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.streams.processor.TimestampExtractor;

/**
 * Windows follow the time of the revision itself, whatever timestamp the broker's record carries. Unusable events
 * keep the record's time, so that they reach the filter that drops them.
 */
final class RevisionTimestampExtractor implements TimestampExtractor {
    @Override
    public long extract(ConsumerRecord<Object, Object> record, long partitionTime) {
        if (record.value() instanceof RevEvent e && e.ts() > 0) return e.ts();
        return record.timestamp() >= 0 ? record.timestamp() : Math.max(0L, partitionTime);
    }
}
