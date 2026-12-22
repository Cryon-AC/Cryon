# FastLadderA (climbing faster than 1.8.9)

Code: `core/.../check/prediction/LadderClimb.java`, run by `PredictionChecks` on PredictionA's ticks and blocks.
Ported from PR #138 (2026-11-19, never merged) on 2026-12-16.

## Rule

`EntityLivingBase.moveEntityWithHeading` on a ladder or vine (the feet cell at the start of the move, `isOnLadder`)
clamps a fall to -0.15, moves, sets `motionY = 0.2` when the move hit a wall, then applies gravity and drag. In the
air (no jump, no step: neither end of the move on the ground) a move up is therefore at most
`(0.2 - 0.08) * 0.98 = 0.1176` or the last move after gravity, whichever is more. A ceiling or the 0.005 cut only
lower it. Exact (1E-7). 1.7.10 clients climb by the same code.

**Not judged:** a liquid or an unknown block in or next to the box (water lifts 0.3 at a wall), velocity and
explosions, teleports, riding, a player who may fly, and every tick PredictionA does not judge (other entities near,
effect changes). Ticks that start or end on the ground are not judged.

**Why its own check.** PredictionA explains climbing exactly but never judges it: every tick against the wall is a
bump, which it judges only strictly, and the keys that climb and those that do not end in the same place (the
difference shows only in the next tick), so the prediction never gets strict. Measured on main (2026-12-16) with the
scripted course of `ClimbAndVoidTest`: PredictionA judges 0 of 80 legit climbing ticks and 0 of 60 FastLadder ticks.

**Buffer.** A failure weighs 1-2 (1 + excess / 0.25), threshold 3.5, decay 0.1. No mitigation (`NO_MITIGATE`),
ban-vl 0: alerts and log only.

## Measured

| Source | Climbing ticks judged | Highest legit rise | FastLadderA |
|---|---|---|---|
| `ClimbAndVoidTest`, legit ladder and vine | 76 + 76 | 0.11760000229 | 0 |
| `ClimbAndVoidTest`, FastLadder 1.5x | 56 / 59 | - | 56/56 and 59/59 ticks fail |
| `MovementSimulationTest`, 16 legit walks (jumps onto ladders, knockback, lag 50-200 ms, stalls) | 717 | 0.3332 (after a jump) | 0 |

No corpus or archive trace climbs a ladder, so real traces judge nothing yet.

**Known false-positive risk:** none known. A piston pushing a player on a ladder is not modelled (pushed ticks are
unknown cells, so not judged). Wanted: a legit trace climbing ladders and vines, and a FastLadder cheat trace.

## Spider and AntiVoid (no new check)

- **Spider** (climbing a plain wall) is FlyA's: FlyA judges gravity per tick in the air and exempts only liquids,
  webs, ladders and vines, not walls (`FlyChecksTest` FLY_UP).
- **AntiVoid** (a bounce up when falling into the void) is a position no input explains: PredictionA catches it in
  open air (`ClimbAndVoidTest`), FlyA too.

1.9+ clients (2026-12-22, flag only): the climb is the same in every release (`LivingEntity.handleOnClimbable`: 0.15
clamp, 0.2 up against a wall or jumping, then gravity and x0.98: 0.1176 a tick); after idle ticks the client may have
run the bound rises by the move threshold. Ladders and vines are unknown blocks in `ModernBlocks` until their branch
lands, so FastLadderA judges no 1.9+ tick yet.
