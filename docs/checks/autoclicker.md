# AutoClicker: AutoClickerA, AutoClickerB, AutoClickerC, AutoClickerD, AutoClickerE, AutoClickerF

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

## AutoClickerD (even, fast clicking; 2026-11-16)

Of the last 100 click intervals (within series, as for B), the share that is exactly one tick is judged every 10 new
intervals. Above `margin` (0.83) the step fails: weight 1-2 (2 at a click in every tick), threshold 2.5, a passed
step removes 0.25. New check: log and alert only (`ban-vl` 0).

Why it separates: clicks are only seen per client tick, so a clicker running at 18-20 clicks/s puts one click in
nearly every tick. A hand that fast is not that even: jitter clicking tops out around 14-16 clicks/s (60-80 % one-tick
gaps), and a butterfly or drag click lands several clicks in one tick (0-tick gaps). AutoClickerA (22/s over 5 s)
misses these clickers because they stay at 16-19/s, and B needs enough 2-tick gaps to judge.

| Traces (all offline traces, 2026-11-16) | Most 1-tick gaps of 100 | AutoClickerD |
|--------|---------------------|--------------|
| Legit corpus (14 traces, alfa's incl. light autoclicker) | 80 (`legit-pvp-a-01`) | 0 |
| Human references (`velocity/(LEGITCPS)*`, `autoclicker-human/019`, `vel-legit*`) | 59 | 0 |
| Slinky jitter / butterfly 14 | 37-66 | 0 |
| Drip autoclicker (11 traces) | 79-99 | 9 fail, 7 confirmed (first confirmed after 6-8 s) |
| Vape autoclicker (7 traces) | 18-98 | Normal 001 and Extra 002 confirmed after 6-7 s; slower Extra settings pass |
| Vape KillAura 360 / angle 25 + AimAssist / AimAssist lag75 / through a player | 91-100 | confirmed after 9-18 s |
| alfa's other cheat traces (reach, backtrack, fakelag; same light clicker as the legit traces) | 80-82 | 0 |

**Stale intervals (2026-11-17).** B and D count click intervals, not time, so an autoclicker turned off kept its
intervals in the window until enough new clicks pushed them out: alfa turned a clicker off, clicked by hand and still
flagged. Now a pause of 3 s (60 ticks) clears both windows, and D only fails when the newest 10 intervals are as even
as the margin on their own (9 or 10 of 10 one tick). Cheat traces still fail (Drip 9/11, Vape Normal/Extra 002, Vape
KillAura traces; a few failures fewer each), legit 0. Trace: `legit-alfa-after-autoclicker-off`.

**Pauses and attacks (2026-12-06, external review).** The 3 s clear let a clicker that is only on in fights of fewer
than 100 clicks (D) or 300 (B) with 3 s+ breaks never be judged. Now a 3 s pause only clears E (its run of tight
judgements stays a run of continuous clicking) and makes D wait for 10 new intervals before it judges again (the newest
10 are then all after the pause); B and D keep their windows until a pause of 30 s (600 ticks). Every tick also counts
at least as many clicks as attacks (a 1.8.9 attack is always a click): a dig that is never finished or a `C08` before
every swing no longer hides the clicks from A-F. AutoClickerF judges every 50 fast windows of all sessions together, so
sessions shorter than 50 windows are judged too. Corpus 0 legit failures; tests `shortFightsWithPausesAreJudgedTogether`,
`attacksCountWhileADigNeverEnds`, `longTermJudgesSessionsShorterThanTheStep`.

Vape KillAura angle 25 with AimAssist hits inside the hitbox, so before AutoClickerD only 4 of 517 hits failed
(HitboxA, confirmed at 34 s); AutoClickerD confirms it at 10 s.

Simulated hand clicks (Gaussian intervals, 20,000 clicks): the most one-tick gaps in 100 reach 79-82 at 16
clicks/s and 86-89 at 17 clicks/s with 5-20 ms jitter. So in practice the check fails steady clicking at about 17
clicks/s or more without double clicks, for 100 clicks in a row (~6 s). **Known false-positive risk:** a human who
jitter-clicks at 17+ clicks/s for 6 s. No such legit trace exists yet; raise `margin` (0.90 = ~18/s) if one shows up.

## AutoClickerE (fast clicks without outlier gaps; 2026-11-22)

Other anticheats (Vulcan, Karhu, Intave, per their public descriptions) judge click intervals with shape statistics:
deviation, kurtosis, skewness, outliers, distinct values. On 1.8.9 a click is only seen per client tick, so at 10-20
clicks/s nearly every interval is 1 or 2 ticks and all those statistics reduce to the share of 2-tick gaps plus the
count of outliers. Measured on every trace (2026-11-22, `ClickDumpTest`): deviation, kurtosis, skewness, entropy,
predictability of the next gap and click/rotation coupling separate nothing below the rates A-D already cover. What
does separate is the outliers:

Every 10 intervals the last 100 (within series, as for B and D) are judged. With mean `m` ticks, an interval is an
outlier when it is neither `floor(m)` nor `floor(m) + 1` ticks (at 13 clicks/s: a double click in one tick, or a gap of
3+ ticks). A judgement is **tight** at 12.5+ clicks/s with at most `margin` (0) outliers. 5 tight judgements in a row
(140 intervals) fail, every further one too: weight 1, threshold 2.5 (confirmed at 7 in a row), a passed judgement
removes 0.5. A 3 s pause clears the window (B and D keep theirs up to 30 s). O(1) per interval (a histogram of the window). Log and alert only.

Why: a hand at 12.5+ clicks/s puts a double click or a longer pause in every ~100 clicks; a clicker that randomises a
few milliseconds around its delay never does.

| Traces | Most tight judgements in a row | AutoClickerE |
|--------|-------------------------------|--------------|
| Human references (Charli, delta002, `legit-player-*`, `velocity/*` legit) | 0 | 0 |
| `legit-highping-200ms-25min` / `legit-pvp-a-01` (light autoclicker) / `legit-npc-before-spawn-fix` | 4 / 1 / 1 | 0 |
| Slinky jitter 14 / jitter 14 ren | 8 / 15 | fail (both new: A-D 0) |
| Drip 007 / 011 | 8 / 17 | fail (new: D passes them) |
| Drip 001-006, 008-010, Vape Normal 001/005, Vape KillAura 360 | 10-67 | fail (also caught by B or D) |
| Vape Extra 002 (alfa's clicker), 003, 004, 006, 007; Slinky butterfly 14 | 0-3 | 0 |
| alfa's backtrack/fakelag Vape traces (same light clicker) | up to 8 | some fail |

Not caught: Vape Extra/Extra+ and Slinky butterfly add 3+ tick gaps (or several clicks per tick) on purpose; at tick
resolution they look like a hand. **Known false-positive risk:** a human clicking 12.5+/s for 7 s without one double
click or pause; the closest legit trace has 4 in a row. Raise `TIGHT_RUN` or `margin` (1) if one shows up.

## Investigated, not caught: Vape Extra/Extra+ and Slinky butterfly (2026-12-09)

The PR 268 regression run lists Vape Extra+ 003/004/006/007 and Slinky butterfly 14 with no flag (Slinky jitter 14
only E=4). Measured on every corpus, archive and project trace (`ClickDumpTest` plus a one-off swing-arrival dump):

| Signal | Vape Extra+ / Slinky butterfly | Legit (alfa's light clicker, Charli, delta002) | Separates? |
|---|---|---|---|
| Gap histogram and transitions (1, 2, 3+ ticks) | 004: 1->1 58 %, 2->1 74 % | `legit-pvp-a-01`: 70 % / 77 % at the same 12.9 CPS | no |
| Repeat excess at lag 1-4 (P(gap = gap L back) minus iid) | 003/004/007: -0.04 to +0.05 | alfa: -0.04 to +0.03; Charli L1 -0.20 | no (alfa's clicker is iid too) |
| Variance ratio of 5-40 gap sums | 0.2-2.9 | 0.6-5.0 | no |
| Swing arrival relative to the tick's flying | under 2 ms before it in 62-96 % | 67-100 % | no (clicks run in `runTick`) |
| Click within 10 ticks after an air click (1.8 miss penalty) | 98-100 % | 74-100 % | no (all clients drop the penalty) |
| Longest run of equal 3-tick gaps | butterfly 11 | up to 14 (Charli, 4-tick) / 7 | one trace only |

Vape Extra/Extra+ randomises each delay independently and adds 3-4 tick drops, so at tick resolution it is an iid
sequence like a hand. The legit corpus traces of alfa use a light autoclicker (the same Vape clicker as his
reach/backtrack traces, see AutoClickerF), so any check that catches Extra/Extra+ per session also flags those legit
traces. AutoClickerF judges it over many sessions. To go further this needs pure hand-click traces at 12-16 CPS from
several players, so alfa's traces can be relabelled, and more Slinky butterfly traces.

## Next

More human references from different people and click styles (especially fast jitter clicking at 15-18 clicks/s for AutoClickerD), and clicker traces from more clients.
`TraceReport` prints the click-interval histogram (0 = several clicks in one tick).

## AutoClickerF (long-term: near-tight windows over all sessions; 2026-11-23)

AutoClickerE needs 5 tight windows in a row. Clickers that randomise with a rare long gap (Vape Extra at ~15 clicks/s,
alfa's "light" clicker) break every run, but per session too little data separates them from a hand. Over many sessions
it does: every E window (100 intervals) at 12.5+ clicks/s counts as **fast**, and a fast window with at most 2 outliers
(intervals outside `floor(mean)` and `floor(mean) + 1`) is **near-tight**. Both counts go into the long-term profile
(`profiles.dat` version 4, 16 bytes more per player) at the end of each session and are loaded at join.

Once 600 fast windows are known (all sessions together; 60 non-overlapping windows, ~6,000 fast clicks, about 8 minutes
of fast clicking), every 50 new fast windows in a session judge the share: above `margin` (0.12) fails, weight 1-2
(2 at twice the margin), threshold 2.5, a passed judgement removes 0.5. It only judges in a session with fast clicking,
so a stored share never alerts on its own. O(1) per window, no allocation; the stored counts are two longs.

| Traces (Java replay, `AutoClickerChecks`) | Fast windows | Near-tight share |
|---|---|---|
| True hands at 12.5+ CPS (Charli `velocity/*`) | 51 | 2 % (0-3 % per trace) |
| delta002, hotel | 0 (never 12.5+ CPS) | - |
| alfa's "legit" traces with his light clicker (`legit-highping-200ms-25min`, `legit-pvp-a-01`, `legit-player-*`, ...) | 198 | 16 % (0-42 % per trace) |
| alfa's Vape clicker in fakelag/backtrack traces | 72-168 each | 8-32 % (pooled 27 %) |
| Vape Extra 002 / Slinky jitter 14 / Vape KillAura 360 | 50-59 | 41 % / 42 % / 61 % |
| Drip clickers (11), Vape Normal 001/005, Slinky jitter ren | 18-67 | 48-100 % (also caught by B/D/E) |
| Vape Extra 003, 004, 006 (more 3-4 tick gaps), reach/hitbox Vape traces | 1-41 | 0-16 % |

No single trace reaches 600 fast windows, so the corpus never judges it (0 legit failures); it fires only across
sessions on a live server. Not caught: Vape Extra settings with frequent 3-4 tick gaps (003/004/006), Slinky butterfly.

**Known false-positive risk.** Only Charli has hand traces at 12.5+ CPS (51 windows). A human jitter clicker who clicks
13+ CPS with almost no double clicks or pauses for many sessions is untested; raise `margin` if one shows up. alfa's
"legit" traces use a light autoclicker, so on a live server AutoClickerF would flag him after enough sessions: that is the
clicker it is meant to catch. Log and alert only (ban-vl 0).
