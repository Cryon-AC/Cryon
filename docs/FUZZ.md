# Packet fuzzer

`replay/src/test/java/.../replay/PacketFuzzer.java` generates a whole connection from a seed: a 1.8.9 client
(protocol 47) against a modelled server, written through the same `ConnectionEvents` contract the plugin feeds, as an
`.actrace`. `PacketFuzzTest` replays it through every replayable check exactly as `CorpusTest.run` wires them (trace
writer and reader included). The same seed always gives the same bytes (`deterministic()` compares hashes).

```
./gradlew :replay:test --tests '*PacketFuzzTest*'          # 24 seeds per test, part of the normal replay job
./gradlew :replay:fuzz                                     # CI job "Pakke-fuzzer": 300 seeds each
./gradlew :replay:fuzz -Dfuzz.seed=51                      # one seed (reproduces a failure)
   [-Dfuzz.seeds=N] [-Dfuzz.ticks=2400] [-Dfuzz.memory.ticks=24000] [-Dfuzz.budget=60]
./gradlew :replay:traceSummary -Dsummary=$PWD/replay/build/fuzz/fuzz-vanilla-51.actrace -Dsummary.check=CriticalsC
```

Output: `replay/build/fuzz-report.md` (CI step summary), failing seeds' traces in `replay/build/fuzz/` (CI artifact
`fuzz-build<run>` on failure), progress per seed in `replay/build/fuzz-progress.txt`.

## Tests

| Test | Seeds (base) | Asserts |
|---|---|---|
| `vanilla` | 1, 2, ... | No violation from any check the model covers (see below), no exception, every requested packet type was sent. |
| `chaos` | 1000001, ... | Protocol-valid noise: nothing throws, nothing hangs (`fuzz.budget` s per seed, the stack of a hang is reported). Flags are expected. |
| `memory` | 2000001, 2000002 | Chaos for `fuzz.memory.ticks`: the state reachable from the `PlayerContext` (its parts, listeners, checks; counted in elements, `ReachableState`) at the end is at most 10 % + 2,000 above its value at 1/4 of the run. |
| `deterministic` | 42 | Both modes: same seed, same bytes. |

## The vanilla client

Everything follows `docs/reference/client-1.8.9.md`:
- **Frames and ticks:** 30-240 fps (±5 % per frame, 1 in 3,000 frames hitches 100-500 ms). Packets from the server are
  processed at the start of a frame (P1), keep-alives on the netty thread as they arrive; then the due ticks run (at
  most 10, the rest dropped, T-rules). The first tick runs only after the join teleport arrived.
- **Network:** uplink and downlink base latency 5-145 ms, jitter 0-25 ms, never reordered (TCP). 1 in 20,000 packets
  per direction is a lost segment: everything behind it arrives together 200-800 ms late (TCP resend), which also
  gives bursts.
- **Input:** a mouse controller with tremor, turns quantized by the sensitivity's step (M5); W-tap, sprint toggles and
  the vanilla sprint rules (sprint continues only forward, not sneaking, not using an item, not into a wall; a hit while
  sprinting slows ×0.6 and stops sprint), sneak.
- **Intents:** walk, fight (clicks at 4-9 CPS, mouse-over by vanilla ray: entity box +0.1, 3.0 reach, miss lock 10
  ticks; a click on a block starts and aborts a dig), build (C08 with vanilla face and cursor, local placement, at most
  48 blocks), dig (vanilla `blockHitDelay` 5, damage from the start tick, `/5` off the ground), block with the sword
  (INTERACT_AT + INTERACT or C08 on a block, then C08 255; C07 release), inventory (C16 open, window clicks with a
  persistent action counter, C0D close), flight when allowed (C13).
- **Movement:** `PlayerPhysics` (the same 1.8.9 physics the checks use) on a stone floor with the placed blocks;
  flying packets by M2 (position only when moved > 0.03 or every 20 ticks, look only when changed).
- **Server:** a transaction every tick, keep-alive every 40 ticks, a second player moving 1.5-3.5 blocks around (≤ 0.28
  per tick, sometimes S18, destroy/respawn), rare S08 teleports and S12 knockback bracketed by transactions.

Packets sent per 300 seeds (2400 ticks each): C03-C06, C0F, C00, C02 attack and interact, C08 block and use, C07,
C09, C0A, C0B, C0E, C0D, C16, C13; the test fails if one of the requested types is missing.

**Not modelled** (`PacketFuzzTest.notModelled`): the Aim and CombatScore families, KillAuraF/G and ScaffoldG judge how a
hand moves a mouse; the fuzzer's mouse is a controller (vanilla-valid steps, no human), so their flags are not counted.

## Chaos

Random but well-formed packets in any order: entities in an id pool spawning, moving, teleporting and disappearing,
S08 with random flags, velocity, explosions, game mode, health, death and respawn, windows, held item, effects,
abilities, attach and camera; on the client side skipped, doubled and wrong transaction answers, packets in any state,
any coordinates (also huge and non-finite where the type allows it).

## Found and fixed (2026-12-20)

| Finding | Where | Proof |
|---|---|---|
| WallA/WallC: the layer loops ran once per block between eye and target, on the main thread: a far claimed position cost unbounded work per hit | `WallGeometry`, `BeamGeometry`: at most `MAX_LAYERS` (16) layers, long arithmetic | `WallGeometryTest.farTargetsCostBoundedWorkAndNearWallsStillProve`, `BeamGeometryTest.farEyesCostBoundedWork` (hang without the fix) |
| TickBaseA flagged one hitched frame in a fight (12 of 300 vanilla seeds) | `TickBaseChecks`: the answers that arrive with the burst are its own frame's and prove nothing | `TickBaseChecksTest.oneHitchedFrameIsNotProof`; 0 of 600 seeds after |
| Harness: speed/no-slow/keep-sprint views judged moves while flight was allowed; unbounded block loops for huge boxes and saturated coordinates | `CorpusTest` (as the plugin's `BukkitMotionView`: `mayFly`, `MAX_BLOCKS`, chunks only inside the world) | chaos seeds 1000415 and others (hang) |

## Known false positives (`PacketFuzzTest.KNOWN`, reported, not failed)

| Check | Cause | Rate (600 vanilla seeds) |
|---|---|---|
| BacktrackE | A TCP stall (lost segment) in a fight: the server sees the view of the target held and the answers late, exactly as a held view looks. Without the generator's stalls (same random stream) the seeds raise no BacktrackE. | 19 seeds, some confirmed |
| CriticalsC | ~30 fps: flying packets lie on the frame grid (two thirds of a tick), so one fall's length is off by up to ~10 % and the median of 10 can reach the 4 % margin. Not loosened: margins move only with real legit traces. | 1-2 seeds |
| VelocityB | Knockback into a block the player placed a few ticks before, during a downlink stall. One unconfirmed flag; cause not pinned down yet. | 1 seed |

Backtrack and Velocity belong to other threads; the issues carry the seeds.
