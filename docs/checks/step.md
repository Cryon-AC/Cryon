# StepA, StepB

Code: `core/.../check/fly/FlyChecks` (`judgeStep`, network thread; it shares Fly's model of when a move follows from
the client's own physics). 1.9+ clients (ViaVersion): the same limits plus the move threshold after idle ticks, flag
only (`docs/CLIENT-1.9.md`). New checks: alert and `violations.log`; no setback and no ban by
default (`mitigate: false`, `ban-vl: 0`).

| Check | Fails | Targets |
|---|---|---|
| StepA | a move from the ground to the ground that rose more than 0.6 (+ `margin`) | Step (1, 1.5, 2 blocks in one tick) |
| StepB | a move from the ground to the ground that sank more than 0.0784 (+ `margin`) | ReverseStep / FastFall that snaps down to the floor |

## Model (1.8.9 client)

On the ground the motion is reset every tick: `motionY = (0 - 0.08) * 0.98 = -0.0784`. `Entity.moveEntity` lifts the
box at most `stepHeight` (0.6F) when a wall stops it while on the ground. `onGround = isCollidedVertically && motionY <
0`. So a tick that starts and ends on the ground (both flying packets `onGround=true`) moves y by at most +0.6 and at
least -0.0784: anything that leaves the ground (jump, walk-off, knockback) sends `onGround=false` first. No block can
explain more, so traces judge it without blocks.

Judged only when both positions were sent (an omitted position is within 0.03), in consecutive ticks, and not after a
velocity or explosion that may have been applied, a teleport, while riding, in creative or spectator. Same rules as
FlyA (`docs/checks/fly.md`).

## Limits

- A piston that pushes the player up can lift it on the ground; not live-tested, hence no setback by default.
- Packet steps (NCP mode: fake jump positions with `onGround=false`, then the top) leave the ground and are FlyA's and
  Timer's job, not Step's.
- Step at 0.6 or less (vanilla height) cannot be told apart.

## Measured (2026-11-09)

Corpus (94 traces): 17,367 ground-to-ground moves judged in 48 traces (the rest started mid-session without the own
entity id), range -0.0625 to +0.5000, 0 failures. Unit test: stairs/slabs (+0.5), +0.6 and -0.0784 pass; Step 1.0 and
drops of 0.5/1.0 fail. No Step cheat traces yet.

## NoFall

NoFall needs no own check: every 1.8.9 NoFall mode breaks Fly's model.
- **Spoof** (`onGround=true` in the air): FlyB (nothing to stand on, live) and FlyA (a landing at the free-fall height
  had nothing to land on).
- **NoGround** (never `onGround=true`): FlyA, because a move down stopped by a block must send `onGround=true`
  (simulator: 185 failed, 184 confirmed in 30 s).
- **Packet** (one `onGround=true` mid-fall to reset the fall distance): FlyA and FlyB (simulator: 88 + 55 failed).

## Traces needed

- `step-<client>-<height>`: Step 1.0, 1.5, 2.0 up blocks; ReverseStep/FastFall if the client has it.
- `nofall-<client>-<mode>`: fall 5, 10, 20 blocks with each mode, to confirm the above live.
