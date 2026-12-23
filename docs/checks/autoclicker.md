# AutoClicker: AutoClickerA, AutoClickerB, AutoClickerC, AutoClickerD, AutoClickerE, AutoClickerG, AutoClickerH, AutoClickerI, AutoClickerJ

Some checks named in the measurements below are gone since 2026-12-22: [removed.md](removed.md).

Code: `core/.../check/autoclicker/AutoClickerChecks`; clicks are counted in `PlayerContext.leftClicksThisTick()`
(`LeftClicks`).

## What counts as a click

A 1.8.9 client sends one `C0A` swing per left click (`clickMouse`), also when it misses. Two other things swing:

- **A placed block**: the first swing after a `C08` with a block face (not 255) in the same tick.
- **The button held on a block** (`sendClickBlockToController`), the last thing of a tick (`runTick`) and at most one
  swing in it.

So of a tick's swings all but the last are clicks, and `LeftClicks` decides the last one by the client's own state:

| At the end of the tick | The last swing is |
|---|---|
| A `C07` ABORT was the tick's last dig packet: the button is up, or the click hit something else | a click |
| Swings after the tick's START or FINISH | the held button (a START's own swing comes before it) |
| An attack in the tick: the crosshair is on an entity | a click |
| A dig runs (START without ABORT or FINISH, no attack since) | the held button |
| Up to 5 swings after a FINISH or a START in creative (`blockHitDelay`, counted down only while the button is held on a block) | the held button |
| The button held after an ABORT: back on the block `onPlayerDamageBlock` digs on without a new START (from 1.14 also when a broken block comes back): a swing per tick with the look on the last started block, until a START, the FINISH or two swings in one tick. An attack or a miss in between does not end it (#323): the button held on after a hit digs on once the opponent is out of the crosshair (`ResumedDig`) | the held button |
| Anything else, also right after a release (`C07` 5) | a click |

From 1.15 a drop (Q) swings right after its `C07`; that swing is left out too. A swing that may be the held button's is
never counted, so digging cannot look like clicking; a click may be missed in the 5 swings after a broken block and
while a dig seems to run.

Until 2026-12-22 every swing in the 6 ticks after any `C07` was left out, also after a sword block let go or a click on
the ground (START, ABORT). A clicker that hit the ground with every fourth click had 2 of its 700 clicks counted, one
that let go of a sword block before every fifth click 1 of 700 (tests `clicksOnTheGroundAreJudged`,
`clicksRightAfterAReleaseAreJudged`). `PlayerContext.clicksThisTick()` still counts that way for the other checks that
use it, for AutoClickerI's runs (a click in every tick at a block is what a held button looks like) and for every
AutoClicker check on a modern server, which only infers when a dig ends ("Modern servers" below).

A START that breaks at once (hardness 0: grass, flowers, torches; any block in creative) leaves `isHittingBlock` as it
was, and no ABORT follows. A 1.7 client digs the block ViaRewind shows it (slime is glass there). Left open: instamine
of a block with hardness (Efficiency, Haste) still counts as a running dig until the next ABORT, FINISH or attack, since
effects, water and ground can make the same dig slow (`DigClickTest`).

Clicks are counted per client tick (flying packet), not per arrival time, so ping, packet bursts and freezes never
change the rate. Teleport answers are not ticks.

1.9+ clients (ViaVersion, from 2026-12-21): the swing after an attack is the click, and the swing after a successful
item use (`C08` face 255) is not one. 1.9-1.21.1 send no flying packet in an idle tick, so a span may hold skipped
ticks: its clicks are spread over them for A and C, and B, D, E/G, H, I and J judge only intervals of known length
(`docs/CLIENT-1.9.md`, "KillAura and AutoClicker"). Their held button swings once in each skipped tick, so a span of
theirs counts no click while a dig runs or in the 6 spans after one.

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

**Every tick, 3 s, and only while it lasts (2026-12-19).** the owner: a blatant 25 CPS clicker toggled off after a few
seconds alerted only after the switch, on his own clicking. A needed 4+ s of 25 CPS before the 5 s average passed 22,
judged it at the next whole second and confirmed it a second later, so a clicker used for 3-5 s was flagged after it
was off or not at all. Now A is evaluated every tick over the last 5 s and the last 3 s (60 ticks), fails at most every
10 ticks, and only while the last second is above `margin` too; a pass still counts every 20 ticks. The highest 3 s
average in a legit trace is 21.3 (`legit-highping-200ms-25min`, the next 18.0), so the cap stays 22 with 0 legit
failures. Synthetic 25 CPS after 10 CPS by hand: confirmed 2.9 s into the clicker (a 3 s burst is confirmed on its last
tick), and no flag after the switch except the judgement of the switch tick itself (before: confirmed 5-6 s in, i.e.
after a 3-5 s burst). Simulator: more A flags on Vape KillAura/Reach traces (`hitbox-vape-lag75` 0 → 3), none on legit.
The other window checks (B, E, H) can fail for up to ~1.5 s after a switch to even clicking by hand at 13+ CPS: those
judgements are mostly of the clicker's intervals.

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
Above `margin` (34 clicks/s, i.e. more than 17 clicks in 10 ticks) the tick fails at once, at most every 5 ticks, with
weight 1-2 (2 at twice the margin), threshold 2.5. At 100 clicks/s the first alert comes after 3 ticks (0.15 s) and
the confirmed flag after 8 ticks (0.4 s); at 50 clicks/s after 7 and 12 ticks, at 36 after 10 and 20.

Counting per client tick keeps a client freeze from bunching clicks: clicks buffered during a freeze land in one tick,
but the 10-tick window still covers the same half second of client time.

| Traces | Most clicks in 10 ticks |
|--------|-------------------------|
| Human references (hotel, delta002, Charli) | 12 |
| Legit corpus (alfa, incl. light autoclicker) | 16 |
| Vape KillAura, two targets | 16 |
| Human model, 30+ hours of seven fitted clickers (`docs/HUMAN-MODEL.md`) | 11 (14 sped up to 60 ms) |

The margin was 40 until 2026-12-22 (`docs/research/margin-audit-2026-12-22.md`). Hand drag clicking can pass 34
clicks/s for half a second: like AutoClickerA's cap this is a server policy, raise `margin` if drag clicking is allowed.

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
10 are then all after the pause); B and D keep their windows until a pause of 30 s (600 ticks; since 2026-12-22 also over
that, see "Short fights with long breaks"). Every tick also counts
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
count of outliers. Measured on every trace (2026-11-22): deviation, kurtosis, skewness, entropy,
predictability of the next gap and click/rotation coupling separate nothing below the rates A-D already cover. What
does separate is the outliers:

Every 10 intervals the last 100 (within series, as for B and D) are judged. With mean `m` ticks, an interval is an
outlier when it is neither `floor(m)` nor `floor(m) + 1` ticks (at 13 clicks/s: a double click in one tick, or a gap of
3+ ticks). A judgement is **tight** at 12.5+ clicks/s with at most `margin` (0) outliers. 5 tight judgements in a row
(140 intervals) fail, every further one too: weight 1, threshold 2.5 (confirmed at 7 in a row), a passed judgement
removes 0.5. Window and run outlast pauses while the window's mean gap is 1+ tick (20 clicks/s or less; over a break of
30 s+ see "Short fights with long breaks"); a 3 s pause only restarts the judgement step, so the clicking after it is judged at the same steps as before
(2026-12-20, issue #37). A faster window (band 0-1, drag and butterfly) still starts over after a 3 s pause. O(1) per interval (a histogram of the window). Log and alert only.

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

## Signals that separate nothing (2026-12-09, 2026-12-17)

Measured on every trace, not built: gap histogram and transitions, repeat excess at lag 1-4, variance of 5-40 gap sums,
swing arrival within the tick, clicks after an air click (1.8's miss penalty), the longest run of equal 3-tick gaps, and
whether a click moves or steadies the mouse (`docs/research/motor-coupling.md`). A clicker that draws every delay on its
own is the same iid sequence as a hand at tick resolution (AutoClickerF judged the share over many sessions until
2026-12-22). Needed to go further: pure hand clicks at 12-18 CPS from several players and click styles.

## Other anticheats' AutoClicker checks (2026-12-15)

Read before AutoClickerG and H (licences checked; see `CREDITS.md`): Karhu (MIT, 19 checks), Nemesis and Medusa
(GPL-3.0), MX (public domain). Grim has no AutoClicker check; Intave's source is PolyForm Perimeter and was not used.

| Their idea | Checks | Here |
|---|---|---|
| CPS cap | Karhu A, Medusa A, Nemesis A | AutoClickerA/C |
| Low standard deviation of tick delays at any rate | Karhu L/I, Nemesis B/C | **AutoClickerG** (below 10.5 CPS; above it E) |
| Max minus min of 50 delays too stable | Karhu P | **AutoClickerH** |
| Only two adjacent delays in 27 | Karhu G | AutoClickerE (12.5+ CPS) |
| Few outliers / kurtosis < 0 / skewness / entropy / semivariance | Karhu B-F, H, K, M, O, U, W; Nemesis D; MX | Reduce to E's outlier count at tick resolution (measured 2026-11-22) |
| Window statistics (std, skewness, kurtosis, entropy) that barely change between windows | Medusa B, Karhu D/E, MX | Not added: an iid clicker and an iid hand have the same window-to-window noise; only drift separates, and Vape Extra+ adds drift on purpose |
| CPS over 50 clicks a whole number; many duplicate delays | Medusa C/D | Covered by D/E/G (constant delay) |
| Hits per swing near a moving target | Karhu Q | Aim/KillAura domain |

## AutoClickerG (steady clicks at 5-10.5 CPS; 2026-12-15)

E only judges 12.5+ CPS. A clicker on a fixed delay below that (100 ms ± 10 ms, a KillAura with APS 10) passed every
check: D needs 1-tick gaps, B 1- and 2-tick pairs, E the rate. G uses E's 100-interval window (same cadence; since
2026-12-20 G keeps window and run through 3 s pauses, see the red team section; before, the same 3 s
pause reset) and judges, at 5-10.5 CPS, the variance of the intervals minus `f(1-f)`, the least variance any
whole-tick intervals with that mean can have (mean 2.3 ticks: at best 70 % 2-tick and 30 % 3-tick gaps, variance
0.21). The excess is the clicker's real jitter at tick resolution, so one margin holds at every rate. At most
`margin` (0.15 ticks²) for 8 judgements in a row (170 intervals) fails: weight 1, threshold 2.5, a passed judgement
removes 0.5. O(1) per interval (sum and sum of squares of the window), no allocation.

Why only up to 10.5 CPS: at 11-12.5 CPS a hand's gaps fall on 1 and 2 ticks just as a clicker's do (delta002's
`LEGITCPS` trace: 100 gaps with no outlier at 11.9 CPS, excess 0.00).

| Traces | Lowest excess at 5-10.5 CPS (one window / worst of 5 in a row) | AutoClickerG |
|---|---|---|
| Legit corpus and archive (delta002, Charli, alfa, Bravo1 hand) | 0.34 / 0.60 (delta002 at 8-9 CPS) | 0 |
| Vape Extra 007, Slinky butterfly 14 (randomised) | 0.48 / 0.52-0.60 | 0 |
| Simulated fixed delay: 10 CPS ± 10 ms, 7 CPS ± 15 ms | 0-0.1 | fail (8 / 2 flags) |

Simulated hand clicks with Gaussian jitter: 10 CPS with sd 20 ms gives a median excess of 0.28, sd 10 ms 0.14.
**Known false-positive risk:** a metronomic hand (sd under ~12 ms) clicking 5-10 CPS for 17+ s without a pause. No legit
trace comes near; raise `margin` if one shows up. Log and alert only (ban-vl 0). The simulator's human model
(`docs/HUMAN-MODEL.md`, 2026-12-22) puts the steadiest corpus clicker (`velocity-LEGITCPS029`: 14 CPS rested, 9 tired)
there: replayed through its own 197 intervals it stays at excess 0.32 or more, but kept clicking for 10 minutes of
10-25 s fights at its tired 8.5 CPS it reaches 0.14 over 170+ intervals and fails G. In 5 hours of 4-16 s fights it is
confirmed 838 times (`docs/research/margin-audit-2026-12-22.md`). Beyond what that trace measured, so no margin change; a
long trace of such a clicker decides it.

## AutoClickerH (gaps between fixed bounds; 2026-12-15)

Vape Extra/Extra+ and Slinky butterfly randomise each delay independently between a fixed shortest and longest delay,
so at tick level they look like a hand in every per-window statistic (see "Signals that separate nothing"). What they do
not have is a hand's tail: their longest gap is the same in every block. Per block of 50 click intervals (within
series, gaps up to 20 ticks, 0 for several clicks in one tick) H keeps the shortest and longest interval. A block with
at least 2 ticks between them and the same pair as the block before extends the run; `margin` (5) blocks in a row
(250 intervals) fail, and every further block too: weight 1, threshold 2.5, a passed block removes 0.5. A spread of
0-1 (only 1- and 2-tick gaps) is D and E's case and resets the run. Until 2026-12-20 the 3 s pause reset it like E; now
blocks and run outlast pauses, and a longest gap above 4 ticks counts only when the block reaches it 3+ times
(see "Red team"). O(1) per interval.

| Traces | Most equal-bound blocks in a row | AutoClickerH |
|---|---|---|
| Legit corpus and archive | 4 (`legit-player-02`, 1-3 ticks at 11.6 CPS), others 0-3 | 0 |
| Vape Extra+ 004 (1-4 ticks) / 006 (1-4) | 8 / 6 | fail (4 / 2 flags), **new** |
| Slinky butterfly 14 (1-3) / jitter 14 (1-3) | 5 / 6 | fail (1 / 2 flags), butterfly **new** |
| `velocity-drip-legit-alfa` (Drip, cheat) | 5 | fail (1 flag) |
| Vape Extra 003, 007; Drip 001-011; Vape Normal | 0-4 | 0 (caught by B/D/E or not at all) |
| Simulated uniform 60-150 ms clicker (fights of 60 and 35 s) | - | fail (2 flags) |

**Known false-positive risk:** a hand at 11-13 CPS that for 250 clicks never double-clicks, never pauses 4+ ticks and
always reaches a 3-tick gap. The closest legit trace has 4 blocks (and is alfa's, who used a light clicker). Raise
`margin` if one shows up. Log and alert only (ban-vl 0).

**Margin 3 (2026-12-19).** The 4 blocks that set the margin at 5 came from `legit-player-02`, recorded with alfa's
light clicker (see "Labels behind the AutoClicker tuning"). With the seven clicker-recorded legit traces marked
`~AutoClicker` in `corpus.tsv`, every other legit trace (corpus and archive) has at most 2 equal-bound blocks in a row,
so 3 (150 intervals) is the strictest margin with 0 legit failures. Simulator, margin 5 → 3:

| Traces | AutoClickerH flags (margin 5 → 3) |
|---|---|
| Legit corpus/archive (not clicker-recorded), simulated hands | 0 → 0 |
| The seven clicker-recorded legit traces (`~AutoClicker`) | 0 → 1-2 on four of them |
| Vape Extra+ 003 / 004 / 006 | 0 / 4 / 2 → 2 / 6 / 4 (003 **new**) |
| Slinky butterfly 14 / jitter 14 | 1 / 2 → 3 / 4 |
| Simulated LiquidBounce log-normal (`sim-bypass-autoclicker-lognormal`) | 0 → 1, **new** |
| Simulated bounded 60-150 ms / Vape Extra+ drop / fixed 7 and 10 CPS | 2 / 0 / 0 / 0 → 7 / 3 / 1 / 2 |
| alfa's Drip traces (`backtrack-drip-delay100`, `lagrange-drip-delay300-crashed`, `velocity-drip-legit-alfa`) | 0 / 0 / 1 → 1 / 1 / 4 |
| hotel's Vape traces (`backtrack-vape-latency100`, `fakelag-vape-dynamic300`, `fakelag-vape-latency300`) | 0 → 4 / 3 / 1 |
| Vape KillAura (`killaura-vape-lowangle-180ms`, `-2targets`) | 0 → 2 / 1 |
| Pending: alfa's `fakelag-drip-static200`, Charli `velocity-test1` ("legit, autoclicker used") | 0 → 1 / 1 |

hotel's Vape traces were read as a fast human reference for B (2026-10-22), but E (4 / 3) and I (2 on
`fakelag-vape-dynamic300`: 11 single clicks in 11 ticks, twice in 20 s) already flagged them, and no hand trace shows
I's pattern, so Vape's clicker was probably on. **If hotel clicked by hand there, these are false positives**: raise
`margin` to 5 (margin 4 still flags `backtrack-vape-latency100` and `fakelag-vape-dynamic300` once each).

**Server pauses (2026-12-19).** The red team (`docs/REDTEAM.md`) found H failing a legit player when the server's main
thread stood still for 1.24 s every 10 s (0.30 s when Paper catches the missed ticks up): the target freezes and jumps
on the client, and the clicks around it can line up the bounds of a few blocks. A block during which the server itself
paused (own transactions 150+ ms apart, `LatencyTracker.serverPausedNanos`, the same measure BlinkB and PingSpoof use)
is not judged and starts the run over. Red team: no flag up to 5 s stalls every 10 s, with and without catch-up, every
other hole unchanged. Simulator: `killaura-vape-2targets` loses its one H flag (A, Hitbox and KillAura still flag it).

## AutoClickerI (clicker held down for moments; 2026-12-16)

A clicker that is only held for half a second at a time (a last hit, a combo) never reaches AutoClickerD's 100
intervals quickly: D confirmed alfa's 2026-11-18 trace after 15.6 s. I counts a run of more than `margin` (9) single
clicks in consecutive ticks, i.e. 11+ clicks in 11 ticks at exactly 20 clicks/s; a run that keeps going counts again
every 20 ticks. A second counted run within 20 s (400 ticks) fails with weight 2.5, so it is confirmed at once; a
counted run with no other one in the window passes and removes 0.5. A double click (two clicks in a tick) or a skipped
tick ends a run. O(1) per tick: a ring of 4 tick numbers.

Ported from PR #113 (2026-11-18, never merged; its ID AutoClickerE has since been given to another check). Its margin
was 7; on today's corpus and archive 7 fails `legit-sneak-ceiling-02` (3 confirmed flags), so 9 is the strictest
margin with 0 legit failures.

| Traces (corpus + archive, 2026-12-16) | AutoClickerI |
|---|---|
| Every legit trace | 0 (longest pair of runs within 20 s: 10 clicks) |
| Vape 003 (Bravo1) | 2 flags, **new**: no other check flags it |
| Drip 001/002/005/006/008/009/010, Vape Normal 001, Vape 002 | 2-36 flags; confirmed after 2.0-3.5 s (D: 6-8 s) |
| Vape KillAura 360, angle 25 + AimAssist, AimAssist lag75, through a player, snap; Drip LagRange; Vape FakeLag | 2-42 flags |
| `timer-vape-slow-to-10` (cheat) | 1 flag |
| 7 unlabelled alfa `mc-test-prediction-*` traces (pending) | 1-2 flags each; 0021 also has AutoClickerD=3, so alfa's light clicker was probably on |

**Known false-positive risk:** a hand that twice within 20 s clicks once in each of 11 ticks in a row without a double
click (jitter clicking at a steady 20/s). No legit trace does; label the pending alfa traces before trusting the
check. Log and alert only (ban-vl 0). The human model's fastest hand (18 CPS, `legit-highping-200ms-25min`) does it
11 times in 4 hours of clicking (`docs/research/margin-audit-2026-12-22.md`).

## AutoClickerJ (a fast delay with a bounded drop; 2026-12-19)

Vape Extra/Extra+ draw a fast delay and add a "drop" to some clicks. At tick resolution that is one or two common
gaps (1-2 ticks at 12-20 CPS) plus a shelf at 3-4 ticks that stops dead: Vape Extra+ 004 has 26 gaps of 3 ticks, 20
of 4 and none of 5-20 in 415. A hand's slow gaps are hesitations that thin out tick by tick (delta002: 71, 38, 12, 17,
8, 18 gaps of 3-8 ticks). Every 10 intervals the last 200 (within series, as for B and D) are judged at 10+ CPS: a gap `g` of 3-6 ticks, at least 2 above the most common gap, with at least 8 intervals and at
least half the count of `g - 1` (the shelf), and not one interval of `g + 1` to `g + 3` ticks (the cliff). `margin` (4)
such judgements in a row fail, and every further one: weight 1, threshold 2.5, a passed judgement removes 0.5. O(1) per
interval (a histogram of the window), O(21) per judgement, no allocation. Log and alert only (ban-vl 0, no
mitigation).

The shelf rule is what keeps a hand out: a smooth distribution (Gaussian or log-normal) has its last populated gaps
far below the count one tick shorter, so a cliff after a full shelf two ticks above the mode is a second, bounded
component.

| Traces (Java replay, 2026-12-19) | Most judgements in a row | AutoClickerJ |
|---|---|---|
| Every legit corpus and archive trace, incl. the ones recorded with a light autoclicker (`legit-player-*`, `legit-pvp-*`) | 0 | 0 |
| Human references (delta002, Charli `LEGITCPS`, Bravo1 `autoclicker-human-019`); hotel's Vape `backtrack-vape-latency100` (clicking not known) | 0 | 0 |
| Vape Extra+ 003 (18-20 CPS) / 004 (15-20) / 006 (12-16) | 7 / 21 / 14 | 4 / 18 / 11 flags; confirmed after 360 / 250 / 280 intervals (23-31 s) |
| alfa's `backtrack-drip-delay100` / `-delay250` (his light clicker, shelf at 4) | 5 / 10 | 2 / 7 flags |
| Synthetic `sim-autoclicker-drop-15-20cps` (50-67 ms, 12 % drops of 75-130 ms) | - | 29 flags |
| Vape Extra+ 007 (8-12 CPS), Slinky butterfly/jitter, Drip, Vape Normal, LiquidBounce log-normal (simulated) | 0 | 0 (no shelf above the mode, or below 10 CPS) |

Simulated hands (50-100 ms mean, Gaussian or log-normal, 0-10 % hesitations, 2 x 5,000 clicks per cell): no failure up
to a coefficient of variation of 0.4. **Known false-positive risk:** a hand whose click gaps vary by 40 %+ of the mean
(sloppy, irregular clicking) and yet never hesitates 1-3 ticks longer than its longest gap for 240+ clicks; log-normal
models at CV 0.41-0.5 without hesitations fail a few windows. No real trace comes near. Raise `margin` if one shows up.

### Labels behind the AutoClicker tuning

Seven legit corpus traces were recorded with an autoclicker on (their notes say `light autoclicker`/`autoclicker`:
`legit-pvp-a-01`, `legit-pvp-b-01`, `legit-player-02`, `legit-player-lag-340ms`, `legit-player-lag75-190ms`,
`legit-player-lag75-drop3`, `legit-player-lag150-330ms`), and their gap histograms stop dead at 3 ticks like a clicker
(`legit-player-02`: 34 gaps of 3 ticks, 0 of 4-5). They are legit for every other family, but D's margin (0.83,
`legit-pvp-a-01` 80 of 100) and H's (5 blocks, `legit-player-02` 4) were set so that they pass; E's run of 5 and I's
9 come from `legit-highping-200ms-25min` (recorded as a Drip timer test) and `legit-sneak-ceiling-02` (16.7 CPS in a
parkour trace), whose clicking is not known either. The only sure hand references are delta002, Charli `LEGITCPS` and
The owner's `autoclicker-human-019`, all below 11 CPS (hotel's Vape traces, see H's margin 3, probably had Vape's clicker on).

Since 2026-12-19 the seven traces list `~AutoClicker` in `corpus.tsv` (a legit trace recorded with that family's cheat
on): CorpusTest lets the AutoClicker family fail them and no other, and SimulatorTest counts their AutoClicker flags as
detections, not false flags. That freed H (margin 3). D (`legit-sneak-ceiling-02`, 81 of 100) and I (the same trace)
stay until its clicking is known; with it marked too, D could go to about 0.74 (`legit-alfa-standing-downlink-lag`, 73)
and I to 7. Hand traces at 11-16 CPS are still the missing reference for all of them.


## Red team

The clicker attacks and what each still reaches are in `RedTeam.java` and `docs/REDTEAM.md`. What they changed here:

- **A clicker held only for combos (2026-12-20).** E, G and H started over after every 3 s without a click. G and H now
  keep window, blocks and run until a 30 s pause, like B, D and J. E keeps its window and run too, and a 3 s pause
  restarts only the judgement step: keeping the step as well failed `legit-highping-200ms-25min`. Windows faster than
  20 clicks/s still start over, or a hand that drags in bursts would fail.
- **H: a long gap reached once is a hesitation (2026-12-20).** A drawn delay reaches its upper bound again and again, so
  a longest gap above 4 ticks counts as a bound only when the block reaches it 3+ times. Before, simulated hands without
  hesitations failed (Gaussian 140 ± 40 ms: 70 of 400 blocks, now 8 and never confirmed).
- **Clicks around a dig (2026-12-22, #326).** Every swing within 6 ticks of any `C07` was left out, so a click on the
  ground or a sword block hid the clicks around it. A-H and J now count every left click (see "What counts as a click").
  H asks for twice the blocks where a block has such a click, I does not count them, and G counts one as a gap twice as
  long: `keepsprint-slinky-trace6`, `legit-staircase-stack-1` and crystal fights failed otherwise.
- **Short fights with long breaks (2026-12-22, #326).** Windows outlast a break of 30 s+, but a failure over a break needs
  a longer run, because a hand is rested in every fight. A shorter run neither fails nor passes:

| Check | Run within a fight | Over a break of 30 s+ | Longest run of a simulated hand over breaks |
|---|---|---|---|
| B | 1 judgement (300 clicks) | 30 (880) | 23 |
| D | 1 (100) | 10 (190) | 3 |
| E | 5 (140) | 40 (490) | 26 |
| G | 8 (170) | 24 (330) | 18 |
| H | 3 blocks (150; 6 with clicks around a dig) | 9 (450) | 8 |
| J | 4 (230) | 25 (440) | 11 |

The last column is the longest run in 5,040 sessions of 60 fights (seven fitted hands, fights of 2-15 s, breaks of
31-60 s): no confirmed flag.

**Known false-positive risks.** E passes `legit-highping-200ms-25min` with 4 of 5 judgements in a row. The hand model says
E can flag a very steady hand in many short fights less than 30 s apart, and E and H a hand on obsidian that keeps
one rate to 8-26 ms for minutes. No real trace looks like either; a long legit trace of a fast, steady clicker decides
whether they need more evidence.

## Modern servers (from 2026-12-22)

On a modern server (only flags; every client, no position needed) clicks are counted from the packets of 1.21.11:

- An attack counts as the click, its swing directly after it does not count again. A swing that belongs to a right click
  (`USE_ITEM_ON`, `USE_ITEM`, 1.15+ `INTERACT`), to a drop or to a dig is no click.
- The server's blocks are not read yet, so `PlayerContext.endUnseenDig` follows a dig by the client's own rules: a client
  that digs swings in every tick, so a tick without a swing, or with an attack, has ended it. A block that breaks at once
  (START alone) is one click.
- `ResumedDig` (a held button that goes back to its block) looks from the eye at the player's current `scale`. Before, a
  legit player the server had resized gave AutoClickerI in the packet fuzzer.

Measured: 2,000 fuzzed connections 0 flags; on a real Paper 1.21.11 a click in every tick gives AutoClickerD, E and I,
hands at 9 clicks a second none.
