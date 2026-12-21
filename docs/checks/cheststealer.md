# ChestStealer

## ChestStealerA: first click after the chest opened

**Rule.** The platform writes a transaction right after `S2D OpenWindow`. The client handles the window and answers the
transaction in the same frame and reads the mouse in `runTick` afterwards (like AutoFishA). A first click (`C0E`) in the
window at most 1 client tick and at most 110 ms after the answer fails: a human has to see the window and move the
mouse to a slot (150 ms+).

**Buffer.** A fast first click adds 1, a slower one subtracts 1. Threshold 2.5: the third fast window in a row is
confirmed. One single fast click can be a click pressed right before the window appeared (LWJGL keeps it).

**Container blocks only.** Only a window the server opens at most 1 s after a block click (`C08` with a face: chest,
furnace, hopper ...) is judged. Plugin menus from NPCs (`C02` interact), commands or items in the air have no block
click and open at once, so a fast first click there is no proof (false flag on an NPC menu, the owner 2026-11-22).

**First click before the answer (2026-12-20, red team).** Until then a first click that arrived before the client
answered the transaction after the `S2D` was skipped, and the window was then done: a stealer that clicks as soon as
it handles the window and answers the transaction after its clicks (or whose answer simply came in a later frame) was
never judged by A. Such a click is now judged from the `S2D`'s send time: the client cannot have handled the window
before that plus the trip down, and the click took the trip up, so `click - S2D sent - fastest round trip of the last
30 s` (`LatencyTracker.floorNanos`) is an upper bound of the reaction. At most 50 ms (one tick) fails like a fast
first click (same buffer); a longer bound proves nothing and is not judged. Holding transaction answers raises the
floor and so only lowers the bound. `ChestStealerChecksTest.firstClickBeforeTheAnswerIsJudgedFromTheOpen`,
`slowFirstClickBeforeTheAnswerPasses`.

**Not judged:** own inventory (window 0), windows without a block click right before, a first click before the answer
whose bound is over 50 ms, no transaction answered in the last 30 s.

**Right click first (2026-12-21).** A player spam-right-clicking a chest, crate or menu block lands the next right
click in the new screen at once (mode 0, button 1). Such a first click is not judged and ends the window's judgement;
stealers take items with left or shift clicks. `ChestStealerChecksTest.rightClickSpamIntoTheOpenedWindowIsNotJudged`.

**Known remainder:** a plugin menu opened by right-clicking a block (e.g. a sign) is still judged on left and shift
first clicks.

## ChestStealerB: shift-click burst

**Rule.** 4 or more shift clicks (`mode 1`) on different slots in one client tick. A hand moves the mouse between the
slots; butterfly clicking gives at most two presses in a tick (legit trace: max 2 different slots). The only vanilla
burst is shift + double click (`GuiContainer.mouseReleased`: all slots with the same item in the same inventory, in one
frame, when the second press is released). Two shift clicks on the same slot within 6 ticks therefore excuse the next
burst (once), but only when every click in that burst that carries a stack carries the same item (the release moves
only slots that can merge with the stack the first press took, `Container.canAddItemToSlot`; an empty result, a full
inventory, is ignored). Until 2026-12-20 any burst was excused: a second shift-click on a slot the first one emptied
costs nothing, so a stealer could arm the excuse before every burst
(`ChestStealerChecksTest.doubleClickExcuseNeedsOneItem`, `doubleClickBurstOfOneItemIsExcused`). Clicks without the
item record (old traces) keep the excuse. Remainder: the item is the client's claim; a client that lies about it gets
every such click refused by the server (`S32` not accepted) but the click still moves the stack. `margin` adds slots
to the 4.

**Buffer.** A failure weighs 2, threshold 3.5: the second burst is confirmed.

## ChestStealerC: click rate (provisional, 2026-12-20)

**Rule.** More than 15 aimed clicks on a new slot within 20 client ticks (one second), in any window (chests and
the own inventory). Counted: pick up, shift-click, number key and drop key on a slot (`mode` 0, 1, 2, 4), only when
the slot differs from the previous click's. Free: repeats on one slot (butterfly presses move nothing new), drags
(`mode` 5, one packet per painted slot), double-click collects (`mode` 6), middle clicks, clicks outside the window;
a shift double-click burst that ChestStealerB excuses counts as 2. Not in creative. `margin` adds clicks to the 15.

**Why 15.** No legit trace of fast looting exists yet. The limit is NoCheatPlus' `inventory.fastclick.limit.normal`
(15 clicks per second, GPL-3.0, credited in `CREDITS.md`), a default NCP has shipped on large servers for years and
which counts every click, repeats included; ours counts fewer, so a click stream NCP lets through passes here too.
A stealer with a human start delay and one click per tick moves 20 slots a second; A (first click) and B (4+ per
tick) miss it.

**Buffer.** One failure per window, weight 2, threshold 3.5: the second fast window is confirmed. A window closed
after 8+ counted clicks without failing removes `decay` (0.5). Counted in client ticks, so lag that bunches packets
does not raise the count.

**Tests.** `ChestStealerChecksTest.delayedStealerAtOneSlotPerTickFailsC` (26 slots at one per tick: C fails both
windows, A and B pass), `fastHandLootingPassesC` (13 new slots a second with butterfly repeats), `dragsAndDoubleClickBurstsAreNotCountedByC`.
Corpus (238) and simulator: no change. The live test's chest bot clicks 150-450 ms apart.

**Tighten or loosen with traces:** a legit trace of the fastest looting (SkyWars, soup refill) decides whether 15
can go down; a legit flag decides whether it must go up.

## False positives and traces

None known. None of the 257 traces has a chest opened (no `S2D`), so ChestStealerA is only unit tested
(`ChestStealerChecksTest`: reactions 3-6 ticks, double-click burst, butterfly). ChestStealerB: 0 failures on 135 clicks
in the own inventory in traces. Alerts only (ban-vl 0).

**Missing:** a legit trace of fast chest emptying (shift-click as fast as possible, also shift double click) and
ChestStealer traces (Vape/Drip/Slinky, delay 0 and e.g. 50-100 ms).

**Known gaps.** A ChestStealer with a 150 ms+ start delay and one click per tick or slower is not caught.
