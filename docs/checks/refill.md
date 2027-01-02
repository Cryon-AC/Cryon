# Refill / InventoryFill

Refill modules move potions or soup from the inventory to the hotbar (shift click or hotbar swap, `C0E` in window 0),
either without opening the inventory or lightning fast after it opened.

## RefillA: click in the inventory without opening it

**Rule.** `Minecraft.runTick` sends `C16 OPEN_INVENTORY_ACHIEVEMENT` right before `displayGuiScreen(new GuiInventory)`
(also in creative; on a horse the horse's window is opened through `C0B` instead, which is another window id). A click
(`C0E`) in window 0 without a `C16` since the inventory was last closed (`C0D`, the server's `S2E`, another window
opened with `S2D`) can therefore not come from a 1.8.9 client.

A close from the server only counts once the client has answered the transaction written after it: a click that crosses
`S2E` on the way is not judged.

**Buffer.** One failure per closed period, weight 2. Threshold 2.5: the second period is confirmed. A period ends at
every close (`C0D`, `S2E`, `S2D`) and 20 client ticks after its failure (2026-12-22): before, only a `C16` ended it, so
an InvManager that never opened the inventory (with or without `C0D` after its clicks) kept one failure forever and was
never confirmed. `sim-refill-no-open` went from 4 to 12 violations, `sim-invmanager-no-open` raises 102.

**Not judged:** before the first `C16` or close in the session (a trace or a reload can start with the inventory open),
creative.

## RefillB: first click too soon after opening

**Rule** (`CursorStart` has the ways). A click at most 1 client tick and at most 110 ms after `C16`, on a slot the mouse had no time to get to.
`MouseHelper.ungrabMouseCursor` puts the cursor in the middle of the window whenever a screen opens: on the upper edge
of slot 13, the middle of the first row. A player who presses the inventory key and a number key right after each other,
or has a clicker on, takes the potion there at once, every time. So by the way from the cursor's start to the slot:

| Way | Slots | Weight |
|---|---|---|
| under 45.5 pixels (2.5 slots) | 11-15, 20-24, 31 | none: a hand, unless a farther slot follows as fast |
| up to 63 (3.5 slots) | 10, 16, 19, 25, 29, 30, 32, 33 | 0.6: five in a row are confirmed |
| farther, armour, crafting, or any slot in the `C16`'s own tick | the rest | 1: three in a row |

**Buffer.** Any other opening with a click subtracts 1. Threshold 2.5.

**2026-12-31.** Until then every first click that soon failed, wherever it was, and a player quick on the keys or with a
clicker was confirmed in the third refill (reported from a server). `RefillChecksTest.quickHandsPass` (240 players of 150
refills, the first press 10-80 ms after the inventory key, number keys and shift-clicks): 0 failures of any refill or
chest rule confirmed. `anAutoclickerOnWhileTheInventoryOpensPasses`: 8-20 clicks a second, the mouse in full flight as the
screen opens, up to 60 slots a second: 0 of 700 confirmed.

## RefillC: far slots as fast as near ones (2026-12-28)

A refill that opens the inventory, waits like a hand and takes a potion every 50-300 ms passes A and B. RefillC judges
the way from slot to slot of the three rows above the hotbar exactly as [ChestStealerD](cheststealer.md) does in a chest
(`SlotPace`, the same limits and the same evidence, kept apart from the chests'): only shift-clicks, and clicks that move
nothing speak for a hand. Class `RefillPaceChecks`. Not judged: creative, and on a 1.8 server clients from 1.17 on, whose
clicks do not carry the stack. A modern server tells what they moved (`cheststealer.md`, "On a modern server").

**From 2026-12-31** also far slots at twice a hand's speed, and two in one tick by any click, number keys included
([ChestStealerD](cheststealer.md)). A refill that takes all its potions in one tick is a burst: ChestStealerB confirms the
second. Before, neither rule judged it.

| Delay (2026-12-31) | full, in order | full, any order | 60 % potions, in order | 60 %, any order |
|---|---|---|---|---|
| 0 ms | 2 | 2 | 2 | 3 |
| 0-50 ms | 27 | 29 | 28 | 38 |
| 50-100 ms | 41 | 15 | 32 | 18 |

**Results** (2026-12-28; `LootSimulation` with `refill`: 3-8 potions at a time). Refills until the confirmed flag, median of 30:

| Delay | full of potions, in order | full, any order | 60 % potions, in order | 60 %, any order |
|---|---|---|---|---|
| 50-100 ms | 70 | 37 | 37 | 42 |
| 150-200 ms | 74 | 41 | 40 | 40 |
| 200-250 ms | 67 | 60 | 54 | 64 |
| 250-300 ms | 71 | 138 | 79 | 147 |

Hands (16,800 players of 150 refills): 8, 10 and 12 bits a second in four orders, a beat of 200 ms, frames that hang,
sweeps with 7-25 clicks a second, drags: 0 flags, the highest evidence 5.8 of the 13.8 a report needs. Tests:
`RefillPaceTest`; simulator `sim-refill-slow`, `sim-legit-refill-fast`. Alerts and `violations.log` only.

## RefillC: stacks thrown out (2026-12-31)

An InventoryCleaner mostly throws out (`C0E` mode 4). `RefillPaceChecks` lets `SlotPace` judge those ways too, with one
difference: the drop key sends nothing over an empty slot, so a player who presses it quickly while the mouse sweeps over the
rows wastes no click that would show the sweep. Only two kinds of evidence count: two far slots in one tick, and speed on a
way that goes back a row (down and then one up, or the other way), which a sweep does not. The rhythm says nothing here.

Simulated (24 players of 60 inventories, half of the stacks junk), inventories until confirmed, median:

| Delay | any order | closest next | in order |
|---|---|---|---|
| 0-50 ms | 22 | 36 | 19 |
| 50-100 ms | 24 | 55 | not caught |
| 100-150 ms | 53 | not caught | not caught |
| 150-200 ms | 59 | not caught | not caught |

What is not caught here falls to RefillD when its times are the same. Quick presses (8, 12 and 20 a second) over 12-55 slots a
second in two orders and hands at 12 bits a second in four: 0 flags in 3,200 players. Simulator `sim-inventory-cleaner`,
`sim-inventory-same-times`, `sim-legit-throws-sweep`.

## RefillD: the same times in every refill (2026-12-31)

A hand's refills differ from each other. A module with a set delay takes the same time for every step, refill after refill,
also where its way looks like a hand's (row by row, always the next potion). Class `RefillPatternChecks`, rule `SameTimes`
(ChestStealerE uses it too), in client ticks. Four kinds of evidence, each against how often a hand would do it:

| Same as in the windows before | 0.95 against | A refill for / against |
|---|---|---|
| first click and every gap equal | 0.35 | +1.0 / -2.6 |
| first click, every gap and the close within two ticks | 0.60 | +0.46 / -2.1 |
| first click and close equal, whatever the clicks between | 0.50 | +0.64 / -2.3 |
| first click and close within two ticks, whatever the clicks between | 0.75 | +0.24 / -1.6 |

A report needs 13.8 and ln 4 more, the next one 2.3 more; the second confirms. The clicks' beat alone is no evidence: a hand
with a rhythm, or one that holds a clicker, is as even as a module, so gaps of up to 2 ticks don't count at all. The way in
and the way out are the hand's own. The order of the slots does not count: players have habits too. Nor do clicks on empty
slots speak for a hand: a module can make them on purpose.

Counted: every visit to the own inventory that the client closes, from one click on: to refill, to put armour on, to throw things
out (a set delay of an AutoArmor or InventoryCleaner is as even as a refill's). The gaps need 3 clicks. Not judged: a first
click within 200 ms (two fingers right after each other are that even); one or two clicks that begin where the cursor starts
(key, click, key are three taps, as even as a drummer's); creative; crafting, drags and double clicks; clients that send no
`C16` (1.12+). A client that sends no packet in idle ticks (1.9-1.11.2) is judged by the clock.

Simulated (`LootSimulation`): a set delay is confirmed after about 24 refills (33 when it is 100 ms or less), a random one of
50 ms or less after about 47 (85 when below 100 ms); more random than that is not caught. 100 players of 150 refills in each
of 30 ways, hands with 8-14 bits a second in four orders, with and without a beat, and clickers of 8-25 clicks a second: 0
flags, the highest evidence 9.1.

With one or two clicks a visit (24 players of 120): the same times every time are confirmed after 29 visits, random within 50 ms
after 76. By hand, the first click within 80 ms and the close within 50 of the same time in every visit: 0 of 200. A hand
within 60 and 30 ms every time would be flagged; one that has to move the mouse differs by more.

## RefillE: potions taken as the mouse passes (2026-12-31)

An inventory fill takes each potion the mouse passes. A clicker, by hand or a program's, knows nothing of the slots:
some clicks hit a slot twice, an empty one, or jump over one. Class `RefillFillChecks`, shift-clicks on potions and soup:

- **None wasted:** the next potion beside the last one, within a tick: +0.24, any other click -1.6 (0.95 against 0.75; a
  clicker of 25 a second over a mouse at a constant speed reaches 0.83).
- **Too fast:** 5 potions or more with at least 1.6 a tick, 32 a second: +3.2, slower -0.67. Not after a frame that hung.
- **Too many:** 3 clicks or more in each of two ticks in a row, on whatever slot, in a refill of 5 clicks or more: +3.2, else
  -0.67. No finger clicks 60 times a second, and a clicker of 25 reaches 2 a tick. 80 a second is confirmed after 7 refills.
  Not after a frame that hung.

Not judged where a double-click's release may have taken the potions. A held clicker in the inventory alone is therefore no
flag. **Mouse Tweaks** and other mods that shift-click what the mouse drags over send the same packets and are flagged when
they refill; a server that allows them turns the rule off (`checks.AutoItem.rules.RefillE.enabled: false`).

Simulated (24 players of 150 refills): a flick of 70 slots a second is confirmed after 11 refills (36 with 60 %
potions), 45 after 25 (7 of 24 players with 60 %), 30 and slower hardly ever. Clickers of 8-25 a second over 12-40 slots
a second and hands: 0 flags, the highest evidence 1.7 of 13.8. Tests of both: `RefillPatternTest`; simulator
`sim-refill-same-times`, `sim-refill-fill`, `sim-refill-clicker-unlimited`, `sim-legit-refill-clicker`. Alerts and
`violations.log` only.

## RefillF: armour changed with clicks at one moment (2027-01-01)

An ElytraSwapper or AutoArmor changes chestplate and elytra with two or three clicks at once: the new piece taken up (or
swapped into the hotbar), the armour slot, the old piece put down. Without a screen RefillA, RefillB, InventoryWalkB and
InventoryWalkC catch that while the player moves. RefillF also catches a player who stands still and a module that waits for
an open inventory. Class `ArmourClickChecks`, 1.8 and modern servers, every client version; what at one moment means is `PutDown`'s
([autototem.md](autototem.md)):

- Two clicks (left, right, slot key, shift-click or drop) on different slots, within 5 ms, in one client tick and with no
  answer to one of our transactions between them: +3.2. Any other such pair: -0.7, as a module may wait between two pieces.
  One of the two is on an armour slot, or a shift-click on a piece of armour (1.17+ clients on a 1.8 server don't name it).
- Slots less than three apart at one moment: nothing. Clients before 1.13 read the mouse once a tick, and a clicker held down
  while the mouse moves reaches two slots in one.
- Shift-clicks that the release of a double-click may have sent: nothing.
- Clicks that one long frame of a slow client sends together: nothing.
- Creative is not judged.

Simulated at 5-150 ms one way with up to 6 ms jitter, chestplate and elytra changed every 1-6 seconds: a module in an open
inventory or standing still is confirmed after 3 changes (400 of 400, 1.20.4 100 of 100). Hands that change them with three
clicks, at 4-10 frames a second with a hang every second: 0 failures in 2,000 rounds of 133 changes.

Simulated on a 1.8 server (`ArmourSimulation`, 1-4 pieces a visit), pieces changed until confirmed, median of 24: three clicks
4, shift-click off and on 9, drop and shift-click 10, a whole set put on at once 29. Hands at 10 and 16 bits a second with two
hanging frames a second, alone and with a clicker of 12 or 200 a second held down: 0 flags in 2,400 players, the highest
evidence 9.0 of 13.8. Not caught: a tick or more between the clicks of one piece (RefillD when the times repeat), and new pieces
put on one by one where nothing is worn.

Tests: `ArmourClickChecksTest`, `ArmourShiftTest`; simulator `sim-autoarmor-shift`, `sim-legit-armour-clicker`. A mod that equips armour with several clicks at once sends the same and is flagged; a server that
allows it turns the rule off (`checks.AutoItem.rules.RefillF.enabled: false`). Alerts and `violations.log` only.

## 1.9+ clients (2026-12-22)

1.9-1.11.2 send `C16` before the own inventory as 1.8.9 does and are judged by A and B alike. 1.12+ send none (1.12.2's
`CPacketClientStatus.State`: respawn and stats only): `ModernRefillChecks` judges them by the last world action (B) and,
from 1.21.2, by their keys (A), as below. Details and sources: `docs/CLIENT-1.9.md`, "Inventory checks".

A 1.9-1.21.1 client sends no flying packet in an idle tick, and behind its inventory it is idle. B therefore adds the
most ticks the client may have run without one, by the clock of the last second's packets (`TickSpans.tickGap`,
`ticksEndedBeforeClick`): a first click that may be fast or slow is not judged, so packets that arrive bunched after a
stall never look like a fast hand. Clients that send a packet every tick are judged as before.

## 1.12+: judged by the keys and the last world action (2026-12-22)

A 1.12+ client opens its own inventory without a packet, so there is no `C16`. A 1.21.2+ client's keys reach Cryon in
front of ViaVersion (`docs/CLIENT-1.9.md`), and with its tick end every tick is exact; up to 1.21.1, or behind a
proxy's ViaVersion, only B judges. Class `ModernRefillChecks`.
Decompiled 1.21.11: only `Minecraft.handleKeybinds` opens an `InventoryScreen`, inside a tick and before the player's
own tick, and window 0 is clicked only from a screen's mouse and key callbacks, between ticks. So the last tick before
a click ran with the screen open.

- **RefillA**: `setScreen` lets go of every key (`KeyMapping.releaseAll`; one may be the debug modifier's,
  `inventory.md`), and that tick sent them up. A click in
  window 0 with movement keys still down, closed again (`C0D`) before the next tick ends, had no screen. From 1.21.9
  the sneak and sprint keys count too (a toggled one stays down before that). A window left open with keys down is
  InventoryWalkC's, not reported twice. Not judged when the last tick sent no position (riding, or a chunk not loaded
  before 1.21.4: the player's tick may not have run), or in creative. Weight 2, the second is confirmed.
- **RefillB**: the screen opened no earlier than the tick of the last attack, use or dig, or the last tick the mouse
  turned the player (`MouseHandler.turnPlayer` needs a grabbed mouse; not while riding: a boat turns its passenger).
  An armour slot (5-8), or a second slot, clicked before the next tick after the one that could open it and at most
  110 ms later is faster than a hand. From 2026-12-28 also the swap key (off hand) on a slot two slots or more from where
  the cursor starts, the middle of the window or 77 pixels left of it beside the open recipe book: the mouse has had no time
  to get there. Practised hands do press inventory key, swap key, inventory key within 100 ms, but only on the slot under
  the cursor. Weight 0.6, so five in a row. Any other single click is not judged: from 1.21.9 an attack click can still
  run in the tick that opened the screen (`ToggleKeyMapping.release` keeps its clicks), and one pressed in a fight can
  land on the new screen, where the cursor starts in the middle. Buffer as above: the third in a row is confirmed.

This is what AutoTotem, AutoArmor, Refill and inventory cleaners do in a fight. Mods that move items without a screen
(hotbar refill of Inventory Profiles Next, Tweakeroo's hand restock) do the same and flag while the player walks.

Measured: `ModernRefillChecksTest` (vanilla order with fights, accidental clicks and closes in the click's own tick: 0
failures; silent swaps, armour and pick-and-place clicks confirmed). 1.12-1.21.1 (7 releases, 14,000 inventories opened
in a fight, delays of 20-80 ms and stalls up to 400 ms): 0 failures; without the hidden ticks the same clients fail.
Silent swaps in a fight fail 11-19 times in 20 there and are confirmed on every release.

**Modern servers (2026-12-23).** 1.21.2+ clients on a 1.21.2+ server are judged the same way: their keys and tick ends
arrive untranslated. `AutoTotemInventoryTest` (`TotemSimulation`): an AutoTotem that clicks the totem over without its
inventory open is caught in 24 of 24 fights of 3 minutes, whether it waits 0, 1-3, 3-6 or 5-30 ticks after the pop, by
RefillA if it closes the window again, by InventoryWalkC if it does not, and by RefillB when it stands still; hands that open
the inventory: 0 flags. One that opens it, swaps the first totem over in the next tick and closes it again is confirmed by
RefillB within a full inventory of 27; 265,000 rolled E-F-E visits in which every twelfth ends on a wrong slot gave 1 flag.
From 2026-12-31 RefillB also judges 1.12-1.21.1 clients there: an AutoTotem that presses the swap key on the totem 2-8 ticks
after the pop, drawn anew each time, is confirmed after 5 pops while it walks and 12-14 while it stands and turns (before:
never). 5,000 fights of the quickest hands (`docs/checks/autototem.md`): 0 flags.
1,000 fuzzed clients on modern servers: 0 flags.

## Name in the alert (AutoArmor, Refill, InvManager)

From 2026-11-23 the bridge sends the item `C0E` carries (in 1.8 the stack in the clicked slot) as the 1.8 item id
before the click (`clientClickedItem`, trace record 56). The alert for RefillA and RefillB starts with the module:

| Click | Name |
|---|---|
| Armour (id 298-317) or an armour slot (5-8) | `AutoArmor` (e.g. `AutoArmor: shift-click on iron chestplate in slot 15`) |
| Potion (373) or soup (282) | `Refill` |
| Other item | `InvManager` |
| No item known (traces before 2026-11-23) | `Refill/AutoArmor` |

The judgement is unchanged; only the text is new. AutoArmor modules shift-click the armour from
the inventory without opening it or lightning fast after `C16`, exactly like Refill.

## False positives and traces

None known. Run against all corpus traces (`CorpusTest`): RefillA 0 failures on 27 clicks in window 0. RefillB 0
failures on legit traces; 2 failures (unconfirmed) on 8 openings in total, both in `backtrack-cheat-07` (live
cheater): shift clicks on consecutive slots 14-16 and 17-20, first click 51-52 ms after `C16`, two clicks in the same
tick. That looks like a Refill/InvManager and is exactly what RefillB should catch; the third opening was slow, so the
buffer did not reach the threshold. The corpus demands 0 RefillB failures on all traces that are not cheats.
Unit tests: `RefillChecksTest`. Alerts only (ban-vl 0).

**Missing:** cheat traces with Refill/InventoryFill and a legit trace with fast
manual refill (E + shift click as fast as possible).
