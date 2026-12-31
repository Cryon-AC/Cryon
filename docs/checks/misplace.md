# MisplaceA, MisplaceB (and HitboxD, ReachD)

Misplace (Vape, Drip, Raven and others) moves the client's *shown* position of other players a little towards the
player, so ordinary hits land from further away. The server never sees the shown position. A shift along the line
of sight only shows up as a ray distance over 3.0 (ReachA), and only on hits where the target really was between
3.0 and 3.0 + shift away; a shift of a few hundredths of a block makes such hits rare, and ReachA, HitboxB and
HitboxC each forget them within about 100 hits. Two new signals close that gap.

| Check | Fails when | Magnitude |
|---|---|---|
| MisplaceA | a right click's hit point (`C02 INTERACT_AT`) lies on no legitimate look ray from any legitimate view of the target | blocks off the nearest ray |
| MisplaceB | a hit is beyond reach under the player's own aim reading, remembered over hundreds of hits | blocks beyond reach |
| HitboxD | a right click's hit point lies outside the vanilla player box (grown by the 0.1 border) | blocks outside the box |

Code: `core/.../check/CombatChecks.java` (`judgeOwnAim`), `HitPointRules.java`, `core/.../combat/AttackGeometry.java`
(`hitPointRayResidual`), `HitPoints.java` (`outside`), `core/.../HitPointQueue.java`.

## The hit point (MisplaceA, HitboxD)

A 1.8.9 client right-clicks only `objectMouseOver`, which `getMouseOver(1.0F)` sets at the start of `runTick` (eye at
the current position, look from the head yaw and the live pitch). On a player, `rightClickMouse` sends `C02
INTERACT_AT` with `hitVec - entity.pos` as three floats, then `C02 INTERACT` (and `C08` with a sword: block-hit).
So the client tells the server exactly where its ray met the box it showed, *relative to where it showed the target*.

- For a legitimate client, (the target's client position) + (hit point) lies on the look ray from the eye. The server
  knows every legitimate client position of the target (the transaction branches of `EntityTracker`), the eye
  (sent position, both eye heights when the sneak state is uncertain, a 0.03 sphere when the position was omitted)
  and every look reading `evaluate` uses for ReachA (previous/current yaw, mouse-delay fix, the trig tables). The
  residual is the distance from that point to the nearest such ray, less the branch radius, the omission slack and
  1e-5 (float rounding of the packet). A shown target moved by `d` is off by the part of `d` across the ray.
- The hit point also lies on the surface of the vanilla player box grown by 0.1: with the eye inside the box,
  `calculateIntercept` gives the exit face (KillAuraJ relies on the same). HitboxD allows the inside too (dead or
  sleeping players show a smaller box). Outside it by more than 1e-5: the client
  ray-traced a bigger box (HitboxD), or a box moved towards the attacker (ReachD, box-moving reach such as Drip
  Lite's, since 2026-12-20). Which one: `reach-hitbox.md`, "ReachD".
- Each hit point is reported under one name (2026-12-20, `CombatAttribution`): off every ray MisplaceA (its distance
  is the move's, so ReachC leaves it), outside the box on a ray HitboxD or ReachD, on the box and a ray but beyond
  reach ReachC. The verdict also names the owner of the player's attack failures, so a Misplace user's long rays
  (ReachA, HitboxB/C, MisplaceB) stay quiet while MisplaceA catches it: `reach-hitbox.md`, "One cheat, one family".
- Resolved like an attack: queued at arrival, judged at the next flying (its rotation), same status rules (unknown
  target, not on the client, no attacker state, degraded tracking, vehicle, camera, spectator: not judged). Players
  only. Skipped for 1.7 clients (the 1.7 protocol has no hit point). 1.9+ clients from 2026-12-22, on their release's
  pick box and look (`reach-hitbox.md`, "1.9+ hit points and edges"); a 1.13+ hit point from an eye inside the box is
  the eye and not judged.
- From 26.1 (the client or the server) the packet carries the hit point as an `LpVec3`: 15 bits per axis of the largest
  one rounded up, so it arrives up to 1.1e-4 from the client's own on a player. That is allowed on top of the 1e-5
  (`Translation.hitPointRounding`). Before 2026-12-31 MisplaceA failed 87 % of the hit points of a legitimate 26.1+
  client in the simulator (18,109 of 20,925); now none.
- On modern servers from 2026-12-31 (`reach-hitbox.md`, "Modern servers"). A 1.9+ client without room for its box has a
  lower eye than its keys say, on a 1.8.8 server too: the point must lie on the ray of any of its eyes.
- Weight `1 + min(1, magnitude / 0.25)`, threshold 2.01, decay 0.01: two failures within ~100 right clicks confirm.
  Margin 0.

## MisplaceB: long memory of small reach

Every attack beyond reach under the aim reading the player's own hits have narrowed to (HitboxC's interpretations;
all readings when none is known yet, and the nearest point when no ray hits) adds 1; every other hit takes 0.002.
Threshold 2.01: three such hits within about 500 confirm. ReachA/HitboxB/HitboxC judge the same hits with decay 0.01
and split them between themselves, so a sparse small misplace never builds up any one of their buffers. Margin 0.
Judged on mobs too (with all readings); on 1.9+ clients from 2026-12-22 with their release's readings. Since
2026-12-20 MisplaceB fails quietly while
another family owns the player's hits and catches the cheat (a reach cheat's hits beyond 3.0 are Reach's); it reports
when no one else does, so a fight it confirms is still reported confirmed (`MisplaceChecksTest`).

Known false positive, fixed 2026-12-25: a Lunar player's hit 2.9999 blocks away was measured as 3.0002
(`reach-hitbox.md`, "Reach in blocks").

## Measured (2026-12-19)

Simulator (`MisplaceChecksTest`, `VanillaCombatSimulation` with right clicks on 40 % of ticks, 6 network profiles
from 0 to 300 ± 120 ms and 80 ± 200 ms jitter):

- Legit: 0 failures of MisplaceA, MisplaceB, HitboxD (and ReachA, HitboxA/B/C) over 36 fights, 17,872 hit points.
- Misplace on block-hits, MisplaceA (failed hit points / judged, fights confirmed of 18): 0.01: 7,854 / 8,958, 18;
  0.02: 7,989 / 9,093, 18; 0.03: 8,039 / 9,064, 18; 0.05: 8,323 / 9,161, 18; 0.10: 8,784 / 9,229, 18. HitboxD 0 (a
  moved box is still a vanilla box).
- Grown hitbox on block-hits, HitboxD: +0.01: 8,977 / 8,977, 18 of 18; +0.05: 9,232 / 9,232, 18; +0.10: 9,278 /
  9,278, 18 (every block-hit: the hit point is always on the surface of the box the client traced).
- Misplace on attacks only (no right clicks, 6,000 ticks), MisplaceB confirmed / ReachA, HitboxB or HitboxC
  confirmed (fights of 18): 0.03: 18 / 16 (281 of 54,159 hits fail MisplaceB); 0.05: 18 / 18; 0.10: 18 / 18.

Real traces (353 corpus, archive and project traces): no trace holds a right click on a player
yet, so MisplaceA and HitboxD have no real data. MisplaceB: 0 failures on every legit trace; cheat traces e.g. Vape
Hitboxes 0.07 34, Reach 3.25 21, Reach 3.25 lag 75 33, Drip Reach 3.36 24, KillAura 360 273, KillAura low angle 16 ms
17 (simulator baseline updated).

Live test (CI, `LiveServerTest`): `LegitBlockHitter` (block-hits on 15 % of its hits, real Paper 1.8.8) must have 0
flags; `CheatMisplace` (shown target moved 0.1 towards the bot, block-hits) must be caught by MisplaceA.

## Limitations

- MisplaceA and HitboxD need block-hits (or any right click on a player). A Misplace user who never right-clicks a
  player is left to MisplaceB and ReachA.
- MisplaceA sees only the part of the shift across the look ray. A shift exactly along the line of sight (straight
  towards the eye) leaves the hit point on the ray; in practice the target's feet, the eye height and the aim point
  are never on one line, so almost every block-hit shows it (88 % at 0.01 in the simulator).
- Not yet seen on a real client: no legit block-hit trace on a player exists. All three are alerts only (no ban, no
  mitigation) until there is one. Needed: legit traces with a lot of block-hitting (different clients: vanilla,
  OptiFine, Lunar, Badlion; ping 20-200 ms), and Misplace cheat traces (Vape/Drip/Raven, 0.05-0.3, with and without
  block-hits).
