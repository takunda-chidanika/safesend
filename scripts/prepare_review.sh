#!/usr/bin/env bash
# Writes the diff and its risk level for the reviewer subagents.
set -euo pipefail
cd "$(git rev-parse --show-toplevel)"
base="${1:-origin/main}"
if [ -n "$(git status --porcelain)" ]; then
  echo "Commit or remove your uncommitted changes first." >&2
  exit 1
fi
mkdir -p .review
git diff "$base...HEAD" > .review/diff.patch
python3 .github/scripts/classify_risk.py --local "$base" > .review/risk.json
cat .review/risk.json
