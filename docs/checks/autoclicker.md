# AutoClicker: AutoClickerA, AutoClickerC, AutoClickerD, AutoClickerE, AutoClickerG, AutoClickerH, AutoClickerI, AutoClickerJ

Some checks named in the measurements below are gone since 2026-12-22: [removed.md](removed.md).

Code: `core/.../check/autoclicker/`; clicks are counted in `Clicks.leftClicksThisTick()` (`LeftClicks`).
`AutoClickerChecks` turns them into rates (A, C: `ClickRate`) and gaps in ticks (`ClickInterval`), which every other rule
gets: D, E and G `EvenRules` (one window of 100 gaps), H `BoundRule`, I `HeldRule`, J `ShelfRule`.
`GapSpread` tells them whether the gaps are a program's or two fingers' ("Two fingers in turns" below).

## What counts as a click

A 1.8.9 client sends one `C0A` swing per left click (`clickMouse`), also when it misses. Three other things swing:

- **A placed block**: the first swing after a `C08` with a block face (not 255) in the same tick.
- **A fishing rod**, cast or reeled in (`ItemFishingRod.onItemRightClick`, 1.7 too): the swing directly after its `C08`
  with face 255. Held down that is one every 4 ticks, 5 clicks/s and as even as a clicker (until 2026-12-28 it counted, and
  AutoClickerG failed it after 35 s).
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
`clicksRightAfterAReleaseAreJudged`). `Clicks.clicksThisTick()` still counts that way for the other checks that
use it, for AutoClickerI's runs (a click in every tick at a block is what a held button looks like) and for every
AutoClicker check on a modern server, which only infers when a dig ends ("Modern servers" below).

A START that breaks at once (hardness 0: grass, flowers, torches; any block in creative) leaves `isHittingBlock` as it
was, and no ABORT follows. A 1.7 client digs the block ViaRewind shows it (slime is glass there). Left open: instamine
of a block with hardness (Efficiency, Haste) still counts as a running dig until the next ABORT, FINISH or attack, since
effects, water and ground can make the same dig slow (`DigClickTest`).

Clicks are counted per client tick (flying packet), not per arrival time, so ping and packet bursts never change the
gaps. Teleport answers are not ticks. What a client's own freezes and frames do to them: next section.

1.9+ clients (ViaVersion, from 2026-12-21): the swing after an attack is the click, and the swing after a successful
item use (`C08` face 255) is not one. 1.9-1.21.1 send no flying packet in an idle tick, so a span may hold skipped
ticks: its clicks are spread over them for A and C, and D, E/G, H, I and J judge only intervals of known length
(`docs/CLIENT-1.9.md`, "KillAura and AutoClicker"). Their held button swings once in each skipped tick, so a span of
theirs counts no click while a dig runs or in the 6 spans after one.

## Ticks that are not 50 ms (2026-12-28, #717)

The game reads the mouse once a frame and gives every click it finds to the frame's first tick. So clicks per tick are
only clicks per second while the game keeps up:

- **A freeze** (a chunk that loads, garbage collection): at most ten ticks of it are caught up, up to 1.12.1 none after
  more than a second, but every click made in it comes in the next ticks. A and C divide by the real time of their ticks
  where that is longer (`TickTimes`). A line that stalls gives the ticks it held back, so the time a clicker's clicks
  take does not grow there.
- **The slow timer** after such a freeze (`FreezeDip`, up to 1.12.1): 50 ms of the game last up to 60 for some seconds,
  and a hand at 17 clicks/s has one in every tick. AutoClickerI does not count runs there.
- **Fewer than 20 frames a second**: two or three ticks run in one frame, and the later ones never have a click, so the
  gaps are those of the frames: 1 and 2 ticks in turn, never 3. Ticks right behind the one before (under 25 ms) that
  hold no click over 16 of them are such ticks, those that a line held up are not (`MouseReads`). H needs its
  shortest and longest gap once without them, and J a shelf of gaps without them.

| Simulated, sessions of 10 minutes | Before | After |
|---|---|---|
| A freeze of 0.3-2.5 s once a minute, hands from 13 clicks/s: confirmed by C | 22-24 of 24 | 0 |
| The same, confirmed by A | 7-24 of 24 | 0 |
| 264 sessions of 11 hands at 8 / 10 / 13 / 15 / 17 fps, confirmed by H | 98 / 84 / 81 / 80 / 80 | 0 / 0 / 0 / 0 / 1 |
| The same by J | 145 / 18 / 1 / 43 / 13 | 0 |
| Clickers of 23-60 clicks/s on a line that stalls, held or in bursts: caught by A and C | all that A and C judge | the same |
| 213 recordings and the red team's 14 clickers | | flagged by the same rules |

A 1.7 client's packets wait for the answer to the last ones (Nagle), which hides its frames: below 20 fps it still fails
H now and then.

**Evidence that counted twice.** The judgements within one fight that D, E, G and J count went on over a pause that
started the rest over (two drags of 130 clicks failed E) and over a break in which nothing was judged. A run of I could
begin at a double click, which made drag clicking fail (18 of 48 sessions, now 5). Tests: `ClickTimingTest`,
`ClickEvidenceTest`.

## AutoClickerA

Every 20 ticks the clicks of the last 100 ticks (5 s of client time) are averaged. A rate above `margin` clicks per
second (default 22) fails that second: weight 1, up to 2 at 5 clicks/s over the cap; a passed second removes `decay`
(0.25). A short burst (a double click, a few seconds of jitter clicking) averages out.

This is a rate cap, not proof of a program: drag clicking can pass 22 clicks/s by hand, so the cap is a server
policy. Raise `margin` if drag clicking is allowed.

## Two fingers in turns (butterfly clicking; 2026-12-28, #743)

Two fingers that take turns share one beat. That made an honest butterfly at 12-18 clicks a second look like a program to
four rules: its slow gaps never come in pairs (AutoClickerB, removed: [removed.md](removed.md)), its gaps are one of two
lengths for hundreds of clicks (E), they stay between the same bounds (H), and near 18 clicks a second there is one in
every tick now and then (D, I).

What sets a program apart is how the gaps add up (`GapSpread`). `V1`, `V2` and `V8` are the variances of one gap, of two in
a row and of eight, in ticks². Rounding to ticks adds the same to all three, so it cancels in their differences.

| | Two in a row: `V2 - V1` | Eight in a row: `V8` |
|---|---|---|
| A program that draws each delay | `V1` or near it: the second gap knows nothing of the first | 8 x the delay's variance |
| A program on a schedule | about 0 | at most 0.27, little more than the rounding |
| Two fingers in turns | about 0, below 0 in uneven turns: a late click makes one gap longer and the next one shorter | 0.35-0.9: the beat wanders |

- **Drawn**: `V2 - V1` is at least half of `V1`. **Drawn wide**: it is also at least 0.1 + 20 / gaps.
- E fails after 140 gaps when they are drawn or on a schedule, any others after 340.
- H fails after 150 gaps when they are drawn wide. Any others take 300 gaps between the same bounds without a double
  click, or 700 without a hesitation.
- I fails at the second run when the last 20 gaps were all one tick, or gaps of 2 ticks follow each other as often as
  chance has it (half as often at least, over 150 gaps). Any others take a fifth run.
- J's gaps must be drawn wide too, and D's margin is 0.86.
- Two fingers in turns stay below a click a tick. Where the judged gaps hold more (over 20 clicks a second), D's margin
  is 0.83 again, E does not wait for 340 gaps, H takes any gaps between the same bounds and I fails at the second run.

Simulated sessions of 5 minutes in fights of 4-16 s (`TwoFingers`), 80 in each of five kinds of turns: even, uneven (35:65)
and far uneven (20:80), each press off by 4-6 % of the cycle, each cycle by 5-8 %. 2 % double clicks and 2 % hesitations,
where recorded hands have 7-16 % of both. Sessions with a confirmed flag, of 400:

| Clicks a second | Before | After |
|---|---|---|
| 11 | G 3, H 28, J 8 | G 3, H 1 |
| 12 | B 1, H 40, J 21 | J 2 |
| 13 | B 80, E 2, H 41, J 18 | 0 |
| 14 | B 80, E 30, H 66, J 60 | H 1 |
| 15 | B 176, E 43, H 82, J 57 | 0 |
| 16 | B 325, E 40, H 85, I 2, J 9 | 0 |
| 17 | B 395, E 31, H 97, I 29 | I 1 |
| 18 | B 400, D 16, E 22, H 133, I 224 | D 2, E 6, I 9 |

A program with nothing but a small random delay does the same as two fingers in even turns, so only the length of the run
tells there, and it takes longer. Simulated clickers, 40 sessions of 5 minutes, median time of fighting and pauses until
the first confirmed flag:

| Delays | Before | After |
|---|---|---|
| Uniform 70-130 / 71-125 / 83-125 ms | 38 / 35 / 35 s | 52 / 49 / 48 s |
| Uniform 62-100 / 60-90 / 50-100 ms | 65 s (39 of 40) / 16 / 15 s | 46 / 39 / 38 s |
| Uniform 62-83 / 65-80 / 55-71 ms | 16 / 16 / 13 s | 22 / 17 / 13 s |
| Uniform 60-150 / 90-110 ms | 38 / 29 s | 44 / 30 s |
| Log-normal 50-100 ms | 30 s | half of them |
| Log-normal 60-150 ms | 24 of 40 | 17 of 40 |

An aura that also misses and starts anew with each opponent breaks the blocks: with 70-130 ms between its clicks on 1.21.11
three of four runs are confirmed within five minutes, before within two (`ModernServerAuraTest`).

Recordings: every clicker that was confirmed still is, but for autoclicker-cheat-15 and -12, whose gaps are
those of a beat for as long as they last: one failure each. `legit-npc-before-spawn-fix` no longer fails (B, twice confirmed).

**Wanted:** a butterfly at 14-18 clicks a second by a known hand, two minutes of fights. Requires more testing.

## AutoClickerC (short bursts)

Players often switch a clicker or KillAura on for only a second or two (a last hit). Every tick, the clicks of the
last 10 ticks are counted; an attack packet without a swing counts too (the larger of swings and attacks per tick).
Above `margin` (34 clicks/s, i.e. more than 17 clicks in 10 ticks) the tick fails at once, at most every 5 ticks, with
weight 1-2 (2 at twice the margin), threshold 2.5. At 100 clicks/s the first alert comes after 3 ticks (0.15 s) and
the confirmed flag after 8 ticks (0.4 s); at 50 clicks/s after 7 and 12 ticks, at 36 after 10 and 20.

The clicks of a freeze land in one tick, so their rate is over the time they were made in ("Ticks that are not 50 ms").

| Traces | Most clicks in 10 ticks |
|--------|-------------------------|
| Human references (hotel, delta002, Charli) | 12 |
| Legit corpus (alfa, incl. light autoclicker) | 16 |
| killaura-cheat-04 | 16 |
| Human model, 30+ hours of seven fitted clickers (`docs/HUMAN-MODEL.md`) | 11 (14 sped up to 60 ms) |

The margin was 40 until 2026-12-22 (`docs/research/margin-audit-2026-12-22.md`). Hand drag clicking can pass 34
clicks/s for half a second: like AutoClickerA's cap this is a server policy, raise `margin` if drag clicking is allowed.

## AutoClickerD (even, fast clicking; 2026-11-16)

Of the last 100 click intervals (within series: a gap over 20 ticks ends one), the share that is exactly one tick is
judged every 10 new intervals. Above `margin` (0.86, until 2026-12-28 0.83) the step fails: weight 1-2 (2 at a click in
every tick), threshold 2.5, a passed step removes 0.25. Over 20 clicks a second it is still 0.83. New check: log and
alert only (`ban-vl` 0).

Why it separates: clicks are only seen per client tick, so a clicker running at 18-20 clicks/s puts one click in
nearly every tick. A hand that fast is not that even: jitter clicking tops out around 14-16 clicks/s (60-80 % one-tick
gaps), and a butterfly or drag click lands several clicks in one tick (0-tick gaps). AutoClickerA (22/s over 5 s)
misses these clickers because they stay at 16-19/s.

| Traces (all offline traces, 2026-11-16) | Most 1-tick gaps of 100 | AutoClickerD |
|--------|---------------------|--------------|
| Legit corpus (14 traces, alfa's incl. light autoclicker) | 80 (`legit-pvp-a-01`) | 0 |
| Human references (`velocity/(LEGITCPS)*`, `autoclicker-human/019`, `vel-legit*`) | 59 | 0 |
| autoclicker-cheat-13 to -15 | 37-66 | 0 |
| autoclicker-cheat-01, -03 to -12 | 79-99 | 9 fail, 7 confirmed (first confirmed after 6-8 s) |
| autoclicker-cheat-02, -16 to -21 | 18-98 | -02 and -16 confirmed after 6-7 s; the slower ones pass |
| killaura-cheat-01 / -08 / -07 / through a player | 91-100 | confirmed after 9-18 s |
| alfa's other cheat traces (reach, backtrack, fakelag; same light clicker as the legit traces) | 80-82 | 0 |

**Stale intervals (2026-11-17).** B and D count click intervals, not time, so an autoclicker turned off kept its
intervals in the window until enough new clicks pushed them out: alfa turned a clicker off, clicked by hand and still
flagged. Now a pause of 3 s (60 ticks) clears both windows, and D only fails when the newest 10 intervals are as even
as the margin on their own (9 or 10 of 10 one tick). Cheat traces still fail (9 of 11 of one kind, autoclicker-cheat-02 and -16,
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

killaura-cheat-08 hits inside the hitbox, so before AutoClickerD only 4 of 517 hits failed
(HitboxA, confirmed at 34 s); AutoClickerD confirms it at 10 s.

Simulated hand clicks (Gaussian intervals, 20,000 clicks): the most one-tick gaps in 100 reach 79-82 at 16
clicks/s and 86-89 at 17 clicks/s with 5-20 ms jitter. So in practice the check fails steady clicking at about 17
clicks/s or more without double clicks, for 100 clicks in a row (~6 s). **Known false-positive risk:** a human who
jitter-clicks at 17+ clicks/s for 6 s. No such legit trace exists yet; raise `margin` (0.90 = ~18/s) if one shows up. Two
fingers at 18 clicks a second failed 0.83 in 36 of 800 simulated sessions and 0.86 in 4.

## AutoClickerE (fast clicks without outlier gaps; 2026-11-22)

Other anticheats (Vulcan, Karhu, Intave, per their public descriptions) judge click intervals with shape statistics:
deviation, kurtosis, skewness, outliers, distinct values. On 1.8.9 a click is only seen per client tick, so at 10-20
clicks/s nearly every interval is 1 or 2 ticks and all those statistics reduce to the share of 2-tick gaps plus the
count of outliers. Measured on every trace (2026-11-22): deviation, kurtosis, skewness, entropy,
predictability of the next gap and click/rotation coupling separate nothing below the rates A-D already cover. What
does separate is the outliers:

Every 10 intervals the last 100 (within series, as for D) are judged. With mean `m` ticks, an interval is an
outlier when it is neither `floor(m)` nor `floor(m) + 1` ticks (at 13 clicks/s: a double click in one tick, or a gap of
3+ ticks). A judgement is **tight** at 12+ clicks/s (12.5 until 2026-12-28) with at most `margin` (0) outliers. 5 tight
judgements in a row (140 intervals; 25 when they could be two fingers': "Two fingers in turns") fail, every further one
too: weight 1, threshold 2.5 (confirmed at 7 in a row), a passed judgement removes 0.5. Window and run outlast pauses while the window's mean gap is 1+ tick (20 clicks/s or less; over a break of
30 s+ see "Short fights with long breaks"); a 3 s pause only restarts the judgement step, so the clicking after it is judged at the same steps as before
(2026-12-20, issue #37). A faster window (band 0-1, drag and butterfly) still starts over after a 3 s pause. O(1) per interval (a histogram of the window). Log and alert only.

Why: a hand at 12.5+ clicks/s puts a double click or a longer pause in every ~100 clicks; a clicker that randomises a
few milliseconds around its delay never does.

| Traces | Most tight judgements in a row | AutoClickerE |
|--------|-------------------------------|--------------|
| Human references (Charli, delta002, `legit-player-*`, `velocity/*` legit) | 0 | 0 |
| `legit-highping-200ms-25min` / `legit-pvp-a-01` (light autoclicker) / `legit-npc-before-spawn-fix` | 4 / 1 / 1 | 0 |
| autoclicker-cheat-15 / -14 | 8 / 15 | fail (both new: A-D 0) |
| autoclicker-cheat-09 and -12 | 8 / 17 | fail (new: D passes them) |
| autoclicker-cheat-01, -03 to -08, -10, -11, autoclicker-cheat-02 and -19, killaura-cheat-01 | 10-67 | fail (also caught by B or D) |
| autoclicker-cheat-16, -17, -18, -20, -21, -13 | 0-3 | 0 |
| alfa's backtrack/fakelag cheat traces (same light clicker) | up to 8 | some fail |

**Known false-positive risk:** a human clicking 12.5+/s for 7 s without one double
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
| Window statistics (std, skewness, kurtosis, entropy) that barely change between windows | Medusa B, Karhu D/E, MX | Not added: an iid clicker and an iid hand have the same window-to-window noise; only drift separates, and some clickers add drift on purpose |
| CPS over 50 clicks a whole number; many duplicate delays | Medusa C/D | Covered by D/E/G (constant delay) |
| Hits per swing near a moving target | Karhu Q | Aim/KillAura domain |

## AutoClickerG (steady clicks at 5-10.5 CPS; 2026-12-15)

E only judges 12.5+ CPS. A clicker on a fixed delay below that (100 ms ± 10 ms, a KillAura with APS 10) passed every
check: D needs 1-tick gaps, E the rate. G uses E's 100-interval window (same cadence; since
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
| autoclicker-cheat-21, autoclicker-cheat-13 (randomised) | 0.48 / 0.52-0.60 | 0 |
| Simulated fixed delay: 10 CPS ± 10 ms, 7 CPS ± 15 ms | 0-0.1 | fail (8 / 2 flags) |

Simulated hand clicks with Gaussian jitter: 10 CPS with sd 20 ms gives a median excess of 0.28, sd 10 ms 0.14.
**Known false-positive risk:** a metronomic hand (sd under ~12 ms) clicking 5-10 CPS for 17+ s without a pause. No legit
trace comes near; raise `margin` if one shows up. Log and alert only (ban-vl 0). The simulator's human model
(`docs/HUMAN-MODEL.md`, 2026-12-22) puts the steadiest corpus clicker (`velocity-LEGITCPS029`: 14 CPS rested, 9 tired)
there: replayed through its own 197 intervals it stays at excess 0.32 or more, but kept clicking for 10 minutes of
10-25 s fights at its tired 8.5 CPS it reaches 0.14 over 170+ intervals and fails G. In 5 hours of 4-16 s fights it is
confirmed 838 times (`docs/research/margin-audit-2026-12-22.md`). Beyond what that trace measured, so no margin change; a
long trace of such a clicker decides it.

**The tempo stays (#987, 2027-01-01).** The steadiest hand fitted to the corpus failed G in most sessions. A hand tires and
recovers; a fixed delay does not. G now also asks that the longest and the shortest of the windows of its last 16
judgements (250 intervals) differ by at most 2 %. `HumanClicks`, 40 sessions of 5 minutes in fights of 4-16 s each, confirmed
by G:

**Long fights (2027-01-01).** 224 simulated sessions of 30 minutes of near-constant fighting: G confirmed 45 without the
tempo and 18 with it (1,864 and 91 confirmed failures), all 18 by `velocity-LEGITCPS029`, once fatigue has reached the
model's cap, where its tempo no longer moves. Not every steady hand passes. 24 judgements in a row instead of 8 leave 4
of the 224, but take about twice as long to the first confirmed failure.

| Simulated | Before | After |
|---|---|---|
| `velocity-LEGITCPS029` / `-034` / `legit-sprint-held-01` / the other four fitted hands | 34 / 2 / 1 / 0 | 0 |
| 27 steadier hands (mean 100-140 ms, cv 0.08-0.15, fatigue 0-0.3), 1,080 sessions | 460 | 46 |
| Ten uniform delays from 100-100 to 180-200 ms, two Gaussian (100 +- 8, 140 +- 12 ms) | 40 of 40 each, after 27-55 s | 40 of 40 each, after 27-55 s |
| The slowest of them to get longer: uniform 85-115 ms | 37 s | 54 s |
| Corpus, archive and simulator, AutoClicker family | | the same |

Left: a hand that is steady to 8-12 % and hardly tires. Requires more testing: a long recording of a steady clicker.

## AutoClickerH (gaps between fixed bounds; 2026-12-15)

Randomising clickers draw each delay independently between a fixed shortest and longest delay,
so at tick level they look like a hand in every per-window statistic (see "Signals that separate nothing"). What they do
not have is a hand's tail: their longest gap is the same in every block. Per block of 50 click intervals (within
series, gaps up to 20 ticks, 0 for several clicks in one tick) H keeps the shortest and longest interval. A block with
at least 2 ticks between them and the same pair as the block before extends the run; `margin` (3, until 2026-12-19 5)
blocks in a row (150 intervals) fail when their delays were drawn ("Two fingers in turns"), and every further block too:
weight 1, threshold 2.5, a passed block removes 0.5. A spread of
0-1 (only 1- and 2-tick gaps) is D and E's case and resets the run. Until 2026-12-20 the 3 s pause reset it like E; now
blocks and run outlast pauses, and a longest gap above 4 ticks counts only when the block reaches it 3+ times
(see "Red team"). O(1) per interval.

| Traces | Most equal-bound blocks in a row | AutoClickerH |
|---|---|---|
| Legit corpus and archive | 4 (`legit-player-02`, 1-3 ticks at 11.6 CPS), others 0-3 | 0 |
| autoclicker-cheat-18 / -20 (1-4 ticks) | 8 / 6 | fail (4 / 2 flags), **new** |
| autoclicker-cheat-13 / -15 (1-3) | 5 / 6 | fail (1 / 2 flags), -13 **new** |
| `velocity-cheat-01` (cheat) | 5 | fail (1 flag) |
| autoclicker-cheat-17, -21; autoclicker-cheat-01, -03 to -12, -02, -19 | 0-4 | 0 (caught by B/D/E or not at all) |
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
| autoclicker-cheat-17 / -18 / -20 | 0 / 4 / 2 → 2 / 6 / 4 (-17 **new**) |
| autoclicker-cheat-13 / -15 | 1 / 2 → 3 / 4 |
| Simulated LiquidBounce log-normal (`sim-bypass-autoclicker-lognormal`) | 0 → 1, **new** |
| Simulated bounded 60-150 ms / a bounded drop / fixed 7 and 10 CPS | 2 / 0 / 0 / 0 → 7 / 3 / 1 / 2 |
| alfa's cheat traces (`backtrack-cheat-02`, `lagrange-cheat-01`, `velocity-cheat-01`) | 0 / 0 / 1 → 1 / 1 / 4 |
| hotel's cheat traces (`backtrack-cheat-01`, `fakelag-cheat-02`, `fakelag-cheat-01`) | 0 → 4 / 3 / 1 |
| KillAura (`killaura-cheat-05`, `-04`) | 0 → 2 / 1 |
| Pending: alfa's `fakelag-cheat-03`, Charli `velocity-test-02` ("legit, autoclicker used") | 0 → 1 / 1 |

hotel's cheat traces were read as a fast human reference for B (2026-10-22), but E (4 / 3) and I (2 on
`fakelag-cheat-02`: 11 single clicks in 11 ticks, twice in 20 s) already flagged them, and no hand trace shows
I's pattern, so a clicker was probably on. **If the player clicked by hand there, these are false positives**: raise
`margin` to 5 (margin 4 still flags `backtrack-cheat-01` and `fakelag-cheat-02` once each).

**Server pauses (2026-12-19).** The red team (`docs/REDTEAM.md`) found H failing a legit player when the server's main
thread stood still for 1.24 s every 10 s (0.30 s when Paper catches the missed ticks up): the target freezes and jumps
on the client, and the clicks around it can line up the bounds of a few blocks. A block during which the server itself
paused (own transactions 150+ ms apart, `LatencyTracker.serverPausedNanos`, the same measure BlinkB and PingSpoof use)
is not judged and starts the run over. Red team: no flag up to 5 s stalls every 10 s, with and without catch-up, every
other hole unchanged. Simulator: `killaura-cheat-04` loses its one H flag (A, Hitbox and KillAura still flag it).

**Swallowed clicks and slow ones (2026-12-26, #469).** Two bounds were none of the clicker's own:

- After a click at nothing the game takes none for 10 ticks. A hand on a beat of 500 ms then has gaps of 9-11 and of 19-21
  ticks, and every block runs "from 9 to 20". A run whose longest gap is 10 ticks or more and that never had some length in
  between is two rhythms and passes; one drawn delay comes out at every length between its bounds.
- H leaves out gaps over 20 ticks as pauses, so clicks slower than that always end at 20. A block that reaches 20 ticks and
  had a gap of 21-40 left out of it has no upper bound.

| `CrystalSimulation`, 2 clicks a second, off by 8-20 ms, 10 minutes each | Before | After |
|---|---|---|
| Hand on a beat that never drifts, 72 fights | 27 with a failure, 6 confirmed | 0 |
| Hand that keeps its own time, 72 fights | 42 with a failure, 7 confirmed | 0 |
| Corpus, archive and simulator, 563 traces | | unchanged |
| Every attack and honest player of the red team, 4,574 runs | | unchanged but for three honest players on a slow PC, who no longer fail H |

**Double clicks (#987).** A shortest gap of 0 ticks is a double click. A hand with 5-8 % of them has one in nearly every
block, so its lower bound repeats by itself and only the longest gap says something. Drawn delays with a shortest gap of 0
ticks now take 6 blocks (twice `margin`) instead of 3; over 20 clicks a second nothing changes.

| Simulated, 40 sessions of 5 minutes each, confirmed by H | Before | After |
|---|---|---|
| 32 hands with 5-8 % double clicks (8.7-12.5 clicks/s, `HumanClicks`), 1,280 sessions | 61 | 3 |
| 32 hands with 0-2 %, 1,280 sessions | 34 | 33 |
| The seven hands fitted to the corpus | 0 | 0 |
| Programs: uniform 40-120, 45-100, 50-150, 60-150, 70-130 ms | 40 of 40 each | the same |
| Uniform 20-120 / 30-150 ms | 40 of 40 after 32 / 42 s | 40 of 40 after 67 / 87 s |
| Log-normal 90 ms, cv 0.4 | 4 of 40 | 3 of 40 |
| `legit-player-lag-340ms`, `legit-player-lag75-drop3` (both with an autoclicker on), `fakelag-cheat-01`: failures, none confirmed | 1 each | 0 |
| `fakelag-cheat-02` (failures, none confirmed; E and I confirm it) / `sim-autoclicker-drop-15-20cps` | 2 / 3 | 1 / 2 |
| The rest of the corpus, archive and simulator | | the same for H |

The hands that never double-click and seldom hesitate (2 %) are the risk that is left. Requires more testing: a legit
recording with many double clicks.

**Known false-positive risk:** a hand below 5 clicks a second that never misses and is off by less than about 30 ms. No
legit trace clicks that slowly.

## AutoClickerI (clicker held down for moments; 2026-12-16)

A clicker that is only held for half a second at a time (a last hit, a combo) never reaches AutoClickerD's 100
intervals quickly: D confirmed alfa's 2026-11-18 trace after 15.6 s. I counts a run of more than `margin` (9) single
clicks in consecutive ticks, i.e. 11+ clicks in 11 ticks at exactly 20 clicks/s; a run that keeps going counts again
every 20 ticks. A second counted run within 20 s (400 ticks) fails with weight 2.5, so it is confirmed at once; a
counted run with no other one in the window passes and removes 0.5. A double click (two clicks in a tick) or a skipped
tick ends a run. O(1) per tick: a ring of 4 tick numbers. From 2026-12-28 it takes a fifth run when the gaps could be two
fingers' ("Two fingers in turns").

Ported from PR #113 (2026-11-18, never merged; its ID AutoClickerE has since been given to another check). Its margin
was 7; on today's corpus and archive 7 fails `legit-sneak-ceiling-02` (3 confirmed flags), so 9 is the strictest
margin with 0 legit failures.

| Traces (corpus + archive, 2026-12-16) | AutoClickerI |
|---|---|
| Every legit trace | 0 (longest pair of runs within 20 s: 10 clicks) |
| autoclicker-cheat-17 | 2 flags, **new**: no other check flags it |
| autoclicker-cheat-01, -03 to -05, -08, -10, -11, autoclicker-cheat-02, autoclicker-cheat-16 | 2-36 flags; confirmed after 2.0-3.5 s (D: 6-8 s) |
| killaura-cheat-01, -08, -07, through a player, snap; LagRange; FakeLag | 2-42 flags |
| `timer-cheat-04` (cheat) | 1 flag |
| 7 unlabelled `prediction-flagged-*` traces (pending) | 1-2 flags each; -13 also has AutoClickerD=3, so a light clicker was probably on |

**Known false-positive risk:** a hand that twice within 20 s clicks once in each of 11 ticks in a row without a double
click (jitter clicking at a steady 20/s). No legit trace does; label the pending alfa traces before trusting the
check. Log and alert only (ban-vl 0). The human model's fastest hand (18 CPS, `legit-highping-200ms-25min`) does it
11 times in 4 hours of clicking (`docs/research/margin-audit-2026-12-22.md`).

## AutoClickerJ (a fast delay with a bounded drop; 2026-12-19)

Some clickers draw a fast delay and add a "drop" to some clicks. At tick resolution that is one or two common
gaps (1-2 ticks at 12-20 CPS) plus a shelf at 3-4 ticks that stops dead: autoclicker-cheat-18 has 26 gaps of 3 ticks, 20
of 4 and none of 5-20 in 415. A hand's slow gaps are hesitations that thin out tick by tick (delta002: 71, 38, 12, 17,
8, 18 gaps of 3-8 ticks). Every 10 intervals the last 200 (within series, as for D) are judged at 10+ CPS: a gap `g` of 3-6 ticks, at least 2 above the most common gap, with at least 8 intervals and at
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
| Human references (delta002, Charli `LEGITCPS`, Bravo1 `autoclicker-human-01`); `backtrack-cheat-01` (clicking not known) | 0 | 0 |
| autoclicker-cheat-17 / -18 / -20 | 7 / 21 / 14 | 4 / 18 / 11 flags; confirmed after 360 / 250 / 280 intervals (23-31 s) |
| `backtrack-cheat-02` / `-03` (a light clicker, shelf at 4) | 5 / 10 | 2 / 7 flags |
| Synthetic `sim-autoclicker-drop-15-20cps` (50-67 ms, 12 % drops of 75-130 ms) | - | 29 flags |
| autoclicker-cheat-21 (8-12 CPS), autoclicker-cheat-01 to -15 and -19, LiquidBounce log-normal (simulated) | 0 | 0 (no shelf above the mode, or below 10 CPS) |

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
9 come from `legit-highping-200ms-25min` and `legit-sneak-ceiling-02` (16.7 CPS in a
parkour trace), whose clicking is not known either. The only sure hand references are delta002, Charli `LEGITCPS` and
`autoclicker-human-01`, all below 11 CPS (`backtrack-cheat-01`, `fakelag-cheat-01` and `-02`, see H's margin 3, probably had a clicker on).

Since 2026-12-19 the seven traces list `~AutoClicker` in `corpus.tsv` (a legit trace recorded with that family's cheat
on): CorpusTest lets the AutoClicker family fail them and no other, and SimulatorTest counts their AutoClicker flags as
detections, not false flags. That freed H (margin 3). D (`legit-sneak-ceiling-02`, 81 of 100) and I (the same trace)
stay until its clicking is known; with it marked too, D could go to about 0.74 (`legit-alfa-standing-downlink-lag`, 73)
and I to 7. Hand traces at 11-16 CPS are still the missing reference for all of them.

**Unknown clicks (2026-12-26).** Nobody knows whether an autoclicker was on in `keepsprint-cheat-01` to `-05`, `legit-sprint-held-01` and
`legit-staircase-stack-1`/`-2`. They list `?AutoClicker`: what the AutoClicker family does there counts neither as a false
flag nor as a detection (CorpusTest, SimulatorTest, the Grim benchmark, the margin audit), nor do the simulated fights with
the clicks fitted to `trace6` (`HumanClicks.UNKNOWN`). Do not use them to tune an AutoClicker check. For every other
family they are what they were.

## Red team

What the clicker attacks in `RedTeam.java` changed here:

- **A clicker held only for combos (2026-12-20).** E, G and H started over after every 3 s without a click. G and H now
  keep window, blocks and run until a 30 s pause, like D and J. E keeps its window and run too, and a 3 s pause
  restarts only the judgement step: keeping the step as well failed `legit-highping-200ms-25min`. Windows faster than
  20 clicks/s still start over, or a hand that drags in bursts would fail.
- **H: a long gap reached once is a hesitation (2026-12-20).** A drawn delay reaches its upper bound again and again, so
  a longest gap above 4 ticks counts as a bound only when the block reaches it 3+ times. Before, simulated hands without
  hesitations failed (Gaussian 140 ± 40 ms: 70 of 400 blocks, now 8 and never confirmed).
- **Clicks around a dig (2026-12-22, #326).** Every swing within 6 ticks of any `C07` was left out, so a click on the
  ground or a sword block hid the clicks around it. A-H and J now count every left click (see "What counts as a click").
  H asks for twice the blocks where a block has such a click, I does not count them (a button held on a block swings in
  every tick), and G counts one as a gap twice as long. H's rule came from `legit-sprint-held-01`, whose clicks are
  unknown now (below): it stays until a trace of a known hand at that speed settles it.
- **Short fights with long breaks (2026-12-22, #326).** Windows outlast a break of 30 s+, but a failure over a break needs
  a longer run, because a hand is rested in every fight. A shorter run neither fails nor passes:

| Check | Run within a fight | Over a break of 30 s+ | Longest run of a simulated hand over breaks |
|---|---|---|---|
| D | 1 (100) | 10 (190) | 3 |
| E | 5 (140; 25 (340) for a beat) | 40 (490) | 26 |
| G | 8 (170) | 24 (330) | 18 |
| H | 3 blocks (150; 6 with clicks around a dig, a shortest gap of 0 ticks or a beat) | 9 (450) | 8 |
| J | 4 (230) | 25 (440) | 11 |

The last column is the longest run in 5,040 sessions of 60 fights (seven fitted hands, fights of 2-15 s, breaks of
31-60 s): no confirmed flag.

**Known false-positive risks.** E passes `legit-highping-200ms-25min` with 4 of 5 judgements in a row. The hand model says
E can flag a very steady hand in many short fights less than 30 s apart, and E and H a hand on obsidian that keeps
one rate to 8-26 ms for minutes. No real trace looks like either; a long legit trace of a fast, steady clicker decides
whether they need more evidence.

## Modern servers (from 2026-12-22)

On a modern server (every client, no position needed) clicks are counted from the packets of 1.21.11:

- An attack counts as the click, its swing directly after it does not count again. A swing that belongs to a right click
  (`USE_ITEM_ON`, `USE_ITEM`, 1.15+ `INTERACT`), to a drop or to a dig is no click.
- The server's blocks are not read yet, so `DigState.endUnseenDig` follows a dig by the client's own rules: a client
  that digs swings in every tick, so a tick without a swing, or with an attack, has ended it. A block that breaks at once
  (START alone) is one click.
- `ResumedDig` (a held button that goes back to its block) looks from the eye at the player's current `scale`. Before, a
  legit player the server had resized gave AutoClickerI in the packet fuzzer.

Measured: 2,000 fuzzed connections 0 flags; on a real Paper 1.21.11 a click in every tick gives AutoClickerD, E and I,
hands at 9 clicks a second none.
