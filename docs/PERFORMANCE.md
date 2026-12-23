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
`CheckService.attach` registers for a 1.8 client, plus the main-thread drains `WallService` runs once per server tick
(motion checks, PhaseA, PredictionA, WallA, InteractA) against the trace's blocks. On top of its own trace every player
sees N other simulated players walking around it (spawn, then one relative move per server tick each), so the per-entity
tracking (`TrackedPlayer`) costs what it costs on a crowded server. Runs as its own CI step after the jar is uploaded
(report in the log and the step summary) and opt-in locally:

```
SERVER_LOAD=1 ./gradlew :replay:test --tests '*ServerLoadTest*' [-Dload.players=200 -Dload.visible=20,199 -Dload.ticks=1200 -Dload.spread=16 -Dload.modern=30]
```

The first load runs once more with 30 % 1.9-1.21 clients (`-Dload.modern` for one share only): the packet fuzzer's
vanilla clients, one per release, through the checks `attach` gives a ViaVersion client, with CPU and allocation split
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

`TrackedPlayer.emit` was 71 % of all packet CPU in the load test with 199 visible players (JFR). Three changes, none
of which changes a single bit a check reads:
- Branches live in one `double[]` (7 per branch: position, target, radius) and one `long[]` (updates applied and
  interpolation steps left) instead of 18 arrays. The next generation is built in one `TrackedPlayer.Generation` per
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
empty slots: both entity trackers start with 128 slots for about two players, and the entity tick, KillAuraI's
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
- VelocityChecks (2026-12-20): knockbacks in flight, candidate boxes and judgements are pooled, and judgements go to
  the main thread and back through two lock-free single-producer rings (`SpscRing`) instead of a `synchronized`
  queue: about 3.8 KB allocated per knockback on the network thread before, 0.5 B after (`VelocityAllocationTest`,
  5,000 knockbacks with and without the checks). `PerfGuardTest` `alloc.checks` 249 → 239 B/tick (JDK 21).
  From a second review the same day: VelocityB/F find the miss on both axes and on each axis alone in one pass (was six
  calls a tick per velocity in flight), the eight key directions once per tick, and squared distances with one root
  per result instead of one per direction and input length (bit-identical results); VelocityE counts its window as
  outcomes enter and leave instead of rescanning 50.
  From 2026-12-21 (VelocityJ, #124): the ticks after a knockback are judged by C, H and J with the same box, which the
  main thread now asks the view about once per drain instead of up to three times. VelocityJ itself allocates nothing
  per tick (its judgements are pooled: 0.5 B per knockback in `VelocityAllocationTest`, as before). `CorpusBench`
  (121 traces, 198,310 ticks per round, two runs each): checks alone 2,781 / 2,929 ns per tick on `main`, 2,942 /
  2,949 with VelocityJ (the noise between two runs of the same code is larger than the difference); allocation 239-241
  B per tick on both.

## Review 2026-12-20 (external review, 100-player target)

- **PredictionA worst case**: corpus measured per predicted tick: mean 46 simulations, max 3,456 (`lagrange-drip-delay100-alfa`); 99.9 % under 2,048. The only multiplier a client controls for free is attacks per tick (slowdowns 0..8). 1.8.9 slows only attacks with knockback `i > 0` (Knockback level, +1 while sprinting) and the first stops the sprint, so without a Knockback item on the hotbar (seen at any attack in the last 200 ticks) a tick is searched with 0-1 slowdowns: 8 attacks cost 2x, not 9x (`AttackSlowdownBoundTest`). One tick may read at most 40,000 blocks (2026-12-23, below): a cheat cannot use that to go unjudged, because what it adds by itself (eight hits, an unsure item, two knockbacks) is mostly cut before the move (`WorstTickTest`). `/ac info` shows the most simulations one tick took.
- **PredictionA, blocks per simulation** (2026-12-22, #237): the other factor of the worst case. A simulation reads every block on the way of the move it tries, so the prediction follows a client only through moves of up to 10 blocks and simulates none above 40 on an axis (`docs/checks/prediction.md`, Cost). Ordinary movement costs what it did: simulations per tick unchanged in `PerfGuardTest`.
- **PredictionA, the worst tick** (2026-12-23): a client beside stairs, slabs, ice and fences that leaves positions out and then moves too far, with its item and its speed unsure, warm JVM, one tick at a time, protocol 47:

  | Knockbacks it may have taken | Mean before | now | Worst before | now | Most block reads before | now |
  |---|---|---|---|---|---|---|
  | none | 0.24 ms | 0.07 ms | 6.0 ms | 1.0 ms | 163,428 | 40,344 |
  | 1 | 0.70 ms | 0.23 ms | 16.8 ms | 1.6 ms | 327,576 | 42,482 |
  | 8 | 3.15 ms | 1.26 ms | 19.1 ms | 4.1 ms | 543,231 | 45,805 |

  Eight such players in one fight, each knocked back by all the others, in the same tick on one lane: mean 2.7 ms, p99 5.0 ms, worst 6.6 ms; with items and speeds unsure as well 6.3, 11.8 and 13.7 ms. Three things do it: an input that cannot end near the client stops before its move, what the blocks around a start do to every input from it is looked up once, and all inputs of a tick share a cap of 40,000 reads. The first two change no verdict (`WorstTickTest` plays them against the plain search); a tick that reaches the cap is possible, never a miss.
- **BlockSync**: `chunks`, `blocks` and `ghosts` are `LongObjectMap`s (no boxed `Long` per lookup in the per-cell `clientState`); pruned block records are reused (up to 1,024) instead of a `new long[11]` per block change.
- **Failures**: a check listener that throws on the network thread is reported (rate-limited, `FailureLog`) and the packet's other listeners still run (`ListenerFailures`; tests and replays still throw). One session's drain setup or setback failing no longer skips the other sessions.
- **Not changed**: packet floods are already capped before the checks by CrasherA (200 a second, burst 2,000: packets beyond it reach no check). Bukkit reads on the drain lanes are by design (the main thread waits in `ParallelDrain`); `getLocation` now fills a lane's `Location`. `getBlockAt(..).getData()` stays for data-dependent blocks (Bukkit 1.8 has no other way to read the data), once per cell per tick.

## Platform layer on a real server (`LivePerfTest`, CI job `Live-test`)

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

### Main thread: where the gap was (2026-12-19)

Profiled with async-profiler on the plugin's server during `LivePerfTest` (`docs/LIVE-TEST.md`). The plugin's share of
the main thread was two thirds auto-replay's block sampling, one third the drains, a little the transactions:

- **Auto-replay blocks** (`ReplayService` → `TraceBlocks.scan`): for every player flagged in the last 30 s (any flag,
  test checks too: on a fighting server nearly everyone, at most 16 a tick) every cell of a 9x9x8 box was read each
  tick through `World.getBlockAt` (a chunk lookup that also touches the unload queue, per cell) and written into a
  boxed `HashMap<Long, Integer>`: 44 % of the main thread's samples, and not in `/ac perf` at all. Now: the chunks
  are looked up once per scan (at most 2 x 2), a cell that still holds what the last scan read there skips the map (a
  16x16x16 window by position), and the map is a primitive `LongIntMap`. The same cells in the same order are written
  (`TraceBlocksTest` checks it against the old scan over 40 random walks with changing blocks, chunks, worlds and
  segment resets). The chunks are looked up on the main thread and the cells read on the drain lanes while it waits.
- **Transactions**: 40 `sendPacket` calls a tick from the main thread, each a task on the connection's event loop
  that wakes it (an `eventfd` write). Now the ids are decided on the main thread as before and the writes go in one
  task per event loop (`Pinger`): 0.19 → 0.09 ms a tick at 40 players.
- **`/ac perf`** only timed the drains and divided them by ticks plus hits (hit validation recorded a count per hit),
  so it showed about half. Now every main-thread part is counted per server tick (above).

Same machine, same load (40 bots, 4 cores, Java 8 server), plain Paper vs. Paper + PacketEvents + plugin:

| | Server thread, plain | + plugin | Extra per tick | `/ac perf` main thread |
|---|---:|---:|---:|---:|
| Before (main @ 830b123) | 43 ms/s | 90 ms/s | 2.37 ms | 1.18 ms (drains only, per tick or hit) |
| After | 42 ms/s | 69 ms/s | 1.35 ms (-43 %) | 2.21 ms (all of it, wall time) |

`/ac perf` now shows more than the main thread's extra CPU: it is wall time, and the main thread waits (parked) while
the lanes finish their drains. Its parts in that run: drains 1.61 ms, auto-replay blocks 0.46, transactions 0.09,
other 0.05. What is left is the drains, half of it PredictionA's movement search on the lanes. Flags are unchanged: no
check code changed (corpus, simulator and live test as before).

## JMH (2026-12-20, independent review)

`replay/src/jmh/` holds JMH benchmarks (JMH 1.37, compiled by `check`, run only on request):

- `ReplayBench`: the corpus's legit traces (69,252 client ticks; `-p set=all` adds the cheat traces) replayed through
  `BenchSession`, which wires every check `CheckService.attach` registers for a native 1.8 client in its order (as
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
tick. `CorpusBench` and `PerfGuardTest` wire 25 of the 55 check classes `CheckService.attach` registers (no WallA/C, PhaseA,
InteractA, ClientChecks, CrasherA, PacketOrder, ...; PredictionA only in `PerfGuardTest`), so they did not see the largest allocation
below.

**CI budget** (`./gradlew :replay:jmhBudget`, job `JMH-budget`): the packet path as the plugin wires it (`all`),
PredictionA's tick (`Prediction`), reach and hitbox (`Combat`, `HitValidator`), the backtrack and lag history
(`BacktrackWait`, `BacktrackStep`, `Lag`), `Wall`, `KillAura`, `TrackedPlayerBench` and `ModernMovementBench`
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
matched to 1 B). So the CI job first measures the base commit (the PR's base, or the previous `main`) on its own runner
(`-Pbudget=update -Pbudget.file=<file>`) and checks the head against that (`-Pbudget.file=<file>`), time and
allocation. Where the base has no benchmarks, or on a manual run, it checks against the committed file, which holds no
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

### PredictionA for 1.9+ clients (2026-12-21, #212)

`ModernMovementBench` replays packets of `ModernClientSimulation` (core test fixtures; the client `ModernMovementTest`
judges): 4 seeds x 2,500 client ticks in a walled 24 x 24 arena with random blocks every few cells, random keys every
8 ticks, sneak, item use, hits and a knockback every 60 ticks or so, idle spells the 1.9+ client sends nothing for.
One reused `MovementPredictor`, one op = one sent packet. `legit`: that client; `speed`: 1 % ground speed, so most
ground ticks miss and are searched again from the skipped ticks the timing allows; `worst`: as `speed` with the timing
bound at 20 skipped ticks on every packet. `protocol=47` is the same client and arena under the 1.8.9 code.

JDK 21, 4 cores, 2 forks (B with escape analysis off):

| Client | 1.8.9 (47) | 1.12.2 (340) | 1.21 (767) |
|---|---:|---:|---:|
| legit, ns per packet | 23,904 | 41,364 | 43,407 |
| legit, ns per client tick (about) | 23,900 | 35,000 | 39,500 |
| speed, ns per packet | 48,690 | 73,357 | 69,306 |
| worst, ns per packet | 259,746 | 229,725 | 96,015 |
| B per packet | 0.1-1.0 | 0.2-0.7 | 0.2-0.3 |

The arena is harsher than play: the `Prediction` family on the corpus's legit traces costs about 7.7 µs per tick, the
1.8.9 client here 24 µs. Per client tick a 1.9+ client costs 1.5-1.7x the 1.8.9 code in the same world (the 1.9+
collision and step, the push-out probe, both item states tried). The bytes are the predictor's growable box lists
filling (the 1.8.9 code shows the same), not a per-tick allocation.

`worst` is a bound, not a rate a client can hold: the timing bound counts the ticks since the last packet
(`skippedBeforeTick`, at most 20), so 20 on every packet means one packet a second. Over a second the idle-run search is
bounded by the client ticks that passed, and one `worst` packet a second costs less than the 20 legit packets it
replaces. Two exact cuts made for #212 (the same result on every simulated release): an idle run without keys is not
tried again with the item in use (the item only scales the keys), and the 1.9+ push-out probe collects the cells under
the four points once instead of four times.

### WallA/WallC: allocation per attack (2026-12-20)

The largest allocation left in the checks: with the test's block world subtracted, WallA/C allocated 287 B per client
tick on legit traces, everything else together about 15. JFR: the look directions of every attack (`looks`: a
`double[3]` per candidate, duplicates included, an `ArrayList`, two `float[]`, `toArray`) on the network thread, and
`WallGeometry.prove` on the drain lanes (two `clone()` per split, a `Proof`, an `int[]` and a capturing lambda per
target, a `Proof[]` and an eye box per attack), which is spent in full on a legit attack because nothing proves a wall.
Now: the look directions are one flat `double[]` built in a scratch buffer (same order, same `==` dedupe); `prove`
splits in a per-check `WallGeometry.Scratch` (per depth, the low half stays intact while it recurses) and allocates
only when a proof is found (its parts are copies of the same numbers); the blockers, WallA's proof array and WallC's
eye and direction are reused and copied only into a `Pending`. LineOfSight and PlayerCovers keep the old entry point.

| | Wall, B per tick | Wall, ns per tick | ServerLoadTest 20 visible | 199 visible |
|---|---:|---:|---:|---:|
| Before | 287 | 586 | 5.21 MB/s (1,311 B per client tick) | 7.64 MB/s (1,924 B) |
| After | 40 | about the same (noise) | 3.40 MB/s (855 B) | 5.89 MB/s (1,483 B) |

The load test's flag fingerprints are identical before and after (`4569e832b18f4c5f`, `994d4284be487410`, 600 ticks),
and the wall tests pass. What is left per attack: the `Query`, its eye box, target boxes (one `double[6]` per
branch) and one look array, which wait in the queue and the hit gate and so cannot be reused without tracking who
still holds them.

## 100 players: profile and what it is made of (2026-12-21, #166)

`ServerLoadTest` with 100 players (20 and 99 visible each, 600 ticks after 200 warm-up, JDK 21, 4 cores), JFR with
`-XX:+DebugNonSafepoints` for exact lines. Runs vary by about 4 % (packets) and 15 % (main thread) between runs, so
every number below is from several runs.

| 100 players | Packets (network threads) | Main thread per tick | Heap per player |
|---|---|---|---|
| 20 visible each | 8.3-9.0 ms CPU per tick (0.17 core) | 4.8-5.2 ms (10 % of 50 ms) | 495 KB |
| 99 visible each | 31.1-32.4 ms (0.63 core) | 4.6-5.2 ms | 721 KB |

Where the CPU goes (share of all samples, 20 visible / 99 visible):

1. **Entity tracking** (`TrackedPlayer.tick` → `emit` → `insert`): 44 % / 59 %. Each viewer keeps 25 branches per moving
   player on average, about 53 successors a tick, and a successor is merged into the nearest one of its group (7 member
   distances on average). The cost is the model, as measured on 2026-12-11. Three exact changes were measured, and none
   was faster within the noise, so none is kept:
   - the largest radius and the smallest update count kept while inserting;
   - the square root taken only when the squares cannot decide;
   - groups skipped by their bounding box.

   The golden test (`TrackedPlayerGoldenTest`) and the fingerprints were unchanged in each.
2. **The test's block world** (`TraceWorld.state`, test code): 17 % / 11 %, and half of the main-thread drain time. Three
   hash lookups per cell read, where the plugin reads a per-tick array (`BukkitPredictionWorld`). This made the load
   test overstate the main thread. It is now one map and one lookup with the same answers: main thread 4.98 → 4.27 ms
   (20 visible) and 4.85 → 4.10 ms (99 visible), mean of 4-5 runs each. Heap per player 495 → 469 KB and 721 → 694 KB
   (the world stays reachable from PredictionA's view of it). Fingerprints and the corpus are identical.
3. **PredictionA's movement search** (`MovementPredictor.search`, `PlayerPhysics`): 28 % / 15 %, about half of it the
   block reads above. The rest is the 45 simulations a tick (`sims.prediction` in `PerfGuardTest`).
4. **KillAura's trigger scan** (`TriggerCheck.scan`): 2-4 %. It reads every branch of every entity each tick. Not
   touched (KillAura is out of this work's scope).
5. **`PlayerContext.entityMoved`** (BacktrackF's per-move listener): 3-5 %, and **`AttackQueue.resolve`** 2.5 %: small
   per call, but run per move per viewer.

Coarse tracking from 12 blocks instead of 24 (`EntityTracker.COARSE_DISTANCE`, 2026-12-21): packets 8.97 → 5.48 ms
(-39 %) and 32.4 → 18.3 ms (-43 %), corpus and simulator unchanged. In the 99-visible load test it added one WallE
flag. That is not a looser cover: `PlayerCovers` builds a cover from every branch's box shrunk by the branch's radius,
so a coarse view only ever makes covers smaller, and the extra flag is a cover proven for every position the client
may show (likely a player that, tracked exactly among 99 moving ones, ran out of compatible branches and was
`degraded`, which is never a cover). The load test's other players are synthetic (the recorded attacker never saw
them), so a proven cover there is not a legit player's flag. Readers only look within about 6 blocks: an entity coming from 12 blocks has had at least ten exact
ticks (6 blocks at 0.6 a tick, sprint plus knockback) to shrink its extra radius to under 2 %.

## Live profile, 60 bots in combat (2026-12-22, #226)

`LivePerfTest` with 60 bots (`-Dlive.perf.bots=60`, JDK 8 server, 4 cores, bots on the same machine) and
async-profiler on the server for 25 s of the measured window (`asprof -e itimer -i 1ms -t -o collapsed`).

| Threads, ms CPU per second | Plain Paper | + PacketEvents + plugin | Extra |
|---|---:|---:|---:|
| Server thread | 48-50 | 73-74 | +24-26 |
| Netty | 461-470 | 828-862 | +367-392 |
| Cryon threads | 0 | 29-30 | +29-30 |

Where the network threads' time goes (share of their samples, with the plugin):

- **54 % `write()` syscalls of vanilla 1.8**: `NetworkManager` writes and flushes every packet on its own, one syscall
  each. Plain Paper pays the same; our own flushes (transactions, name stands) are about 4 % of these writes.
- **21 % PacketEvents listeners**, of which `InboundBridge` 14 % (`PlayerContext.clientFlying` 10 %: entity tracking
  2.4 %, the tick listeners the rest) and `OutboundBridge` 5 % (entity moves into the model 2 %, anti-ESP 1 %).
  Wrapper decoding, `Session.check` and the registry lookups are under 1 % together.
- **3 % anti-ESP name stands** (`NameStand`): encoding the stand's own relative move. Its flush runs inside the
  player packet's flush, so it costs no extra syscall.
- PacketEvents re-encoded every packet a listener had read through a wrapper (`reEncodeByDefault(true)`, the
  standalone plugin's default): 0.5 % of the network threads (`PacketWrapper.write`, 24 of 4,799 samples). Now
  `false`: a packet is written again only where a listener changed it, which every change marks
  (`markForReEncode`: anti-ESP's metadata, equipment, destroy and tab entries, the guard clone's attack). After: 3 of
  5,069 samples. `HitHoldBridge` read `needsReEncode()` as "another plugin changed it", which was always true, so it
  has never held an attack; `HitHoldBridge.HOLD` keeps that until holding is tested live (#247).

Main thread: `/ac perf` 2.39-2.56 ms per tick at 60 players: drains 1.64 (PredictionA most of it), auto-replay
blocks 0.53, transactions 0.16. Heap per player in `ServerLoadTest` (100 players, 20 visible): 539 KB; a fresh
context with every check is 361 KB of it (JOL): PredictionA 75 KB, LagChecks 51 KB, the context 57 KB, KillAura
29 KB, Timer 27 KB; the rest is the per-entity model of the players it sees.

Conclusion: the platform layer has little left to cut. What the plugin adds on the network threads is the core's
work (entity tracking and the checks, see the 100-player profile above); the largest single cost on them is vanilla's
flush per packet, which a plugin should not change.
### Entity tracking: the same-clock scan only where it is used (2026-12-22, #226)

`TrackedPlayer.insert` looked for the nearest member with the same skip clock (a second compare and square root per
member) on every insert, but only the coarse merge reads it. Now only with `coarse`. `TrackedPlayerBench` (lag 1, not
coarse, 2 forks): 2,201 → 1,863 ns per entity tick (-15 %); coarse unchanged (121 ns). `ServerLoadTest` 100 players,
99 visible: packets 15.8-17.0 → 14.6-16.1 ms per server tick, fingerprint identical (`f21bce6b2e7c595d`).
Tried and dropped: remembering the last merge group (no gain); deferring the nearest root to after the scan (slower).

### The 1.9-1.21 batch (#319) against main (2026-12-22)

`ServerLoadTest`, 200 players, 20 visible, 1,200 ticks, Java 8, 4 cores, the two versions run in turn; main cdd3b21,
batch 9d1e30e plus the changes below. A single run's CPU moves by up to 20 %, so read the times as "no difference
found"; allocation and heap repeat within 2 %.

| | main | batch |
|---|---|---|
| 1.8.9 only: allocation per client tick | 1,080 B | 1,053 B |
| 1.8.9 only: heap per player | 466 KB | 488 KB |
| 1.8.9 only: `ReplayBench family=all` (JDK 21, before the changes below) | 1,010 and 1,124 ms | 1,070 and 1,072 ms |
| 30 % 1.9+: a 1.8.9 player per server tick, packets / drains | 84-87 / 77-80 µs | 84-91 / 64-70 µs |
| 30 % 1.9+: a 1.9+ player per server tick, packets / drains | 85-86 / 63-65 µs | 103-115 / 64-65 µs |
| 1.9+ only: heap per player | 317 KB | 398 KB |

A 1.9+ player now passes over 20 more checks, which is its extra packet time and heap. Changed:
- SpeedA-C and FlyA wrote their violation text on the network thread for every move beyond the limit, before the main
  thread knew whether flight, water or a block explains it. A player who may fly (creative, spectator, `/fly`) exceeds
  it every tick, so each tick formatted two or three strings nobody read. The text is now written when the check fails.
  Packet allocation of a 1.9+ player (some of the fuzzer's fly): 440 → 60 B per tick; every violation text unchanged.
- InteractA's ray buffer (7 KB for every player) is sized by the digs a player makes.
- The heap figure no longer counts the test's own block world, which checks keep through the last view they read (in the
  plugin that is the drain lane's view, shared by all players).

The plugin itself on a live Paper 1.8.8 (`LivePerfTest`, 60 fighting 1.8.9 bots, 60 s, two runs each, `/ac perf`; before
the changes of the pull requests merged into the batch after 9d1e30e; no 1.9+ bots):

| | main | batch |
|---|---|---|
| main thread per server tick | 3.37 and 3.32 ms | 2.98 and 3.05 ms |
| of which checks against the world | 2.39 and 2.38 ms | 2.37 and 2.25 ms |
| of which blocks for auto-replays | 0.76 and 0.73 ms | 0.37 and 0.58 ms |
| packets in, per packet | 40.7 and 42.3 µs | 40.9 and 42.8 µs |
| main-thread allocation per tick | 67 KB | 48 and 53 KB |

### 1.9-1.21 clients on a live server (2026-12-22)

`LivePerfTest` with `-Dlive.perf.clients=340,754,763,769 -Dlive.perf.bots=60` (Paper 1.8.8 with ViaVersion 5.13.1 on Java
21, 45 s); 1.8.9 bots on the same server (`-Dlive.perf.via=true`) for comparison. One run each.

| | main thread per tick | `PredictionChecks` per call | packets in, per packet |
|---|---|---|---|
| 1.8.9, main 9f8d5d3 | 3.3 ms | 29 µs | 42.9 µs |
| 1.8.9, now | 2.8 ms | 13 µs | 41.9 µs |
| 1.9+, main 9f8d5d3 | 14.2 ms | 376 µs | 56.2 µs |
| 1.9+, blocks followed | 5.0 ms | 98 µs | 43.2 µs |
| 1.9+, blocks followed, now | 2.4 ms | 17 µs | 40.0 µs |

- "Blocks followed": the bridge recorded chunks and block changes only for clients with the wall checks, so every block was
  unknown to a 1.9+ client's PredictionA: it tried every input (about 480 simulations a tick) and never judged. That
  condition is fixed in a pull request of its own; without it the "1.9+, now" row does not hold.
- "Now": on open flat ground the search stops at the first input that lands exactly (`MovementPredictor.floorDecides`).
  Before, every tick on the floor tried all 36 inputs (72 for a 1.9+ client, whose item use is not known), because a
  clipped move can hide another state. There only the fall is clipped, the same for all of them. `FloorSearchTest` holds
  every verdict against the full search.

### 26.3 viewers' queue of steps (2026-12-22)

A 26.3 viewer's branch is a queue of steps (`StepRows`, 93 doubles: 3 KB for an entity with up to 4 branches and
12 KB at the limit of 16; only for viewers on 26.3). Isolated, 50 entities that move every second tick with the last
update always unproven: beyond `COARSE_DISTANCE` 0.7-0.8 µs per entity tick (1.21.11: 0.2), nearer 3.0-8.1 µs with 6-13
branches (1.21.11: 0.6-0.8); no allocation. In the simulator a near entity has 1-3 branches up to 20 ms of jitter.

From 2026-12-23 a row holds 12 steps of 5 doubles (93 doubles: 744 bytes; `QueueRows`), and 26.4 viewers of a server that
states its steps have one too (`WeightRows`). Isolated, 200 near entities that move every second tick, ns per entity tick,
no allocation once the rows have grown:

| Viewer on server | Every tick known | 1 tick in 20 unproven | Last update always unproven (branches) |
|---|---|---|---|
| 1.21.11 on 1.21.11 | 58 | 69 | 763 (16) |
| 26.3 on 1.8 | 192 | 318 | 3,015 (6.4) |
| 26.3 on 26.3 | 134 | 186 | 1,654 (6.5) |
| 26.4 on 26.3 | 186 | 343 | 7,179 (16) |

## Modern server, 60 clients in combat (Paper 1.21.11, 2026-12-22)
`LivePerfTest.modernPerf` (`-Dlive.scenario=modernperf -Dlive.perf.bots=60`): pairs of 1.21.11 clients that hit each
other, plain Paper against Paper with the modern engine. One run, CPU ms per second over all threads: 1,371 without,
1,918 with. The network threads take 343 of the difference and garbage collection 90. The main thread's 45 are within
what two runs differ by. A CPU profile finds no hot spot in Cryon's code: its listeners are 38 % of what the network
threads take extra (about 90 us per player and tick, a third of it `PlayerContext.clientFlying`). The rest is
PacketEvents around every outgoing packet, the ping per tick and its answer. Limits: a flat world, clients without
physics, and only the checks of `CheckService.attachModern`.

## Live server after #380, #386, #389, #391 (2026-12-22)

60 fighting bots on Paper 1.8.8 (Java 21, ViaVersion), 45 s, one run per row; the machine's noise is about 10-15 %.

| main at | Clients | Main thread per tick | PredictionChecks per call | Client packet |
|---|---|---|---|---|
| 9f8d5d37 | 1.8.9 | 3.3 ms | 29 us | 42.9 us |
| 43670815 | 1.8.9 | 1.9 ms | 10.5 us | 36.1 us |
| 9f8d5d37 | 1.12.2-1.21.4 | 14.2 ms | 376 us | 56.2 us |
| 43670815 | 1.12.2-1.21.4 | 2.7 ms | 16.2 us | 40.1 us |

Then, on top of 43670815:

- `/ac perf detail` booked the whole motion drain on `VelocityChecks`. Each check now has its own time, and setting up
  the view is `BukkitMotionView`. Shares for 1.8.9: PredictionA 22 %, KillAura 14 %, Speed 7 %, Phase 6 %, Velocity 5 %,
  Timer 4 %; every other class at most 3 %.
- SpeedA-C scan for boats and minecarts last, and only when a tick exceeds a limit or a buffer is above 0; a plain pass
  changes no verdict. The scans take a global lock (`EntityScans`) that the drain lanes wait for. Main-thread allocation
  42 -> 35 KB per tick (1.9+: 56 -> 47). The time per tick did not change measurably (1.9 and 2.1 ms).
- The replay buffer's doubling arrays wasted up to half their size; with chunks the live heap after 95 s was
  172 -> 166 MB (about 100 KB per player). Heap with against without the plugin: about 100 MB for 60 players, part of it
  fixed (PacketEvents' registries). It levels off after a few minutes; no leak in 7 minutes.
