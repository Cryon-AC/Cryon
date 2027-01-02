# CrystalAura: CrystalAuraA, CrystalAuraB

| Rule | Fails who | Catches |
|---|---|---|
| CrystalAuraA | places, hits or aims at end crystals as no hand can | auras and triggerbots without a delay of their own, with a fixed one, or that turn to an exact point |
| CrystalAuraB | uses its end crystals only when they are real, not when they only look like it | modules that read the item, however they wait and whoever aims |

# CrystalAuraA

Code: `core/.../check/crystalaura/` (`CrystalAuraChecks`; the timing in `SightTest`, the aim in `check/ExactAim`, which click
belongs to which crystal in `TickClicks`, the pace in `HitPace`), the evidence in `core/.../check/Evidence`, the client's ticks in
`core/.../version/TickGrid`. New: alerts and `violations.log` only, nothing is punished (ban-vl 0).

CrystalAuraA fails a player who places, hits or aims at end crystals as no hand can: CrystalAura / AutoCrystal, crystal
triggerbots. One check with one pool of evidence, whatever the module's delays are.

Only 1.9+ clients on a modern server: a 1.8 client has no end crystal item, and on a 1.8.8 server crystals stand in the
End only. The rules a crystal aura breaks in one packet or one tick have their own checks (BadPacketsC, KillAuraG,
InteractB/F, PacketOrderA, Reach and Hitbox: `docs/research/modern-clients.md`, section 5). This one looks at what is left
when a module keeps every one of them.

## Aim

A crystal never moves, so its base, centre and top are known exactly, and a module turns to one of them. Each hit on
another crystal than the last one, or from another side, is compared:

| The look goes past a point by, on the worse axis | A module's share | A hand's share, assumed | A hand's in the simulator |
|---|---|---|---|
| 0.005° or less | 0.3 | 0.0005 | 0.000002 |
| 0.1° or less (a module that rounds to mouse steps) | 0.2 | 0.02 | 0.0017 |
| more | 0.5 | 0.98 | 0.998 |

The logarithms of module to hand are added up. Three exact hits are enough for a report. A hand that keeps still on one
spot counts once.

From 2026-12-28 the click that places a crystal is compared too, with the middle of the obsidian, of the face it clicks and
of the cell above. A click after its tick's movement packet looks from one tick further on, so both eyes are tried.

## Timing

The player clicks (tick `P`), the server places or breaks a crystal, and the client sees it in tick `V`. How long that
takes is up to the network and the server's tick, not to the player. A hand needs at least 3 ticks (100-150 ms) to
answer to what it sees, so a click before that was already on its way: a fast fighter clicks in the rhythm of his own
hand and does not wait for the crystal. For him it makes no difference whether the crystal came after 2 ticks or after
3. A module clicks when the crystal comes, plus its delay, so its click moves with it.

So every crystal that took another number of ticks than its neighbours is compared with them (up to 16, at most 400
ticks back): did its click come later when it came later, and sooner when it came sooner? For a hand the click's place
in that group is a matter of chance, whatever the rhythm, the spread, the ping or the frame rate. That gives a value
with a mean of at most 1 for every hand (an e-value). Nothing is assumed about how fast a hand clicks. Hits after a
crystal that appeared and places after one that is gone are judged each and both together.

- The sight is exact: a crystal's spawn or removal lies between two transactions, and the tick is counted only when the
  transactions answered before two ticks in a row leave one tick for it.
- 1.9-1.21.1 clients leave out idle ticks. `TickGrid` counts them by the clock: ticks are due every 50 ms from the
  earliest of the last 20 packets. After an uplink stall or a packet before its tick, the ticks before are not certain
  and their crystals are left out.
- A frame that stalls puts more clicks and more packets into one tick. A neighbour only counts when the ticks that
  decide ended no later in the episode with the earlier sight (5 ms), and what is left of that is taken off every value
  (ln 1.15).
- With several crystals at once, a click counts for the crystal its look hits. A click that no look of its tick explains
  is ignored.

## Pace

Many modules also wait at least so many ticks from one hit to the next. When the next crystal is there by then, the hit
comes in exactly that tick, whatever the module saw and when. `HitPace` takes the ticks between the last two hits (7 to
24) as the pace, and asks the next times: is the hit in the tick that is due?

- A tick is judged only when a crystal was under the crosshair, on the looks before and after it, and the client had had
  it for 2 ticks. That does not depend on what the player does, so a hand that waits or misses is judged as well.
- A hand is taken to meet the tick 0.85 of the time, a module 0.98. A hit that was due and came in another tick takes
  back what 14 good ones gave. In the simulator a hand that clicks to a beat which never drifts, off by 12 ms, meets it
  0.89 of the time at most (not enough to gain from it), every other hand less than 0.8.

## Evidence

Each of the five kinds (hits, places, both, aim, pace) is a sum that never falls below 0 (CUSUM). The strongest one
counts, less ln 5 because there are five to choose from. A report needs ln 1,000,000, the next one ln 10 more; the second
confirms (weight 2, threshold 3).

No allocation per tick or click; one instance is about 8 KB, only for the clients it judges. In a crystal fight it adds
0.1-0.5 µs per client tick to the 3.5-5.2 µs the core takes without any check.

## Results

`CrystalSimulation` plays both sides: hands that click in a rhythm, spam, hold the button, track the crystal or react to
it, 20-240 fps with frame drops at explosions, ping swings, a proxy, 1.9 to 1.21.11; and modules with a delay in ticks
from the sight.

- **Hands:** 0 reports in 1,440 fights of 5 minutes (460,000 hits). Highest evidence 7.8 of 13.8.
- **Modules**, 48 fights of 10 minutes each, time to the confirmed flag:

| Module | Caught | Median |
|---|---|---|
| turns to the crystal, no delay | 48/48 | 1 s |
| turns to the crystal, 0-2, 1-3 or 4-12 ticks, drawn anew | 48/48 | 1 s |
| the same, turns by whole mouse steps of 0.05-0.2° | 48/48 | 2 s |
| the hand aims, the module places and hits, no delay | 48/48 | 88 s |
| the same, 0-1 ticks, drawn anew | 47/48 | 134 s |
| the hand aims and places, the module hits, no delay | 47/48 | 160 s |

- **Modules with a pace**, the hand aims and places, the module hits at most every so many ticks (24 fights of 10 minutes
  each):

| Ticks from hit to hit | Caught by the timing alone | With the pace |
|---|---|---|
| 8 | 7-9/24 | 17-19/24 |
| 10 | 4-5/24 | 21-22/24 |
| 14 | 0/24 | 18-20/24 |

- **Hands and the pace:** highest evidence 5.2 of 15.4, also to a beat that never drifts, off by 12 ms or more. Only the
  same beat off by 8 ms is reported (7 of 144 fights); a trained drummer is off by about 12 ms.
- An aura that turns to the block or the crystal for its clicks only is ScaffoldD's, ScaffoldI's and KillAuraG's as well.
- `CrystalPvpTest`: 1,050 fights of 3 minutes on 7 releases against every check at once: 0 flags from this check,
  AnchorAuraA, AutoTotemA, ScaffoldD and I, BadPacketsC, K and U, RefillA and B or InventoryWalkC.
- A real Paper 1.21.11 server: `LiveModernPvpTest` (`docs/LIVE-TEST.md`).
- Simulator patterns `sim19-*crystal*` (`docs/SIMULATOR.md`), unit tests `CrystalAuraChecksTest`.

## Known false positives

None in the simulator with a hand's own rhythm. A hand is assumed not to answer a crystal within 2 ticks.

# CrystalAuraB

Code: `core/.../check/crystalaura/CrystalBaitChecks`, when the items are dealt in `core/.../check/BaitWindows`, the statistics in
`core/.../check/CrystalDraws`, the items in `platform-spigot18/.../CrystalBait`, `HotbarBait` and `Lookalikes`.
New: alerts and `violations.log` only, nothing is punished (ban-vl 0).

1.21.2+ clients on servers from 1.21.2 to 26.4, in survival and adventure.

## The bait

In a crystal fight (four crystals within 10 s) the end crystals of the hotbar and the off hand are written to the client
anew now and then, half of the time as **look-alikes**: armor stands with an end crystal's picture, name, glint and stack
size. On obsidian and bedrock the client does the same with both: it swings, counts one down, or does neither when something is in the way.
The packet of the click is the same as well. The server's own inventory is never touched, so every click still places a
crystal.

A player sees end crystals either way and plays on. A module looks for the item, finds none and stops.

- A **window** opens when the client surely has the items (the transaction behind them was answered). It ends with the
  first crystal placed and up to a second for the hit, or without one after 5 s, or when the hand that held them for 8 ticks
  holds something else.
- New items come while the hand holds something else, because an item dips when it changes. Only a hand that never lets go
  of its crystals for 6 s gets them there. Those of the off hand never leave it, so they wait for the 6 s each time.
- A fight's sample is 8 windows. More follow only while something speaks for a module, at most 250; then the server's own
  crystals come back for at least 5 minutes.
- What the server itself writes there meanwhile (the count after each crystal) is written to match. A click beside the
  obsidian, where only an armor stand is used up, gets its slot written again.
- A window that opens or a click in one ends it: the server's own items come back, 10 server ticks after a click. If some
  of ours were on their way during the click, the server writes the whole inventory once more.
- At least four crystals in a stack, with a name and data of their own or not (`docs/checks/autototem.md`). Not in creative or spectator mode, not with
  `watch-only`, not when the rule is off (`checks.KillAura.rules.CrystalAuraB.enabled: false`).

## The evidence

What a hand does cannot depend on something it cannot see. So nothing is assumed about hands: the draw is ours, and
whatever their habits are, their windows with a crystal hold look-alikes as often as they are drawn. Two sums
(`Evidence`), the stronger one counts:

- **Places:** is a crystal placed in the window at all? A module places in the real ones only.
- **Hits:** is one hit within a second after the first place, whoever placed it? A player who holds the use button places
  with look-alikes too, and the module that hits for them stops.

A report needs ln 1,000,000, the next one ln 10 more; the second confirms. That takes about 25-30 windows.

## Results

`CrystalBaitSimulation`: 1.21.11, 10-minute fights, one way 5-150 ms, jitter 0-6 ms. All modules draw their delays anew for
each click.

| Who | Reported | Median |
|---|---|---|
| Hands: right and left in turn, use button held, never letting go of the crystals, with a mod that takes the use delay away or shows a crystal at once | 0 of 10,000, highest evidence 9.2 of 13.8 | |
| Module that places and hits while the hand holds crystals, 0-2 ticks | 80 of 80 | 102 s |
| ... 3-6 ticks | 79 of 80 | 110 s |
| ... 5-12 ticks | 80 of 80 | 157 s |
| The same with the use button held, 0-2 / 3-6 / 5-12 ticks | 80 / 80 / 76 of 80 | 104 / 126 / 200 s |
| Aura that takes the crystals from the hotbar itself, 0-2 / 3-6 / 5-12 ticks | 80 / 80 / 80 of 80 | 114 / 118 / 134 s |
| Crystals in the off hand: hands | 0 of 2,000 | |
| ... module with the use button held, 0-2 / 3-6 / 5-12 ticks | 80 / 71 / 43 of 80 | |
| ... module that places and hits while it holds crystals | 80 / 79 / 67 of 80 | |
| ... aura | 80 / 75 / 74 of 80 | |

- **Mojang's own clients**, 1.21.3 to 26.4.1, read the plugin's packets and click with both items, in either hand, on obsidian and bedrock:
  free, with a crystal on it, somebody on it or a block above (`ClientOracleTest`, `docs/PHYSICS-ORACLE.md`). Nothing differs.
- A real Paper 1.21.11 server: `LiveModernPvpTest` (`docs/LIVE-TEST.md`).
- Unit tests `CrystalBaitChecksTest`, `CrystalBaitTest`, `LookalikesTest`.

## Known false positives

None known. What a player can notice, without a report: the item's id with advanced tooltips (F3+H), a resource pack that
picks textures by the item instead of its model, a mod that counts the end crystals in the inventory, and a swing at a click
beside the obsidian.
