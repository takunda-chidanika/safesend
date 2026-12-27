#!/usr/bin/env bash
# Proves that dead-letters.sh sends events back byte for byte, believes no header blindly, leaves out repeats, and
# never prints a key or a value. The dead letters are written by hand, in the format of contracts/README.md.
# Run it after a change to dead-letters.sh or dead_letters.py: bash infra/kafka/test-dead-letters.sh
# CI does not run it, because it needs the image of the fraud service, which it builds.
# Needs Docker with Compose. Uses its own project and publishes no port, so the real stack can keep running.
# It removes everything afterwards and is safe to run twice. Takes about a minute.
set -uo pipefail
cd "$(dirname "$0")/../.." || exit

export COMPOSE_PROJECT_NAME="safesend-dlq-test-$$"
# Compose needs a value for every password, but no container that uses one is started here.
export COMPOSE_ENV_FILES=.env.example
unset COMPOSE_FILE

work=$(mktemp -d)
clean_up() { docker compose down -v --rmi local --timeout 1 > /dev/null 2>&1; rm -rf "$work"; }
trap clean_up EXIT
trap 'exit 130' INT TERM

failed=0
ok() { echo "ok   $1"; }
bad() { echo "FAIL $1"; failed=1; }
stop() { echo "FAIL $1"; echo "Stopped, because the later checks need this step."; exit 1; }
# Arguments: what is checked, the actual value, the expected value.
same() { [ "$2" = "$3" ] && ok "$1" || bad "$1: got '$2', expected '$3'"; }
# Everything that the command prints is also kept, to look for content at the end.
letters() { bash infra/kafka/dead-letters.sh "$@" 2>&1 | tee -a "$work/printed"; }

echo "== Start"
docker compose up -d --wait --wait-timeout 300 kafka > "$work/start" 2>&1 || { tail -n 20 "$work/start"; stop "Kafka did not start"; }
docker compose build -q fraud > "$work/start" 2>&1 || { tail -n 20 "$work/start"; stop "the image did not build"; }
docker compose --progress quiet run --rm --no-deps -T fraud python - <<'WRITER' || stop "could not write the dead letters"
import asyncio, os, random
from aiokafka import AIOKafkaProducer

KEY = b"SECRET-KEY"
ODD = [  # Key, value, and headers that the event already had.
    (KEY, b'{"SECRET": 1}', []),
    (b"SECRET\xff\xfe\xc3", b"SECRET\x80\xc3\x28\xed\xa0\x80\x00", []),
    (bytes(range(256)), bytes(range(256)), []),
    (b"SECRET\tk\n\r\n", b"\n\r\n\tSECRET\n\n", []),
    (b"null", b"null", []),
    (None, b"SECRET", []),
    (KEY, None, []),
    (None, None, []),
    (b"", b"", []),
    # Nearly the largest that the original topic takes. With our headers it is over that limit.
    (KEY, random.Random(1).randbytes(1_048_480), []),
    (KEY, b"SECRET", [("trace", b"SECRET\xff"), ("trace", b""), ("none", None)]),
]


def marks(topic, partition, offset, reason=b"UNREADABLE_EVENT"):
    return [("safesend-original-topic", topic), ("safesend-original-partition", b"%d" % partition),
            ("safesend-original-offset", b"%d" % offset), ("safesend-reason", reason),
            ("safesend-set-aside-at", b"2026-12-27T08:00:00.123Z")]


async def main():
    async with AIOKafkaProducer(bootstrap_servers=os.environ["KAFKA_BOOTSTRAP_SERVERS"], acks="all",
                                max_request_size=2097152) as producer:
        async def put(topic, key, value, headers):
            if key is not None or value is not None:
                return await producer.send_and_wait(topic, value, key, headers=headers)
            batch = producer.create_batch()
            batch.append(key=None, value=None, timestamp=None, headers=headers)
            return await (await producer.send_batch(batch, topic, partition=0))

        copies = []
        for key, value, headers in ODD:
            sent = await put("transfer.scored", key, value, headers)
            copies.append((key, value, headers + marks(b"transfer.scored", sent.partition, sent.offset)))
        # The first one again: a service stopped between the copy and the offset.
        for copy in [*copies, copies[0]]:
            await put("wallet.dead-letter", *copy)

        good = marks(b"transfer.scored", 0, 0)
        for headers in (
            marks(b"SECRET.topic", 0, 0), marks(b"wallet.dead-letter", 0, 0), marks(b"transfer.scored\n", 0, 0),
            marks(b"transfer.scored", -1, 0), marks(b"transfer.scored", 0, 0, b"\x1b[31mSECRET"),
            [], good[1:], [*good, good[0]], [(name, None) for name, _ in good],
        ):
            await put("cases.dead-letter", KEY, b"SECRET", headers)


asyncio.run(main())
WRITER

echo "== List"
list=$(letters list)
same "the wallet has 12, and one of them is a repeat" "$(grep '^== wallet' <<< "$list")" '== wallet: 12 set aside, 11 different'
same "the repeat is marked" "$(grep -c 'same event as one above' <<< "$list")" 1
same "all 9 with untrusted headers are listed as unusable" "$(grep -c '^cases.dead-letter/0/[0-9]*  UNUSABLE HEADERS' <<< "$list")" 9

echo "== Replay"
position=$(grep -m 1 '^transfer.scored/' <<< "$list" | cut -d ' ' -f 1)
one=$(letters replay wallet "$position" < /dev/null)
same "one event is sent" "$(tail -n 1 <<< "$one")" '1 sent, 0 failed.'
same "without a yes nothing is sent" "$(letters replay wallet --all <<< no | tail -n 1)" 'Nothing was sent.'
all=$(letters replay wallet --all <<< yes)
same "--all leaves out the repeat" "$(grep -o 'Repeats left out: [0-9]*' <<< "$all")" 'Repeats left out: 1'
same "--all sends the other 11" "$(tail -n 1 <<< "$all")" '11 sent, 0 failed.'
same "--all keeps the order" "$(grep '^sent' <<< "$all" | cut -d ' ' -f 2)" "$(grep '^transfer.scored/' <<< "$list" | grep -v 'same event' | cut -d ' ' -f 1)"
same "untrusted headers: nothing is sent" "$(letters replay cases --all <<< yes | tail -n 1)" 'Nothing to send: cases has set aside no usable event.'

echo "== Bytes"
# Read by Kafka's own Java tool and not by the library that sent them. BytesDeserializer shows unusual bytes as codes.
bytes=org.apache.kafka.common.serialization.BytesDeserializer
docker compose exec -T -e KAFKA_HEAP_OPTS=-Xmx256m kafka /opt/kafka/bin/kafka-console-consumer.sh \
  --bootstrap-server kafka:9092 --topic transfer.scored --from-beginning --max-messages 23 --timeout-ms 30000 \
  --formatter-property print.partition=true --formatter-property print.offset=true \
  --formatter-property print.headers=true --formatter-property print.key=true \
  --formatter-property null.literal='\MISSING' --formatter-property key.deserializer=$bytes \
  --formatter-property value.deserializer=$bytes --formatter-property headers.deserializer=$bytes \
  < /dev/null > "$work/events" 2> /dev/null
same "the topic has the 11 originals and 12 replays" "$(wc -l < "$work/events")" 23
# Each line of the tool: partition, offset, headers, key, value. Each line of the command: sent A again, as B.
result=$(printf '%s\n' "$one" "$all" | grep '^sent' | awk -F '\t' '
  NR == FNR { split($1, p, ":"); split($2, o, ":"); id = "transfer.scored/" p[2] "/" o[2]
              sub(/^[^\t]*\t[^\t]*\t/, ""); event[id] = $0; next }
  { split($0, word, " "); from = word[2]; to = word[5]; split(from, a, "/"); split(to, b, "/"); split(event[from], part, "\t")
    if (event[from] == "" || event[from] != event[to]) print from " is not the same as " to
    else if (a[2] != b[2] && part[2] !~ /MISSING$/) print from " went to another partition"
    else same++ }
  END { print same + 0 " identical" }' "$work/events" -)
same "every replay has the same key, value and own headers, and with a key the same partition" "$result" '12 identical'

echo "== Nothing printed"
grep -q SECRET "$work/events" || bad "the events do not contain the marker, so the next check proves nothing"
grep -qP 'SECRET|\x1b' "$work/printed" && bad "the command printed content" || ok "no key, value or untrusted header was printed"

[ "$failed" = 0 ] && echo "All checks passed." || echo "Some checks failed."
exit "$failed"
