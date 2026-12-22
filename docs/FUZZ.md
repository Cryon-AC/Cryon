# Packet fuzzer

`replay/src/test/java/.../replay/PacketFuzzer.java` generates a whole connection from a seed: a 1.8.9 client
(protocol 47), or a 1.7.10 or 1.9-1.21 client ("Client versions" below), against a modelled server, written through the same `ConnectionEvents` contract the plugin feeds, as an
`.actrace`. `PacketFuzzTest` replays it through every replayable check exactly as `CorpusTest.run` wires them (trace
writer and reader included), plus the ones `CorpusTest.run` leaves out (`PacketFuzzTest.Extra`: PredictionA with
GroundSpoof, Jump, Sprint, NoSlowB, VelocityD and the rest of `PredictionChecks`, PhaseA-D, Inventory, AuraBait,
GuardClone, Client), so every check the plugin registers runs on every stream. Everything comes from one `java.util.Random` per seed, so the same seed always writes the
same bytes (`deterministic()` compares hashes) and every failure reproduces from its seed alone.

```
./gradlew :replay:test --tests '*PacketFuzzTest*'          # 24 seeds per test, part of the normal replay job
./gradlew :replay:fuzz                                     # CI job "Pakke-fuzzer": 300 seeds each, known caps checked
./gradlew :replay:fuzz --tests '*PacketFuzzTest.vanilla' -Dfuzz.seed=51     # one seed (reproduces a failure)
./gradlew :replay:fuzz --tests '*PacketFuzzTest.versions' -Dfuzz.seed=3000036   # a version seed (the version is the seed's)
   [-Dfuzz.seeds=N] [-Dfuzz.offset=K] [-Dfuzz.ticks=2400] [-Dfuzz.memory.ticks=24000] [-Dfuzz.budget=60]
./gradlew :replay:traceSummary -Dsummary=$PWD/replay/build/fuzz/fuzz-vanilla-51.actrace -Dsummary.check=CriticalsC
```

`-Dfuzz.offset=K` explores seeds beyond CI's (vanilla `1+K ...`, chaos `1000001+K ...`); the known caps only apply to
CI's run. Output: `replay/build/fuzz-report.md` (CI step summary), the traces of seeds that flagged or failed in
`replay/build/fuzz/` (CI artifact `fuzz-build<run>` on failure), progress per seed in `replay/build/fuzz-progress.txt`.

## Tests

| Test | Seeds (base) | Asserts |
|---|---|---|
| `vanilla` | 1, 2, ... | No violation from any check the model covers (see "Not modelled"), except the capped known false positives; no exception; every requested packet type was sent. |
| `chaos` | 1000001, ... | Protocol-valid noise and a broken stream: nothing throws, nothing hangs (`fuzz.budget` s per seed; the stack of a hang is reported). Flags are expected. |
| `memory` | 2000001, 2000002 | Chaos for `fuzz.memory.ticks`: the state reachable from the `PlayerContext` (its parts, listeners, checks; counted in elements, `ReachableState`) at the end is at most 10 % + 2,000 above its value at 1/4 of the run. |
| `versions` | 3000001, ... | As `vanilla`, one client version per seed (`PacketFuzzTest.VERSIONS`, in turn); only the checks the plugin registers for that version count (`KNOWN_VERSIONS` capped); ClientE's report of every 1.9+ client is by design. |
| `versionsChaos` | 4000001, ... | As `chaos`, one version per seed. |
| `versionsMemory` | 5000001-5000003 | As `memory`, for 1.7.10, 1.12.2 (skipping idle ticks) and 1.21.11 (tick end). |
| `deterministic` | 42 | Both modes, 1.8.9, 1.7.10, 1.12.2 and 1.21.11: same seed, same bytes. |

Packets the vanilla streams must contain (the test fails if one is missing over the run): C03, C04, C05, C06, C0F, C00,
C02 attack and interact, C08 on a block and use, C07, C09, C13, C0B, C0E, C0A, C0D, C16, and from the server S08 and S12.

A flag report names the conditions active in the 3 s before the first flag (frame rate, frame hitch, uplink or
downlink TCP stall, server lag), e.g. `first at 62.83 s during 32 fps: ...`.

## The vanilla client

Everything follows `docs/reference/client-1.8.9.md`:
- **Frames and ticks:** 30-240 fps (±5 % per frame); now and then the rate changes for 2-20 s (another scene, or the
  window in the background: 10-30 fps, the 1.8.9 slider's floor is 10) and comes back; 1 in 3,000 frames hitches
  100-500 ms. Packets from the server are processed at the start of a frame (P1), keep-alives on the netty thread as
  they arrive; then the due ticks run (at most 10, the rest dropped, T-rules). The first tick runs only after the join
  teleport arrived.
- **Network (TCP):** uplink and downlink base latency 5-145 ms, jitter 0-25 ms. Within a direction nothing is ever
  dropped, duplicated or reordered (the uplink counts queued against written packets and throws if they differ).
  What varies is what TCP allows: the interleaving of the two directions, keep-alive answers from the netty thread
  overtaking the main thread's packets, and 1 in 20,000 packets per direction a lost segment, after which everything
  behind it arrives together 200-800 ms late (the resend), which is also where bursts come from.
- **Server:** a transaction every tick, a keep-alive every 40 ticks, a second player moving 1.5-3.5 blocks around
  (≤ 0.28 per tick, sometimes S18, destroy/respawn), rare S08 teleports and S12 knockback bracketed by transactions. 1
  in 6,000 ticks takes 100-1500 ms (a lag spike: nothing is written, the client's packets keep arriving), then Spigot's
  catch-up runs the missed ticks back to back 1-5 ms apart, never ahead of the schedule.
- **Input:** a mouse controller with tremor, turns quantized by the sensitivity's step (M5); W-taps of 1-4 ticks,
  sprint toggles and the vanilla sprint rules (sprint continues only forward, not sneaking, not using an item, not into
  a wall; a hit while sprinting slows ×0.6 and stops sprint), sneak.
- **Intents:** walk, fight (clicks at 4-9 CPS, mouse-over by vanilla ray: entity box +0.1, 3.0 reach, miss lock 10
  ticks; a click on a block starts and aborts a dig), build (C08 with vanilla face and cursor, local placement, at most
  48 blocks), dig (vanilla `blockHitDelay` 5, damage from the start tick, `/5` off the ground), block with the sword
  (INTERACT_AT + INTERACT or C08 on a block, then C08 255; C07 release), inventory (C16 open, window clicks with a
  persistent action counter, C0D close), flight when allowed (C13).
- **Movement:** `PlayerPhysics` (the same 1.8.9 physics the checks use, checked against vanilla by the physics oracle)
  on a stone floor with the placed blocks; flying packets by M2 (position only when moved > 0.03 or every 20 ticks,
  look only when changed).

**Not modelled** (`PacketFuzzTest.notModelled`): the Aim and CombatScore families, KillAuraF/G and ScaffoldG judge how a
hand moves a mouse; the fuzzer's mouse is a controller (vanilla-valid steps, no human), so their flags are not counted.

## Client versions

`PacketFuzzer(seed, mode, ticks, protocol, tickEnd)`. `versions` cycles through 1.7.10, 1.9, 1.12.2, 1.13.2, 1.14.4,
1.16.5, 1.17.1, 1.18.2, 1.20.1, 1.21, 1.21.2 with and without the tick end, 1.21.5 (tick end) and 1.21.11 (tick end):
one per step in the facts of `docs/CLIENT-1.9.md`. Every 15th seed is a 26.3 or 26.4 client instead (tick end).

| Client | What the generator does differently (`docs/CLIENT-1.7.md`, `docs/CLIENT-1.9.md`) |
|---|---|
| All | The other player as the client's release shows it (`ClientEntityView`, shared with `VanillaCombatSimulation`): teleports, rounding, 26.3's queue, 26.4's steps. |
| 1.7.10 (ViaRewind) | 1.7.10 movement (`World.legacy`: step 0.5, the `ySize` gate); the pick along the current look from the `ySize` eye; a right click on a player sends only `INTERACT`. |
| 1.9+ (ViaVersion) | The release's pick: border 0, look formula (1.13+), current yaw (1.11+), crouching eye 1.27 (1.14+). Attack, block click or miss first, the swing after. No sword block. No `C16` when the inventory opens (1.12+). The movement by `PlayerPhysics`' version branches (`World.protocol`), the sneak slowdown by the last tick's pose (1.14+, `crouched`). |
| 1.9-1.21.1, and 1.21.2+ without ViaVersion 5.13 | A tick sends a flying packet only when it moved past the release's threshold (0.03, 0.0002 from 1.18.2) or 20 ticks passed, turned, or changed onGround (1.21.2+: or its wall contact). |
| 1.21.2+ with the tick end | `clientTickEnd` at the join; a tick that sent no movement ends with a status-only flying packet, unless a teleport answer since the last tick end counted as its movement. |
| 1.21+ (chaos) | ViaVersion's use-item rotation (`clientUseRotation`) with any values, mostly followed by a use. |

## Modern servers

`PacketFuzzer(..., server)` with the server's protocol plays a 1.20.5+ client on that server (`PacketFuzzTest.MODERN`:
client and server from 1.20.5 to 26.4) as `ModernInboundBridge` and `ModernOutboundBridge` hand it to the core. Added to
the version's client: teleports with ids, confirmation and answer in one flush; `/rotate` and look-at; poses, `scale` and
`entity_interaction_range` of both players; shields and swords in either hand; drops; blocks that break at once; double
clicks; entity positions in 1/4096. `modernServer` (0 flags but `KNOWN_MODERN`), `modernServerChaos` (every field any
value, also teleport, rotation and attribute ones) and `modernServerMemory` run in `:replay:test` and `:replay:fuzz`. Only
the checks `CheckService.attachModern` registers count.

2,000 seeds (2026-12-22, about 66 hours of play): BacktrackE on 40 (TCP stalls, #132 and #261; capped at 11 of 300),
nothing else.

**Wiring.** A 1.9+ stream is replayed as `CheckService.attach` wires such a client: `CorpusTest.Probe.protocol()`
makes `CorpusTest.run` build CombatChecks without the edge interpretations and stop tracking mobs, and only checks
in `CorpusTest.registeredForVia` (keep it in step with `CheckService.attach`, #261) count. The other checks still run
on the stream (they must not throw or grow) and their flags are listed under the version report as "Not registered
for 1.9+ yet", for each family's version branch to start from.

## Chaos

The same client with random but well-formed packets in any order: every field any value the 1.8 wire can carry
(slots, entity ids, faces, cursor bytes, actions, window ids, huge and non-finite coordinates where the type allows),
entities in an id pool spawning, moving, teleporting and disappearing, S08 with random flags, velocity, explosions,
game mode, health, death and respawn, windows, held item, effects, abilities, attach and camera; skipped, doubled and
wrong transaction answers, bursts and freezes of up to 30 s. On top of that the stream itself breaks, which TCP never
does: 1 in 300 client packets is dropped, sent twice, or swapped with the one queued before it. ClientChecks gets
any channel with any bytes and any settings now and then (traces carry no plugin messages; `Extra` feeds it). A
flying packet the plugin's `InboundBridge` stops before the context (CrasherD's numbers: outside the world, a
rotation that is not a number) is counted as sent and not written, as no plugin trace can carry one.

## The modern bridges (`ModernBridgeFuzzTest`)

On a modern server the bridges themselves decide much of what the core gets, so the client of the modern server runs is
also written as packets: `ModernEncoder` turns each event into the bytes a vanilla client or server of that release sends
(the client's by hand from its codecs, the server's by PacketEvents), `ModernWire` hands them to `ModernInboundBridge` and
`ModernOutboundBridge`, and the core's events are compared with the sent ones, times included. Runs in
`:platform-spigot18:test` (5 seeds for each of the 10 client and server pairs); `-Dbridge.fuzz.seeds=60` for a sweep.

- **Legit**: every event arrives as it was sent, and no check flags (but BacktrackE, capped by `modernServer`).
- **Hostile**: between a chaos client's packets, one packet in eight is of edge numbers (NaN, infinite, any id or slot),
  cut short, or random bytes. PacketEvents may throw while it reads one (vanilla kicks for it); the bridges and the core
  never do, and no position outside the world and no slot outside the hotbar reaches the core.
- **Memory**: 10,000 new ids in every client packet, twice: the session does not grow in the second half.

Known, in a sweep of 600 connections: a 1.20.5-1.20.6 client's rotation for a use counts as its movement when the server
writes a packet before the use-item packet arrives (5 connections, one TimerC failure, not confirmed); ReachA and ReachB
once with BacktrackE's cause (#132, #261).

## Known false positives (`PacketFuzzTest.KNOWN`)

Reported under the vanilla report, not failed, but capped: on CI's run (300 seeds) more flagged seeds than the cap
fail the test, so none can grow. A fix that removes one lowers its cap in the same PR. Measured with the generator
of 2026-12-21; CI seeds 1-300, and 1,300 seeds for the rate.

| Check | Cause | Cap (of 300) | 1,300 seeds | Issue |
|---|---|---|---|---|
| BacktrackA | A steady 10-20 fps in a fight with jitter: answers wait up to a frame (P1) while about one tick per frame still looks smooth. | 2 | 8 | #131 |
| BacktrackE | A TCP stall in a fight. Uplink: a burst after a silence longer than two retransmission timeouts (2 × (floor + 200 ms); the generator draws 200-800 ms at any floor) is judged by arrival, and its answers read as a held view; shorter uplink stalls are dated by the tick clock (`UplinkClock`). Downlink: the client really sees the target late, as a hold does; counted once per held view. Since #207 (tracking survives a near teleport and a full set of branches instead of giving up) BacktrackE judges stalls it used to skip on a lost target: 23 → 31 seeds of 1,300. | 6 | 31 | #132 |
| BlinkA | An uplink TCP stall of about a second. Log only by design (STATUS.md: cannot be told from TCP retransmission). | 0 | 1 | - |

## Known false positives of the version runs (`PacketFuzzTest.KNOWN_VERSIONS`)

Measured 2026-12-22 on CI's 300 version seeds, with digs that go off a block and back.

| Check | Cause | Cap (of 300) | Issue |
|---|---|---|---|
| BacktrackE | A TCP stall in a fight, as on 1.8.9 (10 seeds, and one of the 20 on 26.3 and 26.4). | 11 | #132, #261 |
| InteractD | With a coarse mouse (steps of 0.4 degrees and more) the look can come back to the exact angles of an earlier dig by chance (one failure each, 0 confirmed). | 2 | #325 |

## Found and fixed

| Finding | Where | Proof |
|---|---|---|
| BadPacketsX and AutoClickerI/D flagged a held attack button that leaves a block and comes back: ABORT keeps `currentBlock`, so the client digs on without a START, swings every tick and sends the FINISH (37 of 100 vanilla seeds) | `PlayerContext.strayDig`, `ResumedDig` (#319) | `BadPacketsChecksTest`, `AutoClickerChecksTest`; 0 of 600 seeds after |
| 1.9 and 1.12.2-1.14.4: TimerB behind skipped idle ticks, PredictionA along a just-placed block (3 of 300 version seeds) | `TickGaps.adjacentInFreeFall` (#306); the ties kept from skipped ticks (#310) | 0 of 300 version seeds after |
| ClientChecks threw a NullPointerException on the network thread for a second `MC|Brand` whose bytes are no string | `ClientChecks.clean` (#266) | `ClientChecksTest.unreadableSecondBrandIsASecondBrand` |
| A 26.4 client was judged as 26.3 (false HitboxA/B on legit hits): PacketEvents names every release newer than it knows as its newest | `Session.clientProtocol`: ViaVersion's own number | `ClientProtocolTest`, `ModernBridgeFuzzTest` |
| KillAuraI flagged legit 1.9+ clients that click on blocks around their target: the START comes before the swing and was no missed click | `PlayerContext.blockClickThisTick`, `TriggerCheck` | `TriggerTest.humanWhoseMissesClickOnABlockPasses`; 0 of 2,000 modern-server seeds after |
| AutoClickerI flagged a legit player whose `scale` the server had changed: the held dig was looked for from the unscaled eye | `ResumedDig` | `ModernDigTest`; 0 of 2,000 seeds after |
| Modern servers: NaN, infinite and out-of-world positions, and slots outside the hotbar, reached the checks | `ModernInboundBridge`: dropped, as on 1.8.8 (CrasherD's rule) | `ModernBridgeFuzzTest` |
| PredictionA hung on a 1.14+ client's move of millions of blocks (a server velocity or a far claimed position): every block on the way was read | `PlayerPhysics.moveModern`: not simulated above `MAX_MOVE`, as in `move` (#257) | `PlayerPhysicsTest.aMotionNoPlayerHasIsNotModelledAndReadsNoBlocksOnItsWay` (1.8 and 1.21.11) |
| WallD hung on a target candidate with a radius of 1.4E17 (seed 4000029): 2^32 x 2^32 cells are 0 in a `long`, below the limit | `Cells.more` compares each side first (WallGeometry, PhaseChecks). The radius itself grows by sqrt(3) per covered tick for a target at rest under a 1.9+ client: fixed in #297 | `WallGeometryTest.aTargetThatMayBeAnywhereCostsBoundedWork`, `CellsTest`; versionsChaos 300 seeds, 0 hangs after |
| Harness: PredictionA failed on 8 of 28 vanilla seeds while building, and on 6 of 300 while digging out the block it stood on | `PacketFuzzTest.Extra`: the client's own placements and digs reach the world as the plugin's `BlockSync.clientState` has them (`TraceWorld.placement`, new `TraceWorld.dig`), not as plain changes a tick judged later already sees | 0 of 300 seeds after |
| Harness: PredictionA hung on positions beyond the `int` range (`blockCollisions`) | `PacketFuzzer.bridgeStops`: such flying packets never reach the context in the plugin | chaos 0 hangs on 1.8.9 after |
| TickBaseA flagged one hitched frame in a fight (16 of 300 vanilla seeds) | `TickBaseChecks`: the answers that arrive with the burst are its own frame's and prove nothing | `TickBaseChecksTest.oneHitchedFrameIsNotProof`; 0 of 1,300 seeds after (#143) |
| WallA/WallC: an attack from a far claimed position walked every block layer between eye and target on the main thread (chaos and memory seeds hung) | `WallChecks.capture`: attacks beyond every reach are not judged (#136) | `WallChecksTest.attacksFromBeyondReachAreNotJudgedAndCostBoundedWork` (hangs without the fix); chaos 300 seeds and memory 0 hangs after |
| NoSlowA flagged a jump out of a sneak at a block edge while raising the sword (2 of 1,300 vanilla seeds): vanilla shortens that move but keeps its motion | `NoSlowChecks`: the kept motion is bounded over the held moves (#41) | `VanillaMovementTest.blockingNeverFlags` (block edges, one block path; both fail without the fix); 0 of 1,300 seeds after |
| Harness: speed/no-slow/keep-sprint views judged moves while flight was allowed; unbounded block loops for huge boxes and saturated coordinates | `CorpusTest` (as the plugin's `BukkitMotionView`: `mayFly`, `MAX_BLOCKS`, chunks only inside the world) | chaos seeds hung before |
| KnockbackDelayD flagged three frame hitches that fell in 3 of 4 judged knockback windows (seed 16, 1 of 1,300 seeds) | `KnockbackDelayChecks`: the reference rate's prior counts independent windows (the references overlap 9 of 10 ticks), #239 | `KnockbackDelayChecksTest.aFewHitchesInKnockbackWindowsDoNotFailKnockbackDelayD` (fails before); 0 of 1,300 seeds after |
| Generator: one-tick W-taps every time (WTapA read them as automated resets); server catch-up ran ahead of the schedule | `PacketFuzzer` | WTapA 1 of 1,300 seeds before, 0 after |
| VelocityB flagged a knockback into a block beside the player (the earlier generator, seed 337, 1 in 600): the client stood 0.018 off its last sent position after a move under the threshold | `VelocityChecks`: the x sweep box and VelocityA's column in the air include how far the tick's start may be from the last sent position, #252 | `VelocityOmittedStartTest` (fails before, 4 of 4); seed 337 of the earlier generator 0 flags after |

## Cost

Test code only; nothing runs in the plugin. Per seed of 2,400 ticks (2 min of play) about 0.05 s: vanilla 300 seeds
15.9 s (9.3 µs per packet generated, written, read and replayed through every check), chaos 300 seeds 22.0 s
(3.7 µs per packet), memory 2 × 24,000 ticks 3.0 s, on a 4-core CI-class machine.
