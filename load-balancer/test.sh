#!/usr/bin/env bash
# Proves what nginx.conf promises: a POST is never sent twice, only the listed addresses are open, forged
# headers do not get through, normal use never meets the rate limits, and logs hold nothing secret.
# Runs the real load balancer from docker-compose.yml against fake gateways that count requests (stub.py).
# Needs Docker with Compose. Uses its own project and publishes no port, so the real stack can keep running.
# It removes everything afterwards and is safe to run twice. Takes about three and a half minutes.
# To test another configuration: bash load-balancer/test.sh /absolute/path/nginx.conf
set -uo pipefail
cd "$(dirname "$0")/.."

export COMPOSE_PROJECT_NAME="safesend-lb-test-$$"
export COMPOSE_FILE=docker-compose.yml:load-balancer/test.yml
# Compose needs a value for every password, but no container that uses one is started here.
export COMPOSE_ENV_FILES=.env.example
export TEST_NGINX_CONF="${1:-$PWD/load-balancer/nginx.conf}"

work=$(mktemp -d)
clean_up() { docker compose down -v --timeout 1 > /dev/null 2>&1; rm -rf "$work"; }
trap clean_up EXIT
trap 'exit 130' INT TERM

failed=0
ok() { echo "ok   $1"; }
bad() { echo "FAIL $1"; failed=1; }
stop() { echo "FAIL $1"; echo "Stopped, because the later checks need this step."; exit 1; }
# Arguments: what is checked, the actual value, the expected value.
same() { [ "$2" = "$3" ] && ok "$1" || bad "$1: got '$2', expected '$3'"; }

in_client() { docker compose exec -T client "$@" < /dev/null; }
# Every request carries these secrets, also the ones that fail, so the log check at the end means something.
request() {
  in_client curl -s --max-time 40 --path-as-is -H 'Authorization: Bearer SECRET-TOKEN' -H 'Cookie: s=SECRET-COOKIE' \
    -e 'http://localhost:8080/?code=SECRET-REFERER' "$@"
}
status() { request -o /dev/null -w '%{http_code}' "$@"; }
get() { status "http://localhost:8080$1?code=SECRET-QUERY"; }
post() { status -d '{"amount":"100.00"}' "http://localhost:8080$1?code=SECRET-QUERY"; }
# Arguments: stub, what to ask. /mode/NAME also sets the count to zero.
stub() { in_client curl -s --max-time 5 "http://$1:9000$2"; }
both() { stub gateway-1 "/mode/$1" > /dev/null; stub gateway-2 "/mode/$1" > /dev/null; }
total() { echo $(($(stub gateway-1 /count) + $(stub gateway-2 /count))); }
# NGINX leaves out a failed gateway for 5 seconds. Each test starts after that, with both in use.
start_as() { both ok; sleep 6; get "$ACCOUNT" > /dev/null; get "$ACCOUNT" > /dev/null; both "$1"; }

ACCOUNT=/api/accounts/11111111-1111-4111-8111-111111111111
CASE=/api/cases/33333333-3333-4333-8333-333333333333
LOGIN=/auth/realms/safesend/protocol/openid-connect

start_load_balancer() {
  docker compose up -d --no-deps --force-recreate --wait load-balancer client > "$work/start.txt" 2>&1 \
    || { cat "$work/start.txt"; docker compose logs load-balancer; stop "the load balancer does not start"; }
}
wait_for_gateways() {
  local seen='' deadline=$((SECONDS + 40))
  while [ "$SECONDS" -lt "$deadline" ]; do
    seen+=" $(request -o /dev/null -w '%header{x-served-by}' "http://localhost:8080$ACCOUNT")"
    [[ "$seen" == *gateway-1* && "$seen" == *gateway-2* ]] && return 0
    sleep 0.5
  done
  return 1
}

echo "== Starting without gateways and Keycloak"
start_load_balancer
ok "NGINX starts and is healthy while they are missing"
same "a payment then gets 502" "$(post /api/transfers)" 502
same "a login then gets 502" "$(get $LOGIN/auth)" 502
docker compose up -d --no-deps --wait gateway-1 gateway-2 keycloak > "$work/start.txt" 2>&1 \
  || { cat "$work/start.txt"; stop "the stubs do not start"; }
wait_for_gateways && ok "both gateways are found once they run" || stop "NGINX does not find both gateways"

echo "== A POST is never sent twice"
for mode in close 503; do
  start_as "$mode"
  [ "$mode" = close ] && expected=502 || expected=503
  same "POST, the gateway reads it, then: $mode. The caller gets $expected" "$(post /api/transfers)" "$expected"
  same "POST, $mode: the gateways received it once" "$(total)" 1
done
start_as hang
same "POST, the gateway never answers. The caller gets 504" "$(post /api/transfers)" 504
same "POST, no answer: the gateways received it once" "$(total)" 1
start_as ok
stub gateway-1 /mode/refuse > /dev/null
sleep 1
codes=''
for _ in 1 2 3 4; do codes+=$(post /api/transfers); done
same "POST, gateway 1 refuses the connection, so nothing was sent: gateway 2 answers" "$codes" 200200200200
same "POST, refused connection: gateway 1 received 0 and gateway 2 received 4" "$(stub gateway-1 /count) $(stub gateway-2 /count)" "0 4"

echo "== A GET may go to the other gateway"
start_as ok
stub gateway-1 /mode/close > /dev/null
# One call for all four, because gateway 1 is tried again after 5 seconds.
codes=$(status "http://localhost:8080$ACCOUNT?code=SECRET-QUERY&n=[1-4]")
same "GET, gateway 1 closes without an answer: the caller still gets 200" "$codes" 200200200200
same "GET: gateway 1 received one, then was left out" "$(stub gateway-1 /count)" 1
start_as 503
same "GET, 503 is an answer and goes to the caller" "$(get "$ACCOUNT")" 503
same "GET, 503: not sent again" "$(total)" 1
start_as close
same "GET, both close: the caller gets 502" "$(get "$ACCOUNT")" 502
same "GET, both close: tried twice, no more" "$(total)" 2

echo "== A gateway comes back with another address"
start_as ok
address() { docker inspect -f '{{range .NetworkSettings.Networks}}{{.IPAddress}}{{end}}' "$(docker compose ps -q gateway-1)"; }
before=$(address)
docker compose rm -sf gateway-1 > /dev/null 2>&1
docker compose up -d --no-deps placeholder > /dev/null 2>&1
codes=''
for _ in 1 2 3 4; do codes+=$(post /api/transfers); done
same "while gateway 1 is gone, gateway 2 takes every POST" "$codes" 200200200200
docker compose up -d --no-deps --wait gateway-1 > /dev/null 2>&1
after=$(address)
[ -n "$after" ] && [ "$after" != "$before" ] || bad "the test did not give gateway 1 another address, so the next line proves nothing"
wait_for_gateways && ok "gateway 1 moved from $before to $after and is used again" || bad "gateway 1 is not used at its new address"

echo "== Addresses"
both ok
stub keycloak /mode/ok > /dev/null
for path in $LOGIN/auth $LOGIN/token $LOGIN/logout /auth/realms/safesend/login-actions/authenticate \
  /auth/realms/safesend/.well-known/openid-configuration /auth/resources/abc12/login/keycloak.v2/css/styles.css; do
  same "open: $path" "$(get "$path")" 200
done
same "Keycloak received these 6" "$(stub keycloak /count)" 6
sleep 3
both ok
stub keycloak /mode/ok > /dev/null
wrong=''
count=0
while read -r path; do
  [ -n "$path" ] || continue
  count=$((count + 1))
  code=$(status "http://localhost:8080$path")
  [ "$code" = 404 ] || wrong+=" $path=$code"
done <<PATHS
/
/api
/API/transfers
/actuator/health
/swagger-ui/index.html
/v3/api-docs
/health
/metrics
/auth
/auth/
/auth/admin
/auth/admin/
/auth/admin/master/console/
/auth/Admin/
/AUTH/admin/
/auth/realms/master
/auth/realms/master/protocol/openid-connect/token
/auth/realms/Master/protocol/openid-connect/token
/auth/realms/safesend
/auth/realms/safesend/account
/auth/realms/safesend/account/
/auth/realms/safesend/clients-registrations/openid-connect
/auth/realms/safesend/clients-registrations/default
/auth/realms/safesend/broker/x/endpoint
/auth/realms/safesend/protocol/openid-connect
/auth/realms/safesend/protocol/saml
/auth/realms/safesend/.well-known/openid-configuration/x
/auth/realms/safesend/.well-known/uma2-configuration
/auth/health/ready
/auth/metrics
/auth/resources
/auth/resources/../admin/
/auth/resources/%2e%2e/admin/
/auth/resources/%2E%2E/admin/
/auth/resources/..%2fadmin/
/auth/resources/%252e%252e/admin/
/auth/resources/..;/admin/
/auth/resources/;/../admin/
/auth/resources/..\\admin/
/auth/resources/..%5cadmin/
/auth//admin/
//auth/admin/
/auth/resources//../admin/
/auth/%61dmin/
/auth;x=1/admin/
$LOGIN/../../../master/protocol/openid-connect/token
$LOGIN/%2e%2e/%2e%2e/%2e%2e/master/protocol/openid-connect/token
$LOGIN/..;/..;/..;/master/protocol/openid-connect/token
$LOGIN//token
/api/../actuator/health
/api/%2e%2e/actuator/health
/api/..%2factuator/health
/api/..;/actuator/health
/api/transfers;x=1
/api//transfers
/api//cases
/api/cases/../../actuator/health
/api/./transfers
/api/transfers/..
/api/accounts/%31
PATHS
same "closed: all $count addresses and tricks give 404" "${wrong:-none}" none
same "closed: a zero byte in the address gives 400" "$(status "http://localhost:8080/api/transfers%00")" 400
same "closed: nothing reached a gateway or Keycloak" "$(total) $(stub keycloak /count)" "0 0"
same "a query may still hold encoded text" "$(status "http://localhost:8080$ACCOUNT?a=http%3A%2F%2Fx%2F..%2F;//")" 200

echo "== Host names and headers"
for host in evil.example evil.example:8080 127.0.0.1:8080 localhost.evil.example keycloak:8080 gateway-1; do
  same "Host $host is refused" "$(status -H "Host: $host" "http://localhost:8080$ACCOUNT")" 421
done
same "HTTP/1.0 without a Host is refused" "$(status -0 -H 'Host:' "http://localhost:8080$ACCOUNT")" 421
forged=(-H 'X-Forwarded-For: FORGED' -H 'X-Forwarded-Proto: FORGED' -H 'X-Forwarded-Host: FORGED' -H 'X-Forwarded-Port: FORGED'
  -H 'X-Forwarded-Prefix: /FORGED' -H 'X-Forwarded-Ssl: FORGED' -H 'X-Real-IP: FORGED' -H 'Forwarded: for=FORGED;host=FORGED'
  -H 'X_Forwarded_Host: FORGED')
for target in keycloak:$LOGIN/auth gateway:$ACCOUNT; do
  name=${target%%:*}
  both ok
  same "$name: a request with forged headers is answered" "$(status "${forged[@]}" -H 'Host: LOCALHOST:1234' "http://localhost:8080${target#*:}")" 200
  if [ "$name" = keycloak ]; then received=$(stub keycloak /last); else received=$(stub gateway-1 /last)$(stub gateway-2 /last); fi
  received=$(tr -d '\r' <<< "$received")
  grep -qi forged <<< "$received" && bad "$name received a forged header" || ok "$name received no forged header"
  same "$name got the fixed host, scheme and port" "$(grep -iE '^(host|x-forwarded-(host|proto|port|for)):' <<< "$received" | tr '[:upper:]' '[:lower:]' | sort | tr '\n' ' ')" \
    "host: localhost:8080 x-forwarded-for: 127.0.0.1 x-forwarded-host: localhost:8080 x-forwarded-port: 8080 x-forwarded-proto: http "
  grep -q 'Bearer SECRET-TOKEN' <<< "$received" && ok "$name got the caller's token unchanged" || bad "$name did not get the caller's token"
done
headers=$(request -D - -o /dev/null "http://localhost:8080$ACCOUNT" | tr -d '\r')
same "an API answer has each security header once" "$(grep -ciE '^(x-content-type-options|x-frame-options|referrer-policy|content-security-policy|cache-control):' <<< "$headers")" 5
grep -qE '^X-Served-By: gateway-[12]$' <<< "$headers" && ok "an API answer names the gateway" || bad "X-Served-By is missing"
grep -qiE '^server: nginx$' <<< "$headers" && ok "the NGINX version is hidden" || bad "the Server header is missing or shows a version"
headers=$(request -D - -o /dev/null "http://localhost:8080$LOGIN/auth" | tr -d '\r')
same "a Keycloak answer keeps its own headers" "$(grep -iE '^(x-frame-options|content-security-policy):' <<< "$headers")" "X-Frame-Options: STUB"

echo "== Errors and sizes"
# Arguments: status, a part of the text, then the request.
problem() {
  local code=$1 text=$2 output
  shift 2
  output=$(request -w '\n%{http_code} %{content_type}' "$@")
  [[ "$output" == *"\"status\":$code,"*"$text"*$'\n'"$code application/problem+json" ]] \
    && ok "$code is a problem detail that says: $text" || bad "$code: got $output"
}
problem 404 'nothing at this address' http://localhost:8080/nothing
in_client sh -c 'head -c 16384 /dev/zero | tr "\0" a > /tmp/limit; head -c 16385 /dev/zero | tr "\0" a > /tmp/over'
same "a body of exactly 16 KB is accepted" "$(status --data-binary @/tmp/limit http://localhost:8080/api/transfers)" 200
problem 413 '16 KB' --data-binary @/tmp/over http://localhost:8080/api/transfers
problem 413 '16 KB' -H 'Transfer-Encoding: chunked' --data-binary @/tmp/over http://localhost:8080/api/transfers
start_as close
problem 502 'same Idempotency-Key' -d '{}' http://localhost:8080/api/transfers
start_as close
problem 502 'Try again in a moment' "http://localhost:8080$ACCOUNT"
start_as hang
problem 504 'same Idempotency-Key' -d '{}' http://localhost:8080/api/transfers
# The whole text, so it says nothing about payments and keys, which a decision does not have.
decision_unknown='"detail":"The result is unknown. The same decision with the same note can safely be sent again."}'
start_as close
problem 502 "$decision_unknown" -d '{}' "http://localhost:8080$CASE/resolve"
same "POST for a case, close: the gateways received it once" "$(total)" 1
problem 502 'Try again in a moment' "http://localhost:8080$CASE"
start_as hang
problem 504 "$decision_unknown" -d '{}' "http://localhost:8080$CASE/resolve"
same "POST for a case, no answer: the gateways received it once" "$(total)" 1

echo "== Rate limits"
# Arguments: a status, number of requests, how many at once, path, options. Prints how many got that status.
answers() {
  local wanted=$1 number=$2 parallel=$3 path=$4
  shift 4
  in_client curl -s -Z --parallel-max "$parallel" -o /dev/null -w '%{http_code}\n' "$@" "http://localhost:8080$path?n=[1-$number]" | grep -c "^$wanted$"
}
start_as ok
same "100 payments one after another, as fast as possible, are all accepted" "$(answers 200 100 1 /api/transfers -d '{}')" 100
same "and each reached a gateway once" "$(total)" 100
sleep 5
[ "$(answers 429 600 50 "$ACCOUNT")" -gt 0 ] && ok "a flood of 600 API requests meets the limit" || bad "600 API requests at once met no limit"
# One call for all 40, because a place becomes free every half second. A later call could get one.
flood=$(in_client curl -s -i "http://localhost:8080$LOGIN/auth?n=[1-40]" | tr -d '\r')
refused=$(grep -A 12 'HTTP/1.1 429' <<< "$flood")
if [[ "$refused" == *'Content-Type: application/problem+json'* && "$refused" == *'Retry-After: 5'* \
  && "$refused" == *'"status":429,'*'Wait 5 seconds'* ]]; then
  ok "40 login requests meet the stricter limit: 429 is a problem detail with Retry-After"
else
  bad "40 login requests met no limit, or the 429 is no problem detail with Retry-After"
fi
sleep 11
same "after a pause, 20 login requests in a row all get 200" "$(answers 200 20 1 $LOGIN/auth)" 20

echo "== Health check"
own_address=$(docker inspect -f '{{range .NetworkSettings.Networks}}{{.IPAddress}}{{end}}' "$(docker compose ps -q load-balancer)")
reach() {
  docker compose exec -T gateway-1 python -c 'import socket, sys
try: socket.create_connection((sys.argv[1], int(sys.argv[2])), timeout=3); print("open")
except OSError: print("closed")' "$own_address" "$1" < /dev/null
}
same "another container reaches port 8080, but not the health check" "$(reach 8080) $(reach 8081)" "open closed"

echo "== Logs"
get /api/accounts/1000000001 > /dev/null
get /api/SECRET-PATH > /dev/null
get "/api/cases/SECRET-PATH/resolve" > /dev/null
get /api/cases > /dev/null
get "$CASE" > /dev/null
request -X POST -d 'password=SECRET-BODY' "http://localhost:8080$LOGIN/token" > /dev/null
# Docker may need a moment to store the last line.
for _ in $(seq 20); do
  logs=$(docker compose logs --no-color --no-log-prefix load-balancer 2> /dev/null)
  grep -qF "POST $LOGIN/token 200" <<< "$logs" && break
  sleep 0.5
done
for expected in "GET $ACCOUNT 200" "POST /api/transfers 502" "POST /api/transfers 504" "GET $LOGIN/auth 429" \
  "GET /api/cases 200" "GET $CASE 200" "POST $CASE/resolve 502" "POST $CASE/resolve 504" 'GET (other) 200' "POST $LOGIN/token 200"; do
  grep -qF -- "$expected" <<< "$logs" && ok "the log shows: $expected" || bad "the log does not show: $expected"
done
if [ -z "$logs" ] || grep -qE 'SECRET|FORGED|1000000001|[?][a-z]|evil' <<< "$logs"; then
  bad "the log is empty, or holds a query, token, cookie, body, account number or forged name"
else
  ok "the log holds no query, token, cookie, body, account number or forged name"
fi

echo "== This test notices a second POST"
if grep -v '^ *#' "$TEST_NGINX_CONF" | grep -q non_idempotent; then
  bad "the configuration contains non_idempotent"
else
  sed 's/^\( *proxy_next_upstream\) .*;/\1 error timeout non_idempotent;/' "$TEST_NGINX_CONF" > "$work/nginx.conf"
  grep -q 'timeout non_idempotent;' "$work/nginx.conf" || bad "could not add non_idempotent to the copy"
  chmod 755 "$work"; chmod 644 "$work/nginx.conf"
  export TEST_NGINX_CONF="$work/nginx.conf"
  start_load_balancer
  wait_for_gateways || bad "NGINX with the changed copy does not find both gateways"
  start_as close
  post /api/transfers > /dev/null
  same "with non_idempotent added to a copy, the same check counts 2 instead of 1" "$(total)" 2
fi

[ "$failed" = 0 ] && echo "The load balancer passed." || echo "The load balancer failed."
exit "$failed"
