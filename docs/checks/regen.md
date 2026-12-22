# Regen

## RegenA: health back with ticks beyond real time

**Why timer.** 1.8 natural regeneration (`FoodStats.onUpdate`: 1 health per 80 updates at food 18+) and the
Regeneration effect both run in `EntityPlayer.onUpdate`, which the server runs once per flying packet. Regen on 1.8
sends extra flying packets while the player is hurt: a timer burst.

**Rule.** The platform writes `serverHealth` for every `S06 UpdateHealth` (trace record 50, from 2026-11-19). A heal of
at most 1.0 (one regeneration step) fails if at least one of the last 80 client ticks failed TimerA (plus `margin`).
Bigger heals (instant health, /heal) are not judged. Requires TimerA. `mitigation.timer-drop` drops the extra ticks.

**Buffer.** Like FastEatA. Ban-vl 0.

**False positives.** Older traces have no S06, so RegenA is only simulated (`RegenChecksTest`: natural regen
passes, 60 extra packets per heart are caught). Needs legit and Regen traces recorded after 2026-11-19.

## 1.9+ clients (2026-12-22)

Judged for every 1.9+ client: it reads TimerA's extra ticks, which judges them as a version branch, with the idle
packets and use rotations that only tick the player on the server (`docs/checks/timer.md`).
Details and sources: `docs/CLIENT-1.9.md`, "Inventory checks". Only flags for 1.9+ (`CheckService.viaFlagOnly`).
