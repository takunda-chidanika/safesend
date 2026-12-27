#!/usr/bin/env bash
# Proves that the databases are separate, the topics exist, the event schemas work, the load balancer never
# sends a POST twice, only its port is published, and events that were set aside are sent back unchanged. If
# Keycloak was started, also that the realm allows only the intended ways to log in. If the gateways were started,
# also that the networks keep the parts separate. If the load balancer was started, also that it runs with the
# current nginx.conf.
# Needs: Docker with Compose, the stack running (docker compose up -d --wait), and internet
# access for images and PyPI. Changes nothing, so it is safe to run twice.
# Takes about four minutes, most of it for the load balancer test, which waits for time limits.
# To check another stack, set COMPOSE_PROJECT_NAME and COMPOSE_ENV_FILES.
set -uo pipefail
cd "$(dirname "$0")/.."

failed=0

echo "== Databases"
# Connects by network name, because PostgreSQL trusts local connections without a password.
docker compose exec -T postgres bash -s <<'CHECK' || failed=1
result=0
ok() { echo "ok   $1"; }
bad() { echo "FAIL $1"; result=1; }
as_user() { PGPASSWORD="$1" psql -h postgres -U "$2" -d "$3" -v ON_ERROR_STOP=1 -qtA 2>&1; }

for name in wallet fraud case keycloak; do
  variable="${name^^}_DB_PASSWORD"
  password="${!variable}"
  user="${name}_user"

  output=$(as_user "$password" "$user" "${name}_db" <<'SQL'
BEGIN;
CREATE TABLE platform_check (id int PRIMARY KEY);
INSERT INTO platform_check VALUES (1);
ALTER TABLE platform_check ADD COLUMN note text;
ROLLBACK;
SELECT rolsuper OR rolcreatedb OR rolcreaterole OR rolreplication OR rolbypassrls FROM pg_roles WHERE rolname = current_user;
SQL
  )
  [ "$output" = f ] && ok "$user can run migrations in ${name}_db and has no admin rights" || bad "$user in ${name}_db: $output"

  output=$(as_user "wrong" "$user" "${name}_db" <<< 'SELECT 1')
  [[ "$output" == *"password authentication failed"* ]] && ok "$user is refused with a wrong password" || bad "$user, wrong password: $output"

  for other in wallet_db fraud_db case_db keycloak_db postgres template1; do
    [ "$other" = "${name}_db" ] && continue
    output=$(as_user "$password" "$user" "$other" <<< 'SELECT 1')
    [[ "$output" == *"permission denied for database"* ]] && ok "$user is refused by $other" || bad "$user, $other: $output"
  done
done
exit $result
CHECK

echo "== Topics"
topics=$(docker compose exec -T -e KAFKA_HEAP_OPTS=-Xmx128m kafka \
  /opt/kafka/bin/kafka-topics.sh --bootstrap-server kafka:9092 --describe)
while read -r topic partitions days bytes; do
  line=$(grep -P "^Topic: \Q$topic\E\s.*PartitionCount: $partitions\s" <<< "$topics")
  # With a comma on both sides, so that only the whole number matches.
  settings=",${line##*Configs: },"
  # A topic from before this setting was named here has Kafka's default, and then --describe does not show it.
  [[ "$settings" == *",max.message.bytes="* ]] || settings+="max.message.bytes=1048588,"
  if [[ "$settings" == *",retention.ms=$((days * 86400000)),"* && "$settings" == *",segment.ms=86400000,"* \
    && "$settings" == *",max.message.bytes=$bytes,"* ]]; then
    echo "ok   $topic: partitions $partitions, keeps events for $days days, each up to $bytes bytes"
  else
    echo "FAIL $topic is missing or has the wrong settings"; failed=1
  fi
done <<'TOPICS'
transfer.requested 6 7 1048588
transfer.scored 6 7 1048588
case.resolved 6 7 1048588
wallet.dead-letter 1 30 2097152
cases.dead-letter 1 30 2097152
fraud.dead-letter 1 30 2097152
TOPICS

echo "== Event schemas"
docker run --rm --memory 256m -v "$PWD/contracts:/contracts:ro" -v "$PWD/infra/check_events.py:/check_events.py:ro" \
  -v "$PWD/infra/check_requirements.txt:/requirements.txt:ro" \
  python:3.14.11-slim sh -c '
    pip install -q --no-cache-dir --root-user-action=ignore --disable-pip-version-check \
      --only-binary :all: --require-hashes -r /requirements.txt && python /check_events.py /contracts' || failed=1

echo "== Login"
# CI creates only the databases and Kafka. A Keycloak that was created but has stopped is a failure.
login_skipped=''
if ! keycloak=$(docker compose ps -aq keycloak); then
  echo "FAIL could not ask Docker about Keycloak"; failed=1
elif [ -z "$keycloak" ]; then
  echo "skip Keycloak was never started here, so login was not checked"
  login_skipped=' Login was NOT checked, because Keycloak was never started.'
elif [ -z "$(docker compose ps -q --status running keycloak)" ]; then
  echo "FAIL Keycloak exists but is not running"; failed=1
else
  # Runs at the address that containers use. Needs no password: the user below does not exist, so no
  # demo user is locked out.
  docker compose exec -T keycloak timeout 60 bash -s <<'CHECK' || failed=1
result=0
ok() { echo "ok   $1"; }
bad() { echo "FAIL $1"; result=1; }
realm=/auth/realms/safesend

# Arguments: method, path, form.
ask() {
  exec 3<>/dev/tcp/keycloak/8080 || return
  printf '%s %s HTTP/1.0\r\nHost: keycloak:8080\r\nContent-Type: application/x-www-form-urlencoded\r\nContent-Length: %s\r\n\r\n%s' \
    "$1" "$realm$2" "${#3}" "$3" >&3
  cat <&3
}
password_login() { ask POST /protocol/openid-connect/token "grant_type=password&client_id=$1&username=nobody&password=wrong"; }
browser_login() { ask GET "/protocol/openid-connect/auth?client_id=safesend-web&response_type=code&scope=openid&redirect_uri=http%3A%2F%2Flocalhost%3A8080%2F$1" ''; }

issuer=$(ask GET /.well-known/openid-configuration '' | grep -oP '"issuer":"\K[^"]*')
[ "$issuer" = http://localhost:8080/auth/realms/safesend ] \
  && ok "the realm safesend exists and names the browser's address as issuer" \
  || bad "the realm safesend is missing or names the wrong issuer: $issuer"

# A wrong password gives invalid_grant. Only this text means that the client may not use passwords at all.
[[ "$(password_login safesend-test)" == *'"error":"invalid_grant"'* ]] \
  && ok "safesend-test may log in with a password, and a wrong one is refused" \
  || bad "safesend-test: a wrong password did not give invalid_grant, so the next checks prove nothing"
for client in safesend-web admin-cli; do
  [[ "$(password_login "$client")" == *'Client not allowed for direct access grants'* ]] \
    && ok "$client may not log in with a password at all" || bad "$client may log in with a password, or gave another answer"
done

# The same request with a challenge must reach the login page, or the refusal could have another cause.
challenge=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA
[[ "$(browser_login "&code_challenge=$challenge&code_challenge_method=S256" | head -n 1)" == *' 200 '* ]] \
  && ok "safesend-web reaches the login page with a code challenge" || bad "safesend-web does not reach the login page"
browser_login '' | grep -qiE '^location: http://localhost:8080/[?]error=invalid_request&error_description=[^&]*code_challenge' \
  && ok "safesend-web is refused without a code challenge" || bad "safesend-web is not refused without a code challenge"
exit $result
CHECK

  # Keycloak imports the realm file only once, so an older database can still have older settings.
  settings() { sed -nE 's/^ *"(revokeRefreshToken|refreshTokenMaxReuse|accessTokenLifespan)" *: *([a-z0-9]+),?$/\1=\2/p' | sort; }
  expected=$(settings < infra/keycloak/safesend-realm.json)
  # kcadm reads the password from the environment of the container, and --no-config saves no token.
  running=$(docker compose exec -T keycloak timeout 60 bash -c '
    KC_CLI_PASSWORD=$KCRAW_BOOTSTRAP_ADMIN_PASSWORD KC_OPTS=-Xmx64m /opt/keycloak/bin/kcadm.sh get realms/safesend --no-config \
      --server http://localhost:8080/auth --realm master --user admin \
      --fields revokeRefreshToken,refreshTokenMaxReuse,accessTokenLifespan' < /dev/null 2> /dev/null | settings)
  if [ "$(wc -l <<< "$expected")" != 3 ]; then
    echo "FAIL the realm file does not set all three token settings"; failed=1
  elif [ -z "$running" ]; then
    echo "FAIL could not read the running realm. Was KEYCLOAK_ADMIN_PASSWORD changed after the first start?"; failed=1
  elif [ "$running" = "$expected" ]; then
    echo "ok   the running realm has the token settings of the realm file"
  else
    echo "FAIL the running realm has ${running//$'\n'/, } but the file says ${expected//$'\n'/, }"
    echo "     Import the file again with the command in infra/keycloak/README.md"; failed=1
  fi
fi

echo "== Design"
# Reads the file and not the containers, because CI starts only the databases and Kafka. The resolved
# configuration holds passwords, so it goes straight into the check and is never printed.
docker compose --profile '*' config --format json 2> /dev/null \
  | docker run --rm -i --network none --memory 64m -v "$PWD/infra/check_compose.py:/check_compose.py:ro" \
    python:3.14.11-slim python /check_compose.py || failed=1

echo "== Load balancer"
# Runs in its own Compose project next to this one, also in CI, where no gateway is started.
env -u COMPOSE_PROJECT_NAME -u COMPOSE_FILE bash load-balancer/test.sh || failed=1

echo "== Events that were set aside"
# Also in its own Compose project. Builds the image of the fraud service if it is not in Docker's cache.
env -u COMPOSE_PROJECT_NAME -u COMPOSE_FILE bash infra/kafka/test-dead-letters.sh || failed=1

echo "== Networks"
network_skipped=''
parts=(load-balancer gateway-1 gateway-2 wallet cases fraud keycloak postgres kafka)
existing=0
missing=''
for part in "${parts[@]}"; do
  [ -z "$(docker compose ps -aq "$part")" ] || case "$part" in postgres | kafka) ;; *) existing=$((existing + 1)) ;; esac
  [ -n "$(docker compose ps -q --status running "$part")" ] || missing+=" $part"
done
if [ "$existing" = 0 ]; then
  echo "skip only the databases and Kafka were started here, so real connections between them were not tried"
  network_skipped=' Connections between containers were NOT tried, because the gateways were never started.'
elif [ -n "$missing" ]; then
  echo "FAIL the networks cannot be checked, because these do not run:$missing"; failed=1
else
  # By address, because a name that is not found would not prove that the address cannot be reached. A service on
  # two networks has two addresses, and closed means that neither can be reached.
  addresses() { docker inspect -f '{{range .NetworkSettings.Networks}}{{.IPAddress}} {{end}}' "$(docker compose ps -q "$1")"; }
  # Arguments: from, to, port. Prints open, closed or unknown. All these images have nc.
  connects() {
    local address result=closed
    for address in $(addresses "$2"); do
      docker compose exec -T "$1" nc -z -w 2 "$address" "$3" < /dev/null > /dev/null 2>&1
      case $? in 0) echo open; return ;; 1) ;; *) result=unknown ;; esac
    done
    [ -n "$(addresses "$2")" ] && echo "$result" || echo unknown
  }
  expect() {
    local found
    found=$(connects "$2" "$3" "$4")
    [ "$found" = "$1" ] && echo "ok   from $2 to $3 port $4: $1" || { echo "FAIL from $2 to $3 port $4: $found, expected $1"; failed=1; }
  }
  # First what must work. Otherwise a broken check or a stopped server would look like a closed door.
  expect open wallet postgres 5432
  expect open wallet kafka 9092
  expect open wallet fraud 8000
  expect open cases postgres 5432
  expect open cases kafka 9092
  expect open load-balancer gateway-1 8080
  expect open load-balancer gateway-2 8080
  for gateway in gateway-1 gateway-2; do
    expect open "$gateway" wallet 8080
    expect open "$gateway" cases 8080
    expect closed "$gateway" postgres 5432
    expect closed "$gateway" kafka 9092
    expect closed "$gateway" fraud 8000
  done
  expect closed load-balancer wallet 8080
  expect closed load-balancer cases 8080
  expect closed load-balancer postgres 5432
  expect closed load-balancer kafka 9092
  expect closed load-balancer fraud 8000
  # Fraud shares the network data with the wallet and the case service, so no network keeps it away from them. Only
  # their token checks do. Its image has no nc. Any other error, such as no connection, prints no status.
  for address in wallet:8080/api/accounts/11111111-1111-4111-8111-111111111111 'cases:8080/api/cases?status=OPEN'; do
    code=$(docker compose exec -T fraud python -c 'import sys, urllib.error, urllib.request
try: print(urllib.request.urlopen("http://" + sys.argv[1], timeout=5).status)
except urllib.error.HTTPError as error: print(error.code)' "$address" < /dev/null 2> /dev/null)
    [ "$code" = 401 ] && echo "ok   from fraud to ${address%%:*}: reachable, but refused without a token, 401" \
      || { echo "FAIL from fraud to ${address%%:*}: ${code:-no answer}, expected 401"; failed=1; }
  done
fi

echo "== Ports and the running configuration"
port_skipped=''
balancer=$(docker compose ps -q load-balancer)
others=''
for container in $(docker compose ps -q); do
  [ "$container" = "$balancer" ] || others+=$(docker port "$container")
done
if [ -z "$(docker compose ps -q)" ] || [ -n "$others" ]; then
  echo "FAIL nothing is running, or another container publishes a port: $others"; failed=1
else
  echo "ok   no other running container publishes a port"
fi
if [ -n "$balancer" ]; then
  ports=$(docker port "$balancer")
  [ "$ports" = '8080/tcp -> 127.0.0.1:8080' ] && echo "ok   the load balancer is published on 127.0.0.1:8080 only" \
    || { echo "FAIL the load balancer publishes: ${ports:-nothing}"; failed=1; }
  # NGINX reads its file only when it starts, and Compose does not notice a changed file. Git replaces the file, and
  # the container then keeps the old one. An editor may change it in place, and then only its time shows that.
  started=$(date -d "$(docker inspect -f '{{.State.StartedAt}}' "$balancer")" +%s)
  changed=$(docker compose exec -T load-balancer stat -c %Y /etc/nginx/nginx.conf < /dev/null)
  if docker compose exec -T load-balancer cat /etc/nginx/nginx.conf < /dev/null | cmp -s - load-balancer/nginx.conf \
    && [ -n "$started" ] && [ -n "$changed" ] && [ "$changed" -le "$started" ]; then
    echo "ok   the load balancer runs with load-balancer/nginx.conf as it is now"
  else
    echo "FAIL the load balancer may run with an older load-balancer/nginx.conf. Start it again with:"
    echo "     docker compose up -d --force-recreate --wait load-balancer"; failed=1
  fi
elif [ -n "$(docker compose ps -aq load-balancer)" ]; then
  echo "FAIL the load balancer exists but is not running"; failed=1
else
  echo "skip the load balancer was never started here, so its running port and configuration were not checked"
  port_skipped=' The running port and configuration were NOT checked, because the load balancer was never started.'
fi

skipped="$login_skipped$network_skipped$port_skipped"
[ "$failed" = 0 ] && echo "All checks passed.$skipped" || echo "Some checks failed.$skipped"
exit "$failed"
