#!/usr/bin/env bash
# Proves that the databases are separate, the topics exist, the event schemas work and, if Keycloak
# was started, that the realm allows only the intended ways to log in.
# Needs: Docker with Compose, the stack running (docker compose up -d --wait), and internet
# access to PyPI for the schema check. Changes nothing, so it is safe to run twice.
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
for topic in transfer.requested transfer.scored case.resolved; do
  line=$(grep -P "^Topic: \Q$topic\E\s.*PartitionCount: 6\s" <<< "$topics")
  if [[ "$line" == *"retention.ms=604800000"* ]]; then
    echo "ok   $topic has 6 partitions and keeps events for 7 days"
  else
    echo "FAIL $topic is missing or has the wrong settings"; failed=1
  fi
done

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

echo "== Ports"
containers=$(docker compose ps -q)
ports=$(for container in $containers; do docker port "$container"; done)
if [ -n "$containers" ] && [ -z "$ports" ]; then
  echo "ok   no running container publishes a port"
else
  echo "FAIL nothing is running, or a port is published: $ports"; failed=1
fi

[ "$failed" = 0 ] && echo "All checks passed.$login_skipped" || echo "Some checks failed.$login_skipped"
exit "$failed"
