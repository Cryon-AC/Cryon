# AutoTotem: AutoTotemA, AutoTotemB, AutoTotemC

| Rule | Fails who | Catches |
|---|---|---|
| AutoTotemA | has a new totem in hand after a pop as no hand can, or puts one into the off hand with two clicks at once | modules without a delay of their own, or with a fixed one; every one that clicks |
| AutoTotemB | keeps putting a new totem over one that only looks like a totem | modules that read the off hand's item, however they wait |
| AutoTotemC | brings, after pop after pop, the one spare totem that is real among look-alikes | modules that look for the next totem by the item, whatever wakes them and however they wait |

# AutoTotemA

Code: `core/.../check/autototem/AutoTotemChecks`, the evidence in `core/.../check/Evidence`, the client's ticks in
`core/.../version/TickStream`. New: alerts and `violations.log` only, nothing is punished (ban-vl 0).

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
- A module can read the pop as it arrives and fill the hand before its client answers anything. So a refill counts from one
  fastest round trip after the pop was written, whatever was answered by then.

## The rule

The first such action after the pop counts, for the off hand and the main hand each. One pool of evidence (`Evidence`)
with two kinds for each hand and one for both (`core/.../check/PutDown`); the strongest one counts, less ln 5. A report needs ln 1,000,000, the next one ln 10 more;
the second confirms.

- **Speed:** +0.43 when it comes within 2 ticks and 140 ms of the pop's arrival. Eyes and hand need more than 150 ms from
  the picture, so for a hand that key was on its way already. A hand that expects every pop does that often, but it is
  too early or too late now and then: an action in the 10 ticks before the pop, or 3 ticks after it and later, takes 4.5
  off (0.996 against 0.65). When it is not certain which of two ticks saw the pop, neither counts.
- **Rhythm:** the ticks from pop to totem against those of the pops before. A hand's reaction spreads by 20 ms (one
  standard deviation) and more, so the same number comes back at most 0.75 of the time. +0.26 for the same number, -2.1
  for another (0.97 against 0.75). Always in the pop's tick or always in the next is no reaction but a guess, off by 40 ms
  and more: +0.66 and -2.8 (0.97 against 0.50), unless the key was already going before the pop.
- **Two clicks at once:** a totem from the inventory takes two clicks, on its slot and on the off hand's, and a mouse moves
  from one to the other in between. +3.9 when the second comes within 5 ms of the first, in the same tick and with no
  answer to one of our transactions between them (packets that the line held back arrive at once too); -3.5 otherwise
  (0.97 against 0.02). Every such move counts, after a pop or not. At less than ten frames a second a hand's two clicks can
  fall into one frame. Such a client answers two transactions at once as well, and then the clicks say nothing.
- **Own explosions are left out:** a pop within 75 ms after the player hit a crystal or set off an anchor. That one a hand
  knows, and the next totem is on its way with the click.
- Judged are only pops whose ticks are all certain, the one that saw it included. One whose ticks are not counts only
  when it was surely slow (5 ticks and more), as a hand's: else the slow ones, which take the most ticks, would be missing.

## The ticks of a client that leaves out idle ones

A 1.8 or 1.21.2+ client ends every tick with a packet. One of 1.9-1.21.1 sends nothing in a tick in which the player
neither moved nor turned, and a packet that comes 60 ms late looks like an idle tick and a packet in time. `TickStream`
tells AutoTotemA and AnchorAuraA which tick each packet belongs to (`HeldTicks`, `TickOdds`):

- Packets come late, never early, and in order. Ticks are due every 50 ms from the earliest packet of the last 3 s. So a
  movement packet ended the tick that was due when it arrived, or an earlier one if those after it need the ticks up to
  theirs. When that is the tick after the last one's, it is settled.
- Else a tick was idle, or everything since came more than a tick late. Each later packet makes one of them more likely,
  by how late packets come on this line and how often this player leaves a tick out. What the client had already answered
  when it sent a packet says when that was at the earliest.
- Until one of them is 49 times as likely as the rest, everything is held back, for 20 movement packets or 0.8 s at most.
  Then the tick counts as not certain.

Of five ticks in a row in which 5 % are idle, all were certain (and the count wrong), 40,000 ticks each; a player who
moves in every tick is counted exactly up to 40 ms:

| Packets late by, on average, each way | 1.5 ms | 10 ms | 20 ms | 40 ms |
|---|---|---|---|---|
| By the clock alone, as before | 0.98 (0.1 %) | 0.68 (2 %) | 0.14 (20 %) | 0.02 (60 %) |
| `TickStream` | 0.99 (0.1 %) | 0.88 (0.3 %) | 0.78 (0.5 %) | 0.67 (4 %) |

No allocation unless the check reports.

## Results

`TotemSimulation`, 1.11 to 26.4, 30-240 fps with hitches, ping 10-300 ms, jitter 0.5-15 ms.

- **Hands** that react to the pop, with slot key and swap key, with a slot key alone or with the mouse on a totem in the
  open inventory: medians of 150-230 ms, spread 15-70 ms, also while they change slots onto totems up to three times a
  second, 0 reports. A swap key held for seconds at a time or pressed four times a second all the time, one pressed 2-5
  times around every hit, and one that follows the player's own anchor by 40-200 ms: 0 reports. With jitter up to 40 ms.
- **The quickest hands**, against every check of a newer server (`QuickTotemHandsTest`): the inventory key, the mouse flicked
  onto a totem or still flying from the fight, the swap key or two clicks, and the inventory key again, with 20-90 ms from
  one to the next; one pop after another; up to 300 ms of ping with 40 ms of jitter and a line that holds packets back
  for up to 400 ms. 1.20.4 and 1.21.11, 11,100 fights of 10 minutes: 0 flags. AutoTotemB and C, the same hands: 0.
- **Slow clients:** 4-30 frames a second with a hang every second, and a mouse that needs 40 or 60 ms a bit for two clicks,
  2,400 fights of 10 minutes: 0 failures.
- A hand that keeps the inventory open with the mouse on a totem and answers every pop 150 ms after it, off by 20 ms (one
  standard deviation) and never more: 1 of 480 fights. Off by 25 ms, or around 170 ms: 0 of 1,920.
- A hand that expects every single pop, off by 55-70 ms (one standard deviation), 3,840 fights: 3 flags. Off by 40 ms: 144 of
  1,920 fights of 10 minutes. No hand is known to foresee an opponent's explosion that well 330 times in a row.
- **Modules**, 192 fights each, pops until the confirmed flag; AutoTotemB needs 2-8 on 1.21.2+:

| Delay after the pop | Caught | Median |
|---|---|---|
| none | 192/192 | 29 |
| 1 tick | 192/192 | 29 |
| 0-2 ticks, drawn anew | 192/192 | 48 |
| 2, 3, 5 or 10 ticks | 768/768 | 70 |
| any of these, with two clicks at once | 1,344/1,344 | 5 |
| none, the client's answers behind the tick | 48/48 | 32-35 |
| 0-2 ticks, drawn anew, the same | 48/48 | 49-55 |

- **Lines that jitter**, a 1.20.1 client, 8 fights of 10 minutes each, pops until the confirmed flag (median), for a player
  who moves and one who stands and leaves one tick in ten out:

| Delay, packets late by on average | 1.5 ms | 15 ms | 40 ms |
|---|---|---|---|
| none | 29, 35 | 29, 45 | 29, 52 |
| 1 tick | 29, 39 | 29, 44 | 29, 72 |
| 0-2 ticks, drawn anew | 62, 63 | 73, 95 | 249, 2 of 8 caught |

- An AutoTotem that clicks the totem over in an inventory it never opened is RefillA's, RefillB's or InventoryWalkC's on
  1.21.2+, whatever its delay (`docs/checks/refill.md`), after 1-5 pops; one that opens the inventory for a tick is
  RefillB's. Up to 1.21.1 it is InventoryWalkB's after 2 if it never closes the window, else RefillB's after 5-14.
- A real Paper 1.21.11 server: `LiveModernPvpTest` (`docs/LIVE-TEST.md`).
- Simulator patterns `sim19-*totem*` (`docs/SIMULATOR.md`), unit tests `AutoTotemChecksTest`.

## Known false positives

None from hands that react. A hand that foresees every pop to 40 ms looks the same, so the rule stays out of anything that
punishes until traces show whether anyone plays like that.

# AutoTotemB

Code: `core/.../check/autototem/TotemBaitChecks`, the statistics in `core/.../check/Surprises`, the items in
`platform-spigot18/.../TotemBait`. New: alerts and `violations.log` only, nothing is punished (ban-vl 0).

1.21.2+ clients on servers from 1.21.2 to 26.4, in survival and adventure.

## The bait

When a totem comes into the off hand, the server's packet is written with a **look-alike** instead 75 % of the time: a
recovery compass with the totem's picture, name, rarity and stack size. Neither item does anything when used. The server's
own inventory is never touched, so a deadly hit still pops the real totem, and the animation is the same.

A player sees a totem either way. A module that asks for the item finds none and puts in another.

- A **refill** is the swap key with a totem in the main hand, or a click that puts something into the off hand.
- The look-alike after a pop costs nothing: the item changes there anyway. It proves nothing either; it only says **whom to
  ask**. Once one was replaced the real totem is put back.
- Then the player is **asked**: while the off hand shows a real totem and nothing else happens, a look-alike is written over
  it, at a moment drawn uniformly from 20 ticks. It dips once, as an item does. A module answers within its delay. An answer,
  or 21 ticks without one, puts the real totem back, and the next moment is drawn.
- It asks until one is left alone or it is certain, 80 times at most. Whoever had no answer is asked again only after 1, 3
  and 7 more replaced look-alikes.
- **Staff can ask at once:** `/cryon probe <player> totem` deals 16 look-alikes, in a fight or not, and says how many were
  replaced and after how many ticks. The player needs a totem in the off hand and another in the hotbar, keeps the real one
  all along and sees nothing but an item that dips. A module with a fixed delay is certain after it; one that waits for a pop
  shows with [pops only that player sees](#pops-staff-can-show-a-player).
- A click in a window restarts the wait, and nothing is written for 10 server ticks: a client moves a click's items itself,
  and one of ours could stay on the screen in a slot the server has empty. If one was on its way during the click, the server
  writes the whole inventory once more.
- A totem of a kit gets a look-alike with the same name, lore, enchantments and data. One with something that decides what a
  use does (a cooldown, food) is left as it is: `CopiedComponents` has the list. Not in creative or spectator mode, not with `watch-only`, not when the rule is off (`checks.AutoItem.rules.AutoTotemB.enabled: false`).

## The evidence

Both have to reach ln 1,000,000, the next report ln 10 more; the second confirms.

- **It answers.** What a hand does cannot depend on a moment it knows nothing of. However it plays, its next refill comes in
  a given tick after the deal one time in 20 at most, for the tick of the deal is drawn from 20. The ticks a module takes are
  learned from its answers so far, before the next one is looked at (a totem that comes before the client's answer, but when
  it can know of the look-alike, is one of its first tick): the same tick again is up to 19 times as likely for it.
  Nothing is assumed about hands, only that they cannot see it: on average one needs a million deals to be reported once.
- **No player who is told answers like that.** Some mods warn their player while the off hand holds no totem, by the item.
  That player sees it too, but as a hand does: never within 2 ticks and 140 ms, never in the same tick nearly every time, and
  in a fight not within 14 ticks more than 75 % of the time. This one starts at ln 100, because few players have such a mod.

A module with a fixed delay is certain after about 8 questions, 15 seconds after the first pop.

## Results

`TotemBaitSimulation`: 1.21.11, 10-minute fights with a pop every 2-20 s, one way 5-150 ms, jitter 0-6 ms. Pops and time
until the confirmed report, median.

| Who | Reported | Pops | Time |
|---|---|---|---|
| Hands that refill after the pop, often once more, always once more, or press the key several times around every pop | 0 of 6,000 | | |
| Hands that a mod warns, and that heed 50 or 70 % of the warnings in time | 0 of 6,000 | | |
| ... 80 % | 1 of 3,000 | | |
| Modules, 0 or 1 tick | 1,000 of 1,000 each | 2 | 14 s |
| 0-2 random ticks | 1,000 of 1,000 | 2 | 22 s |
| 3, 5 or 8 ticks | 1,000 of 1,000 each | 3-4 | 31-38 s |
| 1-3 random ticks | 1,000 of 1,000 | 4 | 40 s |
| 2-4, 3-6, 2-8 or 4-12 random ticks | 1,000 of 1,000 each | 7-8 | 70-87 s |
| A module that clicks | 1,000 of 1,000 | 9 | |
| 8-20 random ticks | AutoTotemC's | | |

- **Mojang's own clients**, 1.21.3 to 26.4.1, read the plugin's packets (`ClientOracleTest`, `docs/PHYSICS-ORACLE.md`): the
  look-alike has the class, picture, name, tooltip, rarity and size of a totem, and every other component but the one that
  saves its holder.
- A real Paper 1.21.11 server: `LiveModernPvpTest` (`docs/LIVE-TEST.md`).
- Unit tests `TotemBaitChecksTest`, `SurprisesTest`, `TotemBaitTest`.

## Known false positives

- A player with a mod that warns by the item and who heeds nearly every warning (90 % and more) within 0.7 s.
- The item's id shows in the inventory with advanced tooltips (F3+H), and a resource pack that picks textures by the item
  instead of its model can show a compass for a moment. Neither makes a report.

# AutoTotemC

Code: `core/.../check/autototem/SpareTotemChecks`, when the items are dealt in `core/.../check/BaitWindows`, the statistics in
`core/.../check/DelayDraws`, the items in `platform-spigot18/.../SpareTotems`, `ItemBait` and `Lookalikes`. New: alerts and
`violations.log` only, nothing is punished (ban-vl 0).

AutoTotemB only sees a module that looks at what the off hand holds. Many do not: they wake at the pop itself, at an off hand
that is empty, or at low health. But every one of them has to find the next totem, and it looks for the item.

1.21.2+ clients on servers from 1.21.2 to 26.4, in survival and adventure.

## The bait

After a pop the server's spare totems, in the hotbar and the main inventory, are written to the client anew before the next
one, **all but one as look-alikes** (the recovery compass of AutoTotemB). Which one is real is drawn anew each time: every
slot of the hotbar is as likely as the main inventory together. A single spare totem is real half of the time. The off hand's
totem is not touched. The server's inventory has the real ones all along, so the swap key brings a real totem in any case and
it pops as always.

A player sees totems everywhere and brings the one that is at hand. A module takes the real one, wherever it is, or finds
none and does nothing.

- A **window** is one pop: from the moment the client surely saw it (the transaction behind it was answered) to the first
  totem it reaches for, by the swap key with a totem in hand, a slot key onto one, or a click in a window; without any
  after 3 s it did not. What was on its way before the client can have known of the pop does not count.
- Nothing shows: the slots change while the hand holds something else, unless it holds a totem for 6 s, and without the
  animation of a new item.
- What the server writes there meanwhile (a totem picked up, one that a swap brings back) is rewritten to match.
- While AutoTotemB asks, the spare totems are real: its modules have to find them.
- The rest is as with the other look-alikes (`docs/checks/crystalaura.md`): a sample of 8 pops, more only while something
  speaks for a module, a kit's totems too, nothing written for 10 server ticks after a click, not with `watch-only`, not when
  the rule is off (`checks.AutoItem.rules.AutoTotemC.enabled: false`).

## The evidence

Both have to reach ln 1,000,000, the next report ln 10 more; the second confirms (`DelayDraws`, shared with AnchorAuraB).

- **It knows the draw.** The totem a hand takes is the real one as often as the draw makes that slot the real one, whatever its
  habits are: one time in four with three totems in the hotbar and more behind them. Each pop is a bet on the draw, placed by
  what the pops before it showed, for four limits between "soon" and "late" (200, 400, 700 and 1,200 ms). For a hand the mean
  of what they win is 1.
- **It goes by it.** A mod that counts totems by the item shows one, or with a single spare totem none. Its player may hesitate
  then, but a hand still brings one as soon as ever at half of those pops or more; a module at none. This one starts at ln 100,
  because few players would hesitate at half of their pops.

## Results

`TotemBaitSimulation`: 1.21.11, 20-minute fights with a pop every 2-20 s, one way 5-150 ms, jitter 0-6 ms. Modules that wake
at the pop or at the empty off hand, with 0, 1-3, 3-6, 4-12 and 8-20 random ticks.

| Who | Reported | Pops until then (median) |
|---|---|---|
| Hands that refill 170, 260, 450 or 900 ms after the pop, often once more, or press the key several times around every pop, with one to four totems in the hotbar and none to many behind them | 0 of 1,200, highest evidence 11.7 of 13.8 | |
| Hands with a counter, who wait a second longer at 30 or 50 % of the pops at which it shows none | 0 of 200 | |
| ... at 70 % | 2 of 100 | |
| Modules, three totems in the hotbar, or two and the main inventory as well | all | 13-16 |
| Two in the hotbar and more behind them, where the module does not look | all | 21 |
| One in the hotbar and more behind it, where the module does not look | all | 33 |
| A single spare totem | all | 42 |
| Modules whose player brings one by hand after each pop they let go by | all | 22 |

- **Mojang's own clients**, 1.21.3 to 26.4.1, read the look-alike out of the plugin's packets (`ClientOracleTest`,
  `docs/PHYSICS-ORACLE.md`): the same class, picture, name, tooltip, rarity and size.
- A real Paper 1.21.11 server: `LiveModernPvpTest` (`docs/LIVE-TEST.md`).
- Unit tests `SpareTotemChecksTest`, `DelayDrawsTest`, `SpareTotemsTest`.

## Known false positives

A player with a single spare totem whose mod counts totems by the item, and who waits at nearly every pop at which it shows
none. What a player can notice without a report: such a counter jumps, and the item's id shows with advanced tooltips (F3+H).

# Pops staff can show a player

`/cryon probe <player> totem pop` is no check, but a test staff asks for, on every modern server and for every client with an
off hand (1.11+). `/cryon probe <player> totem` does the same for clients that cannot be given look-alikes (before 1.21.2).

The player's client is told of 5 totem pops that did not happen: the animation, and an empty off hand. They come 3-7 seconds
apart, at moments drawn by lot, and never right after the player used the off hand or with a totem in the main hand, which
would pop first. The server's inventory is never touched, so a deadly hit still pops the real totem. When the player has put a
new one there, or after 2 seconds, its client gets the server's inventory again. The player sees the pops, as in a fight.

- **Certain:** 4 of 5 answers within 2 ticks and 140 ms of the client having the pop. A hand needs over 150 ms from the
  picture, and it cannot foresee these pops.
- Otherwise staff reads how many ticks each answer took. That proves nothing by itself: a module can wait as long as a hand.
  AutoTotemA and C count these pops as well, since the client cannot tell them apart.

| Simulator (5-150 ms one way, 0-10 ms jitter) | Certain |
|---|---|
| Hands from 150 ms +/- 20 to 220 ms +/- 40, by the keys and in the open inventory | 0 of 80,000 |
| Module, 0-2 ticks after the pop or the empty off hand | 100 % |
| Module, 0-3 random ticks | 62 % |
| Module, 3 ticks and more | none; staff sees the ticks |
