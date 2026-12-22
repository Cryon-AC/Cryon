# Packet fuzzer

`replay/src/test/java/.../replay/PacketFuzzer.java` generates a whole connection from a seed: a 1.8.9 client
(protocol 47) against a modelled server, written through the same `ConnectionEvents` contract the plugin feeds, as an
`.actrace`. `PacketFuzzTest` replays it through every replayable check exactly as `CorpusTest.run` wires them (trace
writer and reader included). Everything comes from one `java.util.Random` per seed, so the same seed always writes the
same bytes (`deterministic()` compares hashes) and every failure reproduces from its seed alone.

```
./gradlew :replay:test --tests '*PacketFuzzTest*'          # 24 seeds per test, part of the normal replay job
./gradlew :replay:fuzz                                     # CI job "Pakke-fuzzer": 300 seeds each, known caps checked
./gradlew :replay:fuzz --tests '*PacketFuzzTest.vanilla' -Dfuzz.seed=51     # one seed (reproduces a failure)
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
| `deterministic` | 42 | Both modes: same seed, same bytes. |
| `trackedViewHoldsWhatTheClientShows` | 1, 2, ... | At the end of every tick the position the client shows the other player at lies in one of the tracked view's branches (`TrackedPlayer`), within 1e-9: Reach, Hitbox, Misplace and Backtrack are exact only while it does. 1,300 seeds, 3.06 million ticks: 0 misses. |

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
  ticks; a click on a block starts and aborts a dig, a held button resumes an aborted one without a START), build (C08 with vanilla face and cursor, local placement, at most
  48 blocks), dig (vanilla `blockHitDelay` 5, damage from the start tick, `/5` off the ground), block with the sword
  (INTERACT_AT + INTERACT or C08 on a block, then C08 255; C07 release), inventory (C16 open, window clicks with a
  persistent action counter, C0D close), flight when allowed (C13).
- **Movement:** `PlayerPhysics` (the same 1.8.9 physics the checks use, checked against vanilla by the physics oracle)
  on a stone floor with the placed blocks; flying packets by M2 (position only when moved > 0.03 or every 20 ticks,
  look only when changed).

**Not modelled** (`PacketFuzzTest.notModelled`): the Aim and CombatScore families, KillAuraF/G and ScaffoldG judge how a
hand moves a mouse; the fuzzer's mouse is a controller (vanilla-valid steps, no human), so their flags are not counted.

## Chaos

The same client with random but well-formed packets in any order: every field any value the 1.8 wire can carry
(slots, entity ids, faces, cursor bytes, actions, window ids, huge and non-finite coordinates where the type allows),
entities in an id pool spawning, moving, teleporting and disappearing, S08 with random flags, velocity, explosions,
game mode, health, death and respawn, windows, held item, effects, abilities, attach and camera; skipped, doubled and
wrong transaction answers, bursts and freezes of up to 30 s. On top of that the stream itself breaks, which TCP never
does: 1 in 300 client packets is dropped, sent twice, or swapped with the one queued before it.

## Known false positives (`PacketFuzzTest.KNOWN`)

Reported under the vanilla report, not failed, but capped: on CI's run (300 seeds) more flagged seeds than the cap
fail the test, so none can grow. A fix that removes one lowers its cap in the same PR. Measured with the generator
of 2026-12-22; CI seeds 1-300, and 1,300 seeds for the rate.

| Check | Cause | Cap (of 300) | 1,300 seeds | Issue |
|---|---|---|---|---|
| BacktrackA | A steady 10-20 fps in a fight with jitter: answers wait up to a frame (P1) while about one tick per frame still looks smooth. | 2 | 8 | #131 |
| BacktrackE | A TCP stall in a fight. Uplink: a burst after a silence longer than two retransmission timeouts (2 × (floor + 200 ms); the generator draws 200-800 ms at any floor) is judged by arrival, and its answers read as a held view; shorter uplink stalls are dated by the tick clock (`UplinkClock`). Downlink: the client really sees the target late, as a hold does; counted once per held view. Since #207 (tracking survives a near teleport and a full set of branches instead of giving up) BacktrackE judges stalls it used to skip on a lost target: 23 → 31 seeds of 1,300. | 7 | 31 | #132 |
| CriticalsC | Low frame rates (mostly 25-35 fps): flying packets on the frame grid stretch the median fall past the margin. | 3 | 8 | #82 |
| BlinkA | An uplink TCP stall of about a second. Log only by design (STATUS.md: cannot be told from TCP retransmission). | 0 | 1 | - |
| VelocityB | Knockback into a block placed a few ticks before, during a downlink stall. | 0 | 0 (1 in 600 with the earlier generator) | #124 |

## Found and fixed

| Finding | Where | Proof |
|---|---|---|
| TickBaseA flagged one hitched frame in a fight (16 of 300 vanilla seeds) | `TickBaseChecks`: the answers that arrive with the burst are its own frame's and prove nothing | `TickBaseChecksTest.oneHitchedFrameIsNotProof`; 0 of 1,300 seeds after (#143) |
| WallA/WallC: an attack from a far claimed position walked every block layer between eye and target on the main thread (chaos and memory seeds hung) | `WallChecks.capture`: attacks beyond every reach are not judged (#136) | `WallChecksTest.attacksFromBeyondReachAreNotJudgedAndCostBoundedWork` (hangs without the fix); chaos 300 seeds and memory 0 hangs after |
| NoSlowA flagged a jump out of a sneak at a block edge while raising the sword (2 of 1,300 vanilla seeds): vanilla shortens that move but keeps its motion | `NoSlowChecks`: the kept motion is bounded over the held moves (#41) | `VanillaMovementTest.blockingNeverFlags` (block edges, one block path; both fail without the fix); 0 of 1,300 seeds after |
| Harness: speed/no-slow/keep-sprint views judged moves while flight was allowed; unbounded block loops for huge boxes and saturated coordinates | `CorpusTest` (as the plugin's `BukkitMotionView`: `mayFly`, `MAX_BLOCKS`, chunks only inside the world) | chaos seeds hung before |
| KnockbackDelayD flagged three frame hitches that fell in 3 of 4 judged knockback windows (seed 16, 1 of 1,300 seeds) | `KnockbackDelayChecks`: the reference rate's prior counts independent windows (the references overlap 9 of 10 ticks), #239 | `KnockbackDelayChecksTest.aFewHitchesInKnockbackWindowsDoNotFailKnockbackDelayD` (fails before); 0 of 1,300 seeds after |
| BadPacketsX, AutoClickerI and HitSelectB flagged a held button that came back on the block it had aborted (44, 7 and 1 of 150 seeds once the generator resumed digs) | `ResumedDig`: one FINISH after an ABORT is vanilla, the resumed dig's swings are not clicks (#323) | `BadPacketsChecksTest`, `DigClickTest`; 0 of 1,300 seeds after |
| Generator: teleported entities (S18) were lifted 1/64 block, which only 1.7.10 does (1,124 ticks outside the tracked view, 1 MisplaceA flag) | `PacketFuzzer` | `trackedViewHoldsWhatTheClientShows`: 0 misses after |
| Generator: one-tick W-taps every time (WTapA read them as automated resets); server catch-up ran ahead of the schedule | `PacketFuzzer` | WTapA 1 of 1,300 seeds before, 0 after |

## Cost

Test code only; nothing runs in the plugin. Per seed of 2,400 ticks (2 min of play) about 0.05 s: vanilla 300 seeds
15.9 s (9.3 µs per packet generated, written, read and replayed through every check), chaos 300 seeds 22.0 s
(3.7 µs per packet), memory 2 × 24,000 ticks 3.0 s, on a 4-core CI-class machine.
