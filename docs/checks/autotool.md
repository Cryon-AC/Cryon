# AutoToolA (switching to the tool in the tick digging starts) and AutoToolB (switching with every hit like no hand)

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
tick sends its `C09` after START, and a switch while the button holds sends `C09`, ABORT, START, as on 1.8.9; both count
as the start's switch. A client that skips idle ticks may send a switch and a later tick's START
between two flying packets: a switch is taken as the START's own only where the span is certainly one tick
(`PlayerContext.tickGapAt`), otherwise the start is not judged.

## AutoToolB (2026-12-22, #265)

AutoWeapon and attribute or axe swap macros change the slot for the hit itself: `C09` and `C02` in one tick, hit after
hit. The hit takes the enchantments of the item it names and the attack damage of the item the server ticked with, so
two items work as one. For a 1.9+ client the switch also resets the attack charge.

**Rule.** The first hit of a tick on a player counts as switched when a `C09` to another slot came before it in its
tick, and no item of the slot it left was used, placed or dug with since the last hit (a rod, food or a block between
two hits is a reason to switch). Pressing the key with the click is a technique people learn (attribute swapping,
stun slam), and the client's order hides which came first: a key up to a tick before the click sends its `C09` in the
click's tick, on 1.9+ in the same place as one pressed in that tick (`Minecraft.handleKeybinds`: hotbar keys, then
attacks). So a switch in the hit's tick is no proof by itself, however many hits have one. Two things are no hand's:

- **Fast**: `margin` (14) or more of the last 16 hits switched, all 16 within 48 ticks: over 6 hits a second, each with
  its own key.
- **Steady**: the switch away again comes the same number of ticks after the hit, hit after hit. Two presses `x` ms
  apart come `floor` or `ceil` of `x / 50` ticks apart, depending on where the ticks fall, so even a hand whose gap spreads
  by 5 ms leaves its usual count at one hit in thirteen. A run is weighed against that hand (0.92 per hit); 110 hits with
  one count fail (about 1 in 9,000 for it), a hit with another count takes 22 off. Only where the span is certainly one
  tick each.

Threshold 2.5, decay 0.25 per hit without a switch: the third failure is confirmed. Alerts and log only (`NO_BAN`,
`NO_MITIGATE`). A 1.9+ client that skips idle ticks: a switch counts only where the span to the hit is one tick
(`PlayerContext.likelyGap`), otherwise the hit is left out. O(1) per packet, 16 booleans and 16 ticks per player.

| Measured | Hits on players | In a switch's tick | AutoToolB |
|---|---|---|---|
| Every bundled and archived trace (372) | 53,232 | 21 | 0 |
| Simulated hand, 10 clicks and 7 random wheel notches a second for half an hour | 18,000 | 35 % | 0 (13 of 16 at most) |
| Practised hand, a swap at every timed hit: 12 gaps and spreads of the key and the way back, 20,000 hits each | 240,000 | up to 100 % | 0 (longest run 89 of 110) |
| Fuzzer's attribute swaps and stun slams (`docs/FUZZ.md`, "Techniques"), 1.8.9 to 1.21.11 | | 37-56 % | 0; the rule before confirmed 40 of 50 sessions of 3 minutes |
| Module, a switch in at every hit and back a fixed tick later, 1.8.9 to 1.21.11 | | all | confirmed in every session of 5 minutes |
| Module, a switch at every click | | all | confirmed within 20 hits |

**Wanted:** a legit fight on 1.20+ with attribute swaps by hand, and a trace of a swap macro.
