# Performance

## Live on the server: `/ac perf`
- `/ac perf`: the anticheat's own usage since the last reset: packets in and out on the network threads (count/s,
  average in µs, max, share of one CPU core) and the main-thread work per server tick (average in ms, share of the
  50 ms tick, max, and KB it allocates per tick). Always on: one `System.nanoTime` pair per packet and per tick in
  striped counters (`LongAdder`), no allocation, no lock. The main tick's allocation is measured with the thread's
  allocation counter (two lookups per server tick, not per packet). The last line shows the heap and how many GCs (and
  ms) the whole JVM has run in the period.
- `/ac perf reset`: starts a new measuring window.
- `/ac perf detail [seconds]` (default 30, 5-300): times every check (tick and hit listeners on the network threads,
  drains on the main thread) in that period and shows the 15 most expensive with ms, share, number of calls and µs per
  call. Only on during the period; otherwise it costs one volatile read per tick.

## CI guard: `PerfGuardTest`
Runs on every build (`./gradlew build`) and replays the whole corpus with the checks and PredictionA. The build fails
if a cost per client tick rises more than the tolerance above `replay/src/test/resources/perf-baseline.properties`:

| Key | What | Tolerance |
|---|---|---|
| `alloc.checks` | bytes the checks allocate per tick | 25 % + 16 B |
| `alloc.prediction` | bytes PredictionA allocates per tick | 25 % + 16 B |
| `sims.prediction` | physics simulations per tick (exact number) | 15 % |
| `cpu.ratio` | CPU for checks + PredictionA divided by CPU for only reading the trace | only reported: swung 15-40 between two CI runs of the same code |

The baseline is stored per Java version (`17.*` is CI's JDK 17, `21.*` local JDK 21): the JIT allocates differently
(CI: 806 B/tick, JDK 21: 447), and the CPU ratio depends on the machine. Allocation and simulations were identical to
the last byte between CI runs. A version without a baseline is only reported. A drop is always fine. After a deliberate
change: `PERF_GUARD_UPDATE=1 ./gradlew :replay:test --tests '*PerfGuardTest*' --rerun` writes a new baseline for the
running JDK, which is committed with the change. The numbers are in `replay/build/perf-guard.txt` and in the CI log.
Measured 2026-11-22 (JDK 21): checks 447 B/tick, PredictionA 8 B/tick and 38 simulations per tick. `TraceWorld` now uses
a primitive hash map, so the test world does not allocate on lookups.

## Corpus bench (opt-in)

Measured with `CorpusBench` (opt-in test): the whole corpus is replayed through all checks, as the plugin wires them.

```
CORPUS_BENCH=1 ./gradlew :replay:test --tests '*CorpusBench*'
```

Writes in `replay/build/`:
- `corpus-bench.txt`: CPU time and heap allocation per client tick (reader alone, context without checks, all checks),
  plus `checks alone, legit`: only legit traces, i.e. what a server with honest players pays.
- `corpus-memory.txt`: heap per connection (context + all checks) after the heaviest trace.
- `corpus-fingerprint.txt`: every violation in every trace, in order. A pure performance change must give a
  byte-identical file before and after (`cmp`).

`CORPUS_BENCH_ROUNDS=<n>` sets the number of measuring rounds (default 5). `CORPUS_BENCH_HISTO=<file>` stores a heap
histogram (`jcmd GC.class_histogram`) from the memory measurement. Profiling: add
`-XX:StartFlightRecording=filename=rec.jfr,settings=profile` to `JAVA_TOOL_OPTIONS` and read with `jfr print`.

## Measurements (101 traces, 178,405 ticks, JDK 21)

| | CPU per tick | Allocation per tick | Heap per connection |
|---|---|---|---|
| Before (main @ cece596) | 4.0 µs | 722 B | 106 KB |
| After PR 1 | 3.3 µs | 443 B | 97 KB |

Per visible other player (`TrackedPlayer`, one per viewer and visible player, i.e. N² on a full server): about 10 KB
before, about 1 KB after.

## Review 2026-12-04 (119 traces, 196,954 ticks, JDK 21)

Profiled with JFR over the whole corpus; only changes without behaviour change (`corpus-fingerprint.txt` byte-identical
before and after, all tests green).

| Checks alone, per client tick | CPU | Allocation |
|---|---|---|
| Whole corpus, before (main @ 87416c5) | 2.39 µs | 495 B |
| Whole corpus, after | 1.93 µs | 208 B |
| Legit traces only, before | 1.92 µs | 240 B |
| Legit traces only, after | 1.63 µs | 84 B |

`PerfGuardTest`: `alloc.checks` 495 → 200 B/tick on JDK 21 and 806 → 339 B/tick on CI's JDK 17; `alloc.prediction`
11.8 → 3.4 (JDK 21) and 10.9 → 8.9 (JDK 17). Both baselines are lowered, so the gain is kept. Heap per connection
unchanged (about 130 KB).

What was changed:
- KeepSprintA/B, VelocityA/B/C/F: the detail text (`String.format`) is only made when a verdict becomes a violation.
  Before, it was formatted at every hit and every knockback candidate, also when the player passed (over half of all
  allocation).
- SpeedA/B/C and FlyA/B: the verdicts from the network thread to the main thread are reused (a pool that grows at most
  to what was queued at once), and the box sits in the verdict: no allocation per tick during normal movement.
- KeepSprint: the 8 input directions are computed once per verdict instead of in each of about 30 `miss` calls (same
  expression, so bit-identical numbers); `axisCut` makes no arrays.
- `LatencyTracker.medianRttNanos`: the window is kept sorted on every answer (binary search + move ≤ 64) instead of
  sorting 64 numbers every time a check asks for a new round trip.
- WallB (`PlayerCovers`, `EntityWallChecks`): eye and target boxes and cover boxes are reused; no lambda per hit.
- KillAura `MouseStep`: reused scratch array.
