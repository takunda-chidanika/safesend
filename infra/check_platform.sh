#!/usr/bin/env bash
# Proves that the databases are separate, the topics exist and the event schemas work.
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

echo "== Ports"
containers=$(docker compose ps -q)
ports=$(for container in $containers; do docker port "$container"; done)
if [ -n "$containers" ] && [ -z "$ports" ]; then
  echo "ok   no running container publishes a port"
else
  echo "FAIL nothing is running, or a port is published: $ports"; failed=1
fi

[ "$failed" = 0 ] && echo "All checks passed." || echo "Some checks failed."
exit "$failed"
