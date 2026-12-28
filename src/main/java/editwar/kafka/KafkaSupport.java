package editwar.kafka;

import editwar.detect.DetectorConfig;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.admin.TopicDescription;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.Serdes;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.apache.kafka.streams.StreamsConfig;
import org.apache.kafka.streams.state.RocksDBConfigSetter;
import org.rocksdb.BlockBasedTableConfig;
import org.rocksdb.Cache;
import org.rocksdb.LRUCache;
import org.rocksdb.Options;

import java.time.Duration;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/** Shared Kafka client properties, topic verification/creation, and bounded RocksDB settings. */
public final class KafkaSupport {
    static final int MAX_STREAM_THREADS = 2;
    private static final Duration COMMIT_EVERY = Duration.ofSeconds(2);

    /** The broker, and how topics are created there when they are missing. */
    public record Cluster(String bootstrap, int partitions, int replication) {
        public Cluster {
            if (partitions < 1) throw new IllegalArgumentException("partitions must be at least 1");
            if (replication < 1 || replication > Short.MAX_VALUE) throw new IllegalArgumentException("replication must be at least 1");
        }
    }

    private KafkaSupport() {}

    /** Bounds the RocksDB cache and write buffers of each store, which RocksDB keeps outside the Java heap. */
    public static final class BoundedRocksDBConfigSetter implements RocksDBConfigSetter {
        private static final long BLOCK_CACHE_BYTES = 8L * 1024 * 1024;
        private static final long WRITE_BUFFER_BYTES = 8L * 1024 * 1024;
        // Keyed by Options instance because multiple partitions share the same storeName.
        private final Map<Options, Cache> caches = Collections.synchronizedMap(new IdentityHashMap<>());

        @Override
        public void setConfig(String storeName, Options options, Map<String, Object> configs) {
            Cache cache = caches.computeIfAbsent(options, k -> new LRUCache(BLOCK_CACHE_BYTES));
            BlockBasedTableConfig tableConfig = options.tableFormatConfig() instanceof BlockBasedTableConfig b
                    ? b
                    : new BlockBasedTableConfig();
            tableConfig.setBlockCache(cache);
            tableConfig.setCacheIndexAndFilterBlocks(true);
            options.setTableFormatConfig(tableConfig);
            options.setWriteBufferSize(WRITE_BUFFER_BYTES);
            options.setMaxWriteBufferNumber(2);
            options.setMaxOpenFiles(256);
        }

        @Override
        public void close(String storeName, Options options) {
            Cache cache = caches.remove(options);
            if (cache != null) cache.close();
        }
    }

    /**
     * Creates missing topics and verifies that {@code revTopic} and {@code tagsTopic} share the
     * same partition count so page-keyed events land on the same {@code page-history} task.
     */
    public static void ensureTopics(Cluster cluster, DetectorConfig cfg) throws Exception {
        List<String> required = List.of(cfg.revTopic(), cfg.tagsTopic(), cfg.revertsTopic(), cfg.alertsTopic());
        try (Admin admin = Admin.create(adminProps(cluster.bootstrap()))) {
            Set<String> existing = admin.listTopics().names().get(20, TimeUnit.SECONDS);
            List<NewTopic> missing = required.stream().filter(topic -> !existing.contains(topic))
                    .map(topic -> new NewTopic(topic, cluster.partitions(), (short) cluster.replication())).toList();
            if (!missing.isEmpty()) admin.createTopics(missing).all().get(20, TimeUnit.SECONDS);
            Map<String, TopicDescription> desc = admin.describeTopics(List.of(cfg.revTopic(), cfg.tagsTopic()))
                    .allTopicNames().get(20, TimeUnit.SECONDS);
            int revPartitions = desc.get(cfg.revTopic()).partitions().size();
            int tagsPartitions = desc.get(cfg.tagsTopic()).partitions().size();
            if (revPartitions != tagsPartitions) {
                throw new IllegalStateException("Co-partitioning mismatch: " + cfg.revTopic()
                        + " has " + revPartitions + " partitions while " + cfg.tagsTopic()
                        + " has " + tagsPartitions);
            }
        }
    }

    static Properties adminProps(String bootstrapServers) {
        Properties p = new Properties();
        p.put(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
        p.put(AdminClientConfig.REQUEST_TIMEOUT_MS_CONFIG, 15_000);
        p.put(AdminClientConfig.DEFAULT_API_TIMEOUT_MS_CONFIG, 20_000);
        return p;
    }

    static Properties producerProps(String bootstrapServers, String clientId) {
        Properties p = new Properties();
        p.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
        p.put(ProducerConfig.CLIENT_ID_CONFIG, clientId);
        p.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
        p.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
        p.put(ProducerConfig.ACKS_CONFIG, "all");
        p.put(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, true);
        p.put(ProducerConfig.LINGER_MS_CONFIG, 20);
        p.put(ProducerConfig.BATCH_SIZE_CONFIG, 32 * 1024);
        p.put(ProducerConfig.COMPRESSION_TYPE_CONFIG, "gzip");
        return p;
    }

    static Properties consumerProps(String bootstrapServers, String groupId) {
        Properties p = new Properties();
        p.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
        p.put(ConsumerConfig.GROUP_ID_CONFIG, groupId);
        p.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        p.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        p.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);
        p.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        p.put(ConsumerConfig.MAX_POLL_RECORDS_CONFIG, 500);
        return p;
    }

    static Properties streamsProps(Cluster cluster, LiveDetector.Options options) {
        Properties p = new Properties();
        p.put(StreamsConfig.APPLICATION_ID_CONFIG, options.appId());
        p.put(StreamsConfig.BOOTSTRAP_SERVERS_CONFIG, cluster.bootstrap());
        p.put(StreamsConfig.STATE_DIR_CONFIG, options.stateDir().toAbsolutePath().toString());
        p.put(StreamsConfig.DEFAULT_KEY_SERDE_CLASS_CONFIG, Serdes.String().getClass().getName());
        p.put(StreamsConfig.DEFAULT_VALUE_SERDE_CLASS_CONFIG, Serdes.String().getClass().getName());
        p.put(StreamsConfig.NUM_STREAM_THREADS_CONFIG, Math.clamp(options.threads(), 1, MAX_STREAM_THREADS));
        p.put(StreamsConfig.REPLICATION_FACTOR_CONFIG, cluster.replication());
        p.put(StreamsConfig.COMMIT_INTERVAL_MS_CONFIG, COMMIT_EVERY.toMillis());
        p.put(StreamsConfig.STATESTORE_CACHE_MAX_BYTES_CONFIG, 16L * 1024 * 1024);
        p.put(StreamsConfig.ROCKSDB_CONFIG_SETTER_CLASS_CONFIG, BoundedRocksDBConfigSetter.class.getName());
        p.put(StreamsConfig.PROCESSING_EXCEPTION_HANDLER_GLOBAL_ENABLED_CONFIG, true);
        p.put(StreamsConfig.consumerPrefix(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG), "earliest");
        return p;
    }
}
