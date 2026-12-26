#!/usr/bin/env bash
# Proves that a payment goes from request to its end with no manual step: 100.00 is completed, and
# 5000.00 is held for review. Also proves that nobody can use another customer's account, that both gateways
# answer, and that only the listed addresses are open. Every login and request goes through the load balancer.
# Needs: Docker with Compose, and the stack running (docker compose up -d --build --wait).
# To check another stack, set COMPOSE_PROJECT_NAME and COMPOSE_ENV_FILES.
#
# It passes ONCE per fresh database. Customer 1 starts with 10000.00. Each run spends 100.00 and leaves
# 5000.00 reserved, because nothing can close a review yet. That leaves 4900.00, too little for a second
# run. Running it again is safe: it says that the money has run out, and sends nothing.
# Do not send other payments for these two customers while it runs, because it compares their balances.
#
# It logs in with the client safesend-test, which is for local use and CI only. Passwords stay inside the
# Keycloak container. Tokens travel over standard input, so neither is printed or on a command line.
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

payment() {
  echo "{\"senderAccountId\":\"$SENDER\",\"recipientAccountNumber\":\"$RECIPIENT_NUMBER\",\"amount\":\"$1\",\"currency\":\"ZAR\"}"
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
send() {
  local amount=$1
  call "$customer_1_token" POST /api/transfers "$(payment "$amount")" "$run-${amount/./-}"
  [ "$code" = 202 ] || stop "send $amount: the payment was not accepted, status ${code:-no answer}"
  transfer_id=$(grep -oP '"id":"\K[^"]*' <<< "$answer")
  [[ "$transfer_id" =~ ^$UUID$ ]] || stop "send $amount: the answer has no transfer ID"
  ok "send $amount: accepted as transfer $transfer_id"
}

# Waits until the payment has the expected status. Any other status than PENDING is final here.
wait_for() {
  local amount=$1 id=$2 expected=$3 status='' deadline=$((SECONDS + WAIT_SECONDS))
  while [ "$SECONDS" -lt "$deadline" ]; do
    call "$customer_1_token" GET "/api/transfers/$id"
    status=''
    [ "$code" = 200 ] && status=$(grep -oP '"status":"\K[^"]*' <<< "$answer")
    case "$status" in
      "$expected") ok "wait for $amount: $expected"; return ;;
      PENDING | '') sleep 1 ;;
      *) stop "wait for $amount: expected $expected, but it is $status" ;;
    esac
  done
  stop "wait for $amount: expected $expected within $WAIT_SECONDS seconds, last seen: ${status:-status code ${code:-missing}}"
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
# With a customer's token, so that a 404 cannot hide a missing login.
for path in / /actuator/health /swagger-ui/index.html /v3/api-docs /api/../actuator/health /auth/admin/ /auth/admin/master/console/ \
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
send 100.00
small=$transfer_id
send 5000.00
large=$transfer_id
wait_for 100.00 "$small" COMPLETED
wait_for 5000.00 "$large" IN_REVIEW
call "$customer_2_token" GET "/api/transfers/$small"
[ "$code" = 404 ] && ok "access: customer 2 cannot read customer 1's payment, 404" \
  || bad "access: customer 2 reads customer 1's payment: ${code:-no answer}, expected 404"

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
for service in load-balancer gateway-1 gateway-2 wallet fraud; do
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
for service in load-balancer gateway-1 gateway-2 postgres kafka keycloak wallet fraud; do
  if ! logs=$(docker compose logs --no-color --no-log-prefix "$service" 2> /dev/null) || [ -z "$logs" ]; then
    bad "logs: could not read the $service log, or it is empty"
  elif grep -qE 'eyJ[A-Za-z0-9_-]+[.]eyJ' <<< "$logs"; then
    bad "logs: the $service log contains a token"
  elif ! docker compose exec -T keycloak bash -c "$NO_PASSWORD" <<< "$logs"; then
    bad "logs: the $service log contains a demo password, or could not be checked"
  else
    ok "logs: the $service log contains no token and no demo password"
  fi
done

[ "$failed" = 0 ] && echo "All checks passed." || echo "Some checks failed."
exit "$failed"
