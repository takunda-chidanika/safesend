#!/usr/bin/env bash
# The failure demos of the brief: stops fraud, then one gateway, then the wallet, while payments are sent, and proves
# that no payment is lost or made twice and that no money appears or disappears. It takes about a minute.
# There is only one wallet, so the last step does not show that a second one takes over.
# Needs: Docker with Compose, and the stack running with the demo customers, as README.md starts it. Any FRAUD_MODE.
# To check another stack, set COMPOSE_PROJECT_NAME and COMPOSE_ENV_FILES.
#
# It passes ONCE per fresh database. It checks everything first, and changes nothing if something is wrong.
# It adds 20 accounts to customer 1 and one to customer 2: infra/seed/failure-wallet.sql. After it, story.sh needs a
# fresh database. Do not send other payments while it runs, because it compares the money of before and after.
# Whatever it stopped, it starts again, also if it fails or you press Ctrl+C.
#
# It logs in with the client safesend-test, which is for local use and CI only. Passwords stay inside the
# Keycloak container. Tokens travel over standard input, so none of these is printed or on a command line.
set -uo pipefail
cd "$(dirname "$0")/../.." || exit 1

FIRST_ACCOUNTS="'11111111-1111-4111-8111-111111111111', '22222222-2222-4222-8222-222222222222'"
ACCOUNT_PREFIX=f0000000-0000-4000-8000-
RECIPIENT=${ACCOUNT_PREFIX}000000000100
RECIPIENT_NUMBER=2000000100
# Each account pays once in each of the three steps. More than five payments of one account within 10 minutes could be
# held by the new rules.
ACCOUNTS=20
SENDERS="SELECT ('$ACCOUNT_PREFIX' || lpad(n::text, 12, '0'))::uuid FROM generate_series(1, $ACCOUNTS) AS n"
PARTS='cases fraud gateway-1 gateway-2 kafka keycloak load-balancer postgres wallet'
WAIT_SECONDS=90
START_SECONDS=180
UUID='[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}'

FRESH='Start with a fresh database, see "Check it" in README.md. That deletes all demo data.'
failed=0
# What a stop has to say about the state it leaves behind.
state='Nothing was changed.'
# The services that this script has stopped and not yet started again.
stopped=''
ok() { echo "ok   $1"; }
bad() { echo "FAIL $1"; failed=1; }
stop() { echo "FAIL $1"; echo "$state"; exit 1; }

# Each service's own user. PostgreSQL trusts connections from inside its container, so no password is needed.
query() { docker compose exec -T postgres psql -v ON_ERROR_STOP=1 -U "$1_user" -d "$1_db" -qtA -F ' ' -c "$2" < /dev/null; }
add() { docker compose exec -T postgres psql -v ON_ERROR_STOP=1 -q -U "$1_user" -d "$1_db" < "infra/seed/failure-$1.sql"; }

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

# Arguments: token, method, path, body, idempotency key. Sets code, gateway and answer. Without an answer, code is empty.
call() {
  local output
  output=$(printf '%s\n%s' "$1" "${4:-}" \
    | timeout 30 docker compose exec -T keycloak bash -c "$REQUEST" request "$2" "$3" "${5:-}" 2> /dev/null)
  read -r code gateway <<< "${output%%$'\n'*}"
  answer=${output#*$'\n'}
}

# A token lasts only 5 minutes, so an old one is replaced.
token=''
token_time=0
fresh_token() {
  [ -n "$token" ] && [ $((SECONDS - token_time)) -lt 180 ] && return
  token=$(login customer1 DEMO_CUSTOMER_PASSWORD) || stop "login: no token for customer1"
  token_time=$SECONDS
}

healthy() { grep -qx "$1 healthy" <<< "$(docker compose ps --status running --format '{{.Service}} {{.Health}}' 2> /dev/null)"; }

# Arguments: service. Starts it and waits until it is healthy.
start_and_wait() {
  local deadline=$((SECONDS + START_SECONDS))
  while [ "$SECONDS" -lt "$deadline" ]; do
    # "return 0", because in a trap a bare "return" gives the status from before the trap.
    healthy "$1" && return 0
    docker compose start "$1" > /dev/null 2>&1
    sleep 2
  done
  return 1
}

# Arguments: service.
stop_service() {
  echo "     stopping $1 ..."
  # Noted first, so that Ctrl+C during the stop also starts it again.
  stopped+=" $1"
  docker compose stop "$1" > /dev/null 2>&1 || stop "$1: could not be stopped"
  healthy "$1" && stop "$1: is still running"
}

start_service() {
  echo "     starting $1 again ..."
  start_and_wait "$1" || stop "$1: not healthy within $START_SECONDS seconds"
  stopped=${stopped/ $1/}
  ok "$1 runs again and is healthy"
}

# Runs however the script ends. A second Ctrl+C does not break it off.
restore() {
  local status=$? service
  trap '' INT TERM
  for service in $stopped; do
    echo "Starting $service again, because this script stopped it."
    # A stop that Ctrl+C broke off could still be going on, and would end after the start. So it is finished first.
    docker compose stop "$service" > /dev/null 2>&1
    if start_and_wait "$service"; then
      echo "$service runs again and is healthy."
    else
      echo "FAIL $service is not healthy. Start it yourself: docker compose up -d --wait"
      status=1
    fi
  done
  exit "$status"
}
# Ctrl+C also ends a program that reads the output, such as tee. Writing to it would then end this script, and leave
# the services stopped.
trap '' PIPE
trap restore EXIT
trap 'echo; echo "Broken off."; echo "$state"; exit 130' INT
trap 'echo; echo "Broken off."; echo "$state"; exit 143' TERM

# Arguments: cents.
money() { printf '%d.%02d' $(($1 / 100)) $(($1 % 100)); }

run="failure-$(date +%s)-$$-$RANDOM"
# What wallet_db must hold at the end, one line for each payment: key, transfer, status, sender and amount.
expected=''
total_cents=0
declare -A transfer_of

# Arguments: step, account number from 1 to 20. Sets key, sender and cents, which are always the same for both.
payment() {
  printf -v key '%s-%d-%02d' "$run" "$1" "$2"
  printf -v sender '%s%012d' "$ACCOUNT_PREFIX" "$2"
  cents=$(((10 + $2) * 100 + $1))
}

# Sends one payment once. Arguments: step, account. True if it was accepted, and then transfer is set.
# False only if there was no answer, or 502, 503 or 504: then it may or may not be saved, and the same key can safely
# be sent again. Anything else stops the script.
try_payment() {
  payment "$1" "$2"
  local body
  body="{\"senderAccountId\":\"$sender\",\"recipientAccountNumber\":\"$RECIPIENT_NUMBER\",\"amount\":\"$(money "$cents")\",\"currency\":\"USD\"}"
  fresh_token
  # From here on, a payment may have been saved.
  state="This run broke off, so the demo is not complete. To run it again: $FRESH"
  call "$token" POST /api/transfers "$body" "$key"
  if [ "$code" = 401 ]; then
    token=''
    fresh_token
    call "$token" POST /api/transfers "$body" "$key"
  fi
  case "$code" in
    202) ;;
    '' | 502 | 503 | 504) return 1 ;;
    *) stop "payment $2 of step $1: refused with status $code" ;;
  esac
  # The answer holds an account number, so it is never printed.
  transfer=$(grep -oP '"id":"\K[^"]*' <<< "$answer")
  [[ "$transfer" =~ ^$UUID$ ]] || stop "payment $2 of step $1: the answer has no transfer ID"
  if [ -z "${transfer_of[$key]:-}" ]; then
    transfer_of[$key]=$transfer
    expected+="$key $transfer COMPLETED $sender $(money "$cents")"$'\n'
    total_cents=$((total_cents + cents))
  fi
}

# Sends one payment, with the same key until it is accepted. Arguments: step, account.
send() {
  local deadline=$((SECONDS + WAIT_SECONDS))
  until try_payment "$1" "$2"; do
    [ "$SECONDS" -lt "$deadline" ] || stop "payment $2 of step $1: not accepted within $WAIT_SECONDS seconds, last status ${code:-no answer}"
    echo "     payment $2: ${code:-no answer}, sending it again with the same key"
    sleep 2
  done
}

# Arguments: step. Waits until all its payments are completed.
wait_until_completed() {
  local count='' deadline=$((SECONDS + WAIT_SECONDS))
  while [ "$SECONDS" -lt "$deadline" ]; do
    count=$(query wallet "SELECT count(*) FROM transfers WHERE idempotency_key LIKE '$run-$1-%' AND status = 'COMPLETED'")
    [ "$count" = "$ACCOUNTS" ] && { ok "all $ACCOUNTS payments of this step are COMPLETED"; return; }
    sleep 1
  done
  stop "step $1: ${count:-no answer} of $ACCOUNTS payments are completed after $WAIT_SECONDS seconds"
}

echo "== Before anything is changed"
missing=''
for part in $PARTS; do
  healthy "$part" || missing+=" $part"
done
[ -z "$missing" ] || stop "stack: these do not run or are not healthy:$missing. Start it: docker compose up -d --build --wait"
ok "stack: every part runs and is healthy"

count=$(query wallet "SELECT count(*) FROM accounts WHERE id IN ($FIRST_ACCOUNTS)") || stop "customers: could not read them"
[ "$count" = 2 ] || stop "customers: the demo customers are missing. Add them with the psql command under \"Start it\" in README.md"
ok "customers: the demo customers exist"

sent=$(query wallet "SELECT count(*) FROM transfers WHERE sender_account_id IN ($SENDERS)") || stop "earlier run: could not read the payments"
[ "$sent" = 0 ] || stop "earlier run: this demo has already run here. $FRESH"
ok "earlier run: this demo has not run here"

held=$(query wallet "SELECT count(*) FROM accounts WHERE reserved <> 0") || stop "money: could not read the accounts"
[ "$held" = 0 ] || stop "money: a payment is still waiting and holds money. Finish it, or: $FRESH"
ok "money: nothing is reserved"

fresh_token
ok "login: customer1 can log in"

echo "== Demo data"
state='No payment was sent. Repair the cause and run this again.'
add wallet || stop "data: could not add the accounts to wallet_db"
ready=$(query wallet "SELECT count(*) FILTER (WHERE id IN ($SENDERS) AND owner_id = 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa'
    AND balance >= 100.00), count(*) FILTER (WHERE id = '$RECIPIENT' AND account_number = '$RECIPIENT_NUMBER') FROM accounts")
[ "$ready" = "$ACCOUNTS 1" ] || stop "data: wallet_db does not hold the $ACCOUNTS accounts and the recipient"
money_before=$(query wallet "SELECT sum(balance) FROM accounts")
[[ "$money_before" =~ ^[0-9]+\.[0-9]{2}$ ]] || stop "data: could not add up the money"
ok "data: $ACCOUNTS accounts of customer 1 and a recipient. All accounts together hold $money_before USD"

echo
echo "== Step 1 of 3: the fraud service goes down"
stop_service fraud
ok "fraud is stopped"
for ((n = 1; n <= ACCOUNTS; n++)); do
  send 1 "$n"
done
echo "     $ACCOUNTS payments from $ACCOUNTS accounts were accepted. Waiting 5 seconds ..."
sleep 5
# Exactly: each account reserves its own payment and nothing has moved, and no other money is reserved anywhere.
waiting=$(query wallet "SELECT count(*) FILTER (WHERE t.status = 'PENDING' AND a.reserved = t.amount
    AND a.balance = a.opening_balance), (SELECT sum(reserved) FROM accounts) = sum(t.amount)
  FROM transfers t JOIN accounts a ON a.id = t.sender_account_id WHERE t.idempotency_key LIKE '$run-1-%'")
healthy fraud && bad "fraud was running during the check"
[ "$waiting" = "$ACCOUNTS t" ] && ok "all $ACCOUNTS wait as PENDING, and exactly their $(money "$total_cents") USD is reserved" \
  || bad "while fraud is stopped, pending with their money reserved, and the reserved total fits: ${waiting:-no answer}, expected $ACCOUNTS t"
start_service fraud
wait_until_completed 1

echo
echo "== Step 2 of 3: a gateway goes down"
half=$((ACCOUNTS / 2))
before=''
after=''
for ((n = 1; n <= ACCOUNTS; n++)); do
  if [ "$n" = $((half + 1)) ]; then
    [[ "$before " == *" gateway-1 "* && "$before " == *" gateway-2 "* ]] && ok "before the stop, both gateways answered" \
      || bad "before the stop, expected both gateways, but got:${before:- none}"
    stop_service gateway-1
    ok "gateway-1 is stopped, and payments go on"
  fi
  send 2 "$n"
  echo "     payment $n: accepted by ${gateway:-an unnamed gateway}"
  [ "$n" -le "$half" ] && before+=" $gateway" || after+=" ${gateway:-unnamed}"
done
only=$(tr ' ' '\n' <<< "${after# }" | sort -u)
[ "$only" = gateway-2 ] && ok "after the stop, only gateway-2 answered" \
  || bad "after the stop, expected only gateway-2, but got:$after"
start_service gateway-1
wait_until_completed 2

echo
echo "== Step 3 of 3: the wallet goes down"
first=6
last_down=8
for ((n = 1; n < first; n++)); do
  send 3 "$n"
  echo "     payment $n: accepted"
done
stop_service wallet
ok "wallet is stopped"
lost=''
for ((n = first; n <= last_down; n++)); do
  if try_payment 3 "$n"; then
    echo "     payment $n: accepted"
  else
    echo "     payment $n: FAILED, ${code:-no answer}"
    lost+=" $n"
  fi
done
[ -n "$lost" ] && ok "payments really failed while the wallet was stopped: number$lost" \
  || bad "no payment failed while the wallet was stopped"
start_service wallet
for n in $lost; do
  send 3 "$n"
  echo "     payment $n: sent again with the same key, accepted"
done
# A client that got no answer cannot know whether the payment was saved. Sending it again must be safe then too.
payment 3 1
first_answer=${transfer_of[$key]}
send 3 1
[ "$transfer" = "$first_answer" ] && ok "payment 1, which was saved already, sent again with its key: the same transfer" \
  || bad "payment 1 sent again with its key gave another transfer"
for ((n = last_down + 1; n <= ACCOUNTS; n++)); do
  send 3 "$n"
  echo "     payment $n: accepted"
done
wait_until_completed 3

echo
echo "== The end: what wallet_db holds"
payments=$((3 * ACCOUNTS))
expected=$(LC_ALL=C sort <<< "${expected%$'\n'}")
found=$(query wallet "SELECT idempotency_key, id, status, sender_account_id, amount FROM transfers
  WHERE sender_account_id IN ($SENDERS) ORDER BY idempotency_key COLLATE \"C\"")
if [ "$found" = "$expected" ] && [ "$(wc -l <<< "$found")" = "$payments" ]; then
  ok "each of the $payments keys has exactly one transfer, the one that was answered, and all are COMPLETED"
else
  # Only keys, transfer IDs, statuses and amounts, never an account number.
  bad "wallet_db does not hold exactly the $payments payments. Missing or different (<), and unexpected (>):"
  diff <(echo "$expected") <(echo "$found") | grep '^[<>]' | awk '{print "     " $1, $2, $3, $4, $6}'
fi

wrong=$(query wallet "SELECT count(*) FROM transfers t WHERE t.sender_account_id IN ($SENDERS) AND NOT (
    (SELECT count(*) FROM ledger_entries l WHERE l.transfer_id = t.id) = 2
    AND EXISTS (SELECT 1 FROM ledger_entries l WHERE l.transfer_id = t.id AND l.direction = 'DEBIT'
      AND l.account_id = t.sender_account_id AND l.amount = t.amount)
    AND EXISTS (SELECT 1 FROM ledger_entries l WHERE l.transfer_id = t.id AND l.direction = 'CREDIT'
      AND l.account_id = t.recipient_account_id AND l.amount = t.amount))")
[ "$wrong" = 0 ] && ok "every transfer has one debit from its sender and one credit to its recipient, of its amount" \
  || bad "transfers with a wrong or missing ledger entry: ${wrong:-no answer}"

totals=$(query wallet "SELECT coalesce(sum(amount) FILTER (WHERE direction = 'DEBIT'), 0),
  coalesce(sum(amount) FILTER (WHERE direction = 'CREDIT'), 0) FROM ledger_entries")
read -r debits credits <<< "$totals"
[ -n "${credits:-}" ] && [ "$debits" = "$credits" ] && ok "all debits equal all credits: $debits USD" \
  || bad "all debits and credits are not equal: ${totals:-no answer}"

held=$(query wallet "SELECT count(*) FROM accounts WHERE reserved <> 0")
[ "$held" = 0 ] && ok "nothing is reserved on any account" || bad "accounts that still have money reserved: ${held:-no answer}"

money_after=$(query wallet "SELECT sum(balance) FROM accounts")
[ "$money_after" = "$money_before" ] && ok "all accounts together still hold $money_after USD, the same to the cent" \
  || bad "all accounts together held $money_before USD before, and now ${money_after:-no answer}"

wrong=$(query wallet "SELECT count(*) FROM accounts a WHERE a.balance <> a.opening_balance
  + (SELECT coalesce(sum(CASE l.direction WHEN 'CREDIT' THEN l.amount ELSE -l.amount END), 0)
     FROM ledger_entries l WHERE l.account_id = a.id)")
[ "$wrong" = 0 ] && ok "every balance is its opening balance plus its ledger entries" \
  || bad "accounts whose balance does not fit the ledger: ${wrong:-no answer}"

echo
if [ "$failed" = 0 ]; then
  LINE='%-14s %9s  %s\n'
  # shellcheck disable=SC2059
  {
    printf "$LINE" Stopped Payments 'What happened'
    printf "$LINE" fraud "$ACCOUNTS" 'waited with their money reserved, then completed'
    printf "$LINE" gateway-1 "$ACCOUNTS" 'gateway-2 took over'
    printf "$LINE" wallet "$ACCOUNTS" 'failed ones were sent again with the same key'
  }
  echo
  echo "$payments payments, $(money "$total_cents") USD: none lost, none made twice, and not a cent appeared or disappeared."
  echo "All checks passed."
else
  echo "Some checks failed. $FRESH"
fi
exit "$failed"
