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
- Requires more testing.

## Known false positives

None in the simulator with a hand's own rhythm. A hand is assumed not to answer a crystal within 2 ticks.
