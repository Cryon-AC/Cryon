# JumpA

Code: `core/.../check/prediction/PredictionChecks` (`jumpTick`), using PredictionA's prediction
(`MovementPredictor.groundJump`). Native 1.8.x clients only. New check: alerts and `violations.log` only
(`mitigate: false`, `ban-vl: 0`).

| Check | Fails | Targets |
|---|---|---|
| JumpA | the 17th and every later jump in a row made in the first tick after landing, less than 10 ticks after the jump before | NoJumpDelay |

## The 1.8.9 rule

`EntityLivingBase.onLivingUpdate`: a jump sets `jumpTicks = 10`, every tick takes 1 off, and the jump key jumps only
on the ground with `jumpTicks == 0`. A tick with the key up sets `jumpTicks = 0`. A normal jump is 12 ticks in the air,
so the delay has always run out by the landing: NoJumpDelay only makes a difference when the player lands sooner (a
low ceiling, a corner, a block up). There, a jump in the first tick after landing and less than 10 ticks after the last
one is only possible if the key was released and pressed again in the air. A hand tapping space can do that, but misses
landings; NoJumpDelay hits every one.

## What counts

Only jumps the prediction proved: the chosen input jumped off the ground, the tick ended within 1E-5 of the sent
position (a jump is 0.42 up, or the ceiling's distance), and no block in it was unknown. So a slime bounce, knockback,
a step or a liquid never counts. A jump that waited a tick, or came 10 or more ticks after the last one, ends the
streak and takes `decay` (1) off the buffer. A teleport or an unknown tick ends the streak. `margin` adds instant jumps
in a row that still pass.

## Measured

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
