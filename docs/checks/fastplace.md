# FastPlaceA, FastPlaceB, FastPlaceC

Code: `core/.../check/fastplace/FastPlaceChecks` (`PlayerContext.PlaceListener`, `TickListener`). Native 1.8.x clients
only. The platform writes where each block click points (`InboundBridge`, contract record `placeTarget`: block
position and the three cursor bytes of the `C08`, after every `C08` with a face). New checks: alert and
`violations.log`; FastPlaceA and FastPlaceC never ban by default (`ban-vl: 0`), FastPlaceB has the normal `ban-vl` 20 (auto-ban is
off globally). Nothing is cancelled.

| Check | Fails | Targets |
|---|---|---|
| FastPlaceA | click ticks exactly one tick apart, 8 + `margin` times in a row | FastPlace delay 0 (a block every tick while the button is held) |
| FastPlaceC | click ticks exactly 2 ticks apart 40 + `margin` times, or 3 ticks apart 22 + `margin` times, in a row | FastPlace delay 1-2 held for 3-4 s (bridging) |
| FastPlaceB | two block clicks in one tick at different blocks, faces or cursor points | Scaffold / multi-place that puts several blocks down per tick, packet "place" modules |

## Model (1.8.9 client)

`Minecraft.runTick()` picks the block under the crosshair once at the start of the tick (`getMouseOver(1.0F)`), then
calls `rightClickMouse()` once per mouse press of the tick (`keyBindUseItem.isPressed()`), and once more if the button
is held and `rightClickDelayTimer` is 0. Every `rightClickMouse()` sets the timer to 4, and the timer counts down once
per tick. The tick's flying packet is sent after the clicks (`onUpdateWalkingPlayer`).

- **Held button**: one block click every 4th tick, never faster. FastPlace removes or shortens the timer: delay 0 =
  every tick.
- **One pick per tick**: every click of a tick uses the same `objectMouseOver`, so every `C08` of one tick carries the
  same block position, face and hit point (cursor bytes). A double click in one tick on the same target is legit (the
  second usually fails client-side and sends nothing, or activates a lever twice); a different target is not.

**Click ticks** (FastPlaceA/C, since 2026-11-18): with an item in the hand every `rightClickMouse()` sends exactly one
`C08`: with a face on a block, face 255 on air, and a face-255 `C08` right after the block one when the block click
did nothing. A tick counts when it has a block click or a face-255 click of an item that does nothing on use (block,
snowball: `USE_NONE`). Before, only block clicks counted, so every tick with air under the crosshair while bridging
broke the run: that is why FastPlace delay 0 was caught only now and then. A second press in one tick (a second block
click, or a face-255 click that does not directly follow a block click) ends the run (fast clickers, never a held
button). Sword, bow and food clicks end the run (blocking/eating belong to other checks). Older traces without
`traceItemUse` count block clicks only.

Ticks are counted from tick-ending flying packets (teleport answers do not count), so ping, jitter and packet bursts do
not move a click to another tick. A span in which the client may have looked through another entity (S43, no flying
packets) ends the run and the pick.

## 1.9+ clients (2026-12-22, #303)

A 1.9+ client clicks the same way (one pick per tick, a held repeat every 4 ticks, clicks before the flying packet);
ViaVersion sends the main hand's block click and every item use as 1.8 `C08`s, the cursor in the same 1/16 cells.
Clients that skip idle ticks (1.9-1.21.1, 1.21.2+ without ViaVersion's tick end) may send the clicks of several ticks
between two flying packets: another target in one span takes a skipped tick, and an interval too short for vanilla takes
one if that makes it long enough. A skipped tick is taken once (`SkipClock`, `docs/CLIENT-1.9.md`), and a click no tick is
left for fails. Before the version branches, a 1.9 client holding the button while standing still
failed FastPlaceB (two targets "in one tick") and FastPlaceC (a 4-tick cadence counted as 2).

**Modern servers (2026-12-29, #307).** The same rules for every 1.9+ client there, with the click's own point. Experimental.

## Measured

No FastPlace, Scaffold or legit bridging traces exist yet (TRACE-LISTE B16-B18). Measured on the corpus (2026-11-09):

- Block clicks: the traces hold only 0-59 block clicks each (no building); FastPlaceA longest run 1, FastPlaceB 0
  same-tick clicks. 0 failures on every trace.
- Strictness of FastPlaceA, by proxy: left clicks of all 130 traces in `/mnt/project-files/traces/`. The longest run
  of single clicks exactly one tick apart is 6 in every legit trace (25 min high-ping PvP included); 10 in
  `legit-pvp-a-01` (which used a light autoclicker); autoclickers 9-56, KillAura 115. FastPlaceA fails from 8 and is
  confirmed from 9. Right-click spam while bridging may differ from left clicks: legit bridging traces are needed.
- Unit tests (2026-11-18): bridging every tick with air under the crosshair, failed block clicks with their
  face-255 follow-up, held every 2 and every 3 ticks fail; sword blocking every tick, second presses in a tick, short
  2/3-tick runs and steady human clicking at 6-11 cps pass.
- Unit tests: held button every 4 ticks, jitter clicking 10-16 cps, 2-tick cadence, double clicks on one target and
  use-item clicks pass; every-tick placing, two blocks/faces/cursor points in one tick fail.

**FastPlaceC, 2 ticks apart: 40 in a row instead of 24 (2027-01-01, #991).** A hand that clicks evenly at 10 a second clicks
every 2nd tick. No legit trace has fast building, so its left clicks stand in for right ones: 25 in a row in
`legit-drop4-delta002` (confirmed by 24), 23 in `legit-lag75-delta002-02`, at most 9 in the other legit traces. Hands of
`HumanClicks` fitted to the corpus, 1,000 sessions of 10 minutes each, share with a run that confirms:

| Hand | From 24 | From 40 |
|---|---|---|
| `legit-drop4-delta002` (100 ms) | 24.9 % | 0 of 1,000 |
| `legit-lag75-delta002-02` (105 ms) | 3.3 % | 0 of 1,000 |
| `velocity-LEGITCPS029` (68 ms, tires) | 10.9 % | 0.2 % |

Runs 3 ticks apart stay at 22: 6 at most in those traces, 20 in the simulated hands. A module with delay 1 now has to hold
the button for 4 s instead of 2.4 s.

Several big anticheats have place-timing and multi-place checks; this is our own implementation from the 1.8.9 client
code, no code copied.

Measured 2026-11-18 (FastPlaceA/C click ticks): all corpus traces 0 FastPlaceA/B/C failures; longest runs 1/1/4
(1/2/3 ticks, `fastbreak-cheat-01`). Right-click (C08) runs over all 130 traces: 1-tick max 1, 2-tick max 2,
3-tick max 4; held button gives 34 four-tick intervals in a row (Charli velocity test3), as the model says.

## Buffer and cost

A FastPlaceA failure adds `1 + min(1, run / 16)` for every click from the 8th one-tick interval on; a FastPlaceC
failure adds 2 from its streak on; a broken run removes
`decay`. A FastPlaceB failure adds 2, a same-target double click removes `decay`. Defaults: threshold 2.5, decay 0.05,
margin 0 (FastPlaceA: extra one-tick intervals before failing; FastPlaceB: unused). So the second failure in a row is
confirmed.

Cost: a few longs per player, O(1) per block click and per tick, nothing allocated unless a failure is reported.

## Traces needed

- `place-legit-<person>`: legit bridging (ninja, speed-bridge, god-bridge), tower up, right-click spam as fast as
  possible, 2 min.
- `fastplace-<client>-<delay>`: FastPlace delay 0, 1 and 2, holding the button while bridging.
- `scaffold-<client>-<mode>`: Scaffold normal, tower, keep-y, sprint.
