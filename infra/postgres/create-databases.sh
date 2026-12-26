#!/usr/bin/env bash
# Runs once, when the data volume is empty. Creates one database and one ordinary user per service.
set -euo pipefail

run_psql() { psql -v ON_ERROR_STOP=1 -v VERBOSITY=terse --no-psqlrc -q -U postgres "$@"; }

create_database() {
  # psql reads the password from the environment and quotes it, so it is never on a command line.
  # The SET stops PostgreSQL logging the statement, and so the password, if it fails.
  SERVICE_PASSWORD="$2" run_psql -d postgres -v db="$1_db" -v user="$1_user" <<'SQL'
SET log_min_error_statement = panic;
\getenv password SERVICE_PASSWORD
CREATE ROLE :"user" LOGIN PASSWORD :'password' NOSUPERUSER NOCREATEDB NOCREATEROLE;
CREATE DATABASE :"db";
REVOKE ALL ON DATABASE :"db" FROM PUBLIC;
GRANT CONNECT, TEMPORARY ON DATABASE :"db" TO :"user";
\connect :"db"
ALTER SCHEMA public OWNER TO :"user";
SQL
}

create_database wallet "$WALLET_DB_PASSWORD"
create_database fraud "$FRAUD_DB_PASSWORD"
create_database case "$CASE_DB_PASSWORD"
create_database keycloak "$KEYCLOAK_DB_PASSWORD"

# template0 already refuses every connection. The health check looks for the comment.
run_psql -d postgres <<'SQL'
REVOKE ALL ON DATABASE postgres, template1 FROM PUBLIC;
COMMENT ON DATABASE postgres IS 'safesend setup complete';
SQL
