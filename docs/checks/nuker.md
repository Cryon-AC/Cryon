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
