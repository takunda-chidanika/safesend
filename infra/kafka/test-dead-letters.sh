#!/usr/bin/env bash
# Proves that dead-letters.sh sends events back byte for byte, believes no header blindly, leaves out repeats, and
# never prints a key or a value. The dead letters are written by hand, in the format of contracts/README.md.
# Run it after a change to dead-letters.sh or dead_letters.py: bash infra/kafka/test-dead-letters.sh
# check_platform.sh runs it too. It builds the image of the fraud service, which the command needs.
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
# Without the library's compiled part, because only its Python part can write a header name that is not text.
docker compose --progress quiet run --rm --no-deps -T -e AIOKAFKA_NO_EXTENSIONS=1 fraud python - <<'WRITER' || stop "could not write the dead letters"
import asyncio, os, random
from aiokafka import AIOKafkaProducer

KEY = b"SECRET-KEY"
ODD = [
    (KEY, b'{"SECRET": 1}'),
    (b"SECRET\xff\xfe\xc3", b"SECRET\x80\xc3\x28\xed\xa0\x80\x00"),
    (bytes(range(256)), bytes(range(256))),
    (b"SECRET\tk\n\r\n", b"\n\r\n\tSECRET\n\n"),
    (b"null", b"null"),
    (None, b"SECRET"),
    (KEY, None),
    (None, None),
    (b"", b""),
    # Nearly the largest that the original topic takes. With our headers it is over that limit.
    (KEY, random.Random(1).randbytes(1_048_480)),
]


class NotText(str):
    """The name of a header that is not valid UTF-8."""

    def encode(self, *_):
        return b"SECRET\xff"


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
        for key, value in ODD:
            sent = await put("transfer.scored", key, value, [])
            copies.append((key, value, marks(b"transfer.scored", sent.partition, sent.offset)))
        # The first one again: a service stopped between the copy and the offset.
        for copy in [*copies, copies[0]]:
            await put("wallet.dead-letter", *copy)

        good = marks(b"transfer.scored", 0, 0)
        for headers in (
            # The case service does not read case.resolved.
            marks(b"SECRET.topic", 0, 0), marks(b"case.resolved", 0, 0), marks(b"transfer.scored\n", 0, 0),
            marks(b"transfer.scored", -1, 0), marks(b"transfer.scored", 0, 0, b"\x1b[31mSECRET"),
            marks(b"transfer.scored", 0, 0, b"SECRET"), [], good[1:], [*good, good[0]],
            [(name, None) for name, _ in good], [*good, ("trace", b"SECRET")], [*good, (NotText("x"), b"SECRET")],
        ):
            await put("cases.dead-letter", KEY, b"SECRET", headers)
        # Behind all of those: one position with two contents, and a good one.
        for value, offset in ((b"SECRET 1", 1), (b"SECRET 2", 1), (b"SECRET 3", 2)):
            await put("cases.dead-letter", KEY, value, marks(b"transfer.scored", 0, offset))


asyncio.run(main())
WRITER

echo "== List"
list=$(letters list)
same "the wallet has 11, and one of them is a repeat" "$(grep '^== wallet' <<< "$list")" '== wallet: 11 set aside, 10 different'
same "the repeat is marked" "$(grep -c 'same event as one above' <<< "$list")" 1
same "all 12 with untrusted headers are listed as unusable" "$(grep -c '^cases.dead-letter/0/[0-9]*  UNUSABLE HEADERS' <<< "$list")" 12
same "both contents at one position are marked" "$(grep -c '^transfer.scored/0/1  .*DIFFERENT CONTENT' <<< "$list")" 2

echo "== Replay"
position=$(grep -m 1 '^transfer.scored/' <<< "$list" | cut -d ' ' -f 1)
one=$(letters replay wallet "$position" < /dev/null)
same "one event is sent" "$(tail -n 1 <<< "$one")" '1 sent, 0 not confirmed.'
same "without a yes nothing is sent" "$(letters replay wallet --all <<< no | tail -n 1)" 'Nothing was sent.'
same "only exactly yes counts" "$(letters replay wallet --all <<< 'yes please' | tail -n 1)" 'Nothing was sent.'
same "no answer is not a yes" "$(letters replay wallet --all < /dev/null | tail -n 1)" 'Nothing was sent.'
all=$(letters replay wallet --all <<< yes)
same "--all leaves out the repeat" "$(grep -o 'Repeats left out: [0-9]*' <<< "$all")" 'Repeats left out: 1'
same "--all sends the other 10" "$(tail -n 1 <<< "$all")" '10 sent, 0 not confirmed.'
same "--all keeps the order" "$(grep '^sent' <<< "$all" | cut -d ' ' -f 2)" "$(sed '/^== cases/,$d' <<< "$list" | grep '^transfer.scored/' | grep -v 'same event' | cut -d ' ' -f 1)"
same "a position with two contents is refused" "$(letters replay cases transfer.scored/0/1 < /dev/null | cut -d : -f 1)" Refused
same "a topic that the service does not read is refused" "$(letters replay cases case.resolved/0/0 < /dev/null)" \
  'Nothing to send: cases has set aside no usable event at case.resolved/0/0.'
# Another good one arrives between the question and the yes.
{
  for _ in {1..60}; do grep -q '^Was the cause' "$work/cases" 2> /dev/null && break; sleep 0.5; done
  docker compose --progress quiet run --rm --no-deps -T fraud python - <<'LATE' > "$work/late" 2>&1
import asyncio, os
from aiokafka import AIOKafkaProducer


async def main():
    async with AIOKafkaProducer(bootstrap_servers=os.environ["KAFKA_BOOTSTRAP_SERVERS"], acks="all") as producer:
        await producer.send_and_wait("cases.dead-letter", b"SECRET 4", b"SECRET-KEY", headers=[
            ("safesend-original-topic", b"transfer.scored"), ("safesend-original-partition", b"0"),
            ("safesend-original-offset", b"3"), ("safesend-reason", b"UNREADABLE_EVENT"),
            ("safesend-set-aside-at", b"2026-12-27T08:00:00.123Z")])


asyncio.run(main())
LATE
  echo yes
} | letters replay cases --all > "$work/cases"
cases=$(< "$work/cases")
same "--all leaves out the 14 that cannot be replayed" "$(head -n 1 <<< "$cases" | cut -d . -f 1)" 'Cannot be replayed: 14'
same "--all still sends the good one behind them" "$(grep '^sent' <<< "$cases" | cut -d ' ' -f 2) $(tail -n 1 <<< "$cases")" \
  'transfer.scored/0/2 1 sent, 0 not confirmed.'
same "what arrived after the question is there, but was not sent" "$(letters list cases | grep -c '^transfer.scored/0/3 ')" 1

echo "== Lost output"
# A docker command that loses the last line of what a container printed, or all of it.
real=$(command -v docker)
mkdir "$work/bin"
printf '#!/bin/sh\nif [ "$1" = logs ]; then "%s" "$@" | sed "$LOSE"; else exec "%s" "$@"; fi\n' "$real" "$real" > "$work/bin/docker"
chmod +x "$work/bin/docker"
for lose in '$d' d; do
  lost=$(PATH="$work/bin:$PATH" LOSE=$lose letters list wallet)
  code=$?
  same "missing output is an error (sed $lose)" "$code $(grep -c '^ERROR: the output is incomplete' <<< "$lost")" '1 1'
done
same "no container is left" "$(docker ps -aq --filter name=safesend-dead-letters- --filter "label=com.docker.compose.project=$COMPOSE_PROJECT_NAME")" ''

echo "== Bytes"
# Read by Kafka's own Java tool and not by the library that sent them. BytesDeserializer shows unusual bytes as codes.
bytes=org.apache.kafka.common.serialization.BytesDeserializer
docker compose exec -T -e KAFKA_HEAP_OPTS=-Xmx256m kafka /opt/kafka/bin/kafka-console-consumer.sh \
  --bootstrap-server kafka:9092 --topic transfer.scored --from-beginning --max-messages 22 --timeout-ms 30000 \
  --formatter-property print.partition=true --formatter-property print.offset=true \
  --formatter-property print.headers=true --formatter-property print.key=true \
  --formatter-property null.literal='\MISSING' --formatter-property key.deserializer=$bytes \
  --formatter-property value.deserializer=$bytes --formatter-property headers.deserializer=$bytes \
  < /dev/null > "$work/events" 2> /dev/null
same "the topic has the 10 originals and 12 replays" "$(wc -l < "$work/events")" 22
# Each line of the tool: partition, offset, headers, key, value. Each line of the command: sent A again, as B.
result=$(printf '%s\n' "$one" "$all" | grep '^sent' | awk -F '\t' '
  NR == FNR { split($1, p, ":"); split($2, o, ":"); id = "transfer.scored/" p[2] "/" o[2]
              sub(/^[^\t]*\t[^\t]*\t/, ""); event[id] = $0; next }
  { split($0, word, " "); from = word[2]; to = word[5]; split(from, a, "/"); split(to, b, "/"); split(event[from], part, "\t")
    if (event[from] !~ /^NO_HEADERS\t/ || event[from] != event[to]) print from " is not the same as " to
    else if (a[2] != b[2] && part[2] !~ /MISSING$/) print from " went to another partition"
    else same++ }
  END { print same + 0 " identical" }' "$work/events" -)
same "every replay of the wallet has the same key and value, no headers, and with a key the same partition" "$result" '11 identical'

echo "== Nothing printed"
grep -q SECRET "$work/events" || bad "the events do not contain the marker, so the next check proves nothing"
grep -qP 'SECRET|\x1b' "$work/printed" && bad "the command printed content" || ok "no key, value or untrusted header was printed"

[ "$failed" = 0 ] && echo "All checks passed." || echo "Some checks failed."
exit "$failed"
