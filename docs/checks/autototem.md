# AutoTotemA

Code: `core/.../check/autototem/AutoTotemChecks`, the evidence in `core/.../check/Evidence`, the client's ticks in
`core/.../version/TickGrid`. New: alerts and `violations.log` only, nothing is punished (ban-vl 0).

AutoTotemA fails a player who has a new totem in hand after a pop as no hand can: AutoTotem, Offhand, AutoDoubleHand and
totem macros. Only 1.11+ clients on a 1.11+ server: a 1.8.8 server has no totems.

## The client's side

- A totem that pops is entity status 35 for the player (`serverTotemPop`, trace record 94). The client shows it in the
  frame that handles the packet. Vanilla never fills a hand by itself.
- The player fills the off hand with the swap key (`F`), in the world or with the mouse on a slot of the inventory, or by
  putting a totem in the off-hand slot. In the world the swap is sent from a tick, on a screen from the key press itself.
- Or the player takes a totem from the hotbar into the main hand with a slot change (`traceUsedItem` before
  `clientHeldItemChange` says what it takes).
- The swap key repeats while it is held, about every 33 ms.
- One transaction is sent right behind the pop, so the tick that saw it is known exactly.

## The rule

The first such action after the pop counts, for the off hand and the main hand each. One pool of evidence (`Evidence`)
with two kinds for each hand; the strongest one counts, less ln 4. A report needs ln 1,000,000, the next one ln 10 more;
the second confirms.

- **Speed:** +0.43 when it comes within 2 ticks and 140 ms of the pop's arrival. Eyes and hand need more than 150 ms from
  the picture, so for a hand that key was on its way already. A hand that expects every pop does that often, but it is
  too early or too late now and then: an action in the 10 ticks before the pop, or 3 ticks after it and later, takes 4.5
  off (0.996 against 0.65). When it is not certain which of two ticks saw the pop, neither counts.
- **Rhythm:** the ticks from pop to totem against those of the pops before. A hand's reaction spreads by 25 ms (one
  standard deviation) and more, so the same number comes back at most 0.80 of the time. +0.19 for the same number, -1.9
  for another (0.97 against 0.80). Always in the pop's tick or always in the next is no reaction but a guess, off by 40 ms
  and more: +0.66 and -2.8 (0.97 against 0.50), unless the key was already going before the pop.
- **Own explosions are left out:** a pop within 75 ms after the player hit a crystal or set off an anchor. That one a hand
  knows, and the next totem is on its way with the click.
- Judged are only pops whose ticks are all certain, the one that saw it included. Clients that skip idle ticks (up to
  1.21.1) are counted by the clock, so theirs are left out around long frames.

No allocation unless the check reports.

## Results

`TotemSimulation`, 1.11 to 26.4, 30-240 fps with hitches, ping 10-300 ms, jitter 0.5-15 ms.

- **Hands** that react to the pop, with slot key and swap key, with a slot key alone or with the mouse on a totem in the
  open inventory: medians of 150-230 ms, spread 15-70 ms, also while they change slots onto totems up to three times a
  second, 0 reports. A swap key held for seconds at a time or pressed four times a second all the time, one pressed 2-5
  times around every hit, and one that follows the player's own anchor by 40-200 ms: 0 reports. With jitter up to 40 ms.
- A hand that expects every single pop, off by 55-70 ms (one standard deviation), 5,760 fights: 1 flag. Off by 40 ms: 121 of
  1,920 fights of 10 minutes. No hand is known to foresee an opponent's explosion that well 330 times in a row.
- **Modules**, 192 fights each, all ways to fill a hand, refills judged until the confirmed flag:

| Delay after the pop | Caught | Median |
|---|---|---|
| none | 192/192 | 29 |
| 1 tick | 192/192 | 29 |
| 0-2 ticks, drawn anew | 192/192 | 52 |
| 2 ticks | 192/192 | 83 |
| 3, 5 or 10 ticks | 572/576 | 95-102 |

- An AutoTotem that clicks the totem over in an inventory it never opened is RefillA's, RefillB's or InventoryWalkC's on
  1.21.2+, whatever its delay (`docs/checks/refill.md`); one that opens the inventory for a tick is RefillB's.
- A real Paper 1.21.11 server: `LiveModernPvpTest` (`docs/LIVE-TEST.md`).
- Simulator patterns `sim19-*totem*` (`docs/SIMULATOR.md`), unit tests `AutoTotemChecksTest`.
- Requires more testing.

## Known false positives

None from hands that react. A hand that foresees every pop to 40 ms looks the same, so the rule stays out of anything that
punishes until traces show whether anyone plays like that.
