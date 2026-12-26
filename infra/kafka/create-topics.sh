#!/usr/bin/env bash
# Creates the event topics. Topics that already exist are left alone, so it is safe to run twice.
# Runs next to the broker each time Kafka starts, and waits for the broker to answer.
set -euo pipefail

export KAFKA_HEAP_OPTS=-Xmx64m

DAY_MS=86400000

for topic in transfer.requested transfer.scored case.resolved; do
  # Kafka deletes whole segments. A new one each day stops old events lingering long past 7 days.
  /opt/kafka/bin/kafka-topics.sh --bootstrap-server kafka:9092 --create --if-not-exists \
    --topic "$topic" --partitions 6 --replication-factor 1 \
    --config retention.ms=$((7 * DAY_MS)) --config segment.ms=$DAY_MS
done
