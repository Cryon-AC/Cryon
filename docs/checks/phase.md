# PhaseA, PhaseB

Code: `core/.../check/phase/PhaseChecks` (positions queued on the network thread, judged on the main thread by
`WallService` through `BukkitBlockView`, the same block view WallA uses). Native 1.8.x clients only. New check: alerts,
`violations.log` and setback on (`mitigate: true`), no ban (`ban-vl: 0`) until live play has measured it.

Idea borrowed (not code) from collision-based anticheats such as Grim: replay the client's own collision rule instead of
guessing limits. The implementation is our own and only models 1.8.9 `Entity.moveEntity` against full cubes.

| Check | Fails | Targets |
|---|---|---|
| PhaseA | a sent position whose box overlaps a full cube (by more than 1E-7 + `margin`) that the box at the last sent position did not overlap at all | Phase/NoClip into walls and floors, NCP-style creeping in small steps, VClip/HClip that ends inside a block |
| PhaseB | one tick's move where every 1.8.9 path (y, x, z, or a step up to 0.6) sweeps a full cube that neither end touches | VClip down through a floor, HClip through a wall, "skip" phases that jump over a block in one packet |

## Model (1.8.9 client)

| # | Fact | Source |
|---|------|--------|
| P1 | `moveEntity` moves y, then x, then z, each clipped against every collision box that overlaps the moving box on the two other axes and lies wholly ahead of it | `Entity.moveEntity`, `AxisAlignedBB.calculate{X,Y,Z}Offset` |
| P2 | A box the player already overlaps is never clipped: a player stuck in a block (ender pearl into a wall, block placed on it) walks out freely | same |
| P3 | Step (on the ground or landing, a wall stopped x/z): up by a lift up to 0.6F, x, z, then down to at most the start height; kept only if it went further | `Entity.moveEntity` |
| P4 | Knockback, explosions, entity pushes and `pushOutOfBlocks` only change the motion; the move is still P1 | `EntityLivingBase`, `EntityPlayerSP` |
| P5 | Box: width 0.6F (half 0.30000001192), height 1.8F; the position sent is the box's centre on x/z and its bottom on y | `EntityPlayer`, `onUpdateWalkingPlayer` |
| P6 | A position is left out while within 0.03 of the last one sent | `onUpdateWalkingPlayer` |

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

## PhaseB

Only for one tick's move (the tick before sent its position, or left it out: then the start is within 0.03 and every
sweep is shrunk by 0.03). Paths tried: P1 (y to the final height, x, z) and P3 (lift, x, z, down) at the lowest lift and
at the lift that clears the cell layer at the feet (the lifts in between only sweep more cells). A full cube in a sweep
fails the path unless the box at either end overlaps it. All paths blocked: fail. Moves sweeping more than 4096 cells
are not judged (no 1.8 move is that long).

## Setback

A failure adds 2.5 to the buffer and the threshold is 2.5, so every failure is confirmed and (with `mitigation.setback`)
sets the player back to the last safe position (the same setback as Speed/Fly). The tick after a teleport is judged
from the teleport position, so a setback gives no free move.

## When it does not judge

Until the own entity id is known (`S01`), while a teleport is unanswered, while possibly riding, dead or in spectator
(no clip), and for 2 s after the player was in bed (the client puts itself on the bed; its box may reach into a low
ceiling). Creative is judged (it collides like survival).

A claimed position outside the world (|x| or |z| beyond 30,000,000, |y| beyond 1,000,000, or not finite; CrasherD's
bounds) is neither judged nor taken as the reference: the next position inside the world is judged against the last
one, so it cannot be used to skip a wall. From 2026-12-21 (#187): before, such a position could loop the main thread.

## Known false positives

None known. Possible in theory:
- A full cube the server holds but the client lost without any packet or event the plugin sees (a plugin that changes
  blocks with NMS directly and sends nothing). `BlockSync` treats any block packet and every Bukkit block event as
  unsettled for 3 s.
- Via clients are not judged (1.9+ differ in other places; they only get Reach/Hitbox).

## Measured (2026-11-17)

Traces carry no blocks, so the corpus cannot replay Phase. Unit test (`PhaseChecksTest`): a simulated 1.8.9
`moveEntity` (y/x/z clipping and both step variants) in 60 random arenas of full cubes and slabs (walls, pillars, low
ceilings, holes, steps), 3,000 ticks each with sprint jumps, knockback up to 1.5 blocks/tick, falls, position omission,
ender pearls into walls and blocks placed on the player: 0 failures in over 100,000 judged moves. Fails and confirms:
VClip -3 through a floor (PhaseB), VClip into a floor (PhaseA, also every later tick inside), HClip 1.7 through a wall
(PhaseB), creeping 0.02 per tick into a wall (PhaseA), and a phase right after a setback. Live play and cheat tests
(Vape/Drip Phase, VClip, HClip) are still missing.
