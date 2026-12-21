# JumpA, JumpB

Code: `core/.../check/prediction/PredictionChecks` (`jumpTick`, `jumpB`), using PredictionA's prediction
(`MovementPredictor.groundJump`). Native 1.8.x clients only (1.7.10 and 1.9+ have the same rule, see below). New
checks: alerts and `violations.log` only (`mitigate: false`, `ban-vl: 0`).

| Check | Fails | Targets |
|---|---|---|
| JumpA | the 17th and every later jump in a row made in the first tick after landing, less than 10 ticks after the jump before | NoJumpDelay |
| JumpB | the 17th and every later jump 3 or fewer ticks after the one before, in a run only a jump that waited on the ground ends | NoJumpDelay, also between open-ground jumps |

## The 1.8.9 rule

`EntityLivingBase.onLivingUpdate`: a jump sets `jumpTicks = 10`, every tick takes 1 off, and the jump key jumps only
on the ground with `jumpTicks == 0`. A tick with the key up sets `jumpTicks = 0`. A normal jump is 12 ticks in the air,
so the delay has always run out by the landing: NoJumpDelay only makes a difference when the player lands sooner (a
low ceiling, a corner, a block up). There, a jump in the first tick after landing and less than 10 ticks after the last
one is only possible if the key was released and pressed again in the air. A hand tapping space can do that, but misses
landings; NoJumpDelay hits every one.

## Why no check can be exact

The jump key is not sent. With the key up for one tick `jumpTicks` is 0, so every early jump is legal if the key was
released and pressed again in the air: a jump sooner than the delay proves a re-press, not a cheat. What the prediction
does prove exactly is each jump and how long the re-press had: a jump 3 ticks after the last (a 2-block ceiling) needed
the key up in one of the 2 ticks between and down again, which a hand mashing space only hits most of the time
(`legit-jumpspam-ceiling-01`: 57 of 76, at most 16 in a row). In water and lava the key does show (0.04 up per tick),
but the jump there is not a ground jump.

## JumpB

At each proven ground jump with the last proven jump known (a teleport or an unknown tick forgets it):

- 3 or fewer ticks after the last: the run grows; past 16 (`JUMP_B_STREAK` + `margin`) each such jump fails, weight 1
  plus the jumps past 16.
- It waited: it came a tick or more after the first tick it stood on the ground, and that tick was within 10 of the
  last jump (a held key waiting out the delay, or a late press). The run ends, `decay` (1) comes off.
- Anything else says nothing and leaves the run: a jump that landed after the delay ran out (open ground, 12 ticks in
  the air), or one 4-9 ticks after the last right at landing (a higher ceiling, a block up: a hand re-presses within
  200-450 ms at ease, so those are not counted at all).

So the difference from JumpA: JumpA ends its run at every open-ground jump, so NoJumpDelay that hits a head-hitter in
bursts of under 17 jumps between open ground never failed it. JumpB keeps the run over open ground, teleports and
unknown ticks, and only counts the cycles a hand struggles with (JumpA also counts 4-9 tick cycles, where a player
tapping space up a staircase can jump on every step).

### Measured (JumpB)

| Trace | Within 3 | Waited | Longest run | Failed | Flags |
|---|---|---|---|---|---|
| `legit-jumpspam-ceiling-01` | 57 | 19 | 16 | 0 | 0 |
| `legit-sneak-ceiling-01` | 41 | 63 | 4 | 0 | 0 |
| `legit-sneak-ceiling-02` | 7 | 28 | 2 | 0 | 0 |
| `nojumpdelay-ceiling-01` | 119 | 1 | 82 | 87 | 85 |
| Every other corpus trace | 0 | | 0 | 0 | 0 |

Simulator (`MovementSimulationTest.noJumpDelayUnderACeilingIsJumpB`, `MovementSimulation.ceiling`/`holdJump`/
`noJumpDelay`): head-hitters 2 blocks wide with 20 open blocks between, jump key held, 6,000 ticks, seeds 21-24.
Vanilla key: 0 flags on every seed. NoJumpDelay with a delay of 0-3 ticks: JumpB on every seed (15-64 flags); JumpA
missed seed 22 at every delay and flagged 2-17 on the others. With 6 open blocks between: JumpB 24-184, JumpA 23-90.

### Red team (`nojumpdelay`, `nojumpdelay-random`, scope: Jump)

- Fixed delay: caught at 7 ticks saved and more (the cap at 0-3: every jump right at landing under a 2-block ceiling).
  The hole is a delay of 4 (6 ticks saved): the jump then waits a tick on the ground, which is what a hand that
  re-presses a tick late does (`legit-jumpspam-ceiling-01`: 19 of 76 jumps 4-5 ticks after the last).
- Random delay drawn from 0-9 per jump: not caught. At most a few jumps in a row come at landing before one waits, the
  same pattern as a fast hand. Open by design: the advantage is what a hand mashing space gets too.

## Other versions

1.7.10 and 1.9-1.21 use the same rule (`jumpTicks`/`noJumpDelay` 10, cleared with the key up, jump only on the ground
at 0), so JumpB needs no version branch. It judges what PredictionA proves: 1.9+ clients are judged once PredictionA
runs their version branch (#212).

## What counts (JumpA)

Only jumps the prediction proved: the chosen input jumped off the ground, the tick ended within 1E-5 of the sent
position (a jump is 0.42 up, or the ceiling's distance), and no block in it was unknown. So a slime bounce, knockback,
a step or a liquid never counts. A jump that waited a tick, or came 10 or more ticks after the last one, ends the
streak and takes `decay` (1) off the buffer. A teleport or an unknown tick ends the streak. `margin` adds instant jumps
in a row that still pass.

## Measured (JumpA)

| Trace | Jumps proven | Instant | Longest streak | Failed | Flags |
|---|---|---|---|---|---|
| `legit-jumpspam-ceiling-01` (space tapped as fast as possible under a 2-block ceiling) | 77 | 57 | 16 | 0 | 0 |
| `nojumpdelay-ceiling-01` (NoJumpDelay, same ceiling) | 121 | 119 | 82 | 87 | 85 |
| Every other corpus trace | | 0 | 0 | 0 | 0 |

Asserted in `PredictionTraceTest` on every build.

## Known risks

- Jump bound to the scroll wheel: it can release and press in every short airtime, like the cheat. One legit trace
  (fast tapping) is measured; JumpA passes exactly its 16 in a row (strict default).
- Needs PredictionA's prediction: where it does not follow (flying, riding, sleeping, unknown blocks, pushing), no jump
  counts. Flight that is only allowed (`/fly`, creative) does count: the client walks and jumps as in survival until it
  really flies, and 5 s after its last flying tick JumpA follows again. (Until 2026-11-18 allowed flight alone stopped
  JumpA, so an admin testing with `/fly` on never got a flag.)
