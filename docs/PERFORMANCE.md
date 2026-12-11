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

## Load test: `ServerLoadTest` (200 players)

A full server, offline: 200 simulated players, each a corpus trace (in its own shuffled order, the next trace joins on
the slot when one ends) replayed side by side one server tick (50 ms) at a time through every check
`CheckService.attach` registers for a 1.8 client, plus the main-thread drains `WallService` runs once per server tick
(motion checks, PhaseA, PredictionA, WallA, InteractA) against the trace's blocks. On top of its own trace every player
sees N other simulated players walking around it (spawn, then one relative move per server tick each), so the per-entity
tracking (`TrackedPlayer`) costs what it costs on a crowded server. Runs as its own CI step after the jar is uploaded
(report in the log and the step summary) and opt-in locally:

```
SERVER_LOAD=1 ./gradlew :replay:test --tests '*ServerLoadTest*' [-Dload.players=200 -Dload.visible=20,199 -Dload.ticks=1200]
```

Reports per scenario: packet CPU per server tick (the network threads; trace decoding subtracted by a second run with a
no-op sink), main-thread drain time per server tick (p50/p99/max), allocation (KB per tick, MB/s, GCs), heap retained per
player, and a fingerprint of every flag in order: a pure performance change leaves it unchanged. The build fails only
far above today's cost on a CI runner: main thread over 30 ms per tick, packets over 15 µs per player per tracked player, or heap over
400 KB + 16 KB per visible player. Not covered: the platform layer (PacketEvents decoding, Bukkit block reads, anti-ESP,
alerts); `/ac perf` measures those live.

Measured 2026-12-11 (JDK 21, 4 cores, 600 ticks after 200 warm-up, after the change below):

| 200 players | Packets (network threads) | Main thread per tick | Allocation | Heap |
|---|---|---|---|---|
| 20 visible each | 21 ms CPU per tick (0.42 core) | 6.1 ms (12 % of 50 ms), p99 11.6 | 5.3 MB/s | 471 KB/player = 92 MB |
| 199 visible each | 158 ms CPU per tick (3.2 cores) | 6.1 ms (12 %), p99 11.3 | 10.2 MB/s | 1.4 MB/player = 281 MB |

The CI runner (2 cores, JDK 17) is slower: main thread 17.6 ms per tick with 20 visible (p99 40.6) and 15.9 ms with
199, packets 8.6 and 6.6 µs per player per tracked player; heap the same. The ceilings are set from those numbers.

What it showed:
- Visible moving players dominate the packet side: about 4 µs per viewer per visible moving player per client tick.
  Every move a viewer may or may not have processed when its client tick ended (`seqBefore == acked`) splits each of
  that entity's branches in two, and a player who moves every tick keeps it at `MAX_BRANCHES` (32). The cost is the
  model, not waste: fewer branches would change what Reach/Hitbox accept. On a real server it runs on the Netty threads
  (parallel, not the main thread), but 100 players in one spot cost about two cores.
- `TrackedPlayer.emit` took 74 % of all CPU. Its nearest-branch scan took a square root for every compatible branch;
  it now compares squares and takes the root only when the square improves (a candidate that is not closer in squares
  cannot be strictly nearer), so the winner and its distance are bit for bit the same. 5.1 → 3.6 µs per entity tick in
  isolation (-30 %); corpus fingerprint and load-test fingerprints identical.
- The main thread costs about 30 µs per player per server tick, most of it PredictionA's movement search (about 45
  physics simulations per client tick): 6 ms per tick at 200 players.
- Tried and dropped (slower): swapping the branch generations by reference instead of copying, and hashing the
  next generation by merge key.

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
