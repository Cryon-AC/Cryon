# PhaseA, PhaseB, PhaseC, PhaseD

Code: `core/.../check/phase/PhaseChecks` (positions queued on the network thread, judged on the main thread by
`WallService` through `BukkitBlockView`, the same block view WallA uses): `MoveReader` and `MoveQueue` are the network
thread's half, `MoveJudge` picks the rule, `CubeSweep` is PhaseA/B, `ShapeSweep` PhaseC/D (both `Sweep`, the client's
order of axes, from a `Reference`), `WaitingMoves` holds failures for a later drain, `GlitchGuard` finds glitch phases.
1.8.x clients, 1.7 (PhaseA/B) and from 2026-12-22 1.9+ as version branches (below). New check: alerts,
`violations.log` and setback on (`mitigate: true`), no ban (`ban-vl: 0`) until live play has measured it.

Idea borrowed (not code) from collision-based anticheats such as Grim: replay the client's own collision rule instead of
guessing limits. The implementation is our own and models 1.8.9 `Entity.moveEntity`: PhaseA/B against full cubes
(WallA's view), PhaseC/D against every collision shape (PredictionA's world and `BlockShapes`). Grim's `Phase` is the
"into" rule (our PhaseA/PhaseC); it has no "through in one tick" rule and skips 1.8 chests and anvils, where PhaseC
counts the part every shared-bounds variant holds.

| Check | Fails | Targets |
|---|---|---|
| PhaseA | a sent position whose box overlaps a full cube (by more than 1E-7 + `margin`) that the box at the last sent position did not overlap at all | Phase/NoClip into walls and floors, NCP-style creeping in small steps, VClip/HClip that ends inside a block |
| PhaseB | one tick's move where every 1.8.9 path (y, x, z, or a step up to 0.6) sweeps a full cube that neither end touches | VClip down through a floor, HClip through a wall, "skip" phases that jump over a block in one packet |
| PhaseC | as PhaseA, for every collision box of a block the client certainly has (doors, trapdoors, gates, fences, walls, panes, iron bars, slabs, stairs, snow, chests, ...) | NoClip and micro-steps into thin and partial blocks, door and gate glitches |
| PhaseD | as PhaseB, for every collision box | HClip through a door, pane, iron bars or a fence; Blink (positions withheld) through them |

## Model (1.8.9 client)

| # | Fact | Source |
|---|------|--------|
| P1 | `moveEntity` moves y, then x, then z, each clipped against every collision box that overlaps the moving box on the two other axes and lies wholly ahead of it | `Entity.moveEntity`, `AxisAlignedBB.calculate{X,Y,Z}Offset` |
| P2 | A box the player already overlaps is never clipped: a player stuck in a block (ender pearl into a wall, block placed on it) walks out freely | same |
| P3 | Step (on the ground or landing, a wall stopped x/z): up by a lift up to 0.6F, x, z, then down to at most the start height; kept only if it went further | `Entity.moveEntity` |
| P4 | Knockback, explosions, entity pushes and `pushOutOfBlocks` only change the motion; the move is still P1 | `EntityLivingBase`, `EntityPlayerSP` |
| P5 | Box: width 0.6F (half 0.30000001192), height 1.8F; the position sent is the box's centre on x/z and its bottom on y | `EntityPlayer`, `onUpdateWalkingPlayer` |
| P6 | A position is left out while within 0.03 of the last one sent | `onUpdateWalkingPlayer` |
| P7 | The answer to a teleport is not the last one sent (P6): a position left out right after it is within 0.03 of the one sent before the teleport | `handlePlayerPosLook`, `onUpdateWalkingPlayer` |

From P1/P2: the client's own movement can never make its box overlap a full cube it did not overlap at the start of
the move. That holds tick by tick, so it also holds from one sent position to the next across left-out ones (P6).
Only a block that appears where the player already is (placed, falling sand, piston) puts it inside one, and then the
box at the last position overlaps it too.

Only full cubes count (stone, dirt, wood, wool, glass, leaves, ice, ores, ...; the WallA list). Slabs, stairs, fences,
doors, panes, soul sand etc. have smaller boxes; leaving them out only makes the check more lenient, never stricter. A
block counts only if `BlockSync` proves the client had it (chunk and block acknowledged, nothing sent, dug or changed
in the last 3 s, no ghost block from a plugin).

## PhaseA

The last sent position is the reference. Every newly sent position is checked against the cells its box overlaps by
more than 1E-7 that the reference box does not overlap; only those cells are looked up, so walking in the open costs no
block reads most ticks. After a failure the reference stays at the last clean position: every later tick inside the
block fails again (also standing still), until a teleport (the setback) gives a new reference.

"Overlaps" is more than 1E-7 for the reference too (from 2026-12-23): a position claimed a hair inside a wall is no way
into it. Up to 1.12.2 the client's own collision only stops a box that is not inside yet, so a legitimate one can be a
rounding error inside and walk in, in three cases, which are allowed exactly:

- **A teleport** builds the box from the position, so a setback to where the client stood at a wall may be a few ulps in
  (1E-12 at most near the axis, 4 ulps farther out). A longer hair is judged, because a setback goes to a place the
  client claimed. Known rare false failure: a plugin that teleports a player to exactly `x.3` against a wall puts it
  1.2E-8 in (0.3F is a little more than 0.3).
- **A relative teleport** (`/tp ~ ~ ~-1`, from 2026-12-29) adds to the client's own position. One a hair short of a block's
  face, as after coming up out of water or being pushed out of a block, may be that hair inside the next one's. Up to 1E-7,
  and only when the teleport moved the client by more than it may have moved without telling (1.8-1.12.2).
- **Not quite out of a block** (from 2026-12-27). A client that a teleport put into a block moves out of it by itself
  (`pushOutOfBlocks`, a jump) and may end a hair short of the edge (`/tp ~0.5` at a wall: 2.2E-8; a jump in a cobweb out
  of a repeater: 4.7E-9). It is still inside and walks back in. Allowed only where the last 16 positions since the answer
  lead back to one surely inside the same block, so a claimed hair is still no way in (`RoundingPhaseTest`).
- **A move stopped by a block** ends at `min + (face - min)`. That is exact at whole coordinates and at every face 1 or
  more from the axis; at the others (a chest at -0.0625) it was a last bit inside in 0.005 % of 16 million simulated
  stops. PhaseC allows it there, within 1E-12; PhaseB and D still judge the way through.

**Blocks that change beside the player** (from 2026-12-27; `ArrivedBlockTest`, `GlitchGuardTest`). A block that came while the
client left its positions out may have come onto it: within 0.03 of the last position sent it is no reason to fail, if
the client certainly did not have it when it sent that one (`ArrivedBlock`). Without a position left out it must have come
onto that position itself, which may reach into it by a hair only (from 2026-12-28, #709; up to 1.12.2). A client that
sank into the ground without its chunk is pushed out by 0.1F a tick towards a chunk still missing, from the middle of a
block to 1.5E-8 inside that chunk. When the chunk comes, nothing stops the client there, and PhaseA failed its next four
ticks (`MissingChunkTest`). A hair claimed in a block the client already had still fails. On a modern
server the blocks of the client's last position are kept for it, two seconds at the most (`PhaseChecks.answeredBefore`);
until 2026-12-31 PhaseA looked at those of the move instead and failed it, and PhaseC took any block for one that had
just come once the client had stood still for a few ticks. The shape of a fence, wall, pane or stair
is not certain while a block beside it may be one of two (`CertainShapes`): PhaseC and D leave it out until the client
has answered.

The first and the last of the three were found by the physics oracle (vanilla 1.8.8 against walls near 0, 0). 1.13+ clients forgive 1E-7, so for them
there is no such case.

**Sand that falls under the player** (from 2026-12-30, `FallingSandPhaseTest`). A 1.8 client takes the block away when
the falling block's entity comes, a packet before the server says so, and drops the tick after. A real player was flagged
and set back ("moved 0.0784"); now the block may be gone from the entity on (`CellHistory.FALLS`).

## PhaseB

Only for one tick's move (the tick before sent its position, or left it out: then the start is within 0.03 and every
sweep is shrunk by 0.03). Paths tried: P1 (y to the final height, x, z) and P3 (lift, x, z, down) at the lowest lift and
at the lift that clears the cell layer at the feet (the lifts in between only sweep more cells). A full cube in a sweep
fails the path unless the box at either end overlaps it. All paths blocked: fail. Moves sweeping more than 4096 cells
are not judged (no 1.8 move is that long).

After a teleport's answer and a tick without a position (P7) the move is also judged from the position sent before the
teleport, but only if the way there from the answer passes the same checks: a cheat that got through a block and was set
back cannot leave a position out to be on the far side again (`aPositionLeftOutAfterASetbackIsNoWayThroughABlock`).
Found by the oracle (`speed-jump-boost | relative | 7409`).

## PhaseC and PhaseD

The same two rules over every 1.8.9 collision box, read from the world PredictionA predicts in
(`BukkitPredictionWorld`, the same `BlockSync` rules: a block counts only in a state the client certainly has). A cell
that is unknown, one of two states (a door the client may have toggled itself, a block it may have dug) or a shape
`BlockShapes` cannot know exactly (a moving piston) is left out. Fences, walls and gates reach 0.5 above their cell,
so the cells under the box are read too. An iron door a plugin opens on the player's click is shut until the client may
have the change (2026-12-25, `PluginDoorPhaseTest`): before, walking where the open leaf already was on the server failed
("moved 0.1875"). A cell WallA's view counts as a full wall is PhaseA's (no second alert). Chests
and anvils: a 1.8 client collides with the shape of the last one it ray-traced, so only the box every variant shares
counts (chest 1/16 in from each side, 0.875 high; anvil 1/8 in on both axes).
A client that stands in the part only another shape has is inside the block once its shape turns, and vanilla lets it walk
on: that passes (`TurnedShapes`) if a chest or anvil with another shape is within 6 blocks, if a teleport brought the client from
farther away than that, or if a teleport put it into the block's own shape. A chest or an anvil alone is still a wall
(`TurnedShapesPhaseTest`). A chest or anvil the client may have counts with every shape it can have or give the one beside
it: the client has the one it placed at once and can look at it before the server answers. Before 2027-01-02 only certain
blocks counted, and a player who placed chests side by side and leaned on one was set back at 150 ms ping and more. PhaseD's step is tried at the lowest lift
and at the top of each box that blocks it at the feet, up to 0.6 (a lift between two of them sweeps the same boxes or
more). 1.7 clients (ViaRewind) are judged by the blocks and
shapes 1.7.10 has (`LegacyBlocks`: a carpet is flat, a cake 0.4375 high; `LegacyShapesPhaseTest`). Until 2026-12-28 they
were judged by the 1.8 shapes, and one that walked over a carpet was set back ("moved 0.0625"; found by the live test).

## Step only on the ground (PhaseB, PhaseD)

`moveEntity` steps only when the player was on the ground before the move or lands in it
(`onGround || d1 != y && d1 < 0`). The on-ground of the last flying packet and of this one say exactly that; after a
teleport answer (which always says false) it counts as on the ground. Before 2026-12-21 the step was tried in the air
too: a jump next to a fence let a clip over its top pass.

The step ends at most as low as it began, except on 1.14-1.20.6 clients: they come down by the lift plus the fall, so a
step over a corner and off its edge ends lower. Both checks try it for a move down there (from 2026-12-22; PhaseD had
failed 2 such steps on snow layers in 104 simulated runs). A jump or knockback goes on by its own rise after the
step the same way: under a low ceiling first, then up behind it (from 2026-12-23).

## One cheat, one alert

A move Phase fails is Phase's alert: PredictionA fails the same sent position quietly (`SubCheck.failQuietly`, the
buffer still moves) instead of raising a second alert. Phase's setback stands. WallService drains Phase before
PredictionA, and PredictionA judges three ticks behind, so the position is always judged by Phase first.

## Setback

A failure adds 2.5 to the buffer and the threshold is 2.5, so every failure is confirmed and (with `mitigation.setback`)
sets the player back to the last safe position (the same setback as PredictionA). The tick after a teleport is judged
from the teleport position, so a setback gives no free move.

## Glitch phase (setback, no alert)

A door or gate the client clicked, or a block it dug, is held both ways until the server answers (`BlockSync`
two-state cells); PhaseC/D skip such cells, because the client's own world may really show them open. A server can still
refuse the change (WorldGuard, spawn protection) while the client has drawn it open for a moment, and a hit from another
player in that window knocks the client into or through the block (a wooden door it may not open, an iron door it mines).
With `mitigation.setback` on (`Punishments.mitigate(PhaseC)`), every move PhaseC/D pass is also run against the server's
own state of those cells (`PredictionWorld.serverState`, read on the main thread in the drain): a move into or through
a box the server holds there is a glitch. The safe position is frozen at once (`markMoveFail`), and after 500 ms
(`GLITCH_CONFIRM_NANOS`, the time a legit dig or allowed click needs to reach the server's world) the player is set back
if the server still holds the block in the same state. A door the server opened, a block the dig broke, the open side of
a door and the near side of the block are never set back. Neither is a player in a chunk still on its way
(`columnInFlight`): without it the client sinks into the ground by itself, as right after a login on a slow line. Nothing is reported: the client did not cheat, it only lost a
race the server must win. `GlitchGuardTest`: knock through a refused door, push into a refused door and a mined block the
server restored are set back; a door the server opened and legit moves past it are not.

## When it does not judge

Until the own entity id is known (`S01`), while a teleport is unanswered, while possibly riding, dead or in spectator
(no clip), and for 2 s after the player was in bed (the client puts itself on the bed; its box may reach into a low
ceiling). Creative is judged (it collides like survival).

A claimed position outside the world (|x| or |z| beyond 30,000,000, |y| beyond 1,000,000, or not finite; CrasherD's
bounds) is neither judged nor taken as the reference: the next position inside the world is judged against the last
one, so it cannot be used to skip a wall. From 2026-12-21 (#187): before, such a position could loop the main thread.

## 1.9+ clients (2026-12-22)

The rule is the same in every release (the collision code clips only boxes wholly ahead of the moving box:
`VoxelShape.collide` looks past the box's own edge), with the release's box and paths (decompiled clients):

| Fact | 1.8.9 | 1.9+ |
|---|---|---|
| Box | 0.6 x 1.8 | 1.9-1.12.2: 1.65 while sneaking (`updateSize`, kept under a low ceiling until 1.8 fits); 1.13: 0.6 swimming (kept likewise out of the water); 1.14+: crouching 1.5, swimming/crawling 0.6 (`Pose`) |
| Axis order | y, x, z | 1.14+: y, then z before x if `abs(x) < abs(z)` |
| Left-out radius | 0.03 | the move threshold (0.0002 from 1.18.2); a tick after idle ticks the client may have run counts as one after a left-out position |
| Shapes | `BlockShapes` | only those `ModernBlocks` models for the release (full cubes, slabs, carpet, stairs up to 1.12.2, ...); every other block is unknown and left out |

The box moved into (PhaseA/C) and swept (PhaseB/D) is the lowest the release may have (`Protocols.lowestBox`: 1.65 for
1.9-1.12.2, 0.6 from 1.13). A block the 1.8 box touches at the start is left out: the player may have been in it. At the
end only one that the lowest box is in is (from 2026-12-29, `FloorClipPhaseTest`), which is PhaseA/C's: a client in a
taller pose sweeps all that its lowest box does, so its own moves cannot fail there. 1.14+ paths are tried in both
horizontal orders. No glitch guard (it sets back). Cost: a clip into a ceiling only at head height is not seen on 1.13+
(PhaseB still sees a clip through one).

Measured (`ModernMovementChecksTest`, 13 releases 1.9-1.21.11, 4 seeds x 6,000 ticks with walls, pillars, slabs,
stairs, head hitters, knockback into corners and skipped idle ticks): 0 PhaseA-D failures; a client walking on into
the walls it hits on the ground (40 times a run) is flagged by PhaseA on every release (276-3,348 failures, PhaseC on
the slabs and stairs).

## When a failure counts

A plugin or a command that sets blocks without a Bukkit event (`/fill`, a cage, a rescue platform, an arena reset) has
them in the server's world at once, but the server writes them to the client only in its next world tick, and the
anticheat's drain can come in between. `BlockSync` has no record of the change yet, so the block looks like an old one
the client has. Until 2026-12-22 a failure counted at once (weight 2.5 = the threshold): a player teleported onto a
platform set in the same tick fell 0.0784 into it and was flagged and set back, on the ground below if that was the last
safe position (#422; three red live tests).

Now a failure counts only on a later drain, once a mark queued on the network thread behind the packets of that world
tick has run, and only if the same rule still fails on the same block: WallA's rule. With a normal tick that is two
drains (100 ms) after the first look. The moves after it wait in order with it (at most 64, the rest stays queued), so a
move that turns out clean is the reference of the next one. Meanwhile the safe position is held, so the setback still
reaches the near side, and PredictionA leaves the move to Phase from the first look on. Nothing a cheat does is lost:
the same moves give the same flags in the same order (`PhaseChecksTest.aPhaseFailsAsBeforeTwoDrainsLater`: 200 random
worlds with NoClip, HClip and VClip, more than 1,000 flags).

Real server (`LiveServerTest` LegitPlatform: a teleport and the platform under it in one tick, every 6 s, a bot at
19 fps so its ticks sweep through the server's; for this measurement the server was also kept busy by a large `/fill` in
that tick): 32, 8 and 32 PhaseA flags in three runs of 45 s before, 0 in four runs after.

## Known false positives

None known. Possible in theory:
- A full cube the server holds but the client lost without any packet or event the plugin sees (a plugin that changes
  blocks with NMS directly and sends nothing). `BlockSync` treats any block packet and every Bukkit block event as
  unsettled for 3 s.
- 1.9+: a pose or path the version branch does not know (see "1.9+ clients").
- PhaseC/D: a block a plugin changes with NMS without any packet or event (as above), and the 1.8 shapes `BlockShapes`
  models (checked against vanilla by the physics oracle, `docs/PHYSICS-ORACLE.md`).

## Modern servers (1.20+)

From 2026-12-22 PhaseA-D also judge native clients on a modern server, with the server's own collision boxes
of every block it has (`BlockTable`), as the client sees them (`ClientBlocks`, `ClientWorld`):

- The box and the step height are the client's own: the `scale` and `step_height` attributes the server sent. The ticks
  around a change are not judged, nor those in a bed or dead (a 0.2 box). A move that waits for a later drain keeps
  the size it was made with (from 2026-12-23: a small player's was judged as a full one's, a rare false flag at a wall).
- `BlockSync`'s 3 s after a change are gone: each cell is known again as soon as the client has answered.
- From 1.19 the client puts its player back by itself: when the server refuses a dig the player had walked into, the
  block that comes back collides with it, and it stands where it stood at the click again (`ClientLevel.syncBlockState`).
  A move that fails from the last position is judged from those places too (`PredictionWorld.returns`).
- A dig that breaks its block at once on the client is one the server may refuse: it may still have the player in the air or,
  from 2026-12-29, under water (`WorldReader.breaks`). Until the answer the block may then be gone.
- Not judged: clients before 1.14, blocks whose shape depends on more than their state, and
  players that were online when the plugin was enabled.

Measured: `ModernPhaseTest` lets a player with the 1.21.11 client's own collision code walk, jump, fall, crawl, dig and
build among fences, slabs and cubes that a server changes as well, over a network with delays and stalls, with refused
clicks, chunks sent again, teleports, scales from 0.5 to 1.5 and step heights of 0.6 and 1: 0 failures in 36,000 games of a
minute. A single step through what stops the player is caught in 90 % of the games, a fall through the floor in 93 %.
`LiveModernPhaseTest` does the same on a real Paper 1.21.11 (`docs/LIVE-TEST.md`): in five minutes 0 flags on the two legit
walkers, 48 flags for 50 walks through walls and 60 for 59 falls through floors.

## Measured (2026-12-21)

- Real traces (`PhaseTraceTest`, CI): every corpus and archive trace with blocks, PhaseA-D: 0 failures. With the
  181 traces of the project folder (`-Dphase.traces=<folder>`): 88 traces with blocks, 43,867 moves judged, 0 failures
  (legit, cheats and pending alike; no trace in them phased). The test holds a cell written within `BlockSync`'s window
  (chunk sent, block changed, own dig) as unknown, as the plugin does from the answered transactions.
- Movement simulator (`MovementSimulationTest.everyPhaseIsCaught`): a legit walk past a row of panes, iron bars, fences,
  walls, a gate and doors fails nothing; HClip through the thin blocks (0.2-1.5 blocks), HClip on the first position
  after left-out ones (Blink), HClip through full and thin blocks, NoClip creep (0.001-0.2 per tick) and VClip up through
  a ceiling (3-4 blocks): every seed that clipped fails Phase. A clip counts only where every 1.8.9 path is blocked
  (x then z, and on the ground every step lift up to 0.6) by 0.05 or more: a corner shaved within the client's own 0.03
  left-out slack is no phase.
- Red team (`phase-*`, `docs/REDTEAM.md`): 0 on every Phase attack.

## Measured (2026-11-17)

Traces carry no blocks, so the corpus cannot replay Phase. Unit test (`PhaseChecksTest`): a simulated 1.8.9
`moveEntity` (y/x/z clipping and both step variants) in 60 random arenas of full cubes and slabs (walls, pillars, low
ceilings, holes, steps), 3,000 ticks each with sprint jumps, knockback up to 1.5 blocks/tick, falls, position omission,
ender pearls into walls and blocks placed on the player: 0 failures in over 100,000 judged moves. Fails and confirms:
VClip -3 through a floor (PhaseB), VClip into a floor (PhaseA, also every later tick inside), HClip 1.7 through a wall
(PhaseB), creeping 0.02 per tick into a wall (PhaseA), and a phase right after a setback. Live play and cheat tests
(Phase, VClip, HClip) are still missing.
