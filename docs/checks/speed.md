# Speed: SpeedA, SpeedB, SpeedC

Code: `core/.../check/speed/SpeedChecks`; judged on the main thread from `WallService` through `BukkitMotionView`
(`calm` for liquids, pistons, flight and vehicles around the moves, `plainFloor` for the block under the feet, `stuck`
for a push out of a block, `clear` for SpeedB's free space). Horizontal movement only; vertical movement (Fly, Step,
NoFall) is a separate family.

The idea of checking each tick against the inputs the client could have pressed comes from prediction anticheats such
as Grim (GPL-3). No code is taken from them: the model below is our own, written from the 1.8.9 client
(`EntityLivingBase.moveEntityWithHeading`, `Entity.moveFlying`, `EntityLivingBase.jump`, `EntityPlayerSP`).

## The model

Per client tick (one flying packet), with `d` the horizontal displacement and `pp`/`prev` the two packets before:

| Part | Value |
|------|-------|
| Motion at the start of the tick | last displacement x friction chosen from onGround two packets ago: 0.91 air, 0.6 x 0.91 plain floor |
| Components under 0.005 | zeroed (`onLivingUpdate`) |
| Sprinting hit before the move (attack key is handled first) | motion x 0.6 per hit; the smallest explanation is taken |
| Jump (left the ground: onGround before and higher now) | + 0.2 along the yaw (`MathHelper.sin` table), sprint flag not trusted |
| Input, ground (onGround in the last packet) | at most 0.13 x (1 + 0.2 per Speed level) x `0.16277136 / 0.546^3` (sprint) |
| Input, air | at most 0.026 (sprint `jumpMovementFactor`) |

`moveFlying` scales the keys so that a diagonal never exceeds the acceleration; sneaking, item use and the 0.98 factor
only shorten it. Everything is computed as the client does (float constants, sine table). On legit traces the largest
input is exactly the limit (`max -0.0001` = `-EPSILON`).

## SpeedA: input too long

The input the tick needed (displacement minus motion) is longer than the vanilla maximum. Blocks can only take motion
away, so per axis:

- a component that moved less far than its motion in the same direction, or not at all, may be a collision this tick
  and counts 0;
- a collision in the last tick zeroes the motion (`Entity.moveEntity`), so the smaller of "with motion" and "from 0"
  is taken.

That keeps SpeedA exact in open space and lets it judge next to walls without knowing the blocks, so the corpus can
replay it. Speed (ground multiplier), Bhop, LowHop, OnGround speed and Strafe with extra speed all fail every tick.

Fails when the input is more than `margin` (default 0, only `EPSILON` = 1e-4) beyond the limit. Weight 1-2 (full at
0.05 blocks), threshold 2.5, decay 0.05 per passed tick.

## SpeedC: sprint speed while not sprinting (NoStop)

A tick the client reported not sprinting must fit the walking input: on the ground this tick's sprint actions, in the
air the previous tick's (jumpMovementFactor is set after the move), no sprint-jump boost. Details and measurements in
`wtap.md`. 0 failures on every legit trace and 160 simulator runs; a simulated NoStop client is confirmed.
The walking speed is the attribute the client holds (`ClientSpeed`): a stop reported while the server's echo of the
flag byte with the sprint bit off may have been processed (reported `S1C`, as PredictionA) may be that echo, which
clears the flag and keeps the sprint modifier until the client sets sprint itself or processes an `S20` (#173).

## SpeedB: input in a direction no keys give

`moveFlying` rotates the strafe and forward inputs by the yaw of the same tick, and every vanilla modifier scales both
keys alike, so the input lies on one of 8 directions 45 degrees apart from the yaw. SpeedB measures how far (in blocks)
the input is from the nearest of them, minus 1 degree of the input's length, 2e-3 rad of the 0.2 jump boost on a jump
tick, and `EPSILON`. OptiFine's Fast Math (also Lunar, Badlion) uses a 4096-entry table indexed by a truncated cast:
for negative yaws the angle is off by up to a whole step, 1.53e-3 rad. The first build allowed 1e-3 and flagged legit
Fast Math players running normally (2026-10-31, live; reproduced in the simulator: 26 failures a minute). 2e-3 rad
still flagged legit players live the same day (no log lines or traces yet), so the input now gets a whole degree;
Strafe and Bhop leave the key directions by 10-45 degrees.
SpeedB is not judged while sneaking on the ground or within 2 ticks of a sneak change: at a block edge
`Entity.moveEntity` stops the move by testing the space one block down (no block in the box) and leaves the motion
unclipped.
The same sneak clip shortens the move but keeps the motion, so the tick after a sneaking ground move does not carry
the displacement times the friction but anything between that and a bound on the unclipped motion (per axis, same
sign): the bound of the move before times its friction plus the largest input (0.3 x 0.98 on both keys while sneaking
steadily, no sprint jump boost since sneaking stops sprinting; the full sprint input within 2 ticks of a sneak change).
SpeedA and SpeedC take the carried motion in that range nearest to the move; SpeedB is not judged that tick.
A jump under a block 1.8 above the feet is stopped at once: the position does not rise and the client reports not on
ground (collided upwards). The sprint jump boost of 0.2 is still added, so such a tick counts as a jump.
Strafe (turning the motion towards the keys without friction) and speeds that set the motion instead of adding to it
leave the direction.

A wall turns a move, so SpeedB is judged only where `MotionView.clear` says no block can have touched the moves, and
only for inputs of at least 0.01. Traces carry no blocks, so **SpeedB is not replayed in the corpus** (like WallA and
WallC). In the corpus without blocks, ticks next to walls fail it (fastbreak tunnels, wall sliding); none of those is
judged on the server. Threshold 4, decay 0.05, margin 0.

## What is not judged

Velocity and explosions (that tick and the next); teleports and the 3 ticks after (the client keeps the motion it
had before an ender pearl and may stand partly inside the block it landed against); riding; creative and spectator; flight allowed; liquids
, moving pistons, soul sand (x0.4 after the move; for 1.15+ clients also up to half a block below the feet) and cobweb
in the box around the moves; ice, packed ice and slime
under the feet; a boat or minecart within 1.2 of the box (`MotionView.alone`; players and mobs never push the
1.8.9 client's own player, `collideWithNearbyEntities` runs only on the server, so close combat is judged since
2026-11-19); a solid block at feet + 0.5 or + 1.5 at any of the four `pushOutOfBlocks` points (the client
sets 0.1 motion out of a normal cube);
positions the client did not send (moved less than 0.03); unknown own entity id (velocity unknown, older traces);
blocks the client was sent that the world does not hold (`BlockSync` ghosts: a combat-tag glass wall sent with
`Player.sendBlockChange`, compared with the world on the main thread every tick; they count as unsettled until the
world's state is sent again or chunk data replaces the section; first seen live 2026-11-09 on an HCF spawn wall);
death: from the transaction before `S19` status 3 / `S06` health 0 until one after the respawn (`EntityPlayer.onDeath` sets the motion to 0.1 up and 0.1 sideways, input is blocked, the box is 0.2).

1.9+ clients (ViaVersion) follow their release's rules as version branches, flag only: `docs/CLIENT-1.9.md`, "Speed, Fly
and Step".

## Measured

- Simulator (`SpeedChecksTest`): 80 legit runs of 60 s, each with the vanilla and the Fast Math sine table (random keys and turns, sprint, sneak, jumps, sprinting hits,
  Speed I/II on and off, knockback, 10-400 ms jittery ping): 0 failures, >500 ticks and >300 directions judged per run.
  Cheats over 30 s: Speed x1.3 (A 62-64 flags), Bhop 0.55 (A 522-525, B 504-513), OnGround x1.1 (A 101-102, B 69-70
  since the 1 degree tolerance), Strafe (A 221-232, B 329-335).
- Corpus (2026-10-29): 2,316 judged ticks in legit traces (`keepsprint-slinky-trace6`, `noslow-bow-switch-legit`, the
  six `fastbreak-legit-*`, `legit-hitflick-delta002`), 0 failed; 21,489 ticks in cheat traces of other checks (lag,
  KeepSprint, KB delay, FastBreak, ...), 0 failed. Older traces (`legit-pvp-*`, `legit-player-*`, `legit-highping-*`)
  have no own entity id and are not judged.
- Outside the corpus (`traces/velocity`, `traces/suspects`): `vel-legit` and `vel-legit-lag75` (75 ms Clumsy lag, being
  hit into walls), `echoplayer-20261028-clean`, and the 2026-10-22 velocity tests: about 21,000 ticks, 0 failed, except
  `(test3)022_Charli`: 6 failed ticks, 5 of them a push out of a block (exactly 0.1 per tick), which `stuck` now skips
  on the server.
- Before the collision rules: `vel-legit` failed 10 ticks (motion zeroed by a wall in the last tick, sprint jump at the
  start of a trace with an unknown sprint flag); both are modelled now.
- 2026-11-23: `legit-sneak-ceiling-01/-02` (Bravo1, sneaking and sprint-jumping under a low roof, parkour-like):
  SpeedA 12 + 8 failures and SpeedC 13 before the fix, 0 after (919 + 782 ticks judged, max excess -0.0001). Every
  other corpus trace judged exactly as before. Simulator: 40 runs of 60 s under a roof (1.8 + 0 and 1.8 + 0.2) with
  random sneak edge clips, 0 failures; Speed x1.3 under the roof still confirmed.
- No Speed cheat traces yet.

## Known false positives (to verify with traces)

- 2026-11-23 (fixed, found by `VanillaMovementTest` (core)): SpeedB `input ... off every key direction (ground)` walking on slime: a move
  that ends on slime has its motion scaled (`BlockSlime.onEntityCollidedWithBlock`), and only the floor the friction
  came from was tested. The floor where the judged move starts must now be plain too.
- Fixed 2026-11-24: a plugin that raises the walk speed (`setWalkSpeed`, attributes) was not known. The bound is now
  the client's attribute from `S20` (`ClientSpeed`, see prediction.md audit 2), from when the client processed it.
- 2026-10-31, live: SpeedA flagged an ender pearl thrown up the side of a wall (`moved 0.064, vanilla at most 0.000 +
  0.0260 input (air)`) on the tick after the teleport answer: the client kept motion from before the teleport, or was
  pushed out of the wall. Fixed by the 3-tick teleport hold and the wider `stuck` test.
- 2026-10-31, live: SpeedB flagged legit players running normally after the Fast Math fix. Without log lines the
  cause is unknown; fixed by the 1 degree tolerance, the sneak skip and the entity skip. Needs a trace if it returns.
- SpeedB: blocks the server and client disagree on (ghost blocks) right next to the player.
- 2026-11-09, live (fixed): SpeedB `input 0.0551 ... off every key direction (air)` and VelocityC `moved 0.431 ...
  (93%, 4 ticks after knockback)` on legit players the moment they died. `S19` status 3 runs `EntityPlayer.onDeath` on
  the client, which sets the motion and blocks input; no check knew. Now not judged from death to respawn
  (`DeathMotionTest` reproduces both flags without the exemption).

- 2026-11-23 (fixed): SpeedA `moved 0.476, vanilla at most 0.148 + 0.1300 input (ground ...)` on a sprint jump
  against a block right above the head (the jump boost was only allowed when the position rose), and SpeedA/SpeedC
  `moved 0.030, vanilla at most 0.000 + 0.0260 input (air)` on the tick after a sneak at a block edge (the clipped
  move was taken as the motion). Traces `legit-sneak-ceiling-01/-02`.

- 2026-12-21 (fixed, #173): SpeedC `moved with input 0.1300 = x1.30 of walking (ground) while not sprinting` on a legit
  fighter in `LiveLagTest` at 300 ms (once in each of three runs): the server's `S1C` (sprint off, after the hit that
  stopped its sprint) reached the client a frame before the `S20`, the client still held the sprint key's modifier.
  `SprintEchoLagTest` reproduces it (`x1.27`) and passes now.

## Ideas, not built

- Exact magnitude: the input length is one of a few values (walk, sprint, sneak, item use, x Speed); SpeedA only bounds
  it by the sprint value, so walking 1.3x faster without sprinting passes.
