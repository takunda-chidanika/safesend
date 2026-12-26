---
name: ship-change
description: Take one SafeSend task from idea to pull request using the coder and reviewer subagents and the risk gate. Use for every code or documentation change.
---
# Ship one change

Work on one small task. If it touches more than one service, split it and ship the event contract first.

1. **Branch.** Update `main`, then create `feat/<short-name>` or `fix/<short-name>`.
2. **Code.** Give the right coder subagent the task, the brief section numbers and what done means.
3. **Commit** with a clear message. Stage files by name.
4. **Classify.** Run `bash scripts/prepare_review.sh`. It writes `.review/diff.patch` and `.review/risk.json`.
5. **Review.**
   - LOW: use the `low-risk-reviewer` subagent. If it answers HIGH, also use the `high-risk-reviewer` subagent.
   - HIGH: use the `high-risk-reviewer` subagent.
   - Tell the reviewer what the task was. Do not argue for the change or suggest a verdict.
6. **Fix.** If the verdict is CHANGES, send the findings to the coder, commit, then repeat from step 4 with a fresh reviewer. After two failed rounds, stop and show Takunda.
7. **Push** the branch and open the pull request with `gh pr create`. The body holds the task, the test result and the full review. If the script or any reviewer said HIGH, include `--label "risk:high"` in that same command, so the risk is set from the start.
8. **Leave the merge to GitHub.** Never merge or approve. After CI passes, the merge gate merges LOW and holds HIGH for Takunda. If it says the branch is behind, merge `origin/main` into the branch and push.
9. **Report.** For HIGH, give Takunda the pull request link and the FOR THE HUMAN section, then stop. Do not start work that depends on it.

If a command is blocked, do not look for another way to do the same thing. Say what was blocked and stop.
