# PredictionA

Code: `core/.../movement/` (the engine: `PlayerPhysics`, `BlockShapes`, `MovementPredictor`, `MoveSpeed`, `FastMath`)
and `core/.../check/prediction/PredictionChecks` (the check: ticks recorded on the network thread, predicted on the
main thread by `WallService` against `BukkitPredictionWorld`). Native 1.8.x clients only. No ban (`ban-vl: 0`) until
live play has measured it.

**Setback** (`mitigate`, off by default until legit traces with blocks have measured the check; toggle per check in
`/ac menu`, and globally with "Setback ved snyd" / `mitigation.setback`): every failure keeps the safe position (the last on-ground position the server saw with no
movement failure in the last moment) from moving on, and a confirmed failure (buffer 3: two failures close together)
teleports the player back to it. The teleport answer restarts the prediction there with zero motion, so a setback
never leads to another. Ticks the prediction is unsure of (positions not sent, knockback that may not have arrived,
blocks not settled on the client, pushing, flight) are not judged, so lag and velocity do not set a player back.

The approach is Grim's (predict every input, follow the client); the code is written from the 1.8.9 client, except the
OptiFine Fast Math table, which follows GrimAC's `LegacyFastMath` (GPL-3.0, credited in the file and the README).

| Check | Fails | Targets |
|---|---|---|
| PredictionA | a sent position farther than the tolerance from every position the 1.8.9 movement code reaches from the last one with any input the client could have had | Speed, Bhop, Strafe, Fly/Glide/AirJump, Step/HighJump, Spider, Jesus, FastLadder, NoWeb, NoSlow on soul sand, Velocity (reduced or ignored knockback), any movement a cheat makes that the client code cannot |

## Engine

`PlayerPhysics.tick` is one client tick, written from `EntityPlayerSP`, `EntityPlayer`, `EntityLivingBase` and `Entity`
of 1.8.9 with the client's float and double arithmetic:

| # | Fact | Source |
|---|------|--------|
| E1 | Order: water test and flow push, `jumpTicks`, motion components under 0.005 zeroed, keys (sneak x0.3, item in use x0.2), jump, keys x0.98, `moveEntityWithHeading` | `onEntityUpdate`, `onLivingUpdate` |
| E2 | Water: `moveFlying` 0.02 (Depth Strider), x0.8 / x0.800000011920929 - 0.02, climb out 0.30000001192092896 against a wall; lava x0.5 | `moveEntityWithHeading` |
| E3 | Ground: input = `getAIMoveSpeed` x 0.16277136 / f^3 with f = slipperiness x 0.91 (0.6, ice 0.98, slime 0.8); air: `jumpMovementFactor` 0.02, 0.026 if sprinting **in the previous tick** (`EntityPlayer.onLivingUpdate` sets it after the move); then gravity -0.08, x0.98 | `moveEntityWithHeading`, `EntityPlayer.onLivingUpdate` |
| E4 | Ladder/vine: x/z clamped to 0.15, y at least -0.15, 0 when sneaking; 0.2 up against a wall | `moveEntityWithHeading` |
| E5 | `moveEntity`: cobweb (x0.25 / x0.05), sneaking at an edge (0.05 steps), y-x-z clipping against every collision box, step (two lift variants, 0.6), `onLanded` (slime bounce), slime walk (x(0.4 + abs(y) x 0.2)), `doBlockCollisions` (soul sand x0.4, cobweb) | `Entity.moveEntity` |
| E6 | Collision boxes of every 1.8.9 block, with the neighbour-dependent ones (stairs, fences, panes, walls, gates, doors, chests); shapes it cannot know (moving pistons, unknown ids) make the tick uncertain | `Block.addCollisionBoxesToList` and subclasses |
| E7 | Jump 0.42 + 0.1 per Jump Boost level; sprinting adds 0.2 along the yaw | `EntityLivingBase.jump` |
| E8 | Movement speed attribute: base and modifiers from `S20`, potion modifiers from the effects, sprint modifier 0.30000001192092896 | `ModifiableAttributeInstance.computeValue` |
| E9 | Sine table: vanilla (65536) or OptiFine Fast Math (4096, Lunar/Badlion) | `MathHelper` |

`PlayerPhysicsTest` checks known values: sprint 0.2806 and walk 0.21585 per tick, the jump arc (0.42, 0.3332, ... and
0 in the 6th tick: 1.8 zeroes motion under 0.005), the slab step, sneaking at an edge, the water sink speed and cobweb.

## Prediction

Per client tick the predictor tries every combination of: keys (9), jump, item in use (when one may be), up to two
sprinting-hit slowdowns (x0.6, when the tick had attacks), a pending velocity (when it may have arrived), the sprint
modifier the server's `S20` left (until the client sets sprint itself), the sine table, the on-ground of the start
(only while not settled), Depth Strider 0-3 (only in water when the boots are unknown). It stops at the first one that
lands on the sent position (1E-9), ordered so that the last keys come first: about 8-15 simulations per tick in
practice, a few microseconds.

**Following the client.** After each tick the chosen input is run again with the difference to the sent position added
to the motion before the move. A free move's post-move motion is the move times the friction, so this reproduces the
client's motion whatever the input was: each tick is judged from where the client really was.

**Uncertainty.** The state is *settled* after three sent positions in a row the prediction landed on (position, then
motion, then the on-ground the motion's friction came from). Settled ticks are judged at 1E-5. Before that a tick is
judged loosely (tolerance 0.01 + the slack) and not at all if its move touched a block. The slack comes from:

| Source | Slack |
|---|---|
| Position not sent (within 0.03 of the last sent one) | 0.03 + distance of the prediction from the last sent position; motion 0.06 + 0.08 + the move |
| Correction from a start that was not exact | friction gap 0.364 x the move + 0.08; 0.5 (not judged) if a jump may have been hidden |
| Sneaking held at an edge | 0.15 (the motion keeps growing behind a position that does not move) |
| Two inputs that end in the same place but leave different states (keys against a wall in water, a jump onto a step) | their difference; on-ground differs: not judged |

Of two inputs that end in the same place, the one whose on-ground matches the client's report is followed (1E-8
tie-break, or the slack while not settled). The report is never trusted otherwise.

## Not judged (followed, not compared)

Flight allowed or recent (5 s), creative, spectator, riding, dead, a pending teleport (the answer restarts the
prediction at the teleport position with zero motion), another player within 0.85 + 1 of the box (pushing), mobs,
boats or minecarts within 4 blocks, an explosion or two velocities in one tick, an effect that changed within 3 ticks
or is in flight, a block that is not loaded or not settled on the client (`BlockSync`, recent block events), a normal
cube at the `pushOutOfBlocks` points, unknown block ids and moving pistons.

## Velocity

`S12` and `S27` carry the transaction written before them. The velocity may have been applied in a tick whose flying
packet came after the client answered that transaction, and certainly was once it answered the next one: the predictor
tries it while it may have arrived and must use it in the first tick it certainly had. A velocity the chosen input used
is dropped with every older one.

## Measured

| Data | Judged ticks | Strict | Failed | Largest legit offset |
|---|---|---|---|---|
| Simulated 1.8.9 client (`MovementPredictorTest`, 40 seeds x 3000 ticks: slabs, stairs, fences, cobweb, ice, soul sand, water, snow, low ceilings, knockback 1-3 ticks late, sprint hits, item use, Fast Math) | 90,144 | 73,093 | 0 | strict 5.0E-15, loose 0.41 (within its slack) |
| Real legit traces, floor inferred from where the player stood (traces before 2026-11-17 carry no blocks) | 98 | 97 | 0 | 1.4E-14 |
| Real legit traces with recorded blocks (5, incl. `legit-alfa-wall-corner-04`: walking in a corner between clay walls, RTT 15 ms, no jitter or loss) | 620 | 600 | 0 | 7.1E-15 |
| `legit-eat-jump-drop-alfa-01/-02` (2026-11-18, blocks): eating, jumping and dropping the food with Q, ~20 ms ping | 231 | 229 | 0 | 2.3E-13 |
| All corpus traces, inferred floor | 3,509 | 3,319 | 56 | (the failures are at walls the inferred world does not have, and cheats) |

Simulated cheats (10 seeds each): Speed x1.15 on the ground 5,629 failed ticks, Fly (no fall) 5,817, Step +1 block 505,
Strafe in the air 8,701.

Real legit traces judged so far are few, because older traces have no blocks and no own entity id. The inferred world
also explained a 1.8.9 detail live data showed at once: the air acceleration uses the previous tick's sprint state.

## Known risks

- Fixed 2026-11-18 (alfa 004, flagged live 14 times in 15 s): the client keeps its bounding box, so against a wall the
  box ends exactly on the block edge, while the box rebuilt from the sent position (+- 0.3F) can end an ulp inside the
  wall (50.69999998807908 + 0.3F = 51.00000000000001). Vanilla's offset code ignores a wall the box already overlaps,
  so the prediction walked through it. Boxes within 1E-9 of a block now count as touching.

- Traces with blocks (recorded from 2026-11-17) have not been replayed yet: the first ones decide the real-world
  numbers. Water, lava, ladders, soul sand and ice are modelled but measured only in the simulator.
- A plugin that changes the player's movement without a packet the core sees (custom velocity through NMS, a walk speed
  set without `S20`) would fail every tick it acts.
- Fixed 2026-11-18: a `C07` drop ended the item use at once, but the client keeps eating (slowed) until the server's
  `S2F` replaces the stack. The two eat-jump-drop traces failed 5 and 9 ticks (0.0039-0.028 blocks), now 0.
- Blocks the client predicts itself (placing under its feet) are unknown until settled: not judged, not a false flag.

## Cost

Network thread: one ring write per tick. Main thread: 8-15 one-tick simulations per tick on clean movement (up to a few
hundred for a cheater or around unknown blocks), a block cache per player and tick (no allocation per lookup), one
entity scan per player per server tick.
