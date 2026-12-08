# Replay-simulator (CI)

`SimulatorTest` (`replay/src/test/java/.../replay/SimulatorTest.java`) runs on every build (`./gradlew build`, GitHub
Actions). It replays every corpus trace (`corpus/corpus.tsv`) and every synthetic pattern (`SimScenarios`) through
every replayable check, wired exactly as `CorpusTest.run` wires them, and compares the violations per check with the
recorded baseline `replay/src/test/resources/simulator/baseline.tsv`. About 4 s for 140 traces.

`CorpusTest` asserts the hard rules (0 failed attacks on legit, every expected check raises on its cheat trace). The
simulator adds what those rules do not see: the *amount* each check flags, on every trace, against the last accepted
state.

## Rules

| Trace | Fails the build when |
|---|---|
| legit / pending (corpus or synthetic) | a check raises more violations than in the baseline: a new false flag |
| cheat (corpus or synthetic) | a check that flagged in the baseline raises nothing (lost detection) or less than half (weakened) |
| synthetic legit | any violation in a check family the generator models, except a documented false positive it names (`known`) |
| synthetic cheat | an expected check raises nothing |
| any | a trace is missing from the baseline, or the baseline holds a trace that is no longer replayed |

Everything else (a cheat flagged more, a legit trace flagged less) passes and shows in the report.

## Report

`replay/build/simulator-report.md`: status, problems and a table of flags per trace with the change against the
baseline. CI appends it to the job summary of the build (Actions → the run → Summary).

## After an intended change

A new corpus trace, a stricter or looser check, a new check: rewrite the baseline and commit it with the change.

```
./gradlew :replay:test --tests '*SimulatorTest*' -Dsimulator.update=true
git diff replay/src/test/resources/simulator/baseline.tsv
```

The diff is the review: every line that changes is a trace whose flags moved. Replays are deterministic (fixed seeds,
trace time only), so an unchanged build always matches.

## Synthetic patterns

Generated with fixed seeds by the core's ground-truth simulations (`core/src/testFixtures/.../sim/`), written as
`.actrace` in memory and replayed like the corpus. Each counts only the check families its generator models
faithfully (`scope`); the rest of its packets are not human (aim by atan2, standing still, ignoring knockback).

| Generator | Families counted | Patterns |
|---|---|---|
| `VanillaCombatSimulation` (1.8.9 mouse-over, interpolation, send rules) | Reach, Hitbox, Timer, Backtrack, FakeLag, Blink, PingSpoof, LagScore, Crasher | legit at 40 / 150 (jitter 80) / 300 ms; Reach 3.4 and 4.0 |
| `NetworkSimulation` (packet timing over the line, strafing target) | as above + AutoClicker | legit: clean, 2 % loss, Wi-Fi power-save bursts, freeze + low fps, 300 ms + 1 % loss; constant 200 ms delay (pending: that is ping); Backtrack 150, Backtrack on hit 300, FakeLag 300, Blink 0.6 (every 4 and 8 s) / 1 / 2 s, Timer 1.03 / 1.1 / 0.8, 20 CPS |

`NetworkSimulation.Config.timerSpeed` (added for the simulator) runs the client's ticks every `50 / timerSpeed` ms.

Findings from the first run (2026-12-08):

- `sim-legit-net-300ms-loss`: BacktrackE refuses 5 legit hits (300 ms line, jitter 40, 1 % loss). Documented in
  `docs/checks/backtrack-fakelag.md` (a lost segment on a slow line holds beyond any window that still catches
  Backtrack); allowed as `known`, held at 5 by the baseline.
- `sim-blink-600`: Blink that holds own packets (keep-alive answers pass) for 0.6 s every 4 s while standing still
  raised no Blink check. 1 s and 2 s are caught (BlinkC/F, BlinkC/E). Fixed the same day: BlinkD judges stalls of
  500 ms+ without the back-to-back chain (60 s window), now 23; `sim-blink-600-every-8s` added (6).

## Adding a pattern

Add it to `SimScenarios.all()` with a fixed seed, a label (`legit`, `cheat`, `pending`), the checks that must raise
(`-` for none) and, for a legit pattern with a documented false positive, `known`. Then rewrite the baseline.
