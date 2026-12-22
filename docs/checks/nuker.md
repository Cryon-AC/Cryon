# Nuker

## NukerA: several blocks in one tick

**Rule.** The 1.8.9 client only digs the block the crosshair picked at the start of the tick (`objectMouseOver` in
`Minecraft.runTick`). A new left click (`clickMouse`) and the held button (`sendClickBlockToController`) use the same
pick: `PlayerControllerMP.clickBlock` sends ABORT for the old block and START for the picked one (instant break happens
here, without FINISH), and `onPlayerDamageBlock` sends FINISH when the damage reaches 1 and then waits 5 ticks. So all
START and FINISH packets in one tick name the same block position. Two or more different positions in one tick fail
(exact, no margin). ABORT is not counted. The position comes from `digTarget` (trace record 41).

**Overlap with Interact.** InteractC (digging beyond 4.5) and InteractD (no ray hits the block) catch a Nuker that
digs out of reach or without turning. NukerA catches the one that turns per block and stays within 4.5, but digs
several blocks per tick.

**Buffer.** A failure weighs 2, threshold 3.5: a second Nuker tick within a few judged ticks is confirmed.

**Not judged:** ticks where the camera may have been on another entity (`S43`, no flying packets, so several ticks
merge).

**Known gaps.** A Nuker that digs one block per tick (20 blocks/s instant break) looks like a player sweeping over tall
grass. FastBreakA judges non-instant blocks.

**False positives.** None known. 0 failures on all 257 traces (corpus + project traces, 1,700+ ticks with digging,
incl. FastMine, Haste, Efficiency V, tool switches, Clumsy lag). Unit tests: grass per tick, ABORT+START, FINISH.
No Nuker cheat traces yet. Alerts only (ban-vl 0).

## NukerB: digging air or a liquid (2026-12-19)

**Rule.** `clickMouse` and `sendClickBlockToController` only dig the picked block when its material is not air, and the
look ray (`rayTraceBlocks`, `stopOnLiquid` false) never picks air, water, lava or fire. So a START or FINISH at a block
that was one of those on the client's screen is never vanilla (packet Nuker, FastBreak that keeps sending after the
block is gone, GhostHand). Exact.

**Certainty.** Same machinery as ScaffoldF (`BlockSync`): the platform reads the server's block when the `C07` arrives
(network thread, before the main thread handles it). Only when that is air/liquid/fire is the dig queued, and only if
the chunk and the block were settled (no change sent or made by the client in the last 3 s, all acknowledged). The main
thread then confirms: the block's record started with this dig, nothing but the dig and the server's echo of the same
state touched it, no ghost, no block event by anyone else, and the world still holds the same block. Otherwise the dig
is not judged. A FINISH is judged only when its START is older than 3 s (the START unsettles the block).

**Buffer.** A failure weighs 2, threshold 2.5: the second is confirmed. Not judged in spectator. Live only: traces hold
the block id of each dig (`digTarget`) but not the client's own view, so `CorpusTest` cannot replay it.

## NukerC: aborting or finishing a block that was not started (2026-12-19)

**Rule.** `PlayerControllerMP.clickBlock` sets `currentBlock` at every START that does not break at once; ABORT
(`resetBlockRemoving`, or `clickBlock` before a new START) and FINISH (`onPlayerDamageBlock` when the damage reaches 1,
only while `isHittingPosition`) always name `currentBlock`. An instant START leaves it as it was, and
`onPlayerDestroyBlock` sets its y to -1 (x and z kept). So each ABORT/FINISH must name the block of the last
ABORT/FINISH (which revealed `currentBlock`), a START since, or, for ABORT on native 1.8.x, one of those with y -1.
In native 1.8.x, y = 255 is a real block layer, not a sentinel. The translated protocol comparison is unchanged
(1.7.10 carries y -1 as 255). We do not need to know which STARTs broke at once. Until the first ABORT/FINISH and
after more than 8 different STARTs
without one the block is unknown and nothing is judged. Exact. A packet miner / "instant break" module that sends FINISH
for blocks it never started fails.

**Found in traces.** Two archive traces (`autoclicker-vape-blockhit-wtapa-0024`, `mc-test-prediction-0015`) hold an
ABORT at y -1 right after an instant START elsewhere: that is the `onPlayerDestroyBlock` quirk above (Grim exempts the
same packet in `WrongBreak`), so it passes.

**Buffer.** Weight 2, threshold 2.5. Positions come from the raw `C07` fields (traces from 2026-11-23 on).

**Measured.** 352 trace files (corpus, archive, uploaded traces): 41 ABORT/FINISH judged against a known block,
0 failures. Unit tests: `NukerChecksTest` (look away and back, instant break in between, y -1 abort, packet mine,
unknown after many STARTs). No packet-mine cheat trace yet.

Audit: 119 corpus and 58 archive traces replayed under each of defaults and ClaudeConfig; no NukerC failures.
These traces provide 17 judged aborts/finishes per preset (all in pending traces); legit traces contain no judged
NukerC comparisons. The native-coordinate boundary is covered by targeted `NukerChecksTest` cases.

## NukerD: the exact look back after a dig (2026-12-22)

**Rule.** ScaffoldI's rule for digs (`scaffold.md`): at the first tick of a new look, the look of up to 30 ticks before
with the same yaw and pitch, bit for bit, is looked for. If the look turned at least 30° in yaw and 10° in pitch away
from it in between and a `C07` START or FINISH came in between (up to the return's own tick), the client went back to
exactly the look it left. A Breaker/Nuker with silent rotations turns the sent look to the block for the START and the
FINISH (1.8.9 sends nothing in between) and hands the camera's own look back; InteractD then sees a look that hits the
block, so only the return shows it. A hand that turns away and back moves the mouse by another count in at least one
axis. Not judged across a server rotation, a camera on another entity or riding.

**Buffer.** As ScaffoldI: +1 per return, -0.25 per dig no return covered, threshold 4.5. Alerts only, ban-vl 0, no
mitigation.

**Measured.** Unit tests (`NukerDTest`): a silent Breaker (START and FINISH each a one-tick turn and back) fails at
every dig; 200 hand turns to a block and back (5-7 ticks each way, a miss of 3-40 mouse steps) 0 failures.
`CorpusTest` and `SimulatorTest` on all corpus and archive traces: 0 failures. No Breaker trace yet.

