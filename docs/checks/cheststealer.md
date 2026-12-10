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

**Not judged:** clicks before the client provably handled the window (the answer came a frame later), own inventory
(window 0), windows without a block click right before.

**Known remainder:** a plugin menu opened by right-clicking a block (e.g. a sign) is still judged.

## ChestStealerB: shift-click burst

**Rule.** 4 or more shift clicks (`mode 1`) on different slots in one client tick. A hand moves the mouse between the
slots; butterfly clicking gives at most two presses in a tick (legit trace: max 2 different slots). The only vanilla
burst is shift + double click (`GuiContainer.mouseReleased`: all slots with the same item in the same inventory, in one
frame, when the second press is released). Two shift clicks on the same slot within 6 ticks therefore excuse the next
burst (once). `margin` adds slots to the 4.

**Buffer.** A failure weighs 2, threshold 3.5: the second burst is confirmed.

## False positives and traces

None known. None of the 257 traces has a chest opened (no `S2D`), so ChestStealerA is only unit tested
(`ChestStealerChecksTest`: reactions 3-6 ticks, double-click burst, butterfly). ChestStealerB: 0 failures on 135 clicks
in the own inventory in traces. Alerts only (ban-vl 0).

**Missing:** a legit trace of fast chest emptying (shift-click as fast as possible, also shift double click) and
ChestStealer traces (Vape/Drip/Slinky, delay 0 and e.g. 50-100 ms).

**Known gaps.** A ChestStealer with a 150 ms+ start delay and one click per tick or slower is not caught.
