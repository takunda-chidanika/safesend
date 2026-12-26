#!/usr/bin/env bash
# Creates the event topics. Topics that already exist are left alone, so it is safe to run twice.
# Runs next to the broker each time Kafka starts, and retries while the broker is not ready.
set -euo pipefail

export KAFKA_HEAP_OPTS=-Xmx64m

DAY_MS=86400000
ATTEMPTS="${TOPIC_ATTEMPTS:-6}"

create_topic() {
  # Kafka deletes whole segments. A new one each day stops old events lingering long past 7 days.
  timeout 20 /opt/kafka/bin/kafka-topics.sh --bootstrap-server kafka:9092 --create --if-not-exists \
    --topic "$1" --partitions 6 --replication-factor 1 \
    --config retention.ms=$((7 * DAY_MS)) --config segment.ms=$DAY_MS
}

for topic in transfer.requested transfer.scored case.resolved; do
  attempt=1
  until create_topic "$topic"; do
    if [ "$attempt" -ge "$ATTEMPTS" ]; then
      echo "ERROR: could not create topic $topic after $ATTEMPTS attempts. Kafka stays unhealthy until it exists." >&2
      exit 1
    fi
    echo "Topic $topic not created, attempt $attempt of $ATTEMPTS. Trying again in 5 seconds." >&2
    attempt=$((attempt + 1))
    sleep 5
  done
done
