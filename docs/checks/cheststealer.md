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

**Under the cursor (2026-12-31).** The cursor starts in the middle of every window that opens (`CursorStart`), in a chest of
27 between its last row and the player's first. A clicker that is on, or a finger that already moves, takes the slot there
at once. A first click under 45.5 pixels (2.5 slots) from it is not judged, one up to 63 weighs 0.6. Only for chests, whose
layout is known; any slot of another container counts as far.

**First click before the answer (2026-12-20, red team).** Until then a first click that arrived before the client
answered the transaction after the `S2D` was skipped, and the window was then done: a stealer that clicks as soon as
it handles the window and answers the transaction after its clicks (or whose answer simply came in a later frame) was
never judged by A. Such a click is now judged from the `S2D`'s send time: the client cannot have handled the window
before that plus the trip down, and the click took the trip up, so `click - S2D sent - fastest round trip of the last
30 s` (`LatencyTracker.floorNanos`) is an upper bound of the reaction. At most 50 ms (one tick) fails like a fast
first click (same buffer); a longer bound proves nothing and is not judged. Holding transaction answers raises the
floor and so only lowers the bound. `ChestStealerChecksTest.firstClickBeforeTheAnswerIsJudgedFromTheOpen`,
`slowFirstClickBeforeTheAnswerPasses`.

The same bound counts for a click after the answer (2026-12-31): an answer that comes late, behind a lost segment, brings the
click closer to it than it was. A real 1.21.11 game with 1 % loss failed once in six minutes this way
(`ChestStealerChecksTest.aLateAnswerDoesNotMakeTheHandFaster`).

**Not judged:** own inventory (window 0), windows without a block click right before, a first click before the answer
whose bound is over 50 ms, no transaction answered in the last 30 s.

**Opened twice (2026-12-31).** With some ping a second right click on the chest leaves before its window came, and the
server opens it again (1.8.8 closes the first window right before). The hand is on its way to a slot since the first
window, so the reaction counts from that one. Before, a click just after the second failed. A click at once after the
first still fails (`ChestStealerChecksTest.aChestOpenedTwiceCountsFromTheFirstWindow`).

**Right click first (2026-12-21).** A player spam-right-clicking a chest, crate or menu block lands the next right
click in the new screen at once (mode 0, button 1). Such a first click is not judged and ends the window's judgement;
stealers take items with left or shift clicks. `ChestStealerChecksTest.rightClickSpamIntoTheOpenedWindowIsNotJudged`.

## Plugin menus are not judged (2026-12-31)

An item in an NPC's menu, a shop, a crate or a kit selector is a button. The `S2D` of such a window looks like a chest's, so
the server says whose it is: `WindowKinds` reads the inventory of every `InventoryOpenEvent` (`CraftInventoryCustom` is what
`Bukkit.createInventory` makes) and tells the core right before the `S2D` (`serverWindowKind`, trace record 131). A to E
judge no click in one. A window without that event came from a plugin's own packet and is a menu as well, once the server
has named one window. The player's own inventory is still judged. Traces from before judge every window, as before.

Loot chests that are a plugin's own windows are not judged either; `chest-stealer-in-menus: true` in `config.yml` turns
that around. Tests: `ChestStealerChecksTest.aPluginsMenuIsNotJudged`, `WindowKindsTest`.

## ChestStealerB: shift-click burst

**Rule.** 4 or more shift clicks (`mode 1`) on different slots in one client tick, besides one double-click release.
A hand moves the mouse between the slots; butterfly clicking gives at most two presses in a tick (legit trace: max 2
different slots).

**The vanilla release** (`GuiContainer.mouseClicked`/`mouseReleased`, `Container.slotClick`, 1.8.9). On the release
of a double click (second press on the slot of the first, within 250 ms, left button) with shift held, the client
shift-clicks every slot of the hovered inventory whose stack is the item of the latest shift-click
(`shiftClickedSlot`), in slot order, in one frame. Two ways to get there:

- A stack on the cursor (the usual way: pick up one stack, shift + double-click another): the presses send nothing,
  the first release shift-clicks the slot once, the second release sends the burst. No click repeats a slot.
- An empty cursor: both presses shift-click the slot. The second press takes `shiftClickedSlot` from the slot again,
  so the burst only comes when the first one left a stack there (the destination was full or nearly).

Every click of the burst carries the stack it moved, or no stack where nothing could move (`transferStackInSlot`
returns the moved copy or null, `PlayerControllerMP.windowClick` sends it).

**Excuse (2026-12-21).** At the end of each tick the item on the most different slots, with every slot whose click
moved nothing, is the release, when it spans two slots or more; only the tick's other slots count against the 4. The
order of the clicks in the tick does not matter (a frame hitch delivers several presses at once). Until 2026-12-21
only two shift-clicks on one slot within 6 ticks armed the excuse, so the cursor way failed B on every release of 4+
stacks and the second chest was confirmed (`ChestStealerChecksTest.cursorShiftDoubleClickReleasePasses` fails on the
old code with B confirmed and C failed; `cursorReleaseInOneFrameWithItsShiftClickPasses`,
`releaseIntoAFullInventoryPasses`, `doubleClickBurstThenAnotherItemInTheSameTickPasses`,
`releaseIsTheMostCommonItemWhateverTheOrder`). Still failing: a burst of different items with no item on two slots
(`doubleClickExcuseNeedsOneItem`, `fourDifferentItemsInATickFail`) and a release with 4+ other items in its tick
(`excusedTickStillCountsOtherItems`).

**The stack is the server's to check.** `NetHandlerPlayServer.processClickWindow` runs the click and compares its
result with the stack the client sent; a different one is refused (`S32` not accepted) and the window takes no more
clicks until the client answers it (`Container.getCanCraft`). A client that sends the release item or no stack for
clicks that move something else gets one such click per round trip; answering before the refusal is BadPacketsQ.
Item ids only: stacks of one id with another damage value (potions) count as one item.

**Only after a double-click (2026-12-31).** The excuse needs what vanilla needs: the last two shift-clicks before the burst
on one slot, or a click other than a shift-click since the client closed its last window, which may have left a stack on
the cursor (`StackRelease`). Before, any burst of one item was a release, so a refill of potions in one tick never failed.

**Frames that hang, and drags (2026-12-31).** A frame that hung reads all its presses in one tick: each 50 ms the tick came
late add a slot to the 4 (10 at most). Where the tick before or after took slots too, 8 are needed: a mod that takes each
slot the mouse passes (Mouse Tweaks) spreads a row over ticks. So 4 to 7 slots are judged one tick later. In the
simulator hands with frames that hang were confirmed before (3 of 24 players at 12 bits a second, 100 chests); now none.
Drags of 40 slots a second: 11 of 16 confirmed before, now none; of 70, 2 of 16.

**Old traces** (no item record, before 2026-11-23): a double-click excuses the next burst whole. `margin` adds slots to the
4.

**Buffer.** A failure weighs 2, threshold 3.5: the second burst is confirmed.

## ChestStealerC: click rate (provisional, 2026-12-20)

**Rule.** More than 15 aimed clicks on a new slot within 20 client ticks (one second), in any window (chests and
the own inventory). Counted: pick up, shift-click, number key and drop key on a slot (`mode` 0, 1, 2, 4), only when
the slot differs from the previous click's. Free: repeats on one slot (butterfly presses move nothing new), drags
(`mode` 5, one packet per painted slot), double-click collects (`mode` 6), middle clicks, clicks outside the window;
the clicks of a release that ChestStealerB excuses count as 2. Not in creative. `margin` adds clicks to the 15.

**Log only (2026-12-21).** No alert, no mitigation, no ban; failures go to
`violations.log`, `/ac lookup` and telemetry. No legit trace of fast looting exists yet, and a hand can pass 15: a
clicker at 16+ cps (butterfly and drag clicking, which the owner counts as legit) who sweeps the mouse over a full
chest puts every press on a new slot (`ChestStealerChecksTest.fastSweepingClickerFailsCSoCIsLogOnly`). Each session
that never failed C offers its highest count to `/ac margins` and telemetry (`steal.1s`), so real servers show how
close legit players come.

**Why 15.** The number is NoCheatPlus' `inventory.fastclick.limit.normal` (15 clicks per second, GPL-3.0, credited in
`CREDITS.md`). NCP counts every click, repeats included, but adds only the excess to a violation level that decays and
acts at 150, so a legit burst never reaches it; C fails at the first second over 15. C is therefore stricter than NCP,
not more lenient, which is why it is provisional. A stealer with a human start delay and one click per tick moves 20
slots a second; A (first click) and B (4+ per tick) miss it.

**Buffer.** One failure per window, weight 2, threshold 3.5: the second fast window is confirmed. A window closed
after 8+ counted clicks without failing removes `decay` (0.5). Counted in client ticks, so lag that bunches packets
does not raise the count.

**Tests.** `ChestStealerChecksTest.delayedStealerAtOneSlotPerTickFailsC` (26 slots at one per tick: C fails both
windows, A and B pass), `fastHandLootingPassesC` (13 new slots a second with butterfly repeats),
`dragsAndDoubleClickBurstsAreNotCountedByC`, `fastSweepingClickerFailsCSoCIsLogOnly`.
Corpus (238) and simulator: no change. The live test's chest bot clicks 150-450 ms apart.

**Tighten or loosen with traces:** a legit trace of the fastest looting (SkyWars, soup refill) decides whether 15
can go down; a legit flag decides whether it must go up.

## ChestStealerD: far slots as fast as near ones (2026-12-28)

A stealer that starts like a hand and takes one slot every 100-250 ms passes A, B and C. It waits as long for the far
corner of the chest as for the slot beside. A hand does not: a way takes `log2(distance / width + 1)` bits (Fitts' law),
and the hands measured so far move at a median of 6-10 bits a second (`docs/research/motor-coupling.md`, F4; aim only,
without the click).

**Rule.** Code: `SlotPace` (RefillC uses it for the own inventory). Only shift-clicks from one slot of a chest to another, less than a second apart, in client
ticks (or by the clock, when a frame that hung brought the ticks late). One pool of evidence (`Evidence`) with four kinds;
the strongest counts, less ln 4. A report needs ln 1,000,000, the next one ln 10 more; the second confirms.

- **Speed:** slots more than 4.3 apart, where the mouse turns back at the slot it leaves (a sweep along a row does not
  stop there). At 12 bits a second and more +0.81, slower -1.79 (0.90 against a hand's 0.40).
- **Rhythm:** a far way and the near one before or after it, at least one bit apart. The far one at most a tick longer
  and at 10.5 bits a second or more: +0.75; more than a tick longer: -2.4 (0.95 against 0.45). As even but slower says
  nothing: a hand with time to spare can keep a beat.
- **Twice a hand's speed (2026-12-31):** a way counted for speed at 24 bits a second and more +2.3, slower -0.64 (0.50
  against a hand's 0.05).
- **Two in one tick (2026-12-31):** slots more than 6.5 apart, both clicked in one tick, by any click but a drag or a
  double-click's collect: +3.9. Not after a frame that hung (85 ms without a tick), nor where the release of a
  double-click may be. The click needs no stack, so 1.17+ clients and number keys are judged by it too.
- **A sweep speaks for a hand:** a click on an empty slot, or two slots in one tick, takes 3.9 off the first three (only the empty slot off the last). Quick clicks
  while the mouse sweeps over the chest, and mods that take each slot it passes (Mouse Tweaks), go any way at any speed.
- **Double-click release:** the first way between two stacks of one item is left out.

The size of the chest comes with the `S2D` (`serverChestSlots`, trace record 108): `minecraft:chest` and
`minecraft:container` with 9 slots a row. Other windows and the player's own slots are not judged. Alerts and
`violations.log` only.

Since 2026-12-31 a stealer with 50-100 ms between slots is confirmed after 7 chests in order (10 before) and 5 in any
order (15 before), one with 0-50 ms after 17 and 15. A clicker with 10 clicks a second whose mouse sweeps at 55 slots a
second: 1 of 16 players confirmed in 100 chests; at 40 none. Hands at 8, 10 and 12 bits a second in
four orders, with and without frames that hang, chests and refills (21,600 players of 100): 0 flags of A, B or D and RefillA-C.

**Results** (2026-12-28, `LootSimulation`; hands: 100 players of 150 chests for each setting, sweeps: 30, stealers: 24). Chests until
the confirmed flag, median:

| Delay | 5-14 items, in order | 5-14 items, any order | 5-14 items, closest next | 20-27 items, in order | 20-27 items, any order |
|---|---|---|---|---|---|
| 50-100 ms | 10 | 15 | 24 | 7 | 5 |
| 150-200 ms | 11 | 13 | 24 | 7 | 5 |
| 200-250 ms | 16 | 20 | 31 | 8 | 8 |
| 250-300 ms | 34 | 51 | 78 | 9 | 18 |

- Hands at 6, 8 and 10 bits a second, that look for the next item, or whose frames hang: 0 flags. So for sweeps with 7-25
  clicks a second and drags, 12-70 slots a second.
- A hand at 10 bits a second that keeps a beat of 200, 250, 300 or 400 ms: 2 flags in 3,200 players (one confirmed).
- A hand at 12 bits a second in every way, the click included: 5 flags in 800 players. At 14: a quarter of them. No hand
  measured is that fast.

Tests: `ChestPaceTest`; simulator `sim-legit-loot*`, `sim-cheststealer-slow*`. Requires more testing.

## ChestStealerE: the same times in every chest (2026-12-31)

[RefillD](refill.md)'s rule (`SameTimes`) for chests, class `ChestPatternChecks`: from the client's answer to the transaction
after the `S2D` to the first click, from click to click and to the close. The time to the first click and to the close count
without the clicks between too, so a stealer that waits longer for a far slot, as a hand does, or clicks on empty slots on
purpose is judged as well. Counted: chests with 3 shift-clicks or more on their own slots and nothing else, closed by the
client. Plugin menus are not judged. A client that skips idle ticks (1.9-1.21.1) is judged by the clock: the answer, the clicks
and the close all come from the client, so its ping does not count, only the jitter.

Simulated: 150-200 ms between slots, with or without a fifth of clicks on empty slots, confirmed after 41 chests; a delay by
the way after 29 (the same opening and closing time) or 76 (random within 50 ms). 100 players of 100 chests in each of 9
ways, hands and a clicker: 0 flags, the highest evidence 3.8 of 13.8. Tests: `RefillPatternTest`; simulator
`sim-cheststealer-same-times`. Alerts and `violations.log` only. Requires more testing.

On 1.9-1.21.1, 100-chest players with 3 ms jitter: confirmed after 34 (same times) or 41 (within 50 ms); with 15 ms after
76 or 115. Hands: 0 of 480 flagged.

## ChestStealerF: a click in a window that is not open (2026-12-31)

A client clicks only in the window on its screen. `ClosedWindowChecks` keeps the last 8 windows the server opened, each until the
client has answered the transaction after what ended it (another `S2D`, an `S2E`), or closed it itself. A click in any other
window but its own inventory fails, once per window; the second is confirmed. A stealer that goes on after the chest closed, or
clicks without one, does that. Not judged: a window from before the plugin saw the player, and more than 8 on their way.
The idea is TotemGuard's `InventoryD` (`CREDITS.md`). Its `InventoryE`, a slot the window does not have, is CrasherB here.

Only alerts and `violations.log`. **Known risk:** a plugin that writes its own window packets past the server's packet pipeline.
Tests: `ClosedWindowTest`. Requires more testing.

## 1.9+ clients (2026-12-22)

A to C judge 1.9+ clients. 1.13+ clicks come between ticks and belong to the span between two flying packets. For a
client that skips idle ticks (1.9-1.21.1; it sends no flying packet while it stands at the chest): A judges the first
click by the `S2D`'s send time only (at most 50 ms after the send less the fastest round trip), B only spans proven
one tick, and C moves its second on by the most ticks each span may hold, so the window never covers more than a
second.
D counts the ticks of a client that skips idle ones by its clock (`TickGrid`). Clients from 1.17 on do not
say which stack they clicked on; on a 1.8 server D does not judge them.
Details and sources: `docs/CLIENT-1.9.md`, "Inventory checks".

## On a modern server (2026-12-30)

A to F judge every client. A 1.17+ click names the slots it changed and what they hold now. A shift-click moves one item,
so whatever those slots hold is what it moved, and one that changed no slot was on an empty slot (`ModernWindows.click`).
That is what 1.8 says in the click itself: B and C tell a double-click release by it, D an empty slot. ViaVersion says
of a client up to 1.16.5 that its click changed nothing: there B falls back to the double click itself and D does not judge. The size of a
chest comes from the menu's type: the six chests, plugin menus included, and shulker boxes.

Measured on Paper 1.20.6, 1.21.11 and 26.4.1 (`LiveModernChestTest`, 1.21.11 clients, 12 chests with 22 stacks each): the
two hands 0 flags of any rule in 264 slots; the instant stealer 12 A and 12 B, the slow one 11 D, on every server.

## False positives and traces

**Fixed 2026-12-21:** ChestStealerB (and C) on the vanilla shift double-click with a stack on the cursor (see B).
**Known risk:** ChestStealerC on 16+ cps sweeps over a full chest (log only). A drag with Mouse
Tweaks at 70 slots a second can fail ChestStealerB. None of the 257 traces has a chest opened (no `S2D`), so ChestStealerA is unit tested
(`ChestStealerChecksTest`: reactions 3-6 ticks, double-click burst, butterfly) and simulated: `sim-legit-chest` (first
click 250-600 ms after the window, then 120-350 ms apart; 40 and 150 ms) is clean, also over 18 more runs at
20-300 ms and 30-144 fps; `sim-cheststealer` (LiquidBounce defaults) fails A in every window, `sim-cheststealer-instant`
fails A, B and C. ChestStealerB: 0 failures on 135 clicks
in the own inventory in traces. Alerts only (ban-vl 0).

**Missing:** a legit trace of fast chest emptying (shift-click as fast as possible, also shift double click) and
ChestStealer traces (at several delays).
