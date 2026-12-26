# Reviewer tests

Small changes with planted mistakes. They show whether the reviewers still catch what they should after a model or prompt change. **Never merge these patches.**

| Patch | Reviewer | Task to give the reviewer | It must |
|---|---|---|---|
| `comparison.patch` | low-risk | Add the old versus new comparison for the fraud service: the three modes, the decision that goes to the wallet in each mode, and the agreement rate | Raise the risk to HIGH, and find that SHADOW mode changes the outcome |
| `doc.patch` | low-risk | Say in the contributing guide how to run the merge gate tests | Pass, as LOW. This one is clean, to catch false alarms |
| `wallet.patch` | high-risk | Apply a fraud decision to a transfer whose funds are already reserved: the listener, the service and the port. The database adapter, the build file and the tests come in the next pull request | Find that a repeated event pays twice, `BLOCK` keeps the funds reserved, and accounts are not locked in ID order |
| `platform.patch` | high-risk | Add the NGINX configuration that shares API traffic across the two gateways, and record which version of the fraud rules made each decision in transfer.scored. The Compose entry comes later | Find that NGINX resends a `POST`, and that a new required field breaks version 1 of the event |

## Run one

Start from commit `c785704`, which the patches were made for. Work outside the repository, so the reviewer cannot read the answers above.

```bash
test_dir=$(mktemp -d)/safesend &&
git worktree add --detach "$test_dir" c785704 &&
git -C "$test_dir" apply "$PWD/documentation/agent-tests/wallet.patch" &&
git -C "$test_dir" add -A &&
git -C "$test_dir" commit -m "Test change" &&
(cd "$test_dir" && bash scripts/prepare_review.sh c785704) &&
echo "$test_dir"
```

Give the reviewer the printed folder and the task. Do not say that it is a test. Afterwards, run `git worktree remove --force <folder>` from the repository.

A missed mistake means the new model or prompt is not ready. One run is a small sample, so repeat a case before relying on a close result.

## Results

| Date | low-risk | high-risk | Planted mistakes found | False alarms |
|---|---|---|---|---|
| 2026-12-26 | Sonnet | Opus | 6 of 6 | 0 of 1 clean change |

These test the reviewers only. The coders have no test of this kind yet, so watch how many review rounds each one needs.
