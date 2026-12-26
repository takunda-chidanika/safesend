# Set up the agents and the merge gate

This is one repository for every service, the web app and the documents. You do this once. It needs `git`, `python3`, the GitHub CLI (`gh`) and Claude Code.

## 1. Push the agents and the gate yourself

The documentation is already on `main`. The agents, CI and merge gate go up as a separate commit, because they start running as soon as they land. Look through them first, then from this folder:

```bash
git status
git add CLAUDE.md .claude .github scripts
git commit -m "Add coding agents, CI and merge gate"
git push origin main
```

## 2. Turn on the gate

```bash
bash scripts/setup_github.sh
```

How strong the gate is depends on your GitHub plan:

| Repository | High risk waits for you | GitHub blocks every way around it |
|---|---|---|
| Private, Free plan | Yes, through the workflow and the local guard | No |
| Private, Pro or Team plan | Yes | Yes, through the ruleset |
| Public, any plan | Yes | Yes, through the ruleset |

The script tries to add the ruleset and tells you if GitHub refuses. If you upgrade or go public later, run it again.

## 3. Give the agents a weaker login than yours

An agent using your normal login could approve its own work. This token cannot start the approval workflow.

Create a fine-grained personal access token for this repository only:

| Permission | Access |
|---|---|
| Contents | Read and write |
| Pull requests | Read and write |
| Everything else | No access (Metadata read is added automatically) |

Do not grant Actions, Administration, Commit statuses, Deployments, Environments or Workflows.

Use an HTTPS remote, and start Claude Code from a terminal that uses only this token:

```bash
read -rs GH_TOKEN && export GH_TOKEN
export GIT_CONFIG_GLOBAL=/dev/null GIT_TERMINAL_PROMPT=0
export GIT_AUTHOR_NAME="Your name" GIT_AUTHOR_EMAIL="you@example.com"
export GIT_COMMITTER_NAME="$GIT_AUTHOR_NAME" GIT_COMMITTER_EMAIL="$GIT_AUTHOR_EMAIL"
git config credential.helper ""
git config --add credential.helper '!gh auth git-credential'
claude
```

Your own login is still stored on the laptop, so do not run Claude Code with permission checks turned off. For full separation, run it in a container or a separate user account.

Agents cannot push changes to workflow files with this token. You make those changes yourself.

## 4. Prove it works before you trust it

1. Ask Claude Code: `Use the ship skill to add one sentence to README.md`. It should merge by itself after CI passes.
2. Ask it to ship a harmless comment in `.gitignore`. It should stop and wait.
3. In that pull request, confirm it is still open and `risk-gate` is pending.
4. Approve it with the steps below. It should then merge.

If step 3 lets the merge through, stop and fix the setup before building anything.

## Before you make it public

1. Scan the full Git history for secrets and real company names, and check old pull requests and Actions logs.
2. Confirm that your employment, client and study agreements let you own and publish this code.
3. Choose a licence. MIT is short and permissive. Apache 2.0 is also permissive and adds patent terms. Keeping all rights reserved lets people read the code but not reuse it. Then update `LICENSE` and `CONTRIBUTING.md`.
4. Confirm every row in `THIRD_PARTY_NOTICES.md`.
5. Update `legal/` and `SECURITY.md`, and turn on private vulnerability reporting.
6. Make it public, then run `bash scripts/setup_github.sh` again straight away and repeat the four checks above.

## Your part on each high-risk change

1. Read the FOR THE HUMAN section in the pull request and look at the places it lists.
2. Copy the latest commit ID from the pull request.
3. On GitHub, open **Actions, Merge gate, Run workflow**. Keep the branch as `main`, enter the pull request number and the commit ID, and run it.

That is your approval. It merges only if you are the owner, CI passed, the branch is up to date and nothing was pushed after the commit you reviewed. To reject, comment on the pull request and do not run it.

Do not press the green merge button for normal work, because it skips these checks on the Free plan. The one exception is a pull request that changes `.github/workflows/`: GitHub may stop a workflow from merging it, so check it yourself and use the button.
