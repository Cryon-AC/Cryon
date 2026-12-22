# AnchorAuraA

Code: `core/.../check/anchoraura/AnchorAuraChecks`, the evidence in `core/.../check/Evidence`, the client's ticks in
`core/.../version/TickGrid`. New: alerts and `violations.log` only, nothing is punished (ban-vl 0).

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

One pool of evidence (`Evidence`) with two kinds; the stronger one counts, less ln 2. A report needs ln 1,000,000, the
next one ln 10 more; the second confirms.

- **Speed:** ticks from the first click to the third: +6.5 for 0, +4.6 for 1 (lag makes a 1 of a hand's 2 once in 100),
  +0.5 for 2, -2 for 3, -3.5 for 4, -5.2 for more. A hand that clicks 18 times a second gets 2 most of the time, a module
  every time.
- **Rhythm:** each anchor's two spans against the ones before. A hand whose clicks are off by 6 ms (one standard
  deviation, a drummer's) gets the same two spans at most 0.84 of the time. +0.14 for the same spans, -2.0 for others
  (0.98 against 0.85): about 100 nearly in a row.
- Judged are only spans whose ticks are certain and took no longer than their ticks do. The first click's tick has to
  be certain too: when packets come in one bunch, the ticks before it look like one, and the span too short.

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

- Simulator patterns `sim19-*anchor*` (`docs/SIMULATOR.md`), unit tests `AnchorAuraChecksTest`.
- **Real traces:** none yet, a modern server is needed. **Wanted:** legit anchor PvP on one, from the fastest player
  there is, and one with an anchor aura or macro.

## Known false positives

None in the simulator up to 18 rolled clicks per second. Not tested on real players yet.
