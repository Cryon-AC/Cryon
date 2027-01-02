# AnchorAuraA

Code: `core/.../check/anchoraura/AnchorAuraChecks`, the evidence in `core/.../check/Evidence`, the aim in
`core/.../check/ExactAim`, the client's ticks in `core/.../version/TickStream` (`docs/checks/autototem.md`). New: alerts and `violations.log` only, nothing is punished (ban-vl 0).

AnchorAuraA fails a player who places, charges and sets off respawn anchors as no hand can: AnchorAura / AutoAnchor and
anchor macros. Only 1.16+ clients on a 1.16+ server, which says which item each click was made with (`traceUsedItem`,
before `clientBlockPlace`).

## The client's side

- An anchor fight takes three right clicks with three items: the anchor, glowstone, anything else. `handleKeybinds`
  reads the hotbar keys before the clicks, so all clicks of a tick use one slot: two of the three in one tick already
  fail PacketOrderC, and vanilla needs 2 ticks from the first to the third.
- The client predicts all of it, so ping plays no part.
- The fastest hands do not take turns between key and click. They roll the slot keys with one hand under a burst of
  clicks with the other. At 80 ms from click to click (12.5 per second) that is 3 ticks two times in three, 4 most of
  the rest, and 2 once in 13.

## The rule

One pool of evidence (`Evidence`) with four kinds; the strongest one counts, less ln 4. A report needs ln 1,000,000, the
next one ln 10 more; the second confirms.

- **Speed:** ticks from the first click to the third: +6.5 for 0, +4.6 for 1 (lag makes a 1 of a hand's 2 once in 100),
  +0.5 for 2, -2 for 3, -3.5 for 4, -5.2 for more. A hand that clicks 18 times a second gets 2 most of the time, a module
  every time.
- **Rhythm:** each anchor's two spans against the ones before. A hand whose clicks are off by 6 ms (one standard
  deviation, a drummer's) gets the same two spans at most 0.84 of the time. +0.14 for the same spans, -2.0 for others
  (0.98 against 0.85): about 100 nearly in a row.
- **Slots:** after placing or charging, the next item is in hand in the very next tick. A slot key cannot do that: the
  tick reads the keys before the clicks, so a key pressed after the click is sent by the next click or 2 ticks later.
  The wheel can, because it turns between the ticks, but one slot at a time, and all notches have to fall between two
  ticks: a wheel that starts 47 ms after every click does it 0.80, 0.68 and 0.56 of the time for 2, 3 and 4 slots
  (assumed: 0.88, 0.78, 0.70). A module or macro that readies its next item does it every time, whatever it waits before
  the click. +0.10, +0.22 or +0.33 each time, -1.4 to -2.3 when it did not. One slot away proves nothing.
- **Aim** (2026-12-28): a module turns to the exact middle of the block, or of the face it clicks. Each of the three
  clicks that moved its aim by a degree or more is compared with those points, as a crystal's are
  (`docs/checks/crystalaura.md`, Aim). Three exact ones are enough, whatever the module waits.
- Judged are only spans whose ticks are certain and took no longer than their ticks do. The first click's tick has to
  be certain too: when packets come in one bunch, the ticks before it look like one, and the span too short.
- On a 1.9-1.21.1 client's line that jitters, one span in 20 may still be a tick off: 0 ticks count +5 there, 1 counts
  +3. Long spans are the least often certain, so one that is not counts as 3 ticks shorter, if that is a hand's.

No allocation unless the check reports; at most 4 anchors are followed at a time.

## Results

`AnchorSimulation`, 30-240 fps with hitches, jitter 0-30 ms, 1.16 to 1.21.11.

- **Hands:** key and click in turn (30-45 ms each) and rolled (55-120 ms from click to click, up to 18 clicks a second),
  spread 5-18 ms, 28,000 fights with 13.6 million anchors: 0 flags, one single report without a second one.
- **Modules**, 192 fights of 5 minutes each, time to the confirmed flag:

| Delay between the clicks | Caught | Median |
|---|---|---|
| none | 192/192 | 1 s |
| 1 tick | 192/192 | 8 s |
| 1 tick, 5 between two anchors | 192/192 | 17 s |
| 0-2 ticks, drawn anew | 192/192 | 4 s |
| 2 ticks | 191/192 | 40 s |
| 3 ticks | 191/192 | 58 s |
| 4 ticks | 188/192 | 74 s |

- **Next item ready** (three slots or more apart): auras with 1-3, 2-4 and 3-9 random ticks and hands with a slot macro at
  6-13 clicks a second, 16 of 16 fights each. Hands that press the key or turn the wheel 10-70 ms after the click, on four
  hotbar layouts: 0 flags in 5,760 fights.

- **Turned to the middle** (2026-12-28), 3-14 ticks between the clicks, the look kept for the click or 4 ticks more: 16 of
  16 fights of a minute. Hands fitted to real players that aim at the block, 2,800 fights of 5 minutes: 0 flags.
- An aura that turns to the block for its clicks only is ScaffoldD's and ScaffoldI's as well (`docs/checks/scaffold.md`).
- A real Paper 1.21.11 server: `LiveModernPvpTest` (`docs/LIVE-TEST.md`).
- Simulator patterns `sim19-*anchor*` (`docs/SIMULATOR.md`), unit tests `AnchorAuraChecksTest`.

## Known false positives

None in the simulator up to 18 rolled clicks per second.

# AnchorAuraB

Code: `core/.../check/anchoraura/AnchorBaitChecks`, when the items are dealt in `core/.../check/BaitWindows`, the statistics in
`core/.../check/DelayDraws`, the items in `platform-spigot18/.../AnchorBait`, `HotbarBait` and `Lookalikes`. New: alerts and
`violations.log` only, nothing is punished (ban-vl 0).

AnchorAuraB fails a player whose anchors a module or a macro charges, however long and however unevenly it waits, and whoever
aims. 1.21.2+ clients on servers from 1.21.2 to 26.4, in survival and adventure.

## The bait

In an anchor fight (three anchors within 10 s) the glowstone of the hotbar is written to the client anew now and then, half
of the time as a **look-alike**: an item frame with glowstone's picture, name and stack size. On an anchor and on any side of
any block the client does the same with both: it swings and counts one down, and the packet of the click is the same. The
server's own inventory is never touched, so every click still charges the anchor.

A player sees glowstone either way and plays on. A module looks for the item, finds none and does nothing.

- A **window** opens when the client surely has the items (the transaction behind them was answered) and ends with the first
  click with glowstone, or without one 3 s after the anchor it was for.
- With real glowstone the client lights the anchor itself, with a look-alike the server's answer does. So the real items
  come back at that first click, in every window: up to it nothing tells the two apart, and nothing after it counts. A click
  on an anchor that is still dark to the client has the server write the inventory once more.
- Only with a median ping up to 300 ms. The evidence holds at any ping, since only the first click counts; with more, an
  anchor that stays dark for a round trip would be in the way of its player. At most half of the sampled anchors do.
- The rest is as with CrystalAuraB (`docs/checks/crystalaura.md`): dealt while the hand holds something else, a sample of 8
  windows, more only while something speaks for a module, a kit's items too, at least four in a stack, not with
  `watch-only`, not when the rule is off (`checks.KillAura.rules.AnchorAuraB.enabled: false`).

## The evidence

Both have to reach ln 1,000,000, the next report ln 10 more; the second confirms (`DelayDraws`, shared with AutoTotemC).

- **It knows the draw.** A hand cannot see which it has, so at every delay from the anchor to the glowstone it has the real
  one as often as not, whatever its habits are. Each window is a bet on the draw, placed by what the windows before it showed
  at such a delay, for four limits between "soon" and "late" at once (200, 400, 700 and 1,200 ms). Whatever a hand does, the
  mean of what those bets win is 1, so no assumption about hands is needed. A module always has the real one when it is soon;
  its player, who charges by hand once nothing happens, is late.
- **It goes by it.** A mod that counts items shows no glowstone while it is a look-alike, and its player may hesitate then.
  But a hand still charges as soon as ever at half of those anchors or more; a module at none. This one starts at ln 100,
  because few players would hesitate at half of their anchors.

## Results

`AnchorBaitSimulation`: 1.21.11, 10-minute fights, one way 5-50 ms, jitter 0-6 ms. All modules draw their delays anew for
each click; the numbers are for players who never charge an anchor by hand, and for those who do 30, 60 or 90 % of the time
once nothing happens.

| Who | Reported | Anchors until then (median) |
|---|---|---|
| Hands, 60-660 ms from anchor to glowstone, even or not, that forget up to 30 % of the anchors and charge others twice | 0 of 10,000, highest evidence 10.5 of 13.8 | |
| The hand places, the module charges and sets off, no delay | 100 / 100 / 100 / 100 % | 33-55 |
| ... 2-5 ticks | 100 / 100 / 100 / 100 % | 32-55 |
| ... 4-9 ticks | 100 / 100 / 95 / 89 % | 54-78 |
| ... 0-12 ticks | 100 / 100 / 96 / 86 % | 55-100 |
| Aura that does all of it, no delay | 100 / 100 / 100 / 100 % | 18-46 |
| ... 2-5 ticks | 100 / 100 / 100 / 100 % | 17-46 |
| ... 4-9 ticks | 100 / 100 / 97 / 93 % | 18-78 |
| ... 0-12 ticks | 100 / 100 / 95 / 89 % | 18-93 |

- **High ping:** 10, 100, 250 and 300 ms, with jitter up to 40 ms each way. Hands that charge after 70, 260 or 650 ms, half
  of them watching for the light, clicking again when the anchor stays dark and slower after that: 0 of 16,200 fights
  reported. Modules with a player who never helps: 20 of 20 in every row, after as many anchors as at a low ping; with one
  who helps 60 % of the time 17-20 of 20.
- **Mojang's own clients**, 1.21.3 to 26.4.1, read the plugin's packets and click with both items on every side of an anchor,
  obsidian, stone and a crafting table (`ClientOracleTest`, `docs/PHYSICS-ORACLE.md`). Nothing differs.
- A real Paper 1.21.11 server: `LiveModernPvpTest` (`docs/LIVE-TEST.md`).
- Unit tests `AnchorBaitChecksTest`, `DelayDrawsTest`, `AnchorBaitTest`, `LookalikesTest`.

## Known false positives

None known. What a player can notice, without a report: what CrystalAuraB's look-alikes show as well (the item's id with
advanced tooltips, a resource pack that picks textures by the item), and an anchor that lights up a round trip later.
A mod that finds the slot with glowstone by its item for the player is reported like a macro: it does that part of the work.
