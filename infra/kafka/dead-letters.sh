#!/usr/bin/env bash
# Shows events that a service set aside, and sends them back after the cause is repaired (ADR 0010).
#
#   bash infra/kafka/dead-letters.sh list [wallet|cases|fraud]
#   bash infra/kafka/dead-letters.sh replay <wallet|cases|fraud> <topic>/<partition>/<offset>
#   bash infra/kafka/dead-letters.sh replay <wallet|cases|fraud> --all
#
# Needs: Docker with Compose, and Kafka running. Sending an event twice moves no money
# twice, because every service recognises repeats. Never shows a key or a value.
# To use another stack, set COMPOSE_PROJECT_NAME and COMPOSE_ENV_FILES. To test it: infra/kafka/test-dead-letters.sh
#
# Kafka's own console tools turn bytes into text and back, which changes bytes that are not valid UTF-8. So this
# borrows the image of the fraud service, whose Kafka library works on bytes. It starts a separate container that is
# removed afterwards, so the fraud service itself does not have to run, and no port is published.
set -euo pipefail
cd "$(dirname "$0")/../.."

if [ -z "$(docker compose ps -q --status running kafka)" ]; then
  echo "Kafka is not running. Start it with: docker compose up -d --wait kafka" >&2
  exit 1
fi
# The program goes in as an argument, because standard input carries the answer to the question before --all.
exec docker compose --progress quiet run --rm --no-deps -T fraud python -c "$(< infra/kafka/dead_letters.py)" "$@"
