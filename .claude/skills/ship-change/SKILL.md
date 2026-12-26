---
name: ship-change
description: Take one SafeSend task from idea to pull request using the coder and reviewer subagents and the risk gate. Use for every code or documentation change.
---
# Ship one change

Work on one small task. If it touches more than one service, split it and ship the event contract first.

1. **Branch.** Update `main`, then create `feat/<short-name>` or `fix/<short-name>`.
2. **Code.** Give the right coder subagent the task, the brief section numbers and what done means. Choose its model from the table below.
3. **Commit** with a clear message. Stage files by name.
4. **Classify.** Run `bash scripts/prepare_review.sh`. It writes `.review/diff.patch` and `.review/risk.json`.
5. **Review.**
   - LOW: use the `low-risk-reviewer` subagent. If it answers HIGH, also use the `high-risk-reviewer` subagent.
   - HIGH: use the `high-risk-reviewer` subagent.
   - Tell the reviewer what the task was. Do not argue for the change or suggest a verdict.
6. **Fix.** If the verdict is CHANGES, send the findings to the coder, commit, then repeat from step 4 with a fresh reviewer. After two failed rounds on Sonnet, run one last round with the same coder on `opus`. If that round fails, or the two failed rounds were already on Opus, stop and show Takunda.
7. **Push** the branch and open the pull request with `gh pr create`. The body holds the task, the test result and the full review. If the script or any reviewer said HIGH, include `--label "risk:high"` in that same command, so the risk is set from the start.
8. **Leave the merge to GitHub.** Never merge or approve. After CI passes, the merge gate merges LOW and holds HIGH for Takunda. If it says the branch is behind, merge `origin/main` into the branch and push.
9. **Report.** For HIGH, give Takunda the pull request link and the FOR THE HUMAN section, then stop. Do not start work that depends on it.

## Which model

Each agent file sets the normal model. For the cases below, pass `model` when you start the subagent.

| Agent | Normal | Change it when |
|---|---|---|
| `spring-coder` | Opus | Pass `sonnet` for the case service and gateway, unless the task touches login, roles, events, retries, load balancing or migrations |
| `fraud-coder` | Sonnet | Pass `opus` for modes, the published decision, or saving and publishing events |
| `web-coder` | Sonnet | Pass `opus` for login, tokens, or sending money and its retries |
| `platform-coder` | Sonnet | Pass `opus` for Keycloak, event contracts, database access or NGINX retries |
| `low-risk-reviewer` | Sonnet | Never |
| `high-risk-reviewer` | Opus | Never |
| `Explore`, `log-reader` | Haiku | Never |

- If you are unsure, use Opus. Never use Haiku to write, review or approve anything.
- For a long log, save it under `.review/`, note the exit code, and give the file to `log-reader`. The exit code decides whether it passed, not the summary.
- After changing a reviewer's model or prompt, run the cases in `documentation/agent-tests/` before trusting it.

If a command is blocked, do not look for another way to do the same thing. Say what was blocked and stop.
