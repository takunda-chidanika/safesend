#!/usr/bin/env bash
# Plays the whole story in a real browser: customer 1 sends about 6000, the analyst approves it with a note, and
# customer 2 gets it. Also proves that a payment whose answer got lost is not made twice, that logging out leaves
# nothing behind, and that both balances changed by exactly what was sent. The steps are in browser/story.spec.js.
# Needs: Docker with Compose, the stack running with the demo customers, curl, Node 24.24.0, and once the two
# commands that this script names if something is missing. It installs nothing by itself.
# To check another stack, set COMPOSE_PROJECT_NAME and COMPOSE_ENV_FILES.
#
# Each run spends up to 6030.00 of customer 1, who starts with 10000.00, so it passes once per fresh database,
# or again after customer 2 has sent money back. With too little money it says so, and sends nothing. It only reads
# the database, and never changes it. A run that stopped early can leave a payment held: log in as analyst1 and
# reject it, and the money comes back.
# Do not send other payments for these two customers while it runs, because it compares their balances.
#
# The test asks the Keycloak container for the demo passwords and keeps them in memory. They are never on a command
# line, printed or in a file. If it fails, it takes screenshots, but never of the login page.
set -uo pipefail
cd "$(dirname "$0")/../.." || exit 1

SENDER=11111111-1111-4111-8111-111111111111
RECIPIENT=22222222-2222-4222-8222-222222222222
NEEDED_CENTS=603000
stop() { echo "FAIL $1"; echo "Nothing was sent."; exit 1; }

# This project's own load balancer, because another one on port 8080 has other passwords.
address=$(docker compose port load-balancer 8080 2> /dev/null)
if [[ "$address" != *:8080 ]] || ! curl -fsS -o /dev/null --max-time 10 http://localhost:8080/ 2> /dev/null; then
  stop "stack: SafeSend does not answer on http://localhost:8080. Start it: docker compose up -d --build --wait"
fi

# Whole cents, because bash has no decimals. Empty if one of the two customers is missing.
available=$(docker compose exec -T postgres psql -v ON_ERROR_STOP=1 -U wallet_user -d wallet_db -qtA -c \
  "SELECT ((s.balance - s.reserved) * 100)::bigint FROM accounts s, accounts r WHERE s.id = '$SENDER' AND r.id = '$RECIPIENT'" \
  < /dev/null 2> /dev/null) || stop "stack: could not read the balances. Is the stack healthy? See: docker compose ps"
[ -n "$available" ] || stop "customers: the demo customers are missing. Add them with the psql command under \"Start it\" in README.md"
# The browser test expects one account for each customer, and rules.sh and failure.sh add more.
accounts=$(docker compose exec -T postgres psql -v ON_ERROR_STOP=1 -U wallet_user -d wallet_db -qtA -c \
  "SELECT count(*) FROM accounts WHERE owner_id IN (SELECT owner_id FROM accounts WHERE id IN ('$SENDER', '$RECIPIENT'))" \
  < /dev/null 2> /dev/null) || stop "stack: could not read the accounts. Is the stack healthy? See: docker compose ps"
[ "$accounts" = 2 ] || stop "customers: they have more than one account each, probably from infra/demo/rules.sh or infra/demo/failure.sh. The story needs a fresh database: README.md says under \"Check it\" how to get one."
[ "$available" -ge "$NEEDED_CENTS" ] || stop "money: customer 1 has too little. A run needs $NEEDED_CENTS cents and $available are available. README.md says under \"Check it\" what to do."

cd infra/demo/browser || exit 1
command -v node > /dev/null || stop "node: Node is missing. Install Node 24.24.0"
[ -d node_modules/@playwright/test ] || stop "browser test: its library is missing. Install it once: (cd infra/demo/browser && npm ci)"
node -e 'process.exit(require("fs").existsSync(require("@playwright/test").chromium.executablePath()) ? 0 : 1)' \
  || stop "browser: it is not installed. Install it once: (cd infra/demo/browser && npx playwright install --no-shell chromium)"

# With one of these set, Playwright would write down everything it does, also the passwords.
unset DEBUG DEBUG_FILE PWDEBUG
# Without this, a failed run would save the text of the open page. The configuration sets it too, for a direct run.
export PLAYWRIGHT_NO_COPY_PROMPT=1
exec node node_modules/@playwright/test/cli.js test
