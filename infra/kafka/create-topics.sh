#!/usr/bin/env bash
# Creates the topics: three for events, and one per service for events that it set aside (ADR 0010).
# Topics that already exist are left alone, so it is safe to run twice, and an older installation gets the
# missing ones at its next start. Runs next to the broker each time Kafka starts, and retries while the broker
# is not ready.
set -euo pipefail

export KAFKA_HEAP_OPTS=-Xmx64m

DAY_MS=86400000
ATTEMPTS="${TOPIC_ATTEMPTS:-6}"

# Arguments: topic, partitions, days to keep, largest event in bytes. The first three topics have Kafka's own default,
# about 1 MB. The others take 2 MB, because a copy is larger than its original: it has extra headers.
create_topic() {
  # Kafka deletes whole segments. A new one each day stops old events lingering long past their limit.
  timeout 20 /opt/kafka/bin/kafka-topics.sh --bootstrap-server kafka:9092 --create --if-not-exists \
    --topic "$1" --partitions "$2" --replication-factor 1 \
    --config retention.ms=$(($3 * DAY_MS)) --config segment.ms=$DAY_MS \
    --config max.message.bytes="$4"
}

while read -r topic partitions days bytes; do
  attempt=1
  until create_topic "$topic" "$partitions" "$days" "$bytes" < /dev/null; do
    if [ "$attempt" -ge "$ATTEMPTS" ]; then
      echo "ERROR: could not create topic $topic after $ATTEMPTS attempts. Kafka stays unhealthy until it exists." >&2
      exit 1
    fi
    echo "Topic $topic not created, attempt $attempt of $ATTEMPTS. Trying again in 5 seconds." >&2
    attempt=$((attempt + 1))
    sleep 5
  done
done <<'TOPICS'
transfer.requested 6 7 1048588
transfer.scored 6 7 1048588
case.resolved 6 7 1048588
wallet.dead-letter 1 30 2097152
cases.dead-letter 1 30 2097152
fraud.dead-letter 1 30 2097152
TOPICS
