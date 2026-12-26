#!/usr/bin/env bash
# Proves that a payment goes from request to its end with no manual step: 100.00 is completed, and
# 5000.00 is held for review.
# Needs: Docker with Compose, and the stack running (docker compose up -d --build --wait).
# To check another stack, set COMPOSE_PROJECT_NAME and COMPOSE_ENV_FILES.
#
# It passes ONCE per fresh database. Customer 1 starts with 10000.00. Each run spends 100.00 and leaves
# 5000.00 reserved, because nothing can close a review yet. That leaves 4900.00, too little for a second
# run. Running it again is safe: it says that the money has run out, and sends nothing.
# Do not send other payments for these two customers while it runs, because it compares their balances.
set -uo pipefail
cd "$(dirname "$0")/../.."

SENDER=11111111-1111-4111-8111-111111111111
RECIPIENT=22222222-2222-4222-8222-222222222222
SENDER_NUMBER=1000000001
RECIPIENT_NUMBER=1000000002
NEEDED_CENTS=510000
WAIT_SECONDS=60
UUID='[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}'

failed=0
ok() { echo "ok   $1"; }
bad() { echo "FAIL $1"; failed=1; }
stop() { echo "FAIL $1"; echo "Stopped, because the later checks need this step."; exit 1; }

# Each service's own user. PostgreSQL trusts connections from inside its container, so no password is needed.
query() { docker compose exec -T postgres psql -v ON_ERROR_STOP=1 -U "$1_user" -d "$1_db" -qtA -F ' ' -c "$2" < /dev/null; }

# No port is published, so requests are sent from inside the wallet container.
call() { docker compose exec -T wallet wget -q -T 20 -O - "$@" < /dev/null; }

# Whole cents, because bash has no decimals: sender balance and reserved, recipient balance and reserved.
read_money() {
  query wallet "SELECT (s.balance * 100)::bigint, (s.reserved * 100)::bigint, (r.balance * 100)::bigint, (r.reserved * 100)::bigint
    FROM accounts s, accounts r WHERE s.id = '$SENDER' AND r.id = '$RECIPIENT'"
}

# Sends one payment and sets transfer_id. The answer holds an account number, so it is never printed.
send() {
  local amount=$1 answer
  answer=$(call --header 'Content-Type: application/json' --header "Idempotency-Key: $run-${amount/./-}" --post-data \
    "{\"senderAccountId\":\"$SENDER\",\"recipientAccountNumber\":\"$RECIPIENT_NUMBER\",\"amount\":\"$amount\",\"currency\":\"ZAR\"}" \
    http://127.0.0.1:8080/api/transfers) || stop "send $amount: the wallet did not accept the payment"
  transfer_id=$(grep -oP '"id":"\K[^"]*' <<< "$answer")
  [[ "$transfer_id" =~ ^$UUID$ ]] || stop "send $amount: the answer has no transfer ID"
  ok "send $amount: accepted as transfer $transfer_id"
}

# Waits until the payment has the expected status. Any other status than PENDING is final here.
wait_for() {
  local amount=$1 id=$2 expected=$3 status='' deadline=$((SECONDS + WAIT_SECONDS))
  while [ "$SECONDS" -lt "$deadline" ]; do
    status=$(call "http://127.0.0.1:8080/api/transfers/$id" 2> /dev/null | grep -oP '"status":"\K[^"]*')
    case "$status" in
      "$expected") ok "wait for $amount: $expected"; return ;;
      PENDING | '') sleep 1 ;;
      *) stop "wait for $amount: expected $expected, but it is $status" ;;
    esac
  done
  stop "wait for $amount: expected $expected within $WAIT_SECONDS seconds, last seen: ${status:-no answer}"
}

# One correlation ID must link the request, the fraud decision and the settlement.
check_audit() {
  local amount=$1 id=$2 decision=$3 settled=$4 correlation count
  correlation=$(query wallet "SELECT correlation_id FROM audit_log WHERE entity_id = '$id' AND outcome = 'ACCEPTED'")
  if ! [[ "$correlation" =~ ^$UUID$ ]]; then
    bad "audit of $amount: wallet_db has no single ACCEPTED entry for the transfer"
    return
  fi
  count=$(query wallet "SELECT count(*) FROM audit_log WHERE entity_id = '$id' AND outcome = '$settled' AND correlation_id = '$correlation'")
  [ "$count" = 1 ] && ok "audit of $amount: wallet_db has $settled with correlation ID $correlation" \
    || bad "audit of $amount: wallet_db has ${count:-no answer}, not 1, $settled entry with correlation ID $correlation"
  count=$(query fraud "SELECT count(*) FROM audit_log WHERE outcome = '$decision' AND correlation_id = '$correlation'")
  [ "$count" = 1 ] && ok "audit of $amount: fraud_db has $decision with the same correlation ID" \
    || bad "audit of $amount: fraud_db has ${count:-no answer}, not 1, $decision entry with correlation ID $correlation"
}

echo "== Seed"
docker compose exec -T postgres psql -v ON_ERROR_STOP=1 -q -U wallet_user -d wallet_db < infra/seed/wallet.sql \
  || stop "seed: could not add the demo customers. Is the stack running and healthy?"
before=$(read_money) || stop "seed: could not read the balances"
read -r sender_balance sender_reserved recipient_balance recipient_reserved <<< "$before"
[ -n "${recipient_reserved:-}" ] || stop "seed: the demo customers are missing"
ok "seed: the demo customers exist"
available=$((sender_balance - sender_reserved))
[ "$available" -ge "$NEEDED_CENTS" ] || stop "money: customer 1 has run out. This run needs $NEEDED_CENTS cents and $available are available. Nothing was sent. Use a fresh database, for example another COMPOSE_PROJECT_NAME."
ok "money: customer 1 has enough for this run"

echo "== Payments"
run="smoke-$(date +%s)-$$-$RANDOM"
send 100.00
small=$transfer_id
send 5000.00
large=$transfer_id
wait_for 100.00 "$small" COMPLETED
wait_for 5000.00 "$large" IN_REVIEW

echo "== Money"
after=$(read_money) || stop "money: could not read the balances after the payments"
read -r sender_balance_after sender_reserved_after recipient_balance_after recipient_reserved_after <<< "$after"
compare() {
  local change=$(($3 - $2))
  [ "$change" = "$4" ] && ok "$1 changed by $4 cents" || bad "$1 changed by $change cents, expected $4"
}
compare "money: sender balance" "$sender_balance" "$sender_balance_after" -10000
compare "money: sender reserved" "$sender_reserved" "$sender_reserved_after" 500000
compare "money: recipient balance" "$recipient_balance" "$recipient_balance_after" 10000
compare "money: recipient reserved" "$recipient_reserved" "$recipient_reserved_after" 0

echo "== Audit logs"
check_audit 100.00 "$small" APPROVE COMPLETED
check_audit 5000.00 "$large" REVIEW IN_REVIEW

echo "== Service logs"
for service in wallet fraud; do
  # An empty log would pass without proving anything. A matching line is not printed, only that there is one.
  if ! logs=$(docker compose logs --no-color --no-log-prefix "$service" 2> /dev/null) || [ -z "$logs" ]; then
    bad "logs: could not read the $service log, or it is empty"
  elif grep -qF -e "$SENDER_NUMBER" -e "$RECIPIENT_NUMBER" <<< "$logs"; then
    bad "logs: the $service log contains a full account number"
  else
    ok "logs: the $service log contains no seeded account number"
  fi
done

[ "$failed" = 0 ] && echo "All checks passed." || echo "Some checks failed."
exit "$failed"
