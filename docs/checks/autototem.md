# AutoTotem: AutoTotemA, AutoTotemB

| Rule | Fails who | Catches |
|---|---|---|
| AutoTotemA | has a new totem in hand after a pop as no hand can | modules without a delay of their own, or with a fixed one |
| AutoTotemB | keeps putting a new totem over one that only looks like a totem | modules that read the item, however they wait |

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

# AutoTotemB

Code: `core/.../check/autototem/TotemBaitChecks`, the statistics in `core/.../check/BlindTest`, the items in
`platform-spigot18/.../TotemBait`. New: alerts and `violations.log` only, nothing is punished (ban-vl 0).

1.21.2+ clients on servers from 1.21.2 to 26.4, in survival and adventure.

## The bait

When a totem comes into the off hand, the server's packet is written with a **look-alike** instead 75 % of the time: a
recovery compass with the totem's picture, name, rarity and stack size. Neither item does anything when used. The server's
own inventory is never touched, so a deadly hit still pops the real totem, and the animation is the same.

A player sees a totem either way. A module that asks for the item finds none and puts in another, and does it again and
again.

- A **refill** is the swap key with a totem in the main hand, or a click that puts something into the off hand, after the
  client surely had the item (the transaction behind it was answered).
- The first windows cost nothing: the item changes there anyway. Once a look-alike was replaced the real totem is put
  back, and more windows follow, 0.7 to 3 s apart, each with a new item in the off hand (real or not, it dips once), until
  a look-alike is left alone or it is certain.
- After a click in a window nothing is written for 10 server ticks: a client moves a click's items itself, and one of ours
  could stay on the screen in a slot the server has empty. If one was on its way during the click, the server writes the
  whole inventory once more.
- Only plain totems: one with a name, an enchantment or other data of its own is left as it is. Not in creative or
  spectator mode, not with `watch-only`, not when the rule is off (`checks.AutoItem.rules.AutoTotemB.enabled: false`).

## The evidence

Both have to reach ln 1,000,000, the next report ln 10 more; the second confirms.

- **It knows the draw.** What a hand does cannot depend on something it cannot see. The windows it acts in hold look-alikes
  exactly as often as they are drawn, whatever its habits are: always once more to be sure, or a key held down. So nothing
  is assumed about hands.
- **It never fails to act.** Some mods warn their player while the off hand holds no totem, by the item. That player knows
  too, but a hand in a fight does not put in a new totem within 0.6 s more than 80 % of the time, look-alike after
  look-alike. A module does. This one starts at ln 100, because few players have such a mod.

About 50 look-alikes are replaced before a report.

## Results

`TotemBaitSimulation`: 1.21.11, 10-minute fights with a pop every 2-20 s, one way 5-150 ms, jitter 0-6 ms.

| Who | Reported | Median |
|---|---|---|
| Hands that refill after the pop, often once more, always once more, or press the key several times around every pop | 0 of 1,600 | |
| Hands that a mod warns, and that heed 50 or 70 % of the warnings in time | 0 of 2,400 | |
| ... 80 % | 3 of 1,200 | |
| Modules with 0, 1-3, 3-6, 2-8 or 4-12 random ticks, two or three totems in the hotbar | 2,000 of 2,000 | 3-4 minutes, about 20 pops |
| The same by clicks in the inventory | 200 of 200 | |

- **Mojang's own clients**, 1.21.3 to 26.4.1, read the plugin's packets (`ClientOracleTest`, `docs/PHYSICS-ORACLE.md`): the
  look-alike has the class, picture, name, tooltip, rarity and size of a totem, and every other component but the one that
  saves its holder. Each new item differs from the last one, so it dips in every window.
- A real Paper 1.21.11 server: `LiveModernPvpTest` (`docs/LIVE-TEST.md`).
- Unit tests `TotemBaitChecksTest`, `TotemBaitTest`.
- Requires more testing.

## Known false positives

- A player with a mod that warns and who heeds nearly every warning (90 % and more) within 0.6 s.
- The item's id shows in the inventory with advanced tooltips (F3+H), and a resource pack that picks textures by the item
  instead of its model can show a compass for a moment. Neither makes a report.
