# Performance

## Live on the server: `/ac perf`
- `/ac perf`: the anticheat's own usage since the last reset: packets in and out on the network threads (count/s,
  average in µs, max, share of one CPU core) and all of the plugin's main-thread work per server tick (average in ms,
  share of the 50 ms tick, the most one tick took, and KB the main tick allocates), split into its parts
  (`Perf.Part`): transactions, checks against the world (the drains, waiting for their lanes included), auto-replay
  blocks, trace blocks, hit validation, alerts, other (probes, bans, alts, guards, margins, menus). Main-thread time is
  wall time: what the plugin holds the tick up, which is what lags a server. Always on: one `System.nanoTime` pair per
  packet and per piece of main-thread work in striped counters (`LongAdder`), no allocation, no lock. The main tick's
  allocation is measured with the thread's allocation counter (two lookups per server tick, not per packet). The last
  line shows the heap and how many GCs (and ms) the whole JVM has run in the period.
- The per-tick work runs in one scheduler task (`MainTick`) in a fixed order: transactions, drains, auto-replay blocks.
  Everything else the plugin runs on the main thread goes through `MainTick.timed(part, task)`, so nothing is left out.
  Before 2026-12-19 only the drains were counted, and divided by ticks plus hits (hit validation added a count per hit).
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
`CheckSet` registers for a 1.8 client in the plugin, plus the main-thread drains `WallService` runs once per server tick
(motion checks, PhaseA, PredictionA, WallA, InteractA) against the trace's blocks, read as the plugin reads a 1.8 client's
(`PlayerBlocks`). On top of its own trace every player
sees N other simulated players walking around it (spawn, then one relative move per server tick each), so the per-entity
tracking (`TrackedPlayer`) costs what it costs on a crowded server. Runs as its own CI step after the jar is uploaded
(report in the log and the step summary) and opt-in locally:

```
SERVER_LOAD=1 ./gradlew :replay:test --tests '*ServerLoadTest*' [-Dload.players=200 -Dload.visible=20,199 -Dload.ticks=1200 -Dload.spread=16 -Dload.modern=30]
```

The first load runs once more with 30 % 1.9-1.21 clients (`-Dload.modern` for one share only): the packet fuzzer's
vanilla clients, one per release, through the checks `CheckSet` gives a ViaVersion client, with CPU and allocation split
per client group. They are played by a class loader of their own: the fuzzer's world class in the same `PlayerPhysics`
made the measured checks' block reads megamorphic and PredictionA 28 % dearer, which no server sees.

Reports per scenario: packet CPU per server tick (the network threads; trace decoding subtracted by a second run with a
no-op sink), main-thread drain time per server tick (p50/p99/max), allocation (KB per tick, MB/s, GCs), heap retained per
player, and a fingerprint of every flag in order: a pure performance change leaves it unchanged. The build fails only
far above today's cost on a CI runner: main thread over 30 ms per tick, packets over 15 µs per player per tracked player, or heap over
400 KB + 16 KB per visible player. Not covered here: the platform layer (PacketEvents decoding, Bukkit block reads,
anti-ESP, alerts); `LivePerfTest` below measures it on a real server.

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
- An update that may leave an entity in two states (a teleport near it, one that restates its target) is walked once
  for each state it can be in, at most 4 (`UpdateWalk`), however many updates one tick handles. A tick handles at most
  32,768 updates and successors for one entity and 262,144 for all of a viewer's (`Generation`); past that an entity's
  view is the box of every place it can be shown at. 200 moving players take about 20,000.
- The main thread costs about 30 µs per player per server tick, most of it PredictionA's movement search (about 45
  physics simulations per client tick): 6 ms per tick at 200 players.
- Tried and dropped (slower): swapping the branch generations by reference instead of copying, and hashing the
  next generation by merge key.

## Coarse tracking of far players (2026-12-15)

An entity more than `EntityTracker.COARSE_DISTANCE` (24 blocks until 2026-12-21, now 12: see the 100-player section) from the
viewer horizontally merges every compatible branch (same update count, steps left and target) into one, however far
apart, with a radius covering both (`TrackedPlayer.tick(acked, coarse)`). The reconstruction stays complete (sound), so
nothing it could show is lost; it is only wider. Branches of one kind share target and step, so the extra radius shrinks
by a third every tick once the entity is within that distance again: walking or running into reach takes dozens of ticks,
by which time it is far below the merge tolerance (`TrackedPlayerTest.coarseTrackingCoversEveryExactCandidate...`).
Every reader of branches (Reach/Hitbox, KillAura scans, HitSelect, Wall covers) only looks within about 6 blocks.

`-Dload.spread=N` spawns the visible players within N blocks on each axis (default 16, as before; Spigot's player
tracking range is 48). 200 players, 199 visible, 200 ticks, JDK 21, 4 cores, packet CPU per server tick:

| Spread | Before | After | Fingerprint |
|---|---|---|---|
| 16 blocks | 224 ms | 194 ms (-13 %) | 8f3b7d44379cb88d, unchanged |
| 48 blocks | 209 ms | 80 ms (-62 %) | f90a9c463bb9afb6, unchanged |

Corpus and simulator baseline unchanged.

## Compact branch store (2026-12-19)

`TrackedPlayer.emit` (now `EntityInterpolation`) was 71 % of all packet CPU in the load test with 199 visible players (JFR). Three changes, none
of which changes a single bit a check reads:
- Branches live in one `double[]` (7 per branch: position, target, radius) and one `long[]` (updates applied and
  interpolation steps left) instead of 18 arrays. The next generation is built in one `Generation` per
  viewer, shared by its player and mob trackers (they tick one after the other), instead of a second set of arrays in
  every tracked entity.
- The nearest-compatible scan only visits successors with the same update count, steps left and target: they are
  chained per merge group in the order they were made, so the winner (the first nearest) is the same. Before, every
  successor was compared (23 on average at the branch limit) to find the about 9 compatible ones.
- The interpolation step divides only when 3 steps are left. Dividing by 1 or 2 is exact, so those take `+ (t - p)`
  and `* 0.5`, which give the same double.

Same results, checked four ways: `TrackedPlayerGoldenTest` folds every value a check can read (branches, radii,
flags, fresh views) over 600 random scenarios (branch limit, lost tracking, near and far teleports, coarse ticks,
shared generation) into one fingerprint, the same with the old class. During development a copy of the old class
was compared bit for bit after every tick over 3,000 such scenarios. The corpus fingerprint
(`corpus-fingerprint.txt`, 16,593 lines) is byte-identical, the simulator baseline is unchanged, and so are the load
test's fingerprints below.

Isolated, at the branch limit (31.6 branches): 3.75 → 2.55 µs per entity tick (-32 %). Load test, 200 players, 600
ticks after 200 warm-up, spread 16, JDK 21, 4 cores, same machine and run:

| 200 players | Packets before | Packets after | Heap per player before | Heap per player after | Fingerprint |
|---|---|---|---|---|---|
| 20 visible each | 14.7 ms | 12.5 ms (-15 %) | 478 KB | 430 KB (-10 %) | af15af6af6a0ce1c, unchanged |
| 199 visible each | 127.6 ms | 93.2 ms (-27 %) | 1,447 KB = 283 MB | 940 KB = 184 MB (-35 %) | 8696ab5a886d4835, unchanged |

Not done, because it would change results: exact tracking only within about 8 blocks and for recent opponents. A
coarse (merged) view only becomes exact again as its extra radius shrinks by a third per tick, and from 8 blocks a
running or knocked-back player is in reach long before that; Reach/Hitbox would judge against a wider box. The 24
blocks of coarse tracking above stay. Sharing the update queue between viewers was not done either: it is about 15 %
of an entity's memory, its transaction numbers are per viewer, and viewers run on different network threads.

## Empty slots and KeepSprint's fit (2026-12-22)

A profile of all checks on the legit corpus (JFR, PredictionA left out) put 0.9 of 7 µs per client tick in loops over
empty slots: both entity trackers start with 128 slots for about two players, and the entity tick, TriggerBotA's
crosshair scan and HitSelect visited every slot on every tick. KeepSprint's fit was the next (0.5 µs). None of the
changes moves a bit a check reads:
- `IntObjectMap.next(from)` finds the next used slot from a bit per slot, 64 at a time, in the same order. The checks'
  loops (`EntityTracker.forEach`) use it.
- A sprint hit the vanilla slowdown explains is no longer tried against 50 other factors that only a failure reads.
- The input fit follows four axes both ways instead of eight directions, and takes one square root instead of nine
  (`KeepSprintFitTest`: the same distance bit for bit for every yaw of the sine table).

Least ns per client tick over three alternating runs, legit corpus, JDK 21, 4 cores (trace reader included):

| Checks | Before | After | Above the context |
|---|---|---|---|
| None (the context) | 1,513 | 1,501 | |
| KillAura | 2,226 | 2,067 (-7 %) | 713 -> 566 |
| HitSelect | 1,642 | 1,534 (-7 %) | 129 -> 33 |
| KeepSprint | 1,861 | 1,661 (-11 %) | 348 -> 160 |
| All but PredictionA | 4,819 | 4,309 (-11 %) | 3,306 -> 2,808 |

Every flag of the corpus and of 120 fuzzed sessions (505,000 ticks, 250,000 flags) is the same, in the same order, with
the same text.

The entity tick's own loop still visits every slot. `next` there saves another 250 ns of the context, but the JMH budget
divides every row by `ReplayBench family=none`, which is that context: with it a sixth faster, every other row looks
slower and the job fails. The budget has to allow for a faster context first.

## Parallel drains (`drain-threads`, 2026-12-13)

The main-thread drains (PredictionA, Velocity/KeepSprint/NoSlow, Phase, WallA, InteractA) run once per
server tick on a small pool (`ParallelDrain`): the main thread hands out the players, takes its own share and waits
until all are done. While it waits the server does nothing else, so the world does not change and every drain reads
exactly what it read on the main thread alone; each player is still drained by one thread at a time. What happens
after the drains and changes the world (setbacks, safe positions: `guard`) stays on the main thread, after the run.
Per thread a lane holds its own block/motion/prediction views; the shared state they read (recent block changes,
piston cells) is only written by the main thread between runs. `drain-threads: auto` is half the cores, at most 3;
`0` turns it off.

Entity scans are the exception to "reads are safe" (#144, 2026-12-21): Spigot 1.8.8 keeps each chunk section's
entities in `UnsafeList`, whose iterators are pooled per list, so two lanes scanning the same chunk could share one
iterator (`Drain failed: NoSuchElementException` in the live test, which skipped that player's drain for the tick).
The lanes' three scans (PredictionA's boats and minecarts near the player, the motion view's `alone` and
`unsupported`) go through `EntityScans`, which lets one lane scan at a time; the result is a fresh list, read without
the lock. `EntityScansTest` runs the prediction and motion views on 4 lanes against a world that counts overlapping
scans (1,187 of 1,200 overlapped before, 0 after) and fails if any other plugin code scans entities outside it.
Cost: one uncontended monitor per scan (tens of ns); the scans themselves are unchanged, only no longer overlapped,
and run at most once per player and drain for PredictionA plus once per motion judgment that reaches the entity test.

`ServerLoadTest` drains through the same pool (`-Dload.drainThreads`, default auto) and reports both the CPU of the
drains and what the main thread waits. The flags' fingerprint is per player and folded in player order, so it is the
same with 0 and 3 threads (checked: `a251e94f7e514df4` / `26c6ceeb773d432e` both ways).

The load test now runs without JaCoCo (`SERVER_LOAD=1` or `CORPUS_BENCH=1` turn it off): its probe arrays are shared
per class, and with several threads writing them the parallel run measured cache contention (10x slower with one
worker). The earlier numbers above included JaCoCo's serial overhead too.

Measured 2026-12-13 (JDK 21, 4 cores, 300 ticks after 100 warm-up, no JaCoCo; this container is slower than the one
above):

| 200 players | Drains, CPU | Main thread waits, 0 workers | Main thread waits, 3 workers |
|---|---|---|---|
| 20 visible each | 12.5-14.4 ms | 13.7 ms (p99 24.8) | 4.7 ms (p99 12.8) |
| 199 visible each | 10.4-13.1 ms | 11.5 ms (p99 20.7) | 3.9 ms (p99 9.5) |

### Main thread with 40 bots (2026-12-24)

Wall-clock profile (async-profiler) of the main thread and the lanes in `LivePerfTest`, 40 bots, 4 cores. Of 0.53 ms per
tick in the drains the main thread was parked for 0.22 ms, waiting for workers, and spent 0.04 ms waking them; with 0, 1
and 2 workers the drains took 0.79, 0.77 and 0.86 ms. Reading blocks was the next largest: `BlockSync`'s lock once per
block, although the client held the world's own state in the whole box around the player.

- `ParallelDrain` starts alone. After 8 items it judges the rest by what they took and wakes one worker per 0.3 ms
  left beyond its own share, so a small server's tick stays on the main thread and a long one still gets every worker.
- `BlockSync.untouched` answers for PredictionA's whole box at once (no change, ghost or missing chunk in it); only
  a box with a change in it is asked block by block.
- `Session.drained` holds the checks the main thread asks for on every tick as fields; box shapes use a scratch per
  `BoxList` instead of a `ThreadLocal`.

| 40 bots, `/ac perf`, ms per tick | Before (3 runs) | After (8 runs) |
|---|---|---|
| Checks against the world | 0.92-1.23 | 0.63-0.76 |
| Transactions | 0.08-0.10 | 0.05-0.08 |
| All of the main thread | 1.17-1.48 | 0.73-0.99 |

The main thread's own CPU time is about the same: it does the work it used to wait for, and the workers do less. In
`ServerLoadTest`, which has nothing else running, the wait is the same within the noise: 200 players 3.1 → 2.9-3.1 ms,
40 players 0.9 → 1.1 ms. Flags are unchanged: the load test's fingerprints are the same (`846f806ca9d0b041` with 200
players, `982fbad365a821d7` with 40), and 1.8 million blocks read both ways in the live test gave no difference.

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

## Platform layer on a real server (`LivePerfTest`, CI job `Live-test (legit)`)

40 bots (fighter/target pairs 16 blocks apart) on PaperSpigot 1.8.8, once on plain Paper and once with PacketEvents +
plugin; 15 s warm-up, 30 s window, server CPU per thread group from `/proc/<pid>/task` (docs/LIVE-TEST.md). Fails only
far above today's cost: over 60 % of a core extra (JIT left out) or 5 ms extra per tick on the main thread.

Measured 2026-12-19 (sandbox, 4 cores, bots on the same machine), ms CPU per second:

| Threads | Plain Paper | + PacketEvents + plugin | Extra |
|---|---:|---:|---:|
| Server thread | 30 | 73 | +43 |
| Netty | 199 | 353 | +154 |
| Cryon threads | 0 | 16 | +16 |
| GC | 2 | 7 | +5 |
| JIT (warm-up) | 51 | 119 | +67 |
| Total | 287 | 572 | +285 |

Main thread per tick 1.50 → 3.67 ms; RSS 866 → 1032 MB. `/ac perf` in the same window counts 0.71 ms per tick on the
main thread and 75 ms/s on the network threads: about half the measured extra is outside its timers (PacketEvents'
own decoding and wrapping, Bukkit events, the per-tick transactions and their encoding). That gap is the next
optimisation target.

## JMH (2026-12-20, independent review)

`replay/src/jmh/` holds JMH benchmarks (JMH 1.37, compiled by `check`, run only on request):

- `ReplayBench`: the corpus's legit traces (69,252 client ticks; `-p set=all` adds the cheat traces) replayed through
  `BenchSession`, which wires every check `CheckRegistry.attach` registers for a native 1.8 client in its order (as
  `ServerLoadTest` does) and runs the main-thread drains after every client tick against the trace's
  blocks. `-p family=<X>` registers only one check class (simple name without `Checks`: `Wall`, `Prediction`,
  `Combat`, `HitValidator`, ...); `none` is the context alone (trace decoding, `PlayerContext`, entity tracking, the
  test's block world) and `all` everything. A family's cost is its row minus `none`.
- `TrackedPlayerBench`: one viewer's client tick of one visible moving player, at the branch limit (`lag=1`) and
  settled (`lag=0`), exact or coarse.
- `ModernMovementBench`: PredictionA's tick for a 1.9+ client, one sent packet per op (below).

```
./gradlew :replay:jmh --args="ReplayBench -p family=none,all,Wall"     # -> replay/build/jmh-results.txt
./gradlew :replay:jmh --args="TrackedPlayerBench"
```

`BenchMain` adds the GC profiler and divides `ReplayBench` by the client ticks, so the table is ns and bytes per client
tick. `CorpusBench` and `PerfGuardTest` wire 25 of the 55 check classes `CheckRegistry.attach` registers (no WallA/C, PhaseA,
InteractA, ClientChecks, CrasherA, PacketOrder, ...; PredictionA only in `PerfGuardTest`), so they did not see the largest allocation
below.

**CI budget** (`./gradlew :replay:jmhBudget`, job `JMH-budget` in `daily.yml`, once a day on `main` and by hand on a
branch): the packet path as the plugin wires it (`all`),
PredictionA's tick (`Prediction`), reach and hitbox (`Combat`, `HitValidator`), the backtrack and lag history
(`BacktrackWait`, `FightLift`, `Lag`), `Wall`, `KillAura`, `TrackedPlayerBench` and `ModernMovementBench`
(`protocol=340,767 client=legit,worst`) against
`replay/src/jmh/resources/jmh-budget.properties`, per Java major version. The build fails if a time rises more than
10 % or an allocation more than 10 % + 2 B. Times are compared as measured, against the base commit on the same machine;
allocation is measured in separate short forks with escape analysis off
(`-XX:-DoEscapeAnalysis`) and compared as measured. With escape analysis on, what C2 removes depends on compile order:
`family=all` measured 369-434 B per tick between runs of the same code on one machine. With it off, the figure is every allocation the code makes (`all` 496 B, `none`
332 B on main e0382b4) and identical to the tenth of a byte across runs and CPU counts, so an allocation failure is a
new allocation, even one C2 might hide on some runs. Over its time budget, everything is measured once more, and a time
fails only if it is over both times. A run whose own error (JMH's 99.9 % interval) is above 10 % cannot tell 10 % apart, so its error is
allowed on top: `ModernMovementBench` compiles to 31 or 39 µs per tick, by fork (run 463: a base with one of each,
±17 %, failed a head that had not ±17 %, failed a head that had not touched it). On CI every `ReplayBench` and `TrackedPlayerBench` row is within 5 %, so
their limit stays 10 %. Two forks that agree on the slower code still missed the budget by 19 % (run 506, base and head
with the same plugin code; the base's own two forks 14.7 and 21.6 µs; `-Xbatch` and C2 alone vary as much). So
`ModernMovementBench` is judged by its work: the one-tick simulations `MovementPredictor` runs per packet, exact and the
same on every machine, may rise 10 %; its time may rise 50 %, for a simulation that itself becomes much dearer (the
code it shares with 1.8 is held to 10 % by `ReplayBench family=Prediction`).

Only one machine's times are comparable. Between two GitHub runners even the ratios between the same code's rows differed
by up to 39 % (`TrackedPlayerBench lag=0` 0.019 and 0.027 of `none`, `KillAura` 1.49 and 1.79), and the runner's JDK 17
allocated about 50 B per tick more in `family=all` than this container's (546.7 and 497.4; `none` and every single family
matched to 1 B). So the CI job first measures the base commit (the last build of `main` that passed, or where the branch left `main`) on its own runner
(`-Pbudget=update -Pbudget.file=<file>`) and checks the head against that (`-Pbudget.file=<file>`), time and
allocation. Where the base has no benchmarks, it checks against the committed file, which holds no
times: allocation only, time shown. The committed JDK 17 values come from a CI run, JDK 21 from a container. The job takes
about twice as long (two measurements).

Until 2026-12-22 every time was divided by `family=none` of its own run. On main 67f73630 that one row was slow in the
base (86.3 ms, slower than `Combat`, which does strictly more; 78.3 in the head), so ten of the eleven others were 10-22 %
over budget while their times had not moved (`Combat` 81.6 and 81.5 ms, `Wall` 86.5 and 87.0). Over 97 CI runs,
base and head compared three ways:

| Compared | Median row's difference | 99 % within | A row 12 % slower: caught | 15 % | 20 % |
|---|---:|---:|---:|---:|---:|
| divided by `none` | 1.1 % | 14.0 % | 81 % | 92 % | 97 % |
| divided by the median of all rows | 0.8 % | 9.3 % | 84 % | 96 % | 99.5 % |
| as measured | 0.9 % | 9.8 % | 86 % | 96 % | 99 % |

As measured also sees what any division hides: the shared context, and every row with it, getting slower. One row in about
230 was more than 10 % over by chance in a single measurement, hence the second; `JmhBudgetTest` holds that run. A time
failure close to 10 % can still be chance; allocation failures are real. Every row includes the base (about 1.5 µs per tick), so the time budget
catches a family that becomes about 150 ns per tick dearer, not 10 % of a family that costs 50 ns. After a
deliberate change in allocation: `./gradlew :replay:jmhBudget -Pbudget=update` and commit the file. To judge time locally:
`-Pbudget=update -Pbudget.file=/tmp/base.properties` on `main`, then `-Pbudget.file=/tmp/base.properties` on the branch. A Java version without values
(the first CI run on a new JDK) is only reported.

Per family, legit traces, JDK 21, 4 cores, before the WallA/C change below (`none` = 1,078 ns and 159 B per tick;
drain families include about 100 B/tick of the test's block world, which `none` did not have then and now does):

| Family | ns per tick | B per tick | | Family | ns per tick | B per tick |
|---|---:|---:|---|---|---:|---:|
| all | 11,222 | 440 | | VelocityHit | 409 | 1.5 |
| Prediction | 7,683 | 101 | | ChestStealer | 158 | 1.5 |
| Wall | 1,152 | 388 | | Timer | 147 | 1.4 |
| KeepSprint | 783 | 109 | | KnockbackDisplace | 141 | 1.5 |
| KillAura | 692 | 1.5 | | BacktrackWait | 134 | 1.5 |
| Velocity | 520 | 101 | | HitSelect | 133 | 1.5 |
| Phase, Speed, Fly, NoSlow, Interact | 447-481 | 101-113 | | every other family | under 125 | under 5 |

`TrackedPlayerBench`: 2.1 µs per entity tick at the branch limit (31.6 branches), 28 ns settled, 133 ns coarse at the
limit; 0 B in every case.

## Modern server, 40 clients (`LiveModernPerfTest`, Paper 1.21.11, 2026-12-30)
Plain Paper against Paper with Cryon, 30 s each on 4 cores shared with the clients
([LIVE-TEST.md](LIVE-TEST.md), `-Dlive.scenario=modernperf`). The clients move by the game's own physics; 30 fight in pairs,
10 run, dig and build, and every check of `ModernCheckSet` runs. CPU in ms per second:

| Threads | Without | With | Difference |
|---|---:|---:|---:|
| Server thread | 345 | 371 | +27 (1.3 ms per tick) |
| Network | 714 | 1001 | +288 |
| Garbage collection | 87 | 142 | +55 |
| All | 1286 | 1742 | +457 |

Memory: 1,653 MB without, 1,768 MB with. `/ac perf` shows 3.8 ms of each tick, waiting for a free core included; it
allocates 13 KB per tick. A profile (JFR) finds no hot spot: on the server thread PredictionA is four fifths of Cryon's
part, spread over the engine's steps, and on the network threads the checks of a client's tick are 18 % of all, PacketEvents
around every outgoing packet most of the rest.

## A whole server for a long time (`LiveSoakTest`, 2026-12-28)

Paper 1.8.8, Java 8, 1 GB heap, 4 cores shared with the bots; pairs of duelling bots, most in sight of each other, 180 s
measured per phase ([LIVE-TEST.md](LIVE-TEST.md)). No tick took 50 ms in any phase; the machine was 70 % idle.

| 40 bots | Whole tick, mean / p99 / longest | Cryon on the main thread | Network threads | Cryon's own threads |
|---|---|---|---|---|
| Fight | 4.4 / 10.9 / 35 ms | 1.40 ms per tick | 592 ms/s | 30 ms/s |
| The same, `/cryon record on` | 4.1 / 10.7 / 17 ms | 1.30 ms per tick | 534 ms/s | 49 ms/s |
| Ten logins a second, recorded | 10.4 / 28.1 / 42 ms | 1.74 ms per tick | | |

Recording costs the main thread nothing that can be measured, and 29 MB in those 3 minutes. Memory after everyone has left stays
the same from phase to phase (84-86 MB). 80 bots left the machine 3-5 % idle, still at 19.9-20 TPS; the ticks over 50 ms
there fell together with the JVM's own GC stops.
