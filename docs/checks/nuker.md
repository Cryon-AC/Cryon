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

FastBreakA judges non-instant blocks.

**False positives.** None known. 0 failures on all 257 traces (corpus + project traces, 1,700+ ticks with digging,
incl. FastMine, Haste, Efficiency V, tool switches, Clumsy lag). Unit tests: grass per tick, ABORT+START, FINISH.
No Nuker cheat traces yet. Alerts only (ban-vl 0).

**On a modern server (2026-12-30)** A and C judge every 1.16.2+ client: `MultiPlayerGameMode` digs as 1.8's
`PlayerControllerMP` does (read in 26.4.1). B is BlockClickChecks' there. Packet fuzzer 0 failures; three STARTs a tick on
Paper are confirmed as NukerA (`LiveModernPacketsTest`).

## NukerB: digging air or a liquid (2026-12-19)

**Rule.** `clickMouse` and `sendClickBlockToController` only dig the picked block when its material is not air, and the
look ray (`rayTraceBlocks`, `stopOnLiquid` false) never picks air, water, lava or fire. So a START or FINISH at a block
that was one of those on the client's screen is never vanilla (packet Nuker, FastBreak that keeps sending after the
block is gone, GhostHand). Exact.

**Certainty.** Same machinery as ScaffoldF (`BlockSync`): the platform reads the server's block when the `C07` arrives
(network thread, before the main thread handles it). Only when that is air/liquid/fire is the dig queued, and only if
the chunk and the block were settled (no change sent or made by the client in the last 3 s, all acknowledged). The main
thread then confirms: the block's record started with this dig, nothing but the dig and the server's echo of the same
state touched it, no ghost, no block event by anyone else, no change the server had not sent yet, and the world still holds the same block. Otherwise the dig
is not judged. A FINISH is judged only when its START is older than 3 s (the START unsettles the block).

**Buffer.** A failure weighs 2, threshold 2.5: the second is confirmed. Not judged in spectator. Replay: traces from
2026-12-22 record the box the platform read each tick (`traceScan`), so `CorpusTest` judges a dig whose cell has been
known (block or confirmed air) for 3 s. Older traces are not judged.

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

## 1.9+ clients (2026-12-22, #303)

`docs/CLIENT-1.9.md`. Every release digs from one pick per tick and sends ABORT and FINISH only for its
`destroyBlockPos` (from 1.14 it keeps its y after a break; the y -1 alias stays accepted). A 1.9-1.21.1 client may send
several ticks' digs between two flying packets: each further block of a span takes a skipped tick (`SkipClock`,
`docs/CLIENT-1.9.md`), and NukerA fails at the block no tick is left for, also when no flying packet comes. NukerB takes fire as pickable from 1.16. NukerC is unchanged.

Modern servers: NukerB is judged by `BlockClickChecks`
([interact.md](interact.md#modern-servers-every-click-and-dig-picked-again-2026-12-28-307)); NukerA and C are not yet.
