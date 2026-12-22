# JumpA

Code: `core/.../check/prediction/PredictionChecks` (`jumpTick`, `judgeJump`), using PredictionA's prediction
(`MovementPredictor.groundJump`). Native 1.8.x clients only (1.7.10 and 1.9+ have the same rule, see below). Alerts and
`violations.log` only (`mitigate: false`, `ban-vl: 0`).

| Check | Fails | Targets |
|---|---|---|
| JumpA | the 17th and every later jump 3 or fewer ticks after the one before, in a run that a jump which waited on the ground, a pause of over 1.5 s, a teleport or an unknown tick ends | NoJumpDelay |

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

## How JumpA judges

At each proven ground jump with the last proven jump known (a teleport or an unknown tick forgets it):

- 3 or fewer ticks after the last: the run grows; past 16 (`JUMP_STREAK` + `margin`) each such jump fails, weight 1
  plus the jumps past 16. More than 30 ticks (`JUMP_RUN_GAP`, 1.5 s) after the last such jump, the run starts over:
  one open-ground jump between head-hitters (3 + 13 + 3 ticks) keeps it, a hand that stopped mashing starts anew.
- It waited: it came a tick or more after the first tick it stood on the ground, and that tick was within 10 of the
  last jump (a held key waiting out the delay, or a late press). The run ends, `decay` (1) comes off.
- A teleport or an unknown tick ends the run and forgets the last jump.
- Anything else says nothing and leaves the run: a jump that landed after the delay ran out (open ground, 12 ticks in
  the air), or one 4-9 ticks after the last right at landing (a higher ceiling, a block up: a hand re-presses within
  200-450 ms at ease, so those are not counted at all).

Until 2026-12-21 JumpA counted jumps in the first tick after landing at any cycle under 10 and ended its run at every
other jump, open-ground jumps included: NoJumpDelay that hit head-hitters in bursts of under 17 jumps with open ground
between never failed it, and a player tapping space up a staircase (9-tick cycles) could. Now the run survives one
open-ground jump, and only the cycles a hand struggles with count. (The first version of #218 kept the run for the
whole session; review: separate legit bursts under 16 would add up, so a pause of over 1.5 s, a teleport or an
unknown tick end it.)

## Measured

| Trace | Within 3 | Waited | Longest run | Failed | Flags |
|---|---|---|---|---|---|
| `legit-jumpspam-ceiling-01` | 57 | 19 | 16 | 0 | 0 |
| `legit-sneak-ceiling-01` | 41 | 63 | 4 | 0 | 0 |
| `legit-sneak-ceiling-02` | 7 | 28 | 2 | 0 | 0 |
| `nojumpdelay-ceiling-01` | 119 | 1 | 82 | 87 | 85 |
| Every other corpus trace | 0 | | 0 | 0 | 0 |

Simulator (`MovementSimulationTest`, `MovementSimulation.ceiling`/`ceilingStripe`/`ceilingGap`/`holdJump`/
`noJumpDelay`/`tapBurst`/`tapPause`), 6,000 ticks, seeds 21-24:

- `noJumpDelayOverHeadHittersIsJumpA`: head-hitters 2 blocks wide with 6 open blocks between, key held. Vanilla: 0
  flags. NoJumpDelay at a delay of 0-3: flagged on every seed (1-94 flags). With 20 open blocks between, seed 22 is
  missed (as by the old JumpA): the stretches under a ceiling are too short for 17 in a row.
- `separatedTapBurstsAreNotOneRun`: a perfect hand mashing (every jump at the first tick on the ground) in bursts of 9
  with the key up 40 ticks between, over head-hitters 6 or 20 blocks apart and under a full ceiling: 0 flags. Bursts of
  9, 12 and 16 with 10 ticks between over the stripes: 0. A burst of 30 under a full ceiling: flagged on every seed.

## Red team (`nojumpdelay`, `nojumpdelay-random`, scope: Jump)

- Fixed delay: caught at 7 ticks saved and more (the cap at 0-3: every jump right at landing under a 2-block ceiling).
  The hole is a delay of 4 (6 ticks saved): the jump then waits a tick on the ground, which is what a hand that
  re-presses a tick late does (`legit-jumpspam-ceiling-01`: 19 of 76 jumps 4-5 ticks after the last).
- Random delay drawn from 0-9 per jump: not caught. At most a few jumps in a row come at landing before one waits, the
  same pattern as a fast hand. Open by design: the advantage is what a hand mashing space gets too.

## Other versions

1.7.10 and 1.9-1.21 use the same rule (`jumpTicks`/`noJumpDelay` 10, cleared with the key up, jump only on the ground
at 0), so JumpA needs no version branch. It judges what PredictionA proves, on the release's own prediction (#212).
From 2026-12-22 it judges 1.9+ (flag only): a client that skips idle ticks may have run some before a packet, and each
counts as a tick (`MovementPredictor.idleBound`: the timing bound, 0 where the search proved no idle tick ends there),
which only makes gaps longer. Simulated 1.9-1.21.11 clients (`ModernMovementChecksTest`): 0 legit failures with the key
held under head hitters, NoJumpDelay flagged on all 13 releases (`docs/CLIENT-1.9.md`).

### 1.21.2+: the jump key is sent (from 2026-12-22)

A 1.21.2+ client sends its keys (`PLAYER_INPUT`, on change, after the tick's movement and before its movement packet;
`LocalPlayer.tick`). ViaVersion drops the packet for a 1.8 server, so Cryon reads it in front of ViaVersion
(`ViaInputTap`, `PlayerContext.inputKeys`, `docs/CLIENT-1.9.md`). Then NoJumpDelay is exact and needs no prediction
(`check/jump/JumpChecks`, Via on this server only):

- 1.21.11 `LivingEntity.aiStep`: the delay counts down first; a ground jump needs the key (`jumping =
  input.keyPresses.jump()`, auto-jump presses it there too) and a delay of 0, and sets 10; a tick without the key (or
  flying, or immobile: dead, asleep) clears it. So a ground jump under 10 ticks after the last one, with the key down
  in every tick between, never happens in vanilla.
- A jump counts only where the client stood on the ground at the end of the tick before, is in the air now and rose by
  exactly the jump power (`(double) (0.42F + 0.1F * level)`, `jumpFromGround`; the jump boost level the client may
  have, the one before until it answered a transaction after the change). A ceiling cutting the jump tick, a higher
  motion (knockback, a bounce), honey or water only hide a jump, and a hidden jump only makes the next look later.
- Ticks: one flying packet per tick (ViaVersion 5.13+'s tick end, `PlayerContext.tickEndReported`); a use rotation
  that was a still tick's only flying packet counts as a tick of its own, each of them
  (`PlayerContext.stillUseRotations`: never too few ticks). A key released in such a tick is seen
  (`PlayerContext.inputKeysThroughout`, the keys held in every input state of the span).
- Teleports, respawns, riding, a possible flight (`S39`) and creative/spectator (both may fly) start over.
- Each early jump fails (weight 1, `margin` adds early jumps in a row that still pass); a counted jump that waited
  passes. Flag only (`CheckService.viaFlagOnly`), as every 1.9+ branch.

Measured (`JumpChecksTest`, a client running 1.21.11's rule): held key under a ceiling 0.7 above the head (lands after
5 ticks) 0 failures in 600 ticks, NoJumpDelay there 99 early jumps and flagged (6 ticks after the last); open-field
jumps never early; releasing the key a tick (also in a use-rotation tick) allows the early jump; consecutive
use-rotation ticks while waiting count; a cut rise and a teleport are never judged. Needs a real 1.21.x trace with
keys.

## What counts

Only jumps the prediction proved: the chosen input jumped off the ground, the tick ended within 1E-5 of the sent
position (a jump is 0.42 up, or the ceiling's distance), and no block in it was unknown. So a slime bounce, knockback,
a step or a liquid never counts. `margin` adds jumps in a row that still pass. Asserted in `PredictionTraceTest` on
every build.

## Known risks

- Jump bound to the scroll wheel: it can release and press in every short airtime, like the cheat. One legit trace
  (fast tapping) is measured; JumpA passes exactly its 16 in a row (strict default).
- Needs PredictionA's prediction: where it does not follow (flying, riding, sleeping, unknown blocks, pushing), no jump
  counts. Flight that is only allowed (`/fly`, creative) does count: the client walks and jumps as in survival until it
  really flies, and 5 s after its last flying tick JumpA follows again. (Until 2026-11-18 allowed flight alone stopped
  JumpA, so an admin testing with `/fly` on never got a flag.)
