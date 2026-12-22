# LagScoreA

Code: `core/.../check/lagscore/LagScoreChecks` (fed every lag violation by `CheckService.onViolation`). Native 1.8.x
clients only. New (2026-12-06): alert and `violations.log` only, no ban (`ban-vl: 0`).

| Check | Fails | Targets |
|---|---|---|
| LagScoreA | 2+ lag checks (Backtrack, FakeLag, Blink, PingSpoof) failed close to their thresholds within about a minute | A lag cheat tuned to stay just under each lag check on its own |

## Model

Every lag check has its own buffer and confirms only at its threshold. A cheat that holds packets a little less than
each check needs still leaves failures in several of them at once: holds while fighting (BacktrackA), hits on
positions the target had left (BacktrackE), keep-alives passing held answers (FakeLagC, PingSpoofG), held own packets
(FakeLagA/B, Blink). A bad line, on the other hand, trips one check (BacktrackA on bad wifi), not several unrelated
ones.

LagScoreA keeps, per lag check, its *level*: how far its buffer got toward its threshold at its latest failure
(`buffer / threshold`, 0-1), halved every 60 s. When a lag check fails, LagScoreA adds up the levels of the checks at
0.25 or more:

- fewer than 2 such checks: nothing (one check alone never fails it, however high);
- more than 1 + `margin` (one check at its threshold): a failure, at most one every 5 s. It adds 1 + (score - 1, at
  most 1) to its own buffer (threshold 2.5, halved every 60 s like the levels), so the second failure confirms.

The alert names the checks and their levels (`lag checks together 1.13: FakeLagB 0.60 BacktrackE 0.53`). Costs nothing
until a lag check fails, then O(lag checks), no allocation except the report.

## Measured

| Traces | LagScoreA |
|---|---|
| every legit trace (corpus + 175 project traces, incl. bad wifi, Clumsy lag/drop 160-340 ms, downlink holds) | 0 (`CorpusTest` asserts it) |
| same, after 40 s of calm walking on a clean line first (`LagWarmup`) | 1 unconfirmed failure: legit-player-lag75-drop3 (Clumsy drop starting with the first fight: PingSpoofB 1 + BacktrackE) |
| Vape Backtrack 100, Vape FakeLag Dynamic 300, Drip LagRange 300/302, Vape Blink out/both, Slinky Blink 1.95/2.95 s, blink-eat | 2-17 failures each, confirmed |
| first unconfirmed alert before any lag check confirmed | Slinky Blink out 1.95 s (4.4 s vs 8.6 s), Vape Blink both (7.3 s vs 11.6 s), Vape Blink out (5.3 s vs 12.8 s) |

No trace yet holds a lag cheat that stays below every lag check (each cheat trace above is also confirmed by a single
check). LagScoreA is the net for that case; tell Claude about any LagScoreA alert without another lag check confirmed.

Research tool: `./gradlew :replay:test --tests '*LagSignalStatsTest*' -Dlagsignal=<dirs> -Dlagsignal.out=<file>`
(`-Dlagsignal.warmup=40` for the warm-up) lists every lag failure and LagScoreA failure with its time.

## Known false positives

A line that is bad enough to trip two different lag checks within a minute (for example Clumsy drop that starts in a
fight, after a clean start) adds up the same way. Alerts only; raise `margin` (e.g. 0.5) to require more.

## 1.9+ clients (2026-12-22)

LagScoreA adds up the lag checks' failures of a 1.9+ client as of a 1.8 one (those checks judge it as version
branches, `docs/CLIENT-1.9.md`, "Lag families"), only flags.
