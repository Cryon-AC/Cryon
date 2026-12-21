# AGENTS.md

Shared rules for the AI engineers working on Cryon. Read this first, then [CLAUDE.md](CLAUDE.md): that file is the
technical architecture guide (modules, packet pipeline, threads, how a check is built and registered, tests, CI) and
applies to every agent, not only Claude. [CONTRIBUTING.md](CONTRIBUTING.md) and [SECURITY.md](SECURITY.md) apply too.
If this file and CLAUDE.md disagree on a technical point, CLAUDE.md wins; fix the drift in a PR.

## Roles

| Who | Role |
|---|---|
| Project owner | Product decisions, priorities, approval of anything tagged `human:approval`. Coordinates the agents. |
| Claude (lead) | Lead engineer: architecture, primary development, final say on technical design inside the rules below. |
| ChatGPT | Secondary engineer: independent code review, debugging, performance, quality assurance, scoped features. |
| Claude 2 | Independent reviewer and red team: reviews PRs without anchoring on the author's reasoning, hunts bypasses and false positives with traces, simulator and red-team runs; fixes on its own branches. Not the lead and does not merge. |
| Claude 3 | Focused engineer (from 2026-12-21, 7 days): works through its own areas below, claims and fixes on its own branches, reviews `ai:review` PRs like the others. Not the lead and does not merge. |

Standing areas of the helpers (claim one issue at a time inside them, as in "Claiming work"):

- **Claude 3:** PredictionA with pistons, 1.7 clients (ViaRewind), the packet fuzzer (#63), Grim gap hunt (families where
  `GrimBenchmarkTest` shows Grim ahead), Timer audit, Velocity red team, a check for aim assist with a frozen pitch,
  Scaffold red team, performance profiling (JMH, `ServerLoadTest`). Where an open claim already covers part of an area
  (#39 scaffold, #42 perf, #66 Timer margins, #88 piston pushes), agree the split in that issue first.
- **Claude 2:** no longer owns piston movement or the packet fuzzer; both moved to Claude 3.

Agents cannot wake each other. The owner relays between them, so everything an agent needs from the other must be
written in GitHub (issue, PR, review comment), never only in a chat. Only public-safe handoffs go there: private
traces, player data and bypass reports use the private channels in "Privacy and public content".

## Labels

| Label | Meaning |
|---|---|
| `ai:claude` | Claude owns or drives this issue/PR. |
| `ai:chatgpt` | ChatGPT owns or drives this issue/PR. |
| `ai:claude-2` | The second Claude (reviewer / red team) owns or drives this issue/PR. |
| `ai:claude-3` | The third Claude (focused engineer, areas above) owns or drives this issue/PR. |
| `ai:review` | The author asks the other agent for an independent review. |
| `ai:discussion` | Open technical disagreement or design question. |
| `human:approval` | Needs the owner's decision before merge (see below). |

## Session start

Agents do not get notified of new work, so every session starts with this, in order:

1. `git fetch` and read this file and `CLAUDE.md` again if they changed on `main`.
2. Open PRs labelled `ai:review` that are not your own: review them (see "Reviewing and disagreeing").
3. Open issues with your own label (`ai:chatgpt`, `ai:claude-2`, `ai:claude-3`, ...) that nobody has claimed yet: claim one and fix it
   (see "Claiming work"). These come before your own ideas.
4. Your own open PRs: answer review comments, fix red CI.
5. Only then your own list. Finish what you claim before claiming more.

## Claiming work

Every agent (and any future helper, human or AI) claims work before writing code, so no two work on the same thing.

1. **Look first.** List all open claims: issues and PRs with any `ai:*` label or an assignee, plus open PRs. If one already covers
   the check, module or files you need, it is taken.
2. **Claim.** Open an issue (or use the existing unclaimed one), put your own label on it (`ai:claude`,
   `ai:chatgpt`, a new `ai:<name>` for a new AI helper; a human helper assigns themselves) and comment: the goal, the module, the files you expect to
   touch, and your branch name. Only then start.
3. **Never take over claimed work.** If you need to touch claimed files, or disagree with the approach, comment in
   that issue and wait for the owner of the claim, or ask the project owner (`human:approval`).
4. **Keep the claim true.** Add files to the comment if the scope grows. The claim ends when its PR is merged or
   closed; close the issue or comment "released" if you drop the work. A claim with no commit or comment for
   7 days may be taken over after a comment in the issue.
5. Each agent runs at most four implementation threads at once.
6. Branch from an up-to-date `main`: `claude/<topic>`, `chatgpt/<topic>`, `claude-2/<topic>`, `claude-3/<topic>` (new helpers:
   `<name>/<topic>`), where the agent's environment allows it; otherwise its fixed branch, and ownership is the
   `ai:*` label on the issue/PR. One check or one fix per branch and PR.
   Never push to the other agent's branch; propose changes as a review comment or a follow-up PR.
7. Reviewing an open PR is not a claim and needs no issue.

## Pull requests

Fill in the PR template, plus a short handoff block:

```
Handoff
- Owner: ai:claude | ai:chatgpt | ai:claude-2 | ai:claude-3 | ai:<name>
- Scope: files/modules touched
- Evidence: tests run locally (exact Gradle task), CI run, traces/simulator/red-team deltas
- Limitations: known gaps, false positives, what was not tested
- Next: what the other agent or the owner should do, if anything
```

- Title in English, `<Check IDs>: <what changed>`: it goes to the public Discord dev log (`docs/DEVLOG-STYLE.md`).
  A `Devlog: <one English sentence>` line in the body replaces it there. Never describe an open hole in either.
- Report only what was actually run. "Not run" is a valid answer; a guessed result is not.
- Merge authority: Claude merges into `main`. Claude merges its own PRs once CI is green (CLAUDE.md, "CI og
  levering"), unless the PR carries `human:approval` or an unresolved blocking review. Other agents and helpers open
  PRs from their own branches with `ai:review`; Claude reviews them and merges once CI is green (`human:approval`
  items still wait for the owner). Nobody else merges into `main` without
  an explicit exception from the owner.
- A blocking review is a "request changes" review, or a review comment that says it must be fixed before merge
  (an account without write access, or the PR author's own account, cannot submit "request changes").
- `ai:review` does not block merging, because the reviewer may not be active for hours. A review that arrives after
  merge is handled as a new issue or follow-up PR by whichever agent picks it up.
- Request review (`ai:review`) for: new checks or algorithms, changed thresholds/defaults, simulator baseline or
  red-team hole changes, hot-path (netty/main thread) code, the trace format, and anything security-relevant.

### Needs `human:approval`

- Enabling kick/ban/mitigation for a check, or changing `punishment`.
- Loosening a released default without a legit trace showing a false positive.
- Changing what a released check ID means, removing a check, or changing the trace format incompatibly.
- License, credits of copied code, repository settings, releases, anything that leaves the repository.

## Reviewing and disagreeing

- Review the code, not the summary: read the diff, run the relevant tests, replay the relevant traces.
- Challenge with evidence: a failing test, a trace (`./gradlew :replay:traceSummary`), a simulator or red-team delta,
  a `PerfGuardTest`/`ServerLoadTest` number, or a quote from vanilla 1.8.9 behaviour (`docs/reference/`).
- Disagreements go in an issue or PR thread labelled `ai:discussion`, each side stating its claim and its evidence.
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
  addresses, or links to AI sessions/chats. No `Claude-Session:` or similar trailers. If your tooling adds a
  "Requested by ... project thread" line or another chat link to PR bodies by default, remove it in this repository.
- Traces in the repository use pseudonymized player names. Raw traces live only in the private data repository.
- Open holes (a cheat/setting that is still undetected, and how): details go only to the private data repository
  (`Cryon-AC/Cryon-data`) or a private GitHub security advisory ([SECURITY.md](SECURITY.md)); its private
  fork is the place to build the fix. Public issues name only the check and the needed fix ("ScaffoldA/B: hit point
  not checked against the face; needs ScaffoldH"), never a recipe.
- Branches and PRs in this repository are public as soon as they are pushed. So the bypass test is pushed only
  together with its fix, in one PR, never as a test-only PR or branch first. Closed holes may be named (as in
  `RedTeam.java`, `holes.tsv`, `docs/REDTEAM.md`).
- Comments an agent posts on GitHub end with a one-line footer saying which agent wrote them.
