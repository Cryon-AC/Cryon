# AutoClicker: AutoClickerA, AutoClickerB, AutoClickerC

Code: `core/.../check/autoclicker/AutoClickerChecks`; clicks are counted in `PlayerContext.clicksThisTick()`.

## What counts as a click

A 1.8.9 client sends one `C0A` swing per left click (`clickMouse`), also when it misses. Swings that are not clicks:

| Swing | Excluded by |
|-------|-------------|
| Holding the button on a block: one swing per tick while breaking, through the 5-tick `blockHitDelay` after a break, and per tick when instant-breaking (a new `C07 START` each tick) | any `C07` in the last 6 client ticks, or a dig still running (START without ABORT/FINISH) |
| A successful block placement swings right after its `C08` | the first swing after a `C08` with a block face (not 255) in the same tick |

Clicks are counted per client tick (flying packet), not per arrival time, so ping, packet bursts and freezes never
change the rate. Teleport answers are not ticks.

## AutoClickerA

Every 20 ticks the clicks of the last 100 ticks (5 s of client time) are averaged. A rate above `margin` clicks per
second (default 22) fails that second: weight 1, up to 2 at 5 clicks/s over the cap; a passed second removes `decay`
(0.25). A short burst (a double click, a few seconds of jitter clicking) averages out.

This is a rate cap, not proof of a program: drag clicking can pass 22 clicks/s by hand, so the cap is a server
policy. Raise `margin` if drag clicking is allowed.

## Corpus (2026-10-21)

| Traces | Highest 5 s average |
|--------|---------------------|
| Legit (8 traces, incl. light autoclicker use) | 18.6 |
| Vape KillAura, two targets (two swings per attack tick) | 24.8-26.8 (fails) |
| `reach-vape-3.25-lag75` (alfa) | 23.0 (fails 3 s) |

The highest 1 s count in a legit trace is 25, which is why the cap is averaged over 5 s.

## AutoClickerB (rhythm)

Click intervals are counted in client ticks (0 = a second click in the same tick, a gap over 20 ticks ends a series).
Over the last 300 intervals, every 20 new intervals:

- `p` = share of 2-tick gaps among the 1- and 2-tick gaps,
- `q` = how often a 2-tick gap is followed by another 2-tick gap (among 2-tick gaps followed by a 1- or 2-tick gap),
- `ratio = q / p`; at least 40 such pairs are needed.

A human's gaps are close to independent: `ratio` is 0.2-1.0. Vape's Normal randomisation spaces clicks so that a slow
gap is never followed by another slow gap (`ratio` ≈ 0.04). `ratio` ≤ `margin` (0.10) fails that step: weight 1,
threshold 2.5, a passed step removes 0.5.

Clicking almost only 1-tick gaps (~19-20 clicks/s) gives too few 2-tick gaps to judge; a clicker that randomises
like a human (Vape Extra/Extra+, most Drip modes) passes. Other anticheats mostly use a CPS cap plus a "too even"
standard deviation, which flags jitter and butterfly clickers; this check uses only the order of gaps.

### Corpus (2026-10-22)

| Traces | Lowest ratio | Fails/flags |
|--------|--------------|-------------|
| hotel, 8 traces (fast human reference) | 0.43 | 0 |
| delta002, 3 traces | 1.01 | 0 |
| Charli, 3 traces | 0.21 | 0 |
| All corpus legit traces (alfa, incl. light autoclicker) | 0.13 | 0 |
| Vape Normal (`autoclicker-vape/005`) | 0.04 | 6/4 |
| Vape Normal (`autoclicker-vape/001`, ~19 clicks/s) | not judged | 0 |
| Vape Extra/Extra+ (002-004, 006, 007) | 0.15-1.02 | 0 |
| Drip (11 traces) | 0.06 (011), others ≥ 0.40 | 6/4 on 011 only |

## AutoClickerC (short bursts)

Players often switch a clicker or KillAura on for only a second or two (a last hit). Every tick, the clicks of the
last 10 ticks are counted; an attack packet without a swing counts too (the larger of swings and attacks per tick).
Above `margin` (40 clicks/s, i.e. more than 20 clicks in 10 ticks) the tick fails at once, at most every 5 ticks, with
weight 1-2 (2 at twice the margin), threshold 2.5. At 100 clicks/s the first alert comes after 5 ticks (0.25 s) and
the confirmed flag after 10 ticks (0.5 s); at 50 clicks/s after 9 and 14 ticks.

Counting per client tick keeps a client freeze from bunching clicks: clicks buffered during a freeze land in one tick,
but the 10-tick window still covers the same half second of client time.

| Traces | Most clicks in 10 ticks |
|--------|-------------------------|
| Human references (hotel, delta002, Charli) | 12 |
| Legit corpus (alfa, incl. light autoclicker) | 16 |
| Vape KillAura, two targets | 16 |

Hand drag clicking can pass 40 clicks/s for a moment; raise `margin` if drag clicking is allowed.

## Next

More human references from different people and click styles, and clicker traces from more clients.
`TraceReport` prints the click-interval histogram (0 = several clicks in one tick).
