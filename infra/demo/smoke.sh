#!/usr/bin/env bash
# Proves that a payment goes from request to its end: 100.00 is completed by itself, and 5000.00 waits for an
# analyst. The analyst rejects one of those, which releases the money, and approves another, which moves it.
# Also proves that a payment in another currency is refused, that nobody can use another customer's account, that
# only an analyst can use the cases and list the set-aside events, that both gateways answer, and that only the
# listed addresses are open. Every login and request goes through the load balancer.
# Needs: Docker with Compose, and the stack running (docker compose up -d --build --wait).
# To check another stack, set COMPOSE_PROJECT_NAME and COMPOSE_ENV_FILES.
#
# It passes ONCE per fresh database. Customer 1 starts with 10000.00. A run needs 5100.00 and spends it: 100.00,
# and the 5000.00 that the analyst approves. That leaves 4900.00, too little for a second run. The rejected
# 5000.00 comes back and costs nothing. Running it again is safe: it says that the money has run out, and sends
# nothing. A run that stopped early can leave a payment held, and its money reserved until an analyst decides.
# Do not send other payments for these two customers while it runs, because it compares their balances.
#
# It logs in with the client safesend-test, which is for local use and CI only. Passwords stay inside the
# Keycloak container. Tokens and notes travel over standard input, so none of these is printed or on a command line.
set -uo pipefail
cd "$(dirname "$0")/../.."

SENDER=11111111-1111-4111-8111-111111111111
RECIPIENT=22222222-2222-4222-8222-222222222222
CUSTOMER_1=aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa
CUSTOMER_2=bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb
ANALYST=cccccccc-cccc-4ccc-8ccc-cccccccccccc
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

# The next two run in the Keycloak container, because it already has the demo passwords, so they never leave it,
# and its bash can open connections. It has no curl or wget. The load balancer accepts only the name localhost.
# Arguments: user name, and the NAME of the variable with the password. Prints only the token.
read -r -d '' LOGIN <<'IN_CONTAINER'
LC_ALL=C
encode() {
  local text=$1 char code i
  for ((i = 0; i < ${#text}; i++)); do
    char=${text:i:1}
    case "$char" in
      [a-zA-Z0-9._-]) printf '%s' "$char" ;;
      *) printf -v code '%d' "'$char"; printf '%%%02X' $((code & 255)) ;;
    esac
  done
}
form="grant_type=password&client_id=safesend-test&scope=openid&username=$1&password=$(encode "${!2}")"
exec 3<>/dev/tcp/load-balancer/8080 || exit 1
printf 'POST /auth/realms/safesend/protocol/openid-connect/token HTTP/1.0\r\nHost: localhost:8080\r\nContent-Type: application/x-www-form-urlencoded\r\nContent-Length: %s\r\n\r\n%s' "${#form}" "$form" >&3
[[ "$(cat <&3)" =~ \"access_token\":\"([^\"]+)\" ]] && echo "${BASH_REMATCH[1]}"
IN_CONTAINER

# Arguments: method, path, idempotency key. Input: the token on the first line, then the body.
# Prints the status code and the name of the gateway on the first line, then the answer.
read -r -d '' REQUEST <<'IN_CONTAINER'
LC_ALL=C
IFS= read -r token
body=$(cat)
exec 3<>/dev/tcp/load-balancer/8080 || exit 1
{
  printf '%s %s HTTP/1.0\r\nHost: localhost:8080\r\n' "$1" "$2"
  [ -z "$token" ] || printf 'Authorization: Bearer %s\r\n' "$token"
  [ -z "$3" ] || printf 'Idempotency-Key: %s\r\n' "$3"
  [ -z "$body" ] || printf 'Content-Type: application/json\r\nContent-Length: %s\r\n' "${#body}"
  printf '\r\n%s' "$body"
} >&3
read -r _ code _ <&3
gateway=''
while IFS= read -r header <&3 && [ "$header" != $'\r' ]; do
  [[ "${header,,}" == x-served-by:* ]] && gateway=${header#*: }
done
echo "$code ${gateway%$'\r'}"
cat <&3
IN_CONTAINER

login() { timeout 30 docker compose exec -T keycloak bash -c "$LOGIN" login "$1" "$2" < /dev/null; }

# Input: a token. Prints only its roles, from the middle part, which is base64 without padding.
roles_of() {
  local claims
  IFS=. read -r _ claims _
  while [ $((${#claims} % 4)) != 0 ]; do claims+='='; done
  tr '_-' '/+' <<< "$claims" | base64 -d 2> /dev/null | grep -oP '"realm_access":\{"roles":\[\K[^]]*'
}

# Arguments: token or nothing, method, path, body, idempotency key. Sets code, gateway and answer.
call() {
  local output
  output=$(printf '%s\n%s' "$1" "${4:-}" \
    | timeout 30 docker compose exec -T keycloak bash -c "$REQUEST" request "$2" "$3" "${5:-}" 2> /dev/null)
  read -r code gateway <<< "${output%%$'\n'*}"
  answer=${output#*$'\n'}
}

# Arguments: amount, and the currency if it is not USD.
payment() {
  echo "{\"senderAccountId\":\"$SENDER\",\"recipientAccountNumber\":\"$RECIPIENT_NUMBER\",\"amount\":\"$1\",\"currency\":\"${2:-USD}\"}"
}

# Arguments: who, their token or nothing, the expected status.
check_refused() {
  local who=$1 token=$2 expected=$3
  call "$token" GET "/api/accounts/$SENDER"
  [ "$code" = "$expected" ] && ok "access: $who cannot read customer 1's account, $code" \
    || bad "access: $who reads customer 1's account: ${code:-no answer}, expected $expected"
  call "$token" POST /api/transfers "$(payment 1.00)" "$run-refused-$expected"
  [ "$code" = "$expected" ] && ok "access: $who cannot pay from customer 1's account, $code" \
    || bad "access: $who pays from customer 1's account: ${code:-no answer}, expected $expected"
}

# Arguments: token or nothing, case, decision. The note goes over standard input, like every body.
resolve() { call "$1" POST "/api/cases/$2/resolve" "{\"decision\":\"$3\",\"note\":\"Smoke test $marker\"}"; }

# Arguments: who, their token or nothing, the expected status, a case.
check_cases_refused() {
  local who=$1 token=$2 expected=$3 id=$4
  call "$token" GET '/api/cases?status=OPEN'
  [ "$code" = "$expected" ] && ok "access: $who cannot list the cases, $code" \
    || bad "access: $who lists the cases: ${code:-no answer}, expected $expected"
  call "$token" GET "/api/cases/$id"
  [ "$code" = "$expected" ] && ok "access: $who cannot read a case, $code" \
    || bad "access: $who reads a case: ${code:-no answer}, expected $expected"
  resolve "$token" "$id" APPROVE
  [ "$code" = "$expected" ] && ok "access: $who cannot decide about a case, $code" \
    || bad "access: $who decides about a case: ${code:-no answer}, expected $expected"
}

# Arguments: who can or cannot, their token or nothing, the expected status.
check_set_aside() {
  call "$2" GET /api/set-aside-events
  [ "$code" = "$3" ] && ok "access: $1 list the set-aside events, $code" \
    || bad "access: list of set-aside events, expected $3 because $1, but got ${code:-no answer}"
}

# Arguments: who, their user ID, the reason. The read and the payment above must each have an entry.
check_refusal_audit() {
  local count
  count=$(query wallet "SELECT count(*) FROM audit_log WHERE id > $last_audit_id AND actor = '$2' AND outcome = 'REFUSED' AND reason_code = '$3'")
  [ "$count" = 2 ] && ok "audit of refusals: wallet_db has both $3 entries of $1" \
    || bad "audit of refusals: wallet_db has ${count:-no answer}, not 2, $3 entries of $1"
}

# Whole cents, because bash has no decimals: sender balance and reserved, recipient balance and reserved.
read_money() {
  query wallet "SELECT (s.balance * 100)::bigint, (s.reserved * 100)::bigint, (r.balance * 100)::bigint, (r.reserved * 100)::bigint
    FROM accounts s, accounts r WHERE s.id = '$SENDER' AND r.id = '$RECIPIENT'"
}

# Sends one payment and sets transfer_id. The answer holds an account number, so it is never printed.
# Arguments: amount, and a name for the key, because the same key would be the same payment.
send() {
  local amount=$1
  call "$customer_1_token" POST /api/transfers "$(payment "$amount")" "$run-$2"
  [ "$code" = 202 ] || stop "send $amount: the payment was not accepted, status ${code:-no answer}"
  transfer_id=$(grep -oP '"id":"\K[^"]*' <<< "$answer")
  [[ "$transfer_id" =~ ^$UUID$ ]] || stop "send $amount: the answer has no transfer ID"
  ok "send $amount: accepted as transfer $transfer_id"
}

# Waits until the payment has the expected status. Only PENDING, and the status it has now, may come before it.
# Arguments: amount, transfer, expected status, and the status it has now, if that is not PENDING.
wait_for() {
  local amount=$1 id=$2 expected=$3 now=${4:-PENDING} status='' deadline=$((SECONDS + WAIT_SECONDS))
  while [ "$SECONDS" -lt "$deadline" ]; do
    call "$customer_1_token" GET "/api/transfers/$id"
    status=''
    [ "$code" = 200 ] && status=$(grep -oP '"status":"\K[^"]*' <<< "$answer")
    case "$status" in
      "$expected") ok "wait for $amount: $expected"; return ;;
      PENDING | '' | "$now") sleep 1 ;;
      *) stop "wait for $amount: expected $expected, but it is $status" ;;
    esac
  done
  stop "wait for $amount: expected $expected within $WAIT_SECONDS seconds, last seen: ${status:-status code ${code:-missing}}"
}

# Waits until the payment has a case, and sets case_id. After a start, the case service needs some seconds before it
# reads from Kafka, so a case is not there at once.
wait_for_case() {
  local id=$1 deadline=$((SECONDS + WAIT_SECONDS))
  while [ "$SECONDS" -lt "$deadline" ]; do
    case_id=$(query case "SELECT id FROM cases WHERE transfer_id = '$id'")
    [[ "$case_id" =~ ^$UUID$ ]] && { ok "case: transfer $id has case $case_id"; return; }
    sleep 1
  done
  stop "case: transfer $id has no case after $WAIT_SECONDS seconds"
}

# Sends the analyst's decision. Arguments: case, decision, the status that the case then has.
decide() {
  local id=$1 decision=$2 status=$3
  resolve "$analyst_token" "$id" "$decision"
  [ "$code" = 200 ] && [[ "$answer" == *"\"status\":\"$status\""* ]] \
    || stop "decide: $decision was not accepted, status ${code:-no answer}"
  ok "decide: the analyst's $decision is saved, 200 and $status"
}

# The payment's one correlation ID must also link the case, the reading, the decision and what the wallet did.
# Arguments: name, transfer, case, how often it was read, the analyst's decision, the wallet's result.
check_case_audit() {
  local name=$1 id=$2 case_id=$3 reads=$4 decided=$5 settled=$6 correlation count
  correlation=$(query wallet "SELECT correlation_id FROM audit_log WHERE entity_id = '$id' AND outcome = 'ACCEPTED'")
  count=$(query case "SELECT count(*) FILTER (WHERE action = 'OPEN_CASE' AND outcome = 'OPENED' AND actor = 'fraud-service'),
    count(*) FILTER (WHERE action = 'READ_CASE' AND outcome = 'ALLOWED' AND actor = '$ANALYST'),
    count(*) FILTER (WHERE action = 'RESOLVE_CASE' AND outcome = '$decided' AND actor = '$ANALYST')
    FROM audit_log WHERE entity_id = '$case_id' AND correlation_id = '$correlation'")
  [ "$count" = "1 $reads 1" ] && ok "audit of $name: case_db has 1 OPENED, $reads times read by the analyst, 1 $decided, with the correlation ID of the payment" \
    || bad "audit of $name: case_db has opened, read and $decided: ${count:-no answer}, expected 1 $reads 1"
  count=$(query wallet "SELECT count(*) FROM audit_log WHERE entity_id = '$id' AND action = 'APPLY_ANALYST_DECISION'
    AND outcome = '$settled' AND actor = '$ANALYST' AND correlation_id = '$correlation'")
  [ "$count" = 1 ] && ok "audit of $name: wallet_db has $settled by the analyst with the same correlation ID" \
    || bad "audit of $name: wallet_db has ${count:-no answer}, not 1, $settled entry by the analyst"
}

# Arguments: where, the text. An empty text would pass without proving anything.
check_no_note() {
  if [ -z "$2" ]; then
    bad "notes: could not read $1, or nothing is there"
  elif [[ "$2" == *"$marker"* ]]; then
    bad "notes: an analyst's note is in $1"
  else
    ok "notes: none in $1"
  fi
}

# One correlation ID must link the request, the fraud decision and the settlement.
check_audit() {
  local amount=$1 id=$2 decision=$3 settled=$4 correlation count
  correlation=$(query wallet "SELECT correlation_id FROM audit_log WHERE entity_id = '$id' AND outcome = 'ACCEPTED'")
  if ! [[ "$correlation" =~ ^$UUID$ ]]; then
    bad "audit of $amount: wallet_db has no single ACCEPTED entry for the transfer"
    return
  fi
  count=$(query wallet "SELECT count(*) FROM audit_log WHERE entity_id = '$id' AND outcome = 'ACCEPTED' AND actor = '$CUSTOMER_1'")
  [ "$count" = 1 ] && ok "audit of $amount: wallet_db names customer 1 as the actor" \
    || bad "audit of $amount: wallet_db does not name customer 1 as the actor"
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

run="smoke-$(date +%s)-$$-$RANDOM"
# In every note, to look for it later. Only letters, because a note with 10 digits is refused.
marker=$(tr '0-9' 'g-p' < /proc/sys/kernel/random/uuid | tr -d '-')

echo "== Login"
customer_1_token=$(login customer1 DEMO_CUSTOMER_PASSWORD) || stop "login: no token for customer1. Is Keycloak running and healthy?"
customer_2_token=$(login customer2 DEMO_CUSTOMER_PASSWORD) || stop "login: no token for customer2"
analyst_token=$(login analyst1 DEMO_ANALYST_PASSWORD) || stop "login: no token for analyst1"
ok "login: customer1, customer2 and analyst1 each got a token"
# The wallet refuses any role but customer, so its 403 alone would not show that this is an analyst.
roles=$(roles_of <<< "$analyst_token")
[ "$roles" = '"analyst"' ] && ok "login: analyst1 has the role analyst and no other" \
  || bad "login: analyst1 has the roles ${roles:-none}, expected only \"analyst\""

echo "== Load balancer"
served=''
for _ in 1 2 3 4 5 6 7 8 9 10; do
  call "$customer_1_token" GET "/api/accounts/$SENDER"
  [ "$code" = 200 ] && served+=" $gateway"
  [[ "$served" == *gateway-1* && "$served" == *gateway-2* ]] && break
done
[[ "$served" == *gateway-1* && "$served" == *gateway-2* ]] && ok "gateways: both answer" \
  || bad "gateways: expected answers from both, but got them from:${served:- none}"
call "" GET /
[ "$code" = 200 ] && [[ "$answer" == *"<app-root"* ]] && ok "web app: / shows it, without a token" \
  || bad "web app: / gave ${code:-no answer}, expected 200 and the page of the app"
# With a customer's token, so that a 404 cannot hide a missing login.
for path in /index.html /nothing /actuator/health /swagger-ui/index.html /v3/api-docs /api/../actuator/health /auth/admin/ /auth/admin/master/console/ \
  /auth/realms/master/protocol/openid-connect/token /auth/realms/safesend/account/ /auth/realms/safesend/clients-registrations/default \
  /auth/health/ready /auth/metrics /auth/resources/../admin/ /auth/resources/%2e%2e/admin/ /auth//admin/; do
  call "$customer_1_token" GET "$path"
  # NGINX's own words, because Keycloak or a gateway could also say 404.
  [ "$code" = 404 ] && [[ "$answer" == *'There is nothing at this address.'* ]] && ok "closed: $path, 404" \
    || bad "closed: $path gave ${code:-no answer}, or the 404 did not come from the load balancer"
done

echo "== Access"
last_audit_id=$(query wallet "SELECT coalesce(max(id), 0) FROM audit_log") || stop "access: could not read the audit log"
check_refused "nobody, without a token," "" 401
check_refused "the analyst" "$analyst_token" 403
check_refused "customer 2" "$customer_2_token" 404
[ "$(read_money)" = "$before" ] && ok "access: no money moved" || bad "access: a refused request changed a balance"
check_refusal_audit "the analyst" "$ANALYST" WRONG_ROLE
check_refusal_audit "customer 2" "$CUSTOMER_2" NOT_OWNER

echo "== Payments"
# The same payment in USD is accepted right after this, so only the currency can be the reason.
call "$customer_1_token" POST /api/transfers "$(payment 100.00 ZAR)" "$run-other-currency"
[ "$code" = 400 ] && [[ "$answer" == *'"currency must be USD"'* ]] && ok "currency: a payment in ZAR is refused, 400" \
  || bad "currency: a payment in ZAR gave ${code:-no answer}, expected 400 and that the currency must be USD"
[ "$(read_money)" = "$before" ] && ok "currency: no money moved or was reserved" || bad "currency: the refused payment changed a balance"
send 100.00 small
small=$transfer_id
send 5000.00 to-reject
large=$transfer_id
wait_for 100.00 "$small" COMPLETED
wait_for 5000.00 "$large" IN_REVIEW
call "$customer_2_token" GET "/api/transfers/$small"
[ "$code" = 404 ] && ok "access: customer 2 cannot read customer 1's payment, 404" \
  || bad "access: customer 2 reads customer 1's payment: ${code:-no answer}, expected 404"

compare() {
  local change=$(($3 - $2))
  [ "$change" = "$4" ] && ok "$1 changed by $4 cents" || bad "$1 changed by $change cents, expected $4"
}
# Arguments: how much each has changed since the start, in cents: the sender's balance and reserved money, then the
# recipient's.
check_money() {
  local after
  after=$(read_money) || stop "money: could not read the balances after the payments"
  read -r sender_balance_after sender_reserved_after recipient_balance_after recipient_reserved_after <<< "$after"
  compare "money: sender balance" "$sender_balance" "$sender_balance_after" "$1"
  compare "money: sender reserved" "$sender_reserved" "$sender_reserved_after" "$2"
  compare "money: recipient balance" "$recipient_balance" "$recipient_balance_after" "$3"
  compare "money: recipient reserved" "$recipient_reserved" "$recipient_reserved_after" "$4"
}

echo "== Money"
check_money -10000 500000 10000 0

echo "== Cases"
wait_for_case "$large"
rejected_case=$case_id
call "$analyst_token" GET '/api/cases?status=OPEN'
if [ "$code" = 200 ] && [[ "$answer" == *"\"id\":\"$rejected_case\""* ]]; then
  ok "list: the analyst sees the case"
  # Reading the list is not recorded, so it must not say whose payment it is.
  [[ "$answer" == *"$large"* || "$answer" == *"$SENDER"* || "$answer" == *"$RECIPIENT"* ]] \
    && bad "list: it names a transfer or an account" || ok "list: it names no transfer and no account"
else
  bad "list: the analyst does not see the case, status ${code:-no answer}"
fi

last_case_audit_id=$(query case "SELECT coalesce(max(id), 0) FROM audit_log") || stop "access: could not read case_db's audit log"
check_cases_refused "nobody, without a token," "" 401 "$rejected_case"
check_cases_refused "customer 1" "$customer_1_token" 403 "$rejected_case"
refused=$(query case "SELECT string_agg(action, ',' ORDER BY action) FROM audit_log WHERE id > $last_case_audit_id
  AND actor = '$CUSTOMER_1' AND outcome = 'REFUSED' AND reason_code = 'WRONG_ROLE'")
[ "$refused" = LIST_CASES,READ_CASE,RESOLVE_CASE ] && ok "audit of refusals: case_db has all three WRONG_ROLE entries of customer 1" \
  || bad "audit of refusals: case_db has these WRONG_ROLE entries of customer 1: ${refused:-none}"

# After the audit check above, which counts every refusal of customer 1.
check_set_aside "the analyst can" "$analyst_token" 200
check_set_aside "customer 1 cannot" "$customer_1_token" 403
check_set_aside "nobody without a token can" "" 401

call "$analyst_token" GET "/api/cases/$rejected_case"
[ "$code" = 200 ] && [[ "$answer" == *"\"transferId\":\"$large\""* && "$answer" == *'"amount":"5000.00"'* \
  && "$answer" == *'"status":"OPEN"'* && "$answer" == *AMOUNT_AT_OR_OVER_LIMIT* ]] \
  && ok "read: the case is still open, and shows the payment and the reason" \
  || bad "read: status ${code:-no answer}, or the case is not open or shows other details"

echo "== Reject"
decide "$rejected_case" REJECT REJECTED
first_answer=$answer
wait_for "the rejected 5000.00" "$large" REJECTED IN_REVIEW
check_money -10000 0 10000 0
resolve "$analyst_token" "$rejected_case" APPROVE
[ "$code" = 409 ] && [[ "$answer" == *ALREADY_RESOLVED* ]] && ok "final: another decision about the same case gets 409" \
  || bad "final: another decision about the same case gets ${code:-no answer}, expected 409 and ALREADY_RESOLVED"
resolve "$analyst_token" "$rejected_case" REJECT
[ "$code" = 200 ] && [ "$answer" = "$first_answer" ] && ok "final: the same decision again gets 200 and the same answer" \
  || bad "final: the same decision again gets ${code:-no answer}, or another answer"
call "$analyst_token" GET "/api/cases/$rejected_case"
# This shows that the marker was really saved. Otherwise looking for it below would prove nothing.
[ "$code" = 200 ] && [[ "$answer" == *"$marker"* ]] && ok "read: the decided case shows its note to the analyst" \
  || bad "read: the decided case does not show its note, status ${code:-no answer}"

echo "== Approve"
send 5000.00 to-approve
approved=$transfer_id
wait_for 5000.00 "$approved" IN_REVIEW
wait_for_case "$approved"
approved_case=$case_id
decide "$approved_case" APPROVE APPROVED
wait_for "the approved 5000.00" "$approved" COMPLETED IN_REVIEW
check_money -510000 0 510000 0

echo "== Audit logs"
check_audit 100.00 "$small" APPROVE COMPLETED
check_audit 5000.00 "$large" REVIEW IN_REVIEW
check_audit "the second 5000.00" "$approved" REVIEW IN_REVIEW
check_case_audit "the rejected 5000.00" "$large" "$rejected_case" 2 REJECTED REJECTED
check_case_audit "the approved 5000.00" "$approved" "$approved_case" 0 APPROVED COMPLETED
count=$(query case "SELECT count(*) FILTER (WHERE outcome = 'REPLAYED'), count(*) FILTER (WHERE reason_code = 'ALREADY_RESOLVED')
  FROM audit_log WHERE entity_id = '$rejected_case' AND action = 'RESOLVE_CASE' AND actor = '$ANALYST'")
[ "$count" = "1 1" ] && ok "audit of repeats: case_db has the repeated and the refused decision" \
  || bad "audit of repeats: case_db has repeated and refused: ${count:-no answer}, expected 1 1"

echo "== Events"
# Ends when nothing has arrived for 10 seconds.
events=$(docker compose exec -T -e KAFKA_HEAP_OPTS=-Xmx128m kafka timeout 60 /opt/kafka/bin/kafka-console-consumer.sh \
  --bootstrap-server kafka:9092 --include 'transfer[.]requested|transfer[.]scored|case[.]resolved' --from-beginning \
  --timeout-ms 10000 < /dev/null 2> /dev/null)
for id in "$rejected_case" "$approved_case"; do
  count=$(query case "SELECT count(*) FROM outbox WHERE payload::jsonb -> 'data' ->> 'caseId' = '$id'")
  # Kafka may have an event twice, but then with the same event ID.
  sent=$(grep -F "\"caseId\":\"$id\"" <<< "$events" | grep -oP '"eventId":"\K[^"]*' | sort -u | wc -l)
  [ "$count $sent" = "1 1" ] && ok "events: case $id has one event, and Kafka has it" \
    || bad "events: case $id has ${count:-no answer} saved and $sent different events in Kafka, expected 1 and 1"
done

echo "== Notes"
check_no_note "Kafka" "$events"
check_no_note "the saved events of the wallet" "$(query wallet "SELECT payload FROM outbox")"
check_no_note "the saved events of fraud" "$(query fraud "SELECT event FROM decisions")"
check_no_note "the saved events of the case service" "$(query case "SELECT payload FROM outbox")"
for name in wallet fraud case; do
  check_no_note "the audit log in ${name}_db" "$(query "$name" "SELECT a::text FROM audit_log a")"
done

echo "== Service logs"
for service in load-balancer gateway-1 gateway-2 wallet cases fraud; do
  # An empty log would pass without proving anything. A matching line is not printed, only that there is one.
  if ! logs=$(docker compose logs --no-color --no-log-prefix "$service" 2> /dev/null) || [ -z "$logs" ]; then
    bad "logs: could not read the $service log, or it is empty"
  elif grep -qF -e "$SENDER_NUMBER" -e "$RECIPIENT_NUMBER" <<< "$logs"; then
    bad "logs: the $service log contains a full account number"
  else
    ok "logs: the $service log contains no seeded account number"
  fi
done

# The log goes to the container that has the passwords, so they never leave it.
read -r -d '' NO_PASSWORD <<'IN_CONTAINER'
log=$(cat)
[ -n "$log" ] && [ -n "$DEMO_CUSTOMER_PASSWORD" ] && [ -n "$DEMO_ANALYST_PASSWORD" ] &&
  [[ "$log" != *"$DEMO_CUSTOMER_PASSWORD"* && "$log" != *"$DEMO_ANALYST_PASSWORD"* ]]
IN_CONTAINER
for service in load-balancer gateway-1 gateway-2 postgres kafka keycloak wallet cases fraud; do
  if ! logs=$(docker compose logs --no-color --no-log-prefix "$service" 2> /dev/null) || [ -z "$logs" ]; then
    bad "logs: could not read the $service log, or it is empty"
  elif grep -qE 'eyJ[A-Za-z0-9_-]+[.]eyJ' <<< "$logs"; then
    bad "logs: the $service log contains a token"
  elif ! docker compose exec -T keycloak bash -c "$NO_PASSWORD" <<< "$logs"; then
    bad "logs: the $service log contains a demo password, or could not be checked"
  elif [[ "$logs" == *"$marker"* ]]; then
    bad "logs: the $service log contains an analyst's note"
  else
    ok "logs: the $service log contains no token, no demo password and no note"
  fi
done

[ "$failed" = 0 ] && echo "All checks passed." || echo "Some checks failed."
exit "$failed"
