# How the agents work

The rules are in `CLAUDE.md`, `.claude/` and `.github/`. If a picture and those files disagree, the files are right.

## The team

![The agent team](agents-team.png)

The main session plans and delegates. Four coders write code, each in their own area. Two reviewers can only read, so a reviewer can never quietly fix what it should report. Two helpers search the code and shorten long logs.

| Agent | Model | Why |
|---|---|---|
| `spring-coder` | Opus | The wallet moves money. Simple case service and gateway work can use Sonnet |
| `fraud-coder`, `web-coder`, `platform-coder` | Sonnet | Clear rules and good guides. Risky work moves up to Opus |
| `low-risk-reviewer` | Sonnet | The last check before an automatic merge, so never Haiku |
| `high-risk-reviewer` | Opus | The strongest check |
| `Explore`, `log-reader` | Haiku | They only find and shorten things |

The main session uses the model chosen in Claude Code. The full list of risky work is in `.claude/skills/ship-change/SKILL.md`. Haiku never writes, reviews or approves anything.

## One change, from task to main

![How one change ships](agents-workflow.png)

1. The main session gives one small task to the right coder.
2. The coder writes the test and the code, then runs the tests.
3. A script reads `.github/risk-policy.json` and marks the change LOW or HIGH. Anything not listed as low is HIGH.
4. The matching reviewer reads it. The low-risk reviewer can escalate. No agent is allowed to lower the risk.
5. If changes are needed, it goes back to the coder. After two failed rounds on Sonnet it gets one last round on Opus. If that fails, or if it was already on Opus, it stops and goes to the owner.
6. The pull request carries the full review. If the script or any reviewer said HIGH, it also gets the `risk:high` label, which the merge gate reads. CI builds what changed.
7. The merge gate works out the risk again from `main`, so a pull request cannot change its own result.
8. LOW merges by itself. HIGH waits until the owner approves that exact commit.

## The harness

![The agent harness](agents-harness.png)

Yes, SafeSend uses a harness approach, with the gaps listed below. A harness is everything around the model that shapes and checks its work:

| Part | Here |
|---|---|
| Guides, before an agent acts | `CLAUDE.md`, the brief, the architecture guide, skills |
| Limits, on what it can do | Tool lists per agent, `.claude/hooks/guard.py`, and a limited GitHub token (steps in `SETUP.md`, not yet done) |
| Checks, after it acts | Tests, risk check, reviewers, CI, merge gate |
| Tests of the checks | Planted mistakes for the reviewers, in `documentation/agent-tests/` |
| Human control | Approval for every high-risk change (the gate holds them, but the approval step has not been used yet) |

**Known gaps**

- **Coder tests:** the reviewers have test cases, but nothing yet measures how well each coder works on its model. Until then, count the review rounds each one needs.
- **Run history:** which agent made a mistake, who caught it and how many rounds it took.
- **Improvement habit:** when an agent makes the same mistake twice, add a test or a rule, not only a fix.
- **Hard blocking:** on a private repository with GitHub Free, GitHub does not physically stop a direct push or merge. The guard catches mistakes, not every command. Once set up, the limited token stops an agent from starting the approval workflow, but it can still push and merge. A ruleset closes this gap, and needs a paid plan or a public repository.
- **Escalation depends on a label:** when the script says LOW and a reviewer says HIGH, only the `risk:high` label tells the merge gate. If the main session forgets it, the change merges.
- **Proof:** on GitHub, the gate has merged one LOW change by itself and marked HIGH changes as waiting. The owner then merged two of those with the merge button, which skips the gate's checks. The approval workflow has not been used yet, so finish the four checks in `SETUP.md`. They do not test the token, so the owner must check its settings separately. The status of each control is in `policies/security.md`.

The reviewers are AI agents too. They appear under Checks because that is the part they play.

Moving versions of the pictures are the `.gif` files. The pictures are drawn from the `.json` files.
