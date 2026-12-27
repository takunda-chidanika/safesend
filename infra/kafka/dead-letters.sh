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

container="safesend-dead-letters-$$-$RANDOM"
trap 'docker rm -f "$container" > /dev/null 2>&1 || true' EXIT
# The second of waiting is for Docker, which may still be creating the container.
trap 'echo "Stopped. If it was sending, some events may have been sent; sending them again is safe." >&2; sleep 1; exit 130' HUP INT TERM

# Runs dead_letters.py, prints what it printed, and sets code and last_line. In a CI run, "docker compose run" once
# showed nothing of what the program prints. The cause is not known. So this does not listen to the running container:
# it reads the output that Docker stored, after the end, and the program's last line proves that nothing is missing.
# Arguments: the offset that a yes was given for, or nothing, and then those of the program.
run() {
  local confirmed_before=$1 output
  shift
  docker compose --progress quiet run -d --no-deps -T --name "$container" -e CONFIRMED_BEFORE="$confirmed_before" \
    fraud python -c "$(< infra/kafka/dead_letters.py)" "$@" < /dev/null > /dev/null
  code=$(docker wait "$container")
  output=$(docker logs "$container")
  docker rm -f "$container" > /dev/null
  last_line=${output##*$'\n'}
  if [[ ! "$last_line" =~ ^==\ (complete|ask\ [0-9]+)$ ]]; then
    [ -z "$output" ] || printf '%s\n' "$output"
    echo "ERROR: the output is incomplete. If this was a replay, events may have been sent; sending them again is safe." >&2
    exit 1
  fi
  printf '%s' "${output%"$last_line"}"
}

run '' "$@"
if [[ "$last_line" == '== ask '* ]]; then
  echo "Was the cause repaired? Type yes to send:"
  if ! IFS= read -r answer || [ "$answer" != yes ]; then
    echo "Nothing was sent."
    exit 1
  fi
  echo "Sending. The result comes at the end."
  run "${last_line#== ask }" "$@"
fi
exit "$code"
