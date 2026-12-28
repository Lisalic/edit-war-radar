CREATE DATABASE IF NOT EXISTS editwar;

CREATE TABLE IF NOT EXISTS editwar.alerts_kafka (
    alertId String,
    version UInt64,
    rule String,
    wiki String,
    domain String,
    pageId UInt64,
    title String,
    ns Int32,
    users Array(String),
    revertCount Int32,
    aToB Int32,
    bToA Int32,
    windowStart Int64,
    windowEnd Int64,
    firstRevertTs Int64,
    lastRevertTs Int64,
    triggerRevId UInt64,
    triggerTs Int64,
    triggerIngestMs Int64,
    emitMs Int64,
    involvesAnon Bool,
    pageUrl String
) ENGINE = Kafka
SETTINGS
    kafka_broker_list = 'kafka:19092',
    kafka_topic_list = 'wiki.alerts',
    kafka_group_name = 'editwar-clickhouse-alerts',
    kafka_format = 'JSONEachRow',
    kafka_flush_interval_ms = 1000,
    kafka_skip_broken_messages = 100;

CREATE TABLE IF NOT EXISTS editwar.alerts (
    alertId String,
    version UInt64,
    rule String,
    wiki String,
    domain String,
    pageId UInt64,
    title String,
    ns Int32,
    users Array(String),
    revertCount Int32,
    aToB Int32,
    bToA Int32,
    windowStart DateTime64(3),
    windowEnd DateTime64(3),
    firstRevertTs DateTime64(3),
    lastRevertTs DateTime64(3),
    triggerRevId UInt64,
    triggerTs DateTime64(3),
    triggerIngestMs DateTime64(3),
    emitMs DateTime64(3),
    latencyMs Int64,        -- received here -> alert
    editToAlertMs Int64,    -- edit made on Wikipedia -> alert
    insertedAt DateTime64(3) DEFAULT now64(3),
    involvesAnon Bool,
    pageUrl String
) ENGINE = ReplacingMergeTree(version)
ORDER BY (wiki, pageId, alertId);

-- Columns are qualified with k. because the DateTime64 aliases reuse the source names.
CREATE MATERIALIZED VIEW IF NOT EXISTS editwar.alerts_mv TO editwar.alerts AS
SELECT
    k.alertId AS alertId, k.version AS version, k.rule AS rule, k.wiki AS wiki, k.domain AS domain,
    k.pageId AS pageId, k.title AS title, k.ns AS ns, k.users AS users,
    k.revertCount AS revertCount, k.aToB AS aToB, k.bToA AS bToA,
    fromUnixTimestamp64Milli(k.windowStart) AS windowStart,
    fromUnixTimestamp64Milli(k.windowEnd) AS windowEnd,
    fromUnixTimestamp64Milli(k.firstRevertTs) AS firstRevertTs,
    fromUnixTimestamp64Milli(k.lastRevertTs) AS lastRevertTs,
    k.triggerRevId AS triggerRevId,
    fromUnixTimestamp64Milli(k.triggerTs) AS triggerTs,
    fromUnixTimestamp64Milli(k.triggerIngestMs) AS triggerIngestMs,
    fromUnixTimestamp64Milli(k.emitMs) AS emitMs,
    k.emitMs - k.triggerIngestMs AS latencyMs,
    k.emitMs - k.triggerTs AS editToAlertMs,
    k.involvesAnon AS involvesAnon, k.pageUrl AS pageUrl
FROM editwar.alerts_kafka AS k;

CREATE TABLE IF NOT EXISTS editwar.reverts_kafka (
    wiki String,
    domain String,
    pageId UInt64,
    title String,
    ns Int32,
    revId UInt64,
    ts Int64,
    reverter String,
    reverted String,
    method String,
    source String,
    exact Bool,
    ingestMs Int64,
    detectedMs Int64
) ENGINE = Kafka
SETTINGS
    kafka_broker_list = 'kafka:19092',
    kafka_topic_list = 'wiki.reverts',
    kafka_group_name = 'editwar-clickhouse-reverts',
    kafka_format = 'JSONEachRow',
    kafka_flush_interval_ms = 1000,
    kafka_skip_broken_messages = 100;

CREATE TABLE IF NOT EXISTS editwar.reverts (
    wiki String,
    domain String,
    pageId UInt64,
    title String,
    ns Int32,
    revId UInt64,
    ts DateTime64(3),
    reverter String,
    reverted String,
    method String,
    source String,
    exact Bool,
    ingestMs DateTime64(3),
    detectedMs DateTime64(3),
    insertedAt DateTime64(3) DEFAULT now64(3)
) ENGINE = MergeTree()
ORDER BY (wiki, ts, pageId, revId);

CREATE MATERIALIZED VIEW IF NOT EXISTS editwar.reverts_mv TO editwar.reverts AS
SELECT
    k.wiki AS wiki, k.domain AS domain, k.pageId AS pageId, k.title AS title, k.ns AS ns, k.revId AS revId,
    fromUnixTimestamp64Milli(k.ts) AS ts,
    k.reverter AS reverter, k.reverted AS reverted, k.method AS method, k.source AS source, k.exact AS exact,
    fromUnixTimestamp64Milli(k.ingestMs) AS ingestMs,
    fromUnixTimestamp64Milli(k.detectedMs) AS detectedMs
FROM editwar.reverts_kafka AS k;
