# ScaffoldA, ScaffoldB, ScaffoldC

Code: `core/.../check/scaffold/ScaffoldChecks` (`PlayerContext.PlaceListener`, `TickListener`). Native 1.8.x clients
only. Uses the platform's `placeTarget` record (block position and cursor bytes of every `C08` with a face, added with
FastPlace). New checks: alert and `violations.log` only, `ban-vl: 0`, nothing cancelled.

| Check | Fails | Targets |
|---|---|---|
| ScaffoldA | the eye is behind the clicked face (inner side of its plane through the hit point) | Scaffold/place modules that click faces they cannot see (e.g. the top of the block they stand on from below, sides from the wrong side) |
| ScaffoldB | no ray along the tick's look passes through the hit point | Scaffold without rotations, rotations a tick late, "silent" place packets |
| ScaffoldC | the hit point is farther from the eye than 4.5 (5.0 creative) | BlockReach, far place |

## Model (1.8.9 client)

`Minecraft.runTick()` picks the clicked block once at the start of the tick: `EntityRenderer.getMouseOver(1.0F)` casts
a ray from `getPositionEyes(1.0F)` (the position at the end of the previous tick, i.e. the last reported position,
plus 1.62, 1.54 sneaking) along `getLook(1.0F)` up to `getBlockReachDistance()` (4.5, creative 5.0).
`EntityLivingBase.getLook(1.0F)` uses `rotationYawHead`, updated during the tick, so the yaw of the previous tick; the
pitch is live and is sent at the end of this tick. Like `AttackGeometry`, every candidate is tried: yaw of the previous
tick, of this tick and of the last tick-ending packet before a teleport answer; pitch of this and the previous tick;
both eye heights for one tick after a sneak change.

`PlayerControllerMP.onPlayerRightClick` sends the hit point as `(int) ((float) (hit - block) * 16.0F)`, so the true hit
point lies in a 1/16 cube. All three checks test that cube.

Slack: 0.03 when the last flying packet omitted the position (`OMITTED_POSITION_RADIUS`), plus 0.01 for float rounding.
Every rotation candidate is tried with the vanilla table, OptiFine Fast Math (up to 3.2e-3 rad off, Lunar/Badlion) and
accurate sine, each exactly (since 2026-11-19; before, Fast Math could fail ScaffoldB at 4+ blocks). `margin` (blocks) adds to it.

## Skipped (honest limits)

- ScaffoldA is skipped while the eye (with slack) may be inside the clicked block: the ray then starts inside it (tall
  grass, sugar cane, a flower at head height) and leaves through any face.
- ScaffoldB is skipped in a tick where the server set the rotation (S08 or respawn).
- Nothing is judged while riding, in a possible spectator mode, or while the camera may be on another entity (S43).
- A Scaffold that turns to a real rotation in time and places at most one block per tick on visible faces in reach
  passes everything here (it looks like a very good bridger). Speed while bridging is the Speed checks' job.

## Measured

No trace in the corpus has `placeTarget` records yet (they were recorded before FastPlace, PR #70), so nothing is
measured on real play. Unit tests: 3,000 random vanilla picks (floor and wall, every yaw/pitch, random positions)
pass; a rotation change between ticks (previous yaw, live pitch) passes; a face above the head, a click while looking
straight ahead, and a click 4.9 blocks away fail. 0 failures on all corpus traces (they have no block clicks with
targets).

Several big anticheats judge place rotation, face and reach; this is our own implementation from the 1.8.9 client code
and the attack model already in `AttackGeometry`, no code copied.

## Buffer and cost

A failure adds `1 + min(1, miss / w)` (w = 0.5 block for A and B, 1 block for C); a passed click removes `decay`.
Defaults: threshold 2.5, decay 0.05, margin 0. Cost: fixed arrays for at most 8 clicks per tick, up to 18 ray tests
per click, a bisection only on failure; nothing allocated unless a failure is reported.

## Traces needed (new jar)

- `place-legit-<person>`: bridging (ninja, speed, god-bridge, breezily), tower, building normally, placing while
  sneaking and jumping, with 0 and 150 ms lag.
- `scaffold-<client>-<mode>`: normal, tower, keep-y, sprint, "legit"/eagle, with and without rotations.
- `blockreach-<client>`: place reach 5-6 if the client has it.
