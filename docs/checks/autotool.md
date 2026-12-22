# AutoToolA (switching to the tool in the tick digging starts)

Code: `core/.../check/autotool/AutoToolChecks.java`. Ported from PR #138 (2026-11-19, never merged) on 2026-12-16.

## Rule

The 1.8.9 client sends `C09` from `syncCurrentPlayItem` right before the `C07 START` of a click when the number key
or scroll came in the same tick. A hand mostly picks the tool a tick or more before it clicks; AutoTool hooks the dig
start and switches in that tick every time. Judged are fresh starts (no `ABORT` in the same tick: switching while
holding the button on a block aborts and restarts it) with a slot change in the last 20 ticks, not in creative. A
start counts as "switched in the same tick" when the switch came in its tick and the item it digs with (`digTarget`)
breaks the block faster than a hand (`BreakSpeed`). 2 such starts in a row fail, and every further one; one start
whose switch came earlier, or to no tool, ends the streak. `margin` = starts added to the 2.

**Buffer.** A failure weighs 1, decay 1, threshold 2.5: the third failure in a row is confirmed (the 4th same-tick
switch in a row). No mitigation (`NO_MITIGATE`), ban-vl 0: alerts and log only. O(1) per packet.

## Measured (corpus + archive, 2026-12-16)

| Traces | Switched digs | Longest same-tick streak | AutoToolA |
|---|---|---|---|
| All legit (most switches in `fastbreak-legit-slotswitch`: 5 of 33 in the same tick, never twice in a row) | 33 | 1 | 0 |
| Cheat traces | - | - | no AutoTool trace exists |

The strict margin (2) is what the corpus allows, but it rests on only 33 switched digs. **Known false-positive risk:**
a player who presses the number key and clicks within the same 50 ms twice in a row (fast switching between stone,
dirt and wood). Wanted: a legit mining trace with quick tool switches, and AutoTool cheat traces (Vape/Raven, with
and without "switch back"). Raise `margin` if a legit trace fails.

## One tick late (2026-12-22, #225)

An AutoTool that switches on the dig event instead of before it sends START with the old item, and in the next tick
C09 to the tool, ABORT and START at the same block (`PlayerControllerMP.clickBlock` restarts a block when the held
item changed). That restart was not judged, and its START (no switch in its tick) ended the streak, so the module
never failed. Now a fresh START without a switch is held one tick: a restart of the same block with a switch to a
faster item in the next tick counts as a dig switched at its start. A hand that notices the wrong tool switches 3+
ticks later (a reaction), which is not counted. `AutoToolChecksTest`: one tick late fails from the 2nd dig; a hand
switching 3-6 ticks late 0 flags. Corpus and simulator unchanged.

## 1.9+ clients (2026-12-22, #303)

Only flags (`docs/CLIENT-1.9.md`). From 1.14 `startDestroyBlock` does not sync the slot: a number key in the click's
tick sends its `C09` after START, and a switch while the button holds sends `C09`, ABORT, START (1.8.9: ABORT, `C09`,
START); both count as the start's switch. A client that skips idle ticks may send a switch and a later tick's START
between two flying packets: a switch is taken as the START's own only where the span is certainly one tick
(`PlayerContext.tickGapAt`), otherwise the start is not judged.
