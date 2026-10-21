# AutoClicker: AutoClickerA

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

## Next

Rhythm checks (interval spread, skew/kurtosis, entropy, repeating patterns) need traces labelled human vs. clicker.
`TraceReport` prints the click-interval histogram (0 = several clicks in one tick).
