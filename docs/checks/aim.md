# AimA, AimB, AimC, AimD, AimE (aim heuristics)

Heuristics on combat rotations of the kind other anticheats run in their "aim" checks (Vulcan, Karhu, Grim's aim
processor; ideas only, our own code). A rotation is judged while the player attacked within the last 20 ticks; ticks
with a server-set rotation, spectator/camera spans and riding are skipped. Each limit sits just above the most any
human did in 145 traces (corpus and `/mnt/project-files/traces`, 2026-11-22). New checks: alerts and
`violations.log` only (ban-vl 0); the limits are to be tuned with aim-cheat traces.

GCD (rotations that are not whole mouse steps of the player's sensitivity) is KillAuraD; one-tick snaps onto the
target are KillAuraF; jump-to-target-and-back is KillAuraG (`docs/checks/killaura.md`).

Code: `core/.../check/killaura/AimHeuristics.java`, run by `KillAuraChecks`. Unit tests: `AimHeuristicsTest`.

| Check | Fails when | Human maximum in 145 traces | Targets |
|---|---|---|---|
| AimA | the yaw turns (1+ degree each, same direction) with a constant non-zero acceleration (within 0.02 degree) 4 ticks in a row | 2 | auras/aim assists with linear easing |
| AimB | each yaw turn is the same fraction of the previous one (within 0.01) 4 ticks in a row | 2 | exponential "smooth" rotations (turn k % of the remaining angle) |
| AimC | while the attacked player's horizontal angle moves 1+ degree per tick, the yaw follows it within 0.05 degree 4 ticks in a row | 2 | aim lock / tracking aim assist |
| AimD | 6 of the last 20 combat yaw turns of 0.5+ degree are the exact same float | 4 | fixed-speed rotations |
| AimE | the pitch aims at the same height on the attacked player (within 0.001 block) at a distance changed by 0.02+, 3 times within 200 ticks | 1 per trace | auras computing pitch with `atan2` to a fixed point |

Buffer: a failure weighs 2, a pass takes 0.02, threshold 3.5 (a second failure within 25 passes is confirmed).

## Measured (2026-11-22)

- All legit traces and every cheat trace without an aim cheat: **0 failures** on AimA-E.
- `killaura-snap-alfa-01` (rotating aura that aims at 1.52 blocks above the feet): AimE 1 failure (not confirmed);
  KillAuraF catches it.
- Vape AimAssist (`aimassist-vape-adaptive-closest`, `killaura-vape-angle25-aimassist`): 0. It moves in whole mouse
  steps with irregular sizes and looks like a human on all five.
- No trace yet holds an aura with smooth (linear/exponential) rotations, so A, B and C have only unit tests on the
  cheat side.

## Known false positives and risks

None in the traces. Risks: cinematic camera / OptiFine zoom smoothing turns towards a target (exponential-like, AimB);
a player strafing in a perfect circle around a still target (AimC). Both need the exact float pattern 4 ticks in a
row. Wanted: Slinky KillAura smooth (S5/S6), AimAssist from other clients against a moving target, and a legit
trace with cinematic camera in combat.
