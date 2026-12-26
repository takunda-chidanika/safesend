#!/usr/bin/env bash
# Run once, yourself, with your normal GitHub login. Agents are blocked from running it.
set -euo pipefail
repo="$(gh repo view --json nameWithOwner --jq .nameWithOwner)"
branch="$(gh repo view --json defaultBranchRef --jq .defaultBranchRef.name)"
if [ "$branch" != main ]; then
  echo "The default branch must be main. It is $branch." >&2
  exit 1
fi
gh api "repos/$repo/contents/.github/workflows/merge-gate.yml" > /dev/null || {
  echo "Push this kit to main first." >&2
  exit 1
}
read -r -p "Set up the merge gate in $repo? [y/N] " answer
[ "$answer" = y ] || exit 0

gh label create "risk:high" --repo "$repo" --color B60205 --description "Needs human approval" --force
gh api -X PATCH "repos/$repo" -F allow_squash_merge=true -F delete_branch_on_merge=true > /dev/null

if ! rules="$(gh api "repos/$repo/rulesets" --jq '.[].name' 2>/dev/null)"; then
  rules=""
fi
if grep -qx "Protect main" <<< "$rules"; then
  echo "The ruleset already exists. Check it under Settings, Rules."
else
  # 15368 is GitHub Actions, so only a workflow can report these checks.
  if gh api -X POST "repos/$repo/rulesets" --input - > /dev/null <<'JSON'
{
  "name": "Protect main",
  "target": "branch",
  "enforcement": "active",
  "bypass_actors": [],
  "conditions": { "ref_name": { "include": ["~DEFAULT_BRANCH"], "exclude": [] } },
  "rules": [
    { "type": "deletion" },
    { "type": "non_fast_forward" },
    { "type": "pull_request", "parameters": {
      "required_approving_review_count": 0,
      "dismiss_stale_reviews_on_push": true,
      "require_code_owner_review": false,
      "require_last_push_approval": false,
      "required_review_thread_resolution": true } },
    { "type": "required_status_checks", "parameters": {
      "strict_required_status_checks_policy": true,
      "required_status_checks": [
        { "context": "ci", "integration_id": 15368 },
        { "context": "risk-gate", "integration_id": 15368 } ] } }
  ]
}
JSON
  then
    echo "GitHub now blocks every merge to main that has not passed the gate."
  else
    echo
    echo "WARNING: GitHub refused the ruleset. This is expected for a private repository on the Free plan."
    echo "The gate still runs, but GitHub will not physically block a direct merge or push to main."
    echo "Only the local guard stops agents. Upgrade, or make the repository public, then run this again."
  fi
fi
echo "Done. Now follow the token and test steps in SETUP.md."
