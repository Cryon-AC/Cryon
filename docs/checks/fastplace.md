# FastPlaceA, FastPlaceB

Code: `core/.../check/fastplace/FastPlaceChecks` (`PlayerContext.PlaceListener`, `TickListener`). Native 1.8.x clients
only. The platform writes where each block click points (`InboundBridge`, contract record `placeTarget`: block
position and the three cursor bytes of the `C08`, after every `C08` with a face). New checks: alert and
`violations.log`; FastPlaceA never bans by default (`ban-vl: 0`), FastPlaceB has the normal `ban-vl` 20 (auto-ban is
off globally). Nothing is cancelled.

| Check | Fails | Targets |
|---|---|---|
| FastPlaceA | block clicks (`C08` with a face) exactly one tick apart, 8 + `margin` times in a row | FastPlace delay 0 (a block every tick while the button is held) |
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

Ticks are counted from tick-ending flying packets (teleport answers do not count), so ping, jitter and packet bursts do
not move a click to another tick. A span in which the client may have looked through another entity (S43, no flying
packets) ends the run and the pick.

## What is not caught (honest limits)

- **FastPlace delay 1-3** (a block every 2nd or 3rd tick while held) is not judged: a steady human clicker at 7-10 cps
  gives the same cadence. Legit left-click runs in the corpus reach 10 equal 2-tick intervals and 7 equal 3-tick
  intervals in a row (Charli velocity test3, legit-pvp-b-01). Telling them apart would need to know whether the
  button is held, which the server cannot see.
- **FastPlace delay 0 with clicking by hand** at under 20 cps looks like normal clicking.
- **Scaffold that places at most one block per tick** passes FastPlaceB. Rotations, face visibility and place reach
  are not judged yet (a later Scaffold family).

## Measured

No FastPlace, Scaffold or legit bridging traces exist yet (TRACE-LISTE B16-B18). Measured on the corpus (2026-11-09):

- Block clicks: the traces hold only 0-59 block clicks each (no building); FastPlaceA longest run 1, FastPlaceB 0
  same-tick clicks. 0 failures on every trace.
- Strictness of FastPlaceA, by proxy: left clicks of all 130 traces in `/mnt/project-files/traces/`. The longest run
  of single clicks exactly one tick apart is 6 in every legit trace (25 min high-ping PvP included); 10 in
  `legit-pvp-a-01` (which used a light autoclicker); autoclickers 9-56, KillAura 115. FastPlaceA fails from 8 and is
  confirmed from 9. Right-click spam while bridging may differ from left clicks: legit bridging traces are needed.
- Unit tests: held button every 4 ticks, jitter clicking 10-16 cps, 2-tick cadence, double clicks on one target and
  use-item clicks pass; every-tick placing, two blocks/faces/cursor points in one tick fail.

Several big anticheats have place-timing and multi-place checks; this is our own implementation from the 1.8.9 client
code, no code copied.

## Buffer and cost

A FastPlaceA failure adds `1 + min(1, run / 16)` for every click from the 8th one-tick interval on; a broken run removes
`decay`. A FastPlaceB failure adds 2, a same-target double click removes `decay`. Defaults: threshold 2.5, decay 0.05,
margin 0 (FastPlaceA: extra one-tick intervals before failing; FastPlaceB: unused). So the second failure in a row is
confirmed.

Cost: a few longs per player, O(1) per block click and per tick, nothing allocated unless a failure is reported.

## Traces needed

- `place-legit-<person>`: legit bridging (ninja, speed-bridge, god-bridge), tower up, right-click spam as fast as
  possible, 2 min.
- `fastplace-<client>-<delay>`: FastPlace delay 0, 1 and 2, holding the button while bridging.
- `scaffold-<client>-<mode>`: Scaffold normal, tower, keep-y, sprint.
