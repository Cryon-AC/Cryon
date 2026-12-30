# GroundSpoof: GroundSpoofA, GroundSpoofB

Code: `core/.../check/prediction/PredictionChecks` (`groundSpoof`, `groundTick`), on PredictionA's prediction
(`core/.../movement/MovementPredictor`). Native 1.8.x clients only. New checks: alerts and `violations.log` only
(`ban-vl: 0`, `mitigate: false`).

The 1.8.9 server takes fall damage and critical hits from the on-ground flag the client sends with every flying
packet: on-ground resets the fall distance (no fall damage), in-the-air with a fall distance above 0 makes a hit
critical. The flag is the client's word; the physics engine decides whether it is true.

| Check | Fails | Targets |
|---|---|---|
| GroundSpoofA | on-ground reported on a tick whose sent position the prediction reached in the air | NoFall (Spoof, "smart" once per fall), Fly/Speed modes that spoof ground |
| GroundSpoofB | in the air reported on a tick whose sent position the prediction reached on the ground | NoGround, ground-spoof Criticals (air only in the hit's tick) |

## Rule

1.8.9 `Entity.moveEntity` sets `onGround = isCollidedVertically && requested motionY < 0` from the same move that
gives the position. A tick is judged when PredictionA judges it strictly (three sent positions in a row reproduced,
tolerance 1E-5, all blocks known, not next to other players or mobs; since 2026-12-19 also while flight is allowed or
the client flies, see `prediction.md`) and the sent position is within the
tolerance of the prediction. It fails when the closest prediction's on-ground differs from the client's **and** no
tried input (keys, jump, sprint, item, hit slowdown, velocity, Fast Math, start on-ground) that ends with the client's
on-ground comes within the tolerance (+ `margin`) of the sent position (`MovementPredictor.groundOffset`). The
search tries every input when the closest one's on-ground differs, so this is the whole answer, not the first hit.

Why not PredictionA alone: NoFall does not change the position (the fall is real, only the flag lies), so PredictionA
passes every NoFall tick. Packet criticals that move the player (0.0625 hops, 1E-5 offsets) are PredictionA, BadPacketsL
and TimerA failures; GroundSpoof takes the ones that only change the flag.

A position the client stands on that the server does not have (ghost block, a block not yet confirmed) makes the
position itself miss (PredictionA) or the tick uncertain; GroundSpoof needs the position to be exactly right, so a
desync cannot fail it alone.

Buffer: a GroundSpoofA failure adds 2.5 and confirms at once (threshold 2.5); a GroundSpoofB failure adds 2 and the
second within about 1000 judged ticks confirms; a judged tick takes `decay` (0.002) off. Since 2026-12-22 (#224) one
GroundSpoofA failure is enough: a "smart" NoFall that claims the ground once per fall over 3 blocks spaces its failures
by the falls, and with one such fall every 40 s or more the decay emptied a weight of 2 before the next one, so it was
never confirmed. The rule is exact (a 1.8.9 client never differs; 0 failures on every legit trace and simulated client),
so one failure is proof. The alert shows the position, the predicted motionY, how far the engine has the player
falling and how far the closest input with the reported flag ends.

## Fall damage owed (`mitigate`, off by default)

Flagging NoFall does not undo it. With `mitigate` on (menu: "Giv faldskade"), a fall in which GroundSpoofA failed
owes its damage at the landing the prediction proves:

- The fall is followed twice, as 1.8.9 `Entity.updateFallState` does: a move down adds to the fall distance (in
  float), an on-ground tick deals `ceil(distance - 3 - Jump Boost level)` and clears it; the landing tick's own move is
  not added. Once with the client's on-ground (what the server dealt at the false claims), once with the prediction's
  (the real fall). Water, lava, cobweb and ladders clear both.
- At the predicted landing: owed = real damage - what the server dealt. Landing on slime without sneaking owes
  nothing (`BlockSlime.onFallenUpon`).
- The plugin sets the player's fall distance to `owed + 3 + Jump Boost level` (never lowering it). The server deals it
  itself on the next on-ground packet, so every vanilla rule applies: Feather Falling, Protection, the `FALL` damage
  event other plugins see, creative/invulnerable.

On a modern server (from 2026-12-30) the same: from 1.21.5 on the landing's own move counts and the damage is rounded
down (`LivingEntity.calculateFallDamage`), so the debt is counted that way there (`Protocols.landingCounts`), and the
server takes what its block, the player's boots and its `safe_fall_distance` give off it. `LiveModernMoveTest`: a client
that denies three falls of 10 blocks loses the 7 half hearts of each.

Measured (`NoFallDebtTest`, 20-block pillar): legit walk-off 0 failures, 0 owed. NoFall on every falling tick: owed 16
(`ceil(18.77 - 3)`; 1.8.9 counts 18.77 of the 20 blocks). One claim per fall: the claim's part was dealt by the server,
the debt is the rest. Slime floor: 0 owed.

Not covered: a fall with no strictly judged spoof (e.g. NoFall only in ticks PredictionA cannot judge) owes nothing.

## Measured (2026-11-19)

- **Simulated legit client** (`MovementPredictorTest`, 40 seeds x 3000 ticks, arena with slabs, stairs, fences, web,
  ice, soul sand, water, snow, low ceilings, knockback, Fast Math): 0 failures on 73.093 strict ticks.
- **Real traces**: corpus (114) and all 140 project traces: 0 failures on 15.273 judged ticks (1.868 on legit traces; combat ticks judged since #121).
  Only traces from 2026-11-17 on carry blocks; older ones run in an inferred floor and judge few ticks.
- **Simulated cheats** (10 seeds x 3000 ticks): NoFall spoof (every falling tick) 5.256 failures of 10.573 spoofed
  ticks, PredictionA 10; NoFall once per fall 725 of 1.050 falls, PredictionA 0; NoGround 6.431 of 14.002; Criticals
  NoGround (air only in hit ticks) 290 of 584. Never the wrong letter. Misses are ticks PredictionA does not judge
  strictly (knockback not yet certain, positions omitted before, item switches).

Known false positive risk: none measured. A block the engine models wrong would show as PredictionA failures first.

Needs traces (with blocks, from the current build): NoFall in every mode (Spoof, Packet, NoGround, "smart") from 5, 10
and 20 blocks; Criticals NoGround/Packet; legit falls (3-20 blocks, onto slabs, slime, hay, water, ladders).

1.9+ clients (2026-12-22, the NoFall debt from 2026-12-26): every release sets on-ground from the same move
(`verticalCollision && y < 0`, 1.18.2+ `verticalCollisionBelow`), so both checks run on the release's own prediction
unchanged. Simulated clients of 13 releases (`ModernMovementChecksTest`): 0 legit failures; NoFall (A) and NoGround on
half the ground ticks (B) flagged on every release. From 2026-12-28 also a 1.9-1.21.1 client that has said "in the air"
since it joined: a tick that ends right where the client did now counts as followed whatever on-ground the client says.
