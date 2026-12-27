#!/usr/bin/env bash
# Shows where the old and the new fraud rules differ: sends the four demo cases of the brief, 11 payments, and prints
# what both decided about each. Then it checks that the comparison, which the analyst sees, says the same.
# Needs: Docker with Compose, and the stack running in SHADOW with the demo customers, as README.md starts it.
# To check another stack, set COMPOSE_PROJECT_NAME and COMPOSE_ENV_FILES.
#
# It passes ONCE per fresh database, because the new rules judge a payment by the earlier ones of its sender. It checks
# everything first, and changes nothing if something is wrong. If it broke off, run it again: it goes on if nothing
# was sent yet, and otherwise says what to do.
# It adds four accounts to customer 1 and two to customer 2, with invented earlier payments: infra/seed/rules-*.sql.
# After it, story.sh needs a fresh database. smoke.sh does not.
# Do not send other payments while it runs, because it compares the numbers of before and after.
#
# It logs in with the client safesend-test, which is for local use and CI only. Passwords stay inside the
# Keycloak container. Tokens travel over standard input, so none of these is printed or on a command line.
set -uo pipefail
cd "$(dirname "$0")/../.." || exit 1

FIRST_ACCOUNTS="'11111111-1111-4111-8111-111111111111', '22222222-2222-4222-8222-222222222222'"
NORMAL=33333333-3333-4333-8333-333333333333
TAKEOVER=44444444-4444-4444-8444-444444444444
DRAIN=55555555-5555-4555-8555-555555555555
SPLITTING=66666666-6666-4666-8666-666666666666
SENDERS="'$NORMAL', '$TAKEOVER', '$DRAIN', '$SPLITTING'"
PARTS='cases fraud gateway-1 gateway-2 kafka keycloak load-balancer postgres wallet'
WAIT_SECONDS=60
UUID='[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}'

# Case, sender, recipient, amount, and what the new rules must say: decision, score, reasons. The old rule approves
# all of them, because each is under 5000.00. No sender has paid its recipient before.
# The rapid drain in SHADOW: the old rule lets payments 1 to 3 through, and they raise the sender's average. So 4 and 5
# are no longer unusual, and 6 is only noticed because it is the sixth within 10 minutes.
PAYMENTS="\
Normal|$NORMAL|1000000002|250.00|APPROVE|15|NEW_RECIPIENT
Account takeover|$TAKEOVER|1000000002|3000.00|REVIEW|50|NEW_RECIPIENT,AMOUNT_UNUSUAL
Rapid drain|$DRAIN|1000000002|2000.00|REVIEW|50|NEW_RECIPIENT,AMOUNT_UNUSUAL
Rapid drain|$DRAIN|1000000003|2000.00|REVIEW|50|NEW_RECIPIENT,AMOUNT_UNUSUAL
Rapid drain|$DRAIN|1000000004|2000.00|REVIEW|50|NEW_RECIPIENT,AMOUNT_UNUSUAL
Rapid drain|$DRAIN|1000000006|2000.00|APPROVE|15|NEW_RECIPIENT
Rapid drain|$DRAIN|1000000007|2000.00|APPROVE|15|NEW_RECIPIENT
Rapid drain|$DRAIN|1000000008|2000.00|REVIEW|45|NEW_RECIPIENT,HIGH_VELOCITY
Splitting|$SPLITTING|1000000002|4600.00|APPROVE|15|NEW_RECIPIENT
Splitting|$SPLITTING|1000000007|4600.00|APPROVE|15|NEW_RECIPIENT
Splitting|$SPLITTING|1000000008|4600.00|REVIEW|50|NEW_RECIPIENT,JUST_UNDER_LIMIT"
COUNT=$(wc -l <<< "$PAYMENTS")
DIFFERENT=$(grep -c '|REVIEW|' <<< "$PAYMENTS")

FRESH='Start with a fresh database, see "Check it" in README.md. That deletes all demo data.'
failed=0
# What a stop has to say about the state it leaves behind.
state='Nothing was changed.'
ok() { echo "ok   $1"; }
bad() { echo "FAIL $1"; failed=1; }
stop() { echo "FAIL $1"; echo "$state"; exit 1; }

# Each service's own user. PostgreSQL trusts connections from inside its container, so no password is needed.
query() { docker compose exec -T postgres psql -v ON_ERROR_STOP=1 -U "$1_user" -d "$1_db" -qtA -F ' ' -c "$2" < /dev/null; }
add() { docker compose exec -T postgres psql -v ON_ERROR_STOP=1 -q -U "$1_user" -d "$1_db" < "infra/seed/rules-$1.sql"; }

# The next two are those of smoke.sh. They run in the Keycloak container, because it already has the demo passwords, so
# they never leave it, and its bash can open connections. The load balancer accepts only the name localhost.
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
# Prints the status code on the first line, then the answer.
read -r -d '' REQUEST <<'IN_CONTAINER'
LC_ALL=C
IFS= read -r token
body=$(cat)
exec 3<>/dev/tcp/load-balancer/8080 || exit 1
{
  printf '%s %s HTTP/1.0\r\nHost: localhost:8080\r\nAuthorization: Bearer %s\r\n' "$1" "$2" "$token"
  [ -z "$3" ] || printf 'Idempotency-Key: %s\r\n' "$3"
  [ -z "$body" ] || printf 'Content-Type: application/json\r\nContent-Length: %s\r\n' "${#body}"
  printf '\r\n%s' "$body"
} >&3
read -r _ code _ <&3
while IFS= read -r header <&3 && [ "$header" != $'\r' ]; do :; done
echo "$code"
cat <&3
IN_CONTAINER

login() { timeout 30 docker compose exec -T keycloak bash -c "$LOGIN" login "$1" "$2" < /dev/null; }

# Arguments: token, method, path, body, idempotency key. Sets code and answer.
call() {
  local output
  output=$(printf '%s\n%s' "$1" "${4:-}" \
    | timeout 30 docker compose exec -T keycloak bash -c "$REQUEST" request "$2" "$3" "${5:-}" 2> /dev/null)
  code=${output%%$'\n'*}
  answer=${output#*$'\n'}
}

# Asks as the analyst, with a new login, because a token lasts only 5 minutes. Sets answer, compared and agreed.
read_comparison() {
  local token
  token=$(login analyst1 DEMO_ANALYST_PASSWORD) || stop "login: no token for analyst1"
  call "$token" GET /api/fraud/comparison
  [ "$code" = 200 ] || stop "comparison: status ${code:-no answer}, expected 200"
  compared=$(grep -oP '"compared":\K[0-9]+' <<< "$answer")
  agreed=$(grep -oP '"agreed":\K[0-9]+' <<< "$answer")
  [[ "$compared" =~ ^[0-9]+$ && "$agreed" =~ ^[0-9]+$ ]] || stop "comparison: the answer has no numbers"
}

# Waits until the payment is completed, which also means that fraud has saved its decision. Argument: transfer.
wait_until_completed() {
  local status='' deadline=$((SECONDS + WAIT_SECONDS))
  while [ "$SECONDS" -lt "$deadline" ]; do
    call "$customer_token" GET "/api/transfers/$1"
    status=''
    [ "$code" = 200 ] && status=$(grep -oP '"status":"\K[^"]*' <<< "$answer")
    case "$status" in
      COMPLETED) return ;;
      PENDING | '') sleep 1 ;;
      *) stop "payment $number: expected COMPLETED, but it is $status" ;;
    esac
  done
  stop "payment $number: not completed within $WAIT_SECONDS seconds, last seen: ${status:-status code ${code:-missing}}"
}

echo "== Before anything is changed"
running=$(docker compose ps --status running --format '{{.Service}} {{.Health}}' 2> /dev/null)
missing=''
for part in $PARTS; do
  grep -qx "$part healthy" <<< "$running" || missing+=" $part"
done
[ -z "$missing" ] || stop "stack: these do not run or are not healthy:$missing. Start it: docker compose up -d --build --wait"
ok "stack: every part runs and is healthy"

mode=$(docker compose exec -T fraud printenv FRAUD_MODE < /dev/null)
[ "$mode" = SHADOW ] || stop "mode: the fraud service runs in ${mode:-an unknown mode}, and this demo needs SHADOW. See \"Choose the fraud rules\" in README.md"
ok "mode: SHADOW, so the old rule decides and the new rules only watch"

count=$(query wallet "SELECT count(*) FROM accounts WHERE id IN ($FIRST_ACCOUNTS)") || stop "customers: could not read them"
[ "$count" = 2 ] || stop "customers: the demo customers are missing. Add them with the psql command under \"Start it\" in README.md"
ok "customers: the demo customers exist"

sent=$(query wallet "SELECT count(*) FROM transfers WHERE sender_account_id IN ($SENDERS)") || stop "earlier run: could not read the payments"
if [ "$sent" -ge "$COUNT" ]; then
  stop "earlier run: this demo has already run here. Its result is still on the page \"Comparison\" for analyst1. $FRESH"
elif [ "$sent" != 0 ]; then
  stop "earlier run: it broke off after $sent of $COUNT payments. It cannot go on, because the new rules would judge the rest differently. $FRESH"
fi
ok "earlier run: these cases were not sent yet"

[ -n "$(login customer1 DEMO_CUSTOMER_PASSWORD)" ] || stop "login: no token for customer1"
read_comparison
compared_before=$compared
agreed_before=$agreed
ok "login: customer1 and analyst1 can log in, and the analyst can read the comparison"

echo "== Demo data"
state='No payment was sent. Repair the cause and run this again: it goes on from here.'
# Fraud first: without the accounts, nobody can send a payment that would be judged without the earlier ones.
add fraud || stop "data: could not add the earlier payments to fraud_db"
add wallet || stop "data: could not add the accounts to wallet_db"
history=$(query fraud "SELECT count(*), count(DISTINCT sender_account_id), count(*) FILTER (WHERE mode = 'LEGACY'
  AND requested_at < now() - interval '24 hours') FROM transfer_history JOIN decisions USING (transfer_id)
  WHERE sender_account_id IN ($SENDERS)")
[ "$history" = "80 4 80" ] || stop "data: fraud_db does not hold exactly the 20 earlier payments of each account"
ready=$(query wallet "SELECT count(*) FROM accounts WHERE id IN ($SENDERS) AND balance - reserved >= 15000.00")
[ "$ready" = 4 ] || stop "data: wallet_db does not hold the four accounts with their money"
ok "data: four accounts of customer 1, each with 20 earlier payments"

echo "== Payments"
run="rules-$(date +%s)-$$-$RANDOM"
number=0
table=''
expected_list=''
last_case=''
# Over its own input (4), because docker would otherwise read the list.
while IFS='|' read -r -u 4 case sender recipient amount decision score reasons; do
  number=$((number + 1))
  if [ "$case" != "$last_case" ]; then
    customer_token=$(login customer1 DEMO_CUSTOMER_PASSWORD) || stop "login: no token for customer1"
    last_case=$case
  fi
  # Without an answer, or with an error, the payment may or may not have been saved. The next run counts them.
  state='This run broke off. Run this again: it goes on if no payment was saved, and otherwise says what to do.'
  call "$customer_token" POST /api/transfers \
    "{\"senderAccountId\":\"$sender\",\"recipientAccountNumber\":\"$recipient\",\"amount\":\"$amount\",\"currency\":\"USD\"}" "$run-$number"
  # The answer holds an account number, so it is never printed.
  [ "$code" = 202 ] || stop "payment $number: not accepted, status ${code:-no answer}"
  transfer=$(grep -oP '"id":"\K[^"]*' <<< "$answer")
  [[ "$transfer" =~ ^$UUID$ ]] || stop "payment $number: the answer has no transfer ID"
  wait_until_completed "$transfer"

  found=$(query fraud "SELECT old_decision, final_decision, coalesce(new_decision, 'NONE'), coalesce(new_score, -1),
    coalesce(array_to_string(new_reasons, ','), '') FROM decisions WHERE transfer_id = '$transfer'")
  [ "$found" = "APPROVE APPROVE $decision $score $reasons" ] && ok "payment $number of $COUNT, $case, $amount: completed, and judged as expected" \
    || bad "payment $number of $COUNT, $case, $amount: old rule, result, new rules, score and reasons are: ${found:-missing}. Expected: APPROVE APPROVE $decision $score $reasons"
  read -r old _ new points why <<< "$found"
  [ "$old" = "$new" ] && differ='' || differ='<- differ'
  table+="$case|$amount|$old|$new|$points|$differ|${why//,/, }"$'\n'
  # The comparison lists the newest first.
  [ "$decision" = APPROVE ] || expected_list="$amount APPROVE $decision $score $reasons APPROVE SHADOW"$'\n'"$expected_list"
done 4<<< "$PAYMENTS"

echo "== Comparison"
state='All payments were sent. Only reading the comparison failed: open the page "Comparison" as analyst1.'
read_comparison
added_compared=$((compared - compared_before))
added_agreed=$((agreed - agreed_before))
result="$added_compared more compared, $added_agreed agreed and $((added_compared - added_agreed)) different"
[ "$added_compared $added_agreed" = "$COUNT $((COUNT - DIFFERENT))" ] && ok "comparison: $result" \
  || bad "comparison: $result. Expected $COUNT, $((COUNT - DIFFERENT)) and $DIFFERENT. Did somebody else send a payment?"
# Each entry of the list is an object without another object inside.
field() { grep -oP "\"$1\":\"?\\K[^\",}]+" <<< "$2"; }
list=''
while IFS= read -r entry; do
  [ -n "$entry" ] || continue
  reasons=$(grep -oP '"newReasons":\[\K[^]]*' <<< "$entry" | tr -d '" ')
  list+="$(field amount "$entry") $(field oldDecision "$entry") $(field newDecision "$entry") $(field newScore "$entry") $reasons $(field finalDecision "$entry") $(field mode "$entry")"$'\n'
done <<< "$(grep -oP '\{[^{}]*"decidedAt"[^{}]*\}' <<< "$answer" | head -n "$DIFFERENT")"
[ "$list" = "$expected_list" ] && ok "comparison: its $DIFFERENT newest differences are these payments, with the same scores and reasons" \
  || { bad "comparison: its $DIFFERENT newest differences are not the expected ones. It lists:"; printf '%s' "$list"; }

echo
LINE='%-17s %8s  %-8s  %-9s  %5s  %-9s  %s\n'
# shellcheck disable=SC2059
printf "$LINE" Case Amount 'Old rule' 'New rules' Score '' 'Reasons of the new rules'
while IFS='|' read -r case amount old new points differ why; do
  # shellcheck disable=SC2059
  printf "$LINE" "$case" "$amount" "$old" "$new" "$points" "$differ" "$why"
done <<< "${table%$'\n'}"
echo
echo "In SHADOW the old rule decides, so all $COUNT payments were completed. Log in as analyst1 and open \"Comparison\" to see this."

[ "$failed" = 0 ] && echo "All checks passed." || echo "Some checks failed. $FRESH"
exit "$failed"
