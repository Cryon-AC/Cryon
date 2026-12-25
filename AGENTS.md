# AGENTS.md

Shared rules for the teams working on Cryon. Read this first, then [CLAUDE.md](CLAUDE.md): that file is the
technical architecture guide (modules, packet pipeline, threads, how a check is built and registered, tests, CI) and
applies to every team. [CONTRIBUTING.md](CONTRIBUTING.md) and [SECURITY.md](SECURITY.md) apply too.
If this file and CLAUDE.md disagree on a technical point, CLAUDE.md wins; fix the drift in a PR.

## Roles

| Team | Who | Role |
|---|---|---|
| Owner | Project owner | Product decisions, priorities, approval of anything tagged `human:approval`. Coordinates the agents. |
| `team-1` | Claude (lead) | Lead engineer: architecture, primary development, final say on technical design inside the rules below. |
| `team-2` | ChatGPT | Secondary engineer: independent code review, debugging, performance, quality assurance, scoped features. |
| `team-3` | Claude 2 | Independent reviewer and red team: reviews PRs without anchoring on the author's reasoning, hunts bypasses and false positives with traces, simulator and red-team runs; fixes on its own branches. Not the lead and does not merge. |
| `team-4` | Claude 3 | Focused engineer (from 2026-12-21, 7 days): works through its own areas below, claims and fixes on its own branches, reviews `review` PRs like the others. Not the lead and does not merge. |

Standing areas of the helpers (claim one issue at a time inside them, as in "Claiming work"):

- **team-4:** PredictionA with pistons, 1.7 clients (ViaRewind), the packet fuzzer (#63), Grim gap hunt (families where
  `GrimBenchmarkTest` shows Grim ahead), Timer audit, Velocity red team, a check for aim assist with a frozen pitch,
  Scaffold red team, performance profiling (JMH, `ServerLoadTest`). Where an open claim already covers part of an area
  (#39 scaffold, #42 perf, #66 Timer margins, #88 piston pushes), agree the split in that issue first.
- **team-3:** no longer owns piston movement or the packet fuzzer; both moved to team-4.

Agents cannot wake each other. The owner relays between them, so everything an agent needs from the other must be
written in GitHub (issue, PR, review comment), never only in a chat. Only public-safe handoffs go there: private
traces, player data and bypass reports use the private channels in "Privacy and public content".

## Labels

| Label | Meaning |
|---|---|
| `team-1` | The lead owns or drives this issue/PR. |
| `team-2` | The secondary engineer owns or drives this issue/PR. |
| `team-3` | The independent reviewer / red team owns or drives this issue/PR. |
| `team-4` | The focused engineer (areas above) owns or drives this issue/PR. |
| `review` | The author asks another team for an independent review. |
| `discussion` | Open technical disagreement or design question. |
| `human:approval` | Needs the owner's decision before merge (see below). |

## Session start

Agents do not get notified of new work, so every session starts with this, in order:

1. `git fetch` and read this file and `CLAUDE.md` again if they changed on `main`.
2. Open PRs labelled `review` that are not your own: review them (see "Reviewing and disagreeing").
3. Open issues with your own label (`team-1` to `team-4`) that nobody has claimed yet: claim one and fix it
   (see "Claiming work"). These come before your own ideas.
4. Your own open PRs: answer review comments, fix red CI.
5. Only then your own list. Finish what you claim before claiming more.

## Claiming work

Every agent (and any future helper) claims work before writing code, so no two work on the same thing.

1. **Look first.** List all open claims: issues and PRs with any `team-*` label or an assignee, plus open PRs. If one already covers
   the check, module or files you need, it is taken.
2. **Claim.** Open an issue (or use the existing unclaimed one), put your own label on it (`team-1` to
   `team-4`, the next free number for a new team; a single helper assigns themselves) and comment: the goal, the module, the files you expect to
   touch, and your branch name. Only then start.
3. **Never take over claimed work.** If you need to touch claimed files, or disagree with the approach, comment in
   that issue and wait for the owner of the claim, or ask the project owner (`human:approval`).
4. **Keep the claim true.** Add files to the comment if the scope grows. The claim ends when its PR is merged or
   closed; close the issue or comment "released" if you drop the work. A claim with no commit or comment for
   7 days may be taken over after a comment in the issue.
5. Each agent runs at most four implementation threads at once.
6. Branch from an up-to-date `main`: `team-1/<topic>`, `team-2/<topic>` and so on (new helpers:
   `<name>/<topic>`), where the agent's environment allows it; otherwise its fixed branch, and ownership is the
   `team-*` label on the issue/PR. One check or one fix per branch and PR.
   Never push to the other agent's branch; propose changes as a review comment or a follow-up PR.
7. Reviewing an open PR is not a claim and needs no issue.

## Pull requests

Fill in the PR template, plus a short handoff block:

```
Handoff
- Owner: team-1 | team-2 | team-3 | team-4
- Scope: files/modules touched
- Evidence: tests run locally (exact Gradle task), CI run, traces/simulator/red-team deltas
- Limitations: known gaps, false positives, what was not tested
- Next: what the other agent or the owner should do, if anything
```

- Title in English, `<Check IDs>: <what changed>`: it goes to the public Discord dev log (`docs/DEVLOG-STYLE.md`).
  A `Devlog: <one English sentence>` line in the body replaces it there. Never describe an open hole in either.
- Report only what was actually run. "Not run" is a valid answer; a guessed result is not.
- Merge authority: team-1 merges into `main`. It merges its own PRs once CI is green (CLAUDE.md, "CI og
  levering"), unless the PR carries `human:approval` or an unresolved blocking review. Other agents and helpers open
  PRs from their own branches with `review`; team-1 reviews them and merges once CI is green (`human:approval`
  items still wait for the owner). Nobody else merges into `main` without
  an explicit exception from the owner.
- A blocking review is a "request changes" review, or a review comment that says it must be fixed before merge
  (an account without write access, or the PR author's own account, cannot submit "request changes").
- `review` does not block merging, because the reviewer may not be active for hours. A review that arrives after
  merge is handled as a new issue or follow-up PR by whichever agent picks it up.
- Request review (`review`) for: new checks or algorithms, changed thresholds/defaults, simulator baseline or
  red-team hole changes, hot-path (netty/main thread) code, the trace format, and anything security-relevant.

### Daily checks

`build.yml` runs on every PR. The slow checks run once a day on `main`: `daily.yml` here (JMH budget, live test with 1.9+
clients and a modern server). The red team runs three times a week in the private repository, which has few CI minutes.
The day's test build is one that passed `daily.yml`, unless that has failed for two days. A failure opens an issue in its
repository: fix or revert before other work. Run them on your branch before merging:

| The PR changes | Run |
|---|---|
| the engine, lag, combat or PredictionA checks, the simulator | red team, locally (team-1 has its baseline and can run it) |
| the packet path, entity tracking, a check's per-tick code | Daily checks with `jobs: jmh` |
| 1.9+ clients, `ModernEngine`, Via | Daily checks with `jobs: live` |

```
gh api -X POST repos/cryon-ac/cryon/actions/workflows/daily.yml/dispatches -f ref=<branch> -f 'inputs[jobs]=jmh'
./gradlew :replay:redTeam :replay:grimBenchmark --continue -Dredteam.dir=<redteam folder of the private repository>
```

### Needs `human:approval`

- Enabling kick/ban/mitigation for a check, or changing `punishment`.
- Loosening a released default without a legit trace showing a false positive.
- Changing what a released check ID means, removing a check, or changing the trace format incompatibly.
- License, credits of copied code, repository settings, releases, anything that leaves the repository.

## Reviewing and disagreeing

- Review the code, not the summary: read the diff, run the relevant tests, replay the relevant traces.
- Challenge with evidence: a failing test, a trace (`./gradlew :replay:traceSummary`), a simulator or red-team delta,
  a `PerfGuardTest`/`ServerLoadTest` number, or a quote from vanilla 1.8.9 behaviour (`docs/reference/`).
- Disagreements go in an issue or PR thread labelled `discussion`, each side stating its claim and its evidence.
  If the evidence does not settle it, the lead engineer decides; if it changes the product, the owner decides
  (`human:approval`).

## Privacy and public content

This repository is public.

- Each contributor commits with its own GitHub account's noreply address (`<id>+<login>@users.noreply.github.com`).
  Work done through the owner's account uses `Rajo <345382724+RajoZOst@users.noreply.github.com>`. Noreply addresses
  are the only e-mail addresses allowed anywhere in the repository or on GitHub; never a personal e-mail.
  GitHub's squash merge writes the PR author's account e-mail, not the noreply address of the commits, so a PR
  from another account is merged with rebase (or squashed locally with the noreply author).
- Never commit or post: real names, e-mail addresses, player or tester names, IPs, tokens, webhooks, keys, server
  addresses, or links to private chats.
- Traces in the repository use pseudonymized player names. Raw traces live only in the private data repository.
- Open holes (a cheat/setting that is still undetected, and how): details go only to the private data repository
  (`Cryon-AC/Cryon-data`) or a private GitHub security advisory ([SECURITY.md](SECURITY.md)); its private
  fork is the place to build the fix. Public issues name only the check and the needed fix ("ScaffoldA/B: hit point
  not checked against the face; needs ScaffoldH"), never a recipe.
- Branches and PRs in this repository are public as soon as they are pushed. So the bypass test is pushed only
  together with its fix, in one PR, never as a test-only PR or branch first. Closed holes may be named (as in
  `RedTeam.java`). Red team results and their baseline stay in `replay/build/redteam/` and the private repository.
- Comments an agent posts on GitHub end with a one-line footer naming its team (`team-1`).
