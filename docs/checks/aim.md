# AimA-AimO (aim heuristics, AimAssist, GCD fix, one-frame turns, smoothing without momentum, combat acceleration entropy, frozen pitch)

Heuristics on combat rotations of the kind other anticheats run in their "aim" checks (Vulcan, Karhu, Grim's aim
processor; ideas only, our own code). A rotation is judged while the player attacked within the last 20 ticks; ticks
with a server-set rotation, spectator/camera spans and riding are skipped. Each limit sits just above the most any
human did in 145 traces (corpus and `/mnt/project-files/traces`, 2026-11-22). New checks: alerts and
`violations.log` only (ban-vl 0); the limits are to be tuned with aim-cheat traces.

GCD (rotations that are not whole mouse steps of the player's sensitivity) is KillAuraD; one-tick snaps onto the
target are KillAuraF; jump-to-target-and-back is KillAuraG (`docs/checks/killaura.md`).

Code: `core/.../check/killaura/AimHeuristics.java`, run by `KillAuraChecks`. Unit tests: `AimHeuristicsTest`.

| Check | Fails when | Human maximum in 145 traces | Targets |
|---|---|---|---|
| AimA | the yaw turns (1+ degree each, same direction) with a constant non-zero acceleration (within 0.02 degree) 4 ticks in a row | 2 | auras/aim assists with linear easing |
| AimB | each yaw turn is the same fraction of the previous one (within 0.01) 4 ticks in a row | 2 | exponential "smooth" rotations (turn k % of the remaining angle) |
| AimC | while the attacked player's horizontal angle moves 1+ degree per tick, the yaw follows it within 0.05 degree 4 ticks in a row | 2 | aim lock / tracking aim assist |
| AimD | 6 of the last 20 combat yaw turns of 0.5+ degree are the exact same float; 9 from about 102 % sensitivity (from about 130 % only turns of 8+ mouse steps) | 4 | fixed-speed rotations |
| AimE | the pitch aims at the same height on the attacked player (within 0.001 block) at a distance changed by 0.02+, 3 times within 200 ticks | 1 per trace | auras computing pitch with `atan2` to a fixed point |

Buffer: a failure weighs 2, a pass takes 0.02, threshold 3.5 (a second failure within 25 passes is confirmed).

## Measured (2026-11-22)

- All legit traces and every cheat trace without an aim cheat: **0 failures** on AimA-E.
- `killaura-snap-alfa-01` (rotating aura that aims at 1.52 blocks above the feet): AimE 1 failure (not confirmed);
  KillAuraF catches it.
- Vape AimAssist (`aimassist-vape-adaptive-closest`, `killaura-vape-angle25-aimassist`): 0. It moves in whole mouse
  steps with irregular sizes and looks like a human on all five.
- No trace yet holds an aura with smooth (linear/exponential) rotations, so A, B and C have only unit tests on the
  cheat side.

**AimD by sensitivity (2026-12-22).** The coarser the mouse step, the fewer counts a hand's turns differ by, and the more
of them are equal by chance. The first grid (2026-12-20) had no sensitivity between 100 % and 150 %; the live test's legit
fighter at 120 % found the gap. Simulated hand, 16 two-minute fights each, fights with a confirmed AimD at 60 / 144 / 300
FPS, and slow fixed-speed auras (1 and 2 degrees per tick) caught in 8 fights:

| Equal turns | 100 %: hand | 100 %: auras | 120 %: hand | 120 %: auras |
|---|---|---|---|---|
| 6 (before) | **0 / 0 / 1** | **7, 0** | 10 / 16 / 16 | 8, 8 |
| 7 | 0 / 0 / 0 | 6, 0 | 2 / 6 / 11 | 8, 7 |
| 8 | 0 / 0 / 0 | 3, 0 | 0 / 0 / 3 | 8, 3 |
| 9 | 0 / 0 / 0 | 0, 0 | **0 / 0 / 0** | **8, 0** |

`AimSensitivityTest` now covers 104, 120 and 130 %. Faster auras close the angle in one or two ticks, so their turns differ;
they are the other checks' part at every limit. At 100 % the limit stays 6: with 7 a hole of the red team's
`aim-assist-yaw-only` grows, and the hand fails 1 fight of 48. Real players in the corpus are all at 87 % or less (limit 6,
unchanged).

## Known false positives and risks

None in the traces. Risks: cinematic camera / OptiFine zoom smoothing turns towards a target (exponential-like, AimB);
a player strafing in a perfect circle around a still target (AimC). Both need the exact float pattern 4 ticks in a
row. Wanted: Slinky KillAura smooth (S5/S6), AimAssist from other clients against a moving target, and a legit
trace with cinematic camera in combat.

## AimF: crosshair that never crosses through the target (2026-11-30, reworked 2026-12-19)

A hand that moves the crosshair towards a player's centre now and then carries on past it; an aim assist pulls
towards the centre while the crosshair is near the player, so it slides in and stays on its own side. Code:
`OvershootCheck`; unit tests `AimAssistTest`.

**Approach.** In combat (an attack within 20 ticks), the attacked player 1-6 blocks away (client view, first branch),
the yaw at least 4 degrees off the centre of the player (at close range that is still inside the hitbox). It ends
within 11 ticks when the yaw is within the hitbox (`atan(0.4 / distance)` of the centre) or has crossed the centre.
Only slow ends are judged: the yaw turned less than half a hitbox half-width in that tick (a fast flick crosses for
anyone). It **crosses through** if, in that tick or the 7 after it, the yaw lies more than **half** a hitbox
half-width past the centre on the other side. A server rotation, another target, riding, spectator or an unknown look
drops it.

**Rule.** Of the last **150** judged approaches, at most **4** cross through: failure (the window starts over).
Otherwise each approach passes. Buffer as AimA-E (a failure weighs 2, threshold 3.5): a second failure within 25
approaches of the refilled window is confirmed.

**Why 150 and half a half-width (2026-12-19).** Live false positive: alfa (legit) "crossed through the target in only
1 of 30 slow approaches (legit: at least 2)". The old rule (past the far edge, at most 1 of 30) rested on 15 legit
traces whose least was exactly 2. alfa's own Drip velocity/backtrack traces (aim untouched by the cheat) cross the far
edge in only 7-14 %, Vape AimAssist in 0-3 %: at 30 approaches that cannot be told apart, and the old rule failed
alfa's style about once per 40 approaches. Measured with `AimOvershootDumpTest` (every slow approach of corpus,
archive and project traces; worst case = block bootstrap of a trace's approaches to 200,000):

| Crossed through = past the centre by | Least legit share (83 traces without aim cheats) | Vape AimAssist adaptive / angle 25 / KillAura low angle |
|---|---|---|
| a whole half-width (old) | 7.2 % (alfa `velocity-drip-h0`) | 0 % / 2.3 % / 2.7 % |
| half a half-width (new) | 14.5 % (alfa `velocity-drip-h0`), Charli LEGITCPS 16.7 % | 2.8 % / 7.0 % / 2.7 % |

| Rule | Worst legit trace, failures per 1,000 approaches | AimAssist adaptive / angle 25 / low angle: median approaches to the first failure |
|---|---|---|
| old: past a half-width, at most 1 of 30 | 23.6 | 29 / 29 / 29 |
| past half a half-width, at most 3 of 120 | 0.105 | 119 / 1034 / 139 |
| **past half a half-width, at most 4 of 150** | **0.020** | **149 / ~1000 / 149** |
| past half a half-width, at most 5 of 150 | 0.065 | 149 / 942 / 149 |

A fight gives 30-55 slow approaches a minute, so AimF judges after 3-5 minutes of fighting and catches an
adaptive-style assist within 5-10 minutes; a fast assist (angle 25) is left to KillAuraI/AutoClicker. The corpus
AimAssist traces are 36-43 approaches long, so AimF no longer judges them (simulator: AimF 1 -> 0 on Vape AimAssist
adaptive/angle 25 and KillAura low angle 180 ms, and on alfa's/Charli's Drip velocity, lagrange and backtrack traces,
the Vape KeepSprint 0.65 live2 and Hitbox lag75 traces). CombatScoreA (removed 2026-12-21) lost the aim evidence on the same traces
(alfa velocity h0 delay3 24 -> 11, Charli test3 23 -> 10, lagrange 15 -> 3). 0 legit failures before and after.
Wanted: 10+ minutes of fighting with Vape AimAssist (own clicks) and the same player legit (AA1/AA2 in
`/mnt/project-files/traces/AIMASSIST-TRACES.md`).

Tried and dropped: counting only approaches that start outside the hitbox leaves 2-4 approaches per Vape trace;
splitting by distance or entry speed does not separate alfa from the assist (both cross the centre least when the
target drifts into a still crosshair).

**Review (2026-12-20).** A swing + attack on an entity id nobody has (or a player the client has not spawned) once per
approach made the attacked target unknown and dropped every approach; the same attack every 6 ticks kept AimJ's runs
too short to judge. AimF, AimI, AimJ, KillAuraG and KillAuraN now follow the first player of the tick's attacks that the
client knows (`AimEvasionTest`). **Not caught:** an assist that carries the crosshair half a half-width past the centre
on purpose on 1 approach in 20 (5 % > the 4 of 150 allowed): the crosshair never leaves the player.

## AimG: sensitivity only changes in fights (2026-11-30)

`RotationCheck` (KillAuraD) learns the mouse step from calm pitch changes (no attack within 20 ticks). AimG learns a
second step from the pitch changes near fights (an attack within 20 ticks) with the same estimator (`MouseStep`) and
compares the two each time the fight's step is fitted: equal within the pitch rounding (3e-4 degrees, plus `margin`
times the step) passes, anything else fails. A mouse keeps its sensitivity in a fight; an aim assist that rounds its
turns to a mouse step of another sensitivity ("GCD fix" with a fixed or wrong sensitivity) moves the fight's step and
only there. A change of the calm step (the player changed sensitivity) restarts the fight's estimate. From 2026-12-06 a
fight step that is a whole multiple of the calm one passes too (the fight's window held no one-step change: the same
mouse, and its turns are whole calm steps anyway); a step between multiples still fails.

**Fixed 2026-12-20 (live test, two legit players).** A few glides of a zoom or cinematic camera between the fight's
mouse turns (pitch changes of 0.007-0.04 degrees) left too few samples on the real step, so the estimator fell to a
whole fraction of it: 0.15000 / 9 and 0.11831 / 12. Both failed. A fight step that is the calm step / n (n >= 2,
within n times the rounding) is no longer judged: it is the same mouse plus odd samples. An assist rounding to another
sensitivity lands on such a fraction only by chance; its turns that are not whole calm steps stay KillAuraD's.

**Measured.** 7,096 comparisons in 199 traces: **0 failures**. Every trace's fight step equals its calm step.
Vape AimAssist cannot be judged here: its traces hold no calm rotations, and its turns are whole steps of the
player's own sensitivity (it adds whole mouse counts), so AimG is aimed at clients that round to a fixed
sensitivity. An assist whose turns are not whole steps at all is KillAuraD.

## AimAssist ideas tested 2026-11-30, not built

Measured on the same traces with `RotationDumpTest` dumps (combat = an attack within 10 ticks):

- **Pitch held still while the yaw moves** (assists that only pull horizontally): Vape 1.2-1.5 % of combat yaw turns,
  legit 1.4-33 %. No separation.
- **Small turns towards the centre** (1-2 mouse steps while near the target): towards the centre 56-64 % for Vape,
  42-67 % for legit. No separation.
- **Share of tiny turns** (1-2 mouse steps of all combat turns): Vape 10-19 %, legit 3-12 % (alfa at low sensitivity
  12 %). Promising only against the player's own calm baseline; needs traces with calm play and AimAssist from one
  player.
- **Sensitivity from the GCD in combat vs outside** for Vape: identical (it adds whole mouse counts). Built as AimG
  for other clients.

**Fitts' law (2026-12-17, not built).** Throughput of target acquisitions (index of difficulty per second): legit
6.1-9.1 bit/s, Vape AimAssist 7.1 / 9.8 / 12.8 with only 5-19 acquisitions per trace (the assist keeps the crosshair
near the player). The pure AimAssist trace sits inside the legit range. Details: `docs/research/motor-coupling.md`.

## AimH: turns that are a fixed share of the angle left (2026-12-05)

Smoothed aim (aura "smooth" rotations, AimAssist with a speed) turns each tick by a share `k` of the angle left
between the yaw and the target: `turn = k * error`. AimB only sees this against a still target (the turns then shrink
by `1 - k`) and without rounding; AimH fits the share directly, so a moving target and turns rounded to whole mouse
steps ("GCD fix") do not hide it.

**Rule.** In combat (an attack within 20 ticks), with the attacked player 1-6 blocks away, every tick whose previous
yaw was at least 5 degrees off the player's centre and that turned towards it joins a run if one least-squares share
`k` (0.05-0.95) explains every turn of the run within one mouse step (KillAuraD's learnt step) plus 0.01 degree.
5 such turns in a row fail. Not judged before the mouse step is known (calm rotations first), on server rotations,
target changes, riding or spectator.

**Measured (202 traces, 2026-12-05):** 17,562 judged turns, **0 failures**. Longest run of legit traces 3, of all
traces 4. Vape AimAssist is not proportional (runs of 3). **Simulated** (`AimAssistTest`, player strafing at 0.15
block a tick 2 blocks from the target, turns rounded to whole mouse steps): a fixed share 0.3 fails, a share drawn from
0.28-0.32 each tick fails, shares of 0.1-0.7 with up to 4 mouse counts of noise pass.

**Pauses and passes (2026-12-06, review B5/C11).** A tick without a yaw turn no longer ends the run: up to 2 such
ticks in a row are skipped (a slow assist that turns every second tick, or rounds a share under half a mouse step to
0, broke every run before). Only a turn away from the target, 3+ idle ticks, an angle under 5 degrees or a target
change ends it. A run that breaks no longer lowers the buffer for free: only a turn that no share explains on its own
passes. Measured on all corpus + project traces: legit runs unchanged (max 3; with a run of 3 the same traces fail
as before, plus 2 more failures on Charli's velocity test 3, which already had runs of 4); 0 failures at 5.
`AimAssistTest`: a share of 0.2 turned only every second tick now fails (passed before); hand-like shares with the
same pauses pass.

**Not caught by this rule:** smoothing with a share that varies more than a mouse step's worth per tick (the second rule
below), or a capped constant turn speed (exact repeats of that speed are AimD).

### Second rule: a turn onto a player at full speed from its first tick (2026-12-22, #243)

Code: `TurnStartCheck` (own buffer, same `AimH` settings), run by `KillAuraChecks`; unit tests `TurnStartTest`;
simulated aura and hand `AuraSimulation` (core `testFixtures`).

**Idea.** The first rule needs one fixed share. Smoothing that draws a new share every tick, towards a point that
wanders over the player, leaves no tick-to-tick pattern, plays whole mouse counts out over the frames, and passed every
Aim check. It still turns by a share of the *whole* angle in its very first tick, so that tick is the fastest of the
turn. A hand starts somewhere inside a tick and has to speed up: its largest turn comes in the second tick or later.

**Rule.** A move is a row of ticks whose yaw turns 1+ degree the same way after a tick that did not. It is judged when
it turned 25+ degrees, 15+ of them in one tick, ended on a player 1-6 blocks away (inside the box plus 2 degrees) and
that player was attacked during it or within 20 ticks. It started at full speed when its first tick is its largest turn
and covered at least the share of the move that the second covered of the rest. It started as a hand's when the largest
turn came 1-3 ticks later. Anything else says nothing: a hand's quick flick with a correction behind it, or a flick over
in two ticks (a real one covered 97 % in its first). While 7 of the last 12 judged moves started at full speed, each such
move fails. A failure weighs 2, threshold 3.5, decay 0.02: the second failure confirms. Alerts only, as AimH.

A tick closer than 35 ms to the one before leaves the move out: below about 40 FPS a tick gets the mouse of one frame or
of two, and a hand can seem fastest at once. A server rotation, riding, spectator or an unknown look drops the move.

**Measured (2026-12-22, corpus + archive):**

| Moves | At full speed | Most in 12 | AimH |
|---|---|---|---|
| Real, 48 traces without an aim cheat (legit, network, reach and velocity tests) | 1 of 204 | 1 | 0 failures |
| Real, Vape HitFlick 180 degrees / a snapping aura / Vape AimAssist | 9 of 25 / 3 of 4 / 2 of 7 | 6 / 3 / 2 | 0 (short traces) |
| Simulated hand (`AuraSimulation`), 10 profiles (20-240 FPS, 1-3 opponents), 24 sessions of 10 minutes each | 1-13 % | 3 | 0 of 240 sessions |
| The 14 hands of #305, fitted to the legit corpus, against the same moving opponents, 30-240 FPS, 12 sessions of 10 minutes each | 0-8 % | 6 (the fastest hand at 30 FPS; the others up to 4) | 0 of 840 sessions |
| Simulated aura, random share 0.2-0.4 to 0.5-1.0, wandering, random or multipoint aim | 63-87 % | 12 | confirmed in 142 of 144 sessions of 10 minutes, half of them within 4 |
| Same, share 0.1-0.6 | 53 % | 12 | confirmed in 43 of 48 |

**The limits.** The first version judged turns of 20 degrees with 12 in one tick. The fitted hands showed why that is
too little: the two fastest have a correction of 12-20 degrees done in little more than a tick, so 15-26 % of their
judged turns started at full speed. At 25 and 15 degrees the worst hand is at 8 % and the auras rise. At 8 % the window
confirms 0.003 failures per 1,000 judged turns, at 12 % 0.03; ten minutes of steady fighting hold 10-30 of them.

The simulated hand follows the corpus: movement time by turn size (25 degrees 3 ticks, 52 degrees 6, 95 degrees 9),
landing error (median 5 degrees), reaction time.

Red team `aura-random-share` (new, ten minutes of fights): 0.28 of the angle per tick is the most the search finds without
a flag, 0.49 without this rule; none of five new seeds passes either.

**Wanted:** a legit fight at about 30 FPS, and a real aura or aim assist with a random share.

## AimI: the same spot on a moving target, hit after hit (2026-12-07)

An aura computes its yaw towards a fixed point of the target (the centre, or a point it picked), so the horizontal aim
error at each hit hardly changes wherever the target moves. A hand chasing a moving target hits all over the hitbox.
Code: `AimSpreadCheck`; unit tests `SpreadSwitchTest`.

**Rule.** At every tick with an attack (first target of the tick, 1-6 blocks away, tracked exactly, no server
rotation, not riding) the direction to the target's centre and the aim error (yaw minus that direction) join a window
of the last 20 hits. When the direction spread (standard deviation) over the window is at least 10 degrees, the error
spread must be above **1.0 degree minus `margin`**, otherwise a failure (the window starts over). Standing still
against a still target is never judged (no direction spread). Buffer as AimA-E (threshold 3.5): the second failure
within 25 judged windows confirms. Alerts only, ban-vl 0.

**Measured (2026-12-07, corpus + 175 project traces, 13,722 judged windows):**

| Trace | Least error spread in a window | AimI |
|---|---|---|
| Every `legit-*` trace and the unlabelled Bravo1/Charli/delta002 tests | 1.45 degrees (Charli test3), labelled legit 2.19 | 0 failures |
| `killaura-snap-alfa-01` (rotating aura) | 0.02 | 4, confirmed |
| `walla-slinky-piercing` (Slinky aura through a wall) | 0.21 | 2, confirmed |
| `reach-vape-3.25`, `reach-vape-3.25-lag75`, `keepsprint-vape-retain0.7` | 0.41-0.80 | 1 each, not confirmed (which aim module was on is not recorded) |
| Vape AimAssist (`aimassist-vape-adaptive-closest`, `killaura-vape-angle25-aimassist`, `killaura-aimassist-lag75`) | 1.02-1.24 | 0 |

`CorpusTest` asserts 0 AimI failures on every legit trace.

**Not caught:** auras that randomise the aim point by more than about 1.7 degrees per hit (uniform noise of +-1.7
degrees has a spread of 1.0), and Vape AimAssist (a human still moves the mouse). Raising the limit towards 1.45 would
catch Vape AimAssist at 1.02 but leaves almost no room over the closest legit window; it waits for more legit traces.
Known risk: a player who tracks a strafing target perfectly for 20 hits in a row; nothing in the traces comes close.
Wanted: `legit-aim-*` traces (AA1 in `/mnt/project-files/traces/AIMASSIST-TRACES.md`) and an aura with a random aim
point.

**Duplicates not built (2026-12-07).** Asked for at the same time and already covered: per-hit reach uncertainty from
ping jitter and interpolation (ReachA judges every transaction branch with the client's 3-step interpolation, slack
1E-6), velocity after a hit with jump reset told apart (VelocityA-F, jump reset modules VelocityE), and hitbox
expansion accumulated over hits (HitboxB with ReachA's 2-in-100 buffer).

## AimJ: reaction time to the target's own moves (2026-12-08)

A statistical model over long windows instead of a fixed pattern. Code: `ReactionCheck`; unit tests
`AimReactionTest`; research harness `AimReactionStatsTest` (`-Daimreaction=<dirs>`).

**Idea.** A hand reacts to what it sees with the eye's and arm's delay; an aim assist reads the rendered target
every frame and turns at once. Each combat tick (an attack within 20 ticks, the last attacked player 1-6 blocks
away, tracked exactly) pairs the yaw turn with the angle the target itself moved, seen from the player's previous
position (the player's own walking is left out, since a hand can anticipate its own keys). Over 400 such ticks
(about 20 s of fighting) the correlation between the turn and the target's motion k ticks earlier is measured for
k = 0-6. Humans: correlation spread over lags 2-6, peaking at 3-5. Vape AimAssist: sharp peak at lag 1, gone by 3.

**Rule.** lead = max(corr lag 0, lag 1) - max(corr lag 3, 4, 5). Fails when lead > **0.30 minus `margin`**. Windows
where lags 0-1 correlate under 0.3 (no tracking at all) are not judged. A server rotation, riding, spectator, an
untracked target or a target change breaks the run of consecutive ticks (the window keeps its sums). A spike (the yaw
leaves by 10+ degrees and comes back within a quarter of that after 1-2 ticks: a silent flick, a hit-flick) is
replaced by the straight line between its ends, so ticks are paired 2 ticks late. Buffer as AimA-E (threshold 3.5):
the second failed window confirms. Alerts only, ban-vl 0. Cost per tick: two `atan2` and 21 multiply-adds, no
allocation.

**Review (2026-12-20).** One silent flick of 45-170 degrees and straight back every 5-20 s swamped the turn variance:
lags 0-1 fell under 0.3 and every window was thrown away unjudged. With spikes straightened the assist fails at every
flick size and rate (`AimEvasionTest`). Measured again (corpus, archive, project traces): largest legit lead 0.20
(`legit-player-lag75-190ms`), Vape AimAssist 0.38 -> 0.44, 0 legit failures. A flat cap on the turn size was tried
first: capping at 10 degrees cost the Vape detection (0.29), at 20 degrees a 19-degree flick still swamped the window.

**Measured (2026-12-08, corpus + 172 project traces):**

| Trace | Largest lead | AimJ |
|---|---|---|
| Every `legit-*` trace (alfa, delta002, Charli, Bravo1, ping 15-340 ms, loss, bad wifi) | 0.19 in the check's windows, 0.27 in sliding windows (`legit-player-lag75-190ms`) | 0 failures |
| All other cheat traces (reach, backtrack, fakelag, velocity, keepsprint with Vape/Drip/Slinky) | 0.20 | 0 |
| `aimassist-vape-adaptive-closest` | 0.38 | 1 failure (not confirmed: the trace holds only 2 judged windows) |
| Vape KillAura traces | not judged (the aura turns without tracking the target's moves) | 0 |

Only 53 windows in all traces were judged (a window needs 400 ticks of fighting one player at 1-6 blocks), so the
limit rests on few legit windows; `CorpusTest` asserts 0 AimJ failures on every legit trace. Simulated
(`AimReactionTest`): an assist that closes 80 % of the angle to the last rendered position each tick fails and is
confirmed; hands reacting after 3-5 ticks with 1 degree of jitter pass.

**Not caught:** an assist that waits one extra tick before turning (peak at lag 2 sits inside the human band), and
auras that do not track the target's movement at all (KillAuraF/HitboxA and AimI cover those). Known risk: a
player who predicts a target's strafe perfectly; the closest legit window is 0.27.

**Generic distribution statistics measured first and not built.** On combat yaw turns over 200-tick windows (422
legit windows, 19 legit traces; aim cheats: Vape KillAura/AimAssist, alfa's aura, Slinky through walls):

| Statistic | Legit range (min-max) | Aim cheats (median per trace) |
|---|---|---|
| Excess kurtosis | 0.7-89 | 2.9-68 |
| Entropy (bins of 1/8 SD) | 0.8-4.8 bit | 1.7-4.2 |
| Normalized jerk (SD of 2nd diff / SD) | 0.42-2.30 | 0.44-2.14 |
| Lag-1 autocorrelation | 0.02-0.90 | 0.20-0.90 |
| Share of zero turns | 0.005-0.84 | 0.08-0.62 |
| Pitch/yaw SD ratio | 0.03-3.07 | 0.23-2.91 |

Every cheat sits inside the legit range on each statistic. A Mahalanobis distance over ten of them together
(leave-one-trace-out on legit) gives legit windows up to 12.2 and the cheat traces a largest window of 4.2-12.5: no separation either. The spread
between players, sensitivities and pings is larger than the difference an aim cheat makes, so a model of the
rotation distribution alone cannot judge without a per-player baseline. Only measures tied to the target's motion
(AimI's error spread, AimJ's reaction time) separate.

## AimK: turns on the float of a GCD fix (2026-12-19)

Code: `MouseFloat` (the exact sensitivity from the floats) and `GcdFixCheck`, run by `RotationCheck`; unit tests
`GcdFixTest`; research tools `RotationFloatStatsTest` (`-Drotfloat=<dirs>`) and `GcdFixReplayStatsTest`
(`-Dgcdfix=<dirs>`).

**Idea.** The 1.8.9 client adds `(double) ((float) counts * f1) * 0.15` to the float yaw and pitch once per frame and
rounds to float after every frame. A GCD fix makes an aura's turn whole mouse steps (so it passes KillAuraD and AimG),
but adds it once per tick to the last sent angle, in its own arithmetic:

| Formula (`a` = last angle, `k` = steps, `f = sensitivity * 0.6F + 0.2F`) | Seen in |
|---|---|
| `a ± k * (f * f * f * 1.2F)`, all float | older LiquidBounce, Tenacity, most skids |
| `a ± k * ((float) pow(f, 3) * 1.2F)`, all float | LiquidBounce legacy (`getFixedSensitivityAngle`) |
| `a ± (float) (k * f1 * 0.15D)` / `(float) (a ± k * f1 * 0.15D)` | Rise-style step in double |
| `a ± (float) (k * fd^3 * 1.2)` / `(float) (a ± k * fd^3 * 1.2)`, `fd` in double | double sensitivity |

For most turns the fix's float is the float one frame of the mouse makes. On "telling" turns (about 10 % of pitch
turns of 4+ steps, 2 % of yaw turns, under 1 % of small turns; 100-130 per minute of fighting) it is a neighbouring
float. A mouse lands there only by chance (several frames per tick spread its float over a few ulps; at 20 FPS or
less it lands on the one-frame float, never on the fix's), an aura with that fix every time.

**Sensitivity.** Found from calm pitch changes: every slider position `k/142` and every two-decimal value from
options.txt whose single frame of whole counts misses a change by more than 40 ulps is ruled out; after 8 changes the
one left is locked (0 % and 200 % have `f1` exactly 64 apart: the larger is kept). 3 misses in the last 8 start over.
Every corpus player sits exactly on a slider position (alfa 30/142 and 20/142, delta002 20, Charli 62, Bravo1 30).

**Rule.** Per formula, telling turns in fights (an attack within 20 ticks) fill windows of 32; a window fails when
`margin` (0.875, 28 of 32) landed on the formula's float. A formula is judged only once the player's own calm turns
missed its float 4 times by a few ulps (any calm turn) and at most 75 % of the last 16 telling calm turns landed on
it: a client that itself turns once per tick in that arithmetic never misses and is never judged. A failure weighs 2,
threshold 3.5, decay 0.01: a second failed window within 50 passes confirms. Alerts only, ban-vl 0, no mitigation.
Cost: up to 6 float formulas per axis per tick, no allocation.

**Measured (2026-12-19, corpus + archive, 178 traces):**

| Run | AimK |
|---|---|
| Every trace as recorded (legit at 15-340 ms, loss, bad wifi; all cheat traces incl. Vape aura and AimAssist) | 2,073 windows judged in 49 traces, 0 failures. Most turns on a fix's float in one window: 18 of 32 (mean 5.5) |
| The same traces with every fight turn made by a GCD fix from the real turn (`GcdFixReplayStatsTest`), 34 traces with 1+ minute of fighting | float formulas 28-29 of 34 confirmed (median 47 s after the trace starts), `(float) (a ± k * f1 * 0.15D)` 26, double sensitivity 30 (median 25 s) |

The 4-6 traces not confirmed have under ~10 s of calm (the formula is never armed) or almost no turning in fights
(velocity tests). Simulated (`GcdFixTest`): a mouse at 20-1000 FPS at three sensitivities 0 failures; every formula
that differs from vanilla at that sensitivity fails and confirms; a client turning once per tick by a formula is never
judged; a sensitivity change is found again.

**Margin tried at 25 of 32 (2026-12-22), kept at 28.** Legit windows of the corpus hold at most 18, but the simulated
hand reaches 21-28 at some sensitivities (106 %, 150-200 %): there a turn spread over a few frames often rounds to the
float of the fix. Since then a window must also lie four standard deviations over the share of the player's own calm
turns on that float (`byChance`); at most sensitivities that stays under 28.

**Sensitivity search (2026-12-20).** A calm pitch change that no candidate makes at all (no whole count of any
sensitivity) is skipped: it neither misses nor rules anything out. Before, tiny pitch nudges (0.0055 degrees every 4th
calm tick) kept the sensitivity unknown, so AimK and AimL never judged. While a new search runs, AimK and AimL keep
judging by the sensitivity found last (turns of another sensitivity are no whole counts of it, so a wrong one passes).
Not caught: nudges of whole counts of another sensitivity from the join on, so that none is ever found.

**F8, the client's float profile.** `/ac info` shows the sensitivity found, the share of calm turns of 4+ steps whose
float is 2+ ulps from one frame (turned over several frames; legit 2-85 %, 0 % only at 20 FPS or less or for a client
that turns per tick), and how often telling calm turns landed on a fix's float (legit 4-42 %). A client landing on one
formula every time in calm turns per tick in that arithmetic (a modified client, or an aura that is also active
outside fights). Shown for staff, not judged on its own.

**Not caught:** fixes that emulate the mouse frame by frame (several angle updates per tick) and aim assists that move
the real mouse (Vape AimAssist): bit-exact vanilla. Whole counts in one frame per tick (no fix at all) are AimL. `(float) (a ± k * f1 * 0.15D)` at exactly 100 % sensitivity
(`f1 = 1`: vanilla's float). An aura that also turns the same way in calm closes its own gate. A first fight right
after joining is judged only after enough calm turns.

**Known risks:** a client mod that turns once per tick in a fix's arithmetic only in fights (none known). FPS drops in
fights lower a mouse's matches (one frame lands on vanilla's float), they never raise them. Needs a real GCD-fix aura
trace (LiquidBounce or Rise KillAura with "GCD fix"/"sensitivity fix").

## AimL: whole mouse steps in one frame per tick (2026-12-20)

Code: `OneFrameCheck`, fed by `GcdFixCheck` (same turns, same sensitivity from `MouseFloat`); unit tests
`OneFrameTest`; research tool `GcdFixReplayStatsTest` (`-Dgcdfix=<dirs>`, run "one frame").

**Idea.** The red team's biggest hole (2026-12-19) was an aura that turns a drawn share of the angle each tick and
sends it as whole mouse counts through `Entity.setAngles`, once per tick: whole steps of the player's own sensitivity on
vanilla's own float, so KillAuraD, AimG and AimK pass it (83 % of the angle per tick went unflagged). A mouse adds its
counts frame by frame and the float is rounded after every frame, so above 20 FPS a turn of 2+ counts usually lands an
ulp or more off the float one frame of the same counts makes (`MouseFloat.yawFrame`/`pitchFrame`). The aura lands on
the one-frame float every time.

**Rule.** A telling turn is one axis of a tick that turned 2+ whole counts of the found sensitivity and lies within 40
ulps of one frame of them (a mouse turn); yaw only while 160 of its ulps are under one step. Between attacks (one within
10 ticks before and one within 10 ticks after) a run of `margin` (300) on the one-frame float fails: each telling turn
on it adds 1, one off it passes (decay 0.01) and takes 100 off the run (floor 0). Turns at the edge of a fight (the hand turning towards or away from
it) and ticks without a turn neither break nor lengthen a run, so a run goes on over the next fight. Judged only while
at least 25 % of the last 32 telling calm turns (no attack within 20 ticks; 16 seen at least) were off the one-frame
float: a client at 20 FPS or less turns in one frame anyway and is never judged. A failure weighs 2, threshold 3.5: a
second failed run within 50 off-frame turns confirms. Alerts only, ban-vl 0, no mitigation. Cost: one float compare
per axis on top of AimK's arithmetic, no allocation.

**Margin 300 and "between attacks" (2026-12-20, review).** At 96 a hand fighting at a steady 21-22 FPS while calm play
ran at 60 FPS failed (one tick in ten or twenty has two frames: 1-3 % of the turns off one frame). With 300 and only
turns between attacks, `OneFrameEvasionTest` holds 22-30 FPS fights for 10 minutes at 0 violations; once-per-tick
counts are still confirmed within 3 fights of 20 s at every sensitivity. Longest run between attacks on all corpus,
archive and project traces: 22.

**Leaky run (2026-12-20, review).** One off-frame turn used to start the run over, so an aura that spread one tick's
counts over a few frames every ~280 turns never reached 300. Now an off turn costs 100: legit runs at a steady 22 FPS
(1-3 % off) reach 171-243 instead of 171-205 (`OneFrameEvasionTest`, 0 violations); an aura needs an off turn every
~110 turns to stay under (`auraWithARareMouseLikeTickIsConfirmed`: one every 120 ticks is confirmed). Every 40 ticks
still evades; that is AimF/AimI/AimJ's.

**Measured (2026-12-20, corpus + project traces; per-turn dump of 214 distinct traces, then `KillAuraChecks` on 294
trace runs):**

| Traces | Telling turns off the one-frame float | Longest run on it in fights |
|---|---|---|
| Every `legit-*` trace, calm | 43-95 % | |
| Every `legit-*` trace, fights | 48-86 % | 11 (delta002), 19 (alfa's Drip velocity test, aim untouched) |
| Cheat traces without a once-per-tick aim (Vape/Drip/Slinky reach, backtrack, FakeLag, velocity, KillAura, AimAssist) | 58-90 % in fights | 12 |
| `fakelag-vape-dynamic300` (a fight at about 20 FPS: one frame per tick, 1-2 off per 32) | 59 % in fights | 47 |
| `KillAuraSimulation` SMOOTH through mouse counts | 0 % in its fights | 190-220 (one fight) |

AimL as recorded: 106 traces judged, **0 failures**. With every fight turn of the same traces replaced by its whole
counts in one frame (`GcdFixReplayStatsTest`, "one frame"): 35 of the 40 traces with a minute of fighting or more
confirmed (median 14 s after the trace starts); the other 5 have under 16 telling calm turns (never armed) or a single
long run. Simulated (`OneFrameTest`): a mouse at 20-1000 FPS at sensitivity 0-200 % and every legit
`KillAuraSimulation` profile (stutters, cinematic camera, zoom, teleports, yaw 4,000 and 3,000,000) 0 failures; a client
at 20 FPS everywhere is never judged; once-per-tick counts at every sensitivity and SMOOTH at shares 0.05-1.0 confirm.
Red team: `aim-smoothing-mouse` 0.826 -> 0.016 of the angle per tick (caught above by AimD and AimL), the same floor
as the GCD-fix variant.

**Not caught:** an assist that spreads its counts over the frames of the tick (Vape AimAssist; the red team's
`aim-smoothing-frames`): bit-exact vanilla, so it is left to AimF, AimI, AimJ, KillAuraI and (from 2026-12-20) AimM. An assist that adds its
counts once per tick on top of a hand that keeps turning (the hand's frames put the sum off one frame). An aura that
also turns once per tick in calm closes its own gate (as for AimK). A yaw made huge once in calm (36,000: the yaw float
gets too coarse to tell frames apart) with pitch turns under 2 counts. Skipping turns on some ticks does not help: each
tick it turns is still one frame.

**Known risk:** fights at about 21 FPS or less while calm play runs clearly above 25 FPS (nearly every fight turn is one
frame). Closest real case: `fakelag-vape-dynamic300` (a fight at about 20 FPS), a run of 47 in fights before the
review, now under 22 between attacks. A player at 20 FPS everywhere is not judged.

## AimM: a share of the angle closed each tick, without a hand's momentum (2026-12-20)

Code: `CorrectionCheck`, run by `KillAuraChecks`; unit tests `CorrectionTest`; research tool `AimCorrectionStatsTest`
(`-Daimcorrection=<dirs>`, `-Daimcorrection.sim=true` adds the simulated assist at a grid of shares and noise).

**Idea.** The red team's last open aim hole (2026-12-20): a smoothing assist that plans each tick's turn from the angle
left to the target (a share of it plus noise) and plays its whole mouse counts out over the frames of the next tick
(`aim-smoothing-frames`, what an AimAssist that adds to the mouse delta of every frame does). Every turn is bit-exact
mouse arithmetic, so AimK and AimL cannot see it, and with 2-3 degrees of noise per tick AimD, AimH and AimI pass it at
any share (100 % of the angle per tick went unflagged). What is left is the controller: the assist's turn depends on
the error alone, while a hand carries on from its last turn (the arm's inertia) and closes the error slowly. A
least-squares fit of the yaw turn on both separates them:

`turn(n+1) = share * error(n) + momentum * turn(n) + target motion of ticks n-1, n, n+1 + constant`

`error(n)` is the angle from the yaw to the attacked player's centre at tick n (client view, first branch), the target
motion terms take out tracking (a hand following a strafing target, or its own strafe). The score is share minus
momentum.

**Rule.** Between attacks (one at most 10 ticks before and one at most 10 after; ticks are judged 10 ticks late for
that), with the last attacked player 1-6 blocks away and tracked exactly, a tick joins the fit when the error at the
tick before was at most 10 degrees (flicks onto the target are left out) and the turns into it and the two ticks before
it were all there. A tick without a turn (no frame before it at low FPS or in a stutter, or a still hand) only starts a
new run: the turn after it covers two ticks and the start of a movement looks like a correction without momentum (the
first version without this failed every simulated client under 20 FPS and several at 400 FPS). Every 300 such ticks
(about 15-20 s of fighting) the fit is solved: a score above `margin` (0.15) fails. A failure weighs 2, threshold 3.5,
decay 0.02: a second failed window within 75 passes confirms. A server rotation, riding, spectator, an untracked target
or a target change breaks the run; the fit keeps its sums. Alerts only, ban-vl 0, no mitigation. Cost per tick: one
`atan2` and 27 multiply-adds, one 6x6 solve per window, no allocation.

**Measured (2026-12-20, corpus + archive + project traces, 51 traces judged, 75 windows):**

| Traces | Share minus momentum (largest window) | AimM |
|---|---|---|
| Every `legit-*` trace and every cheat trace without an aim cheat (alfa, delta002, Charli, Bravo1, 15-340 ms, loss, bad wifi) | -0.20 (`legit-drop4-delta002`), -0.21 (`legit-delta002-badwifi`) | 0 failures |
| Vape AimAssist (`aimassist-vape-adaptive-closest`, `killaura-vape-angle25-aimassist`) | -0.22 / -0.23 | 0 (the hand keeps moving, the assist adds to it) |
| `reach-via-foxtrotplayer` (1.9+ client through ViaVersion; judged as 1.21.9 from 2026-12-22: 1 failure, `docs/CLIENT-1.9.md`) | 0.30 | 2 failures |
| `KillAuraSimulation` legit hand at every profile (stutters, cinematic camera, zoom, teleports, 400 FPS, 8-25 FPS with a stutter every 2 s, 10 seeds) | 0.05 (18 FPS), -0.31 at 120 FPS | 0 failures |
| `KillAuraSimulation` assist over the frames, share 0.25-1.0, noise 0-3 degrees | 0.25-0.94 | confirmed in 5/5 seeds within 69-105 s (share 0.3 without noise 4/5) |
| Same, once per tick and with a GCD fix (share 0.5) | | confirmed in 5/5 |

The share the fit finds is about 0.83 of the assist's own (the counts not yet played out when the next tick starts are
dropped), so the limit of 0.15 sits at a share of about 0.15-0.2 per tick. Red team: `aim-smoothing-frames` 1.0 ->
0.117 of the angle per tick (that setting is caught on the 5 new seeds; the next step, 0.125, is caught by AimM).

**Tried and dropped.** The share alone (no momentum term): legit up to 0.48 in 200-tick windows (`legit-player-lag75-
drop3`, alfa's lagrange test), so the limit would sit at a share of about 0.6. Lag-1 autocorrelation of the turns or of
the error: legit windows come down to 0.02, the assist at full noise to -0.2 (no separation). Merging a tick without a
turn into the next turn instead of starting over: catches an assist that holds still every third tick, but a hand at
12-15 FPS (one frame covering 1-2 ticks) failed every window.

**Not caught:** an assist that keeps the hand's momentum, either because the player keeps moving the mouse and the
assist adds its pull on top (Vape AimAssist as recorded: -0.22) or because it carries part of its last turn over or
draws its noise smoothly; an assist that holds still every third tick (at tick level a client at 15 FPS, which is
judged almost never); shares under about 0.12 per tick; an assist that pulls towards a point that wanders slowly over
the hitbox instead of the centre (its error to the centre is not what it corrects).

**Known risk:** a player whose hand has no momentum in fights at all and corrects fast (none of 51 traces comes within
0.35 of the limit); clients under 20 FPS are judged only in stretches with a frame before every tick (the simulated
hand at 15-18 FPS stays under 0.06).

## AimO: the yaw tracks the target while the pitch stays frozen (2026-12-21, #123)

Code: `FrozenPitchCheck`, run by `KillAuraChecks`; unit tests `FrozenPitchCheckTest`; research tool
`AimFrozenPitchStatsTest` (`-Daimfrozen=<dirs>`). `AimN` is reserved for #80.

**Idea.** An aim assist that turns only the yaw (a horizontal pull while the hand is off the mouse) can play its turns
out as whole mouse counts, so KillAuraD, AimK and AimL see a mouse, and with a little noise AimD/AimH/AimI/AimM pass it
too (red team without AimO: 0.195 of the angle per tick unflagged). What it cannot fake without extra work is the hand's
vertical axis: a hand that follows a player across the screen moves the mouse along a wobbling, slanted line, and the
1.8.9 client applies every vertical count to the pitch (`EntityRenderer.updateCameraAndRender`, `Entity.setAngles`).
So a long run of ticks in which the yaw follows the attacked player while the pitch is the exact same float is the tell.

**Rule.** A run: consecutive ticks in a fight (an attack on the same player within 20 ticks) whose pitch is the exact
float of the tick before and not clamped at +-90 (a hand pushing past straight up or down leaves the pitch there). A
tick of the run *tracks* when the player's horizontal bearing from the eye (1-6 blocks away, client view, first branch)
moved by at least 0.25 degree, the yaw turned the same way, and the yaw now lies inside the player's box seen from the
eye (`atan(0.4 / distance)` of the bearing). A tick whose yaw turned and ended off the box (or with the target out of
range) is *off*. Every *limit* tracking ticks of one run with at most half as many off ticks fail. A server rotation,
riding, spectator, an unknown look, another target, the end of the fight or any pitch change ends the run; ticks
without a yaw turn neither count nor end it. A run with 3+ tracking ticks that never failed passes. A failure weighs 2,
threshold 3.5, decay 0.02: a second failure (two failed runs, or 2 x limit tracking ticks in one run) confirms. Alerts
only, ban-vl 0, no mitigation.

**Limit and the mouse step.** `margin` (12) tracking ticks, or 80 ticks per degree of mouse step when that is more. A
coarse step (high sensitivity, one count up to 0.61 degrees at 200 %) leaves a hand's small vertical wobble under one
count for longer: the first version with a flat limit of 12 failed the simulated legit hand at 200 % (3 of 40 sessions,
longest run 17). The step is KillAuraD's calm step, raised to the run's smallest yaw turn (whole counts, so never below
the real step) up to twice the calm step and 0.6144: a step learnt as half the real one, or before a sensitivity change,
cannot lower the limit much. While no calm step is known (a session that starts with a fight), AimO learns one from
every pitch change of the player, fights included (`MouseStep`, re-fitted every 32nd change once known); while neither
is known the limit is 97 (`MouseStep.MAX_STEP`). Limits with a one-count turn in the run: 12 at 100 % sensitivity or
below, 17 at 120 %, 31 at 160 %, 50 at 200 %; up to twice that when the run's smallest turn is 2+ counts.

**Measured (2026-12-21).**

| Traces | Most tracking ticks in one frozen-pitch run | AimO |
|---|---|---|
| All 180 corpus and archive traces (legit, pending and every cheat trace: all with a hand on the mouse; 15-340 ms, loss, bad wifi) | 6 (`legit-highping-200ms-25min`, ~200 ms), then 5 (Charli's velocity test) | 0 failures |
| `legit-highping-200ms-25min`: 140 ticks with a frozen pitch while the yaw swings 2,679 degrees (pure sideways mouse moves while circling a player at 0.2-1.8 blocks) | 6 tracking; the swings are off the box | 0 |
| Vape AimAssist (`aimassist-vape-adaptive-closest`, `killaura-vape-angle25-aimassist`, `killaura-aimassist-lag75`): moves the pitch too | 1, 1, 3 | 0 (not this check's) |
| `KillAuraSimulation` legit hand, every profile of `KillAuraChecksTest`, 8-25 FPS with stutters, sensitivity 0-200 %, 200 % with cinematic camera, OptiFine zoom, a zoom that scales the mouse, 20/400 FPS, 250 ms with 80 ms jitter and 30-60 s fights, 10 seeds each | 12 at 200 % (2-minute sessions), 20 at 200 % in 30-60 s fights; 5-9 at 100 % | 0 failures |
| `AimSensitivityTest` (legit hand, 10 sensitivities x 7 frame rates/camera modes, 3-minute fights, 3 seeds) | | 0 failures |
| `KillAuraSimulation` yaw-only assist (`smoothYawOnly`), share 0.2-1.0, noise 0-2 degrees, GCD fix / one frame / spread over the frames, 100 % sensitivity, 5 seeds | 49-84 | confirmed 5/5 every setting, 35-105 s (fights of 2-6 s every 4-10 s) |
| Same with noise 1 at 120 % / 160 % / 200 % sensitivity (10 seeds, 2 minutes) | 17-73 | confirmed 8-10/10 / 8-9/10 / 3/10 (share 0.2) to 9/10 (share 1.0) |

Red team `aim-assist-yaw-only` (new): 0.195 -> 0.016 of the angle per tick (at 0.031 AimD catches the noiseless
assist; with noise AimO catches it from there up). The other aim rows are unchanged.

**Cost.** Per fight tick one `atan2`, one `atan`, one square root and three `IEEEremainder`; no allocation after
construction. Replaying the 121 corpus traces (201,186 ticks, Xeon 2.3 GHz, JDK 21, timer cost subtracted): about 45 ns
per tick with a known calm step, about 100 ns while it learns its own step from the pitch changes; 0 bytes per tick.
`PerfGuardTest` `alloc.checks` 240.5 B/tick on this branch against 246.4 on `main` (noise; AimO allocates nothing).

**Not caught.** An assist that also moves the pitch (any vertical count ends the run: that is the other aim checks'
job, and #80's); an assist that only pulls while the target is under 1 or over 6 blocks away; a yaw that follows the
target from outside its box; at 120-200 % sensitivity runs shorter than the higher limit.

**Known risk.** A mouse with angle snapping (or a player who moves the mouse purely sideways) who also tracks a
strafing player for 12+ ticks at 100 % sensitivity or below: the one such player in the corpus (`legit-highping-200ms-
25min`, 36 % of fight turns with a frozen pitch) never tracked for more than 6. Wanted: the Drip Lite AimAssist trace
(Cryon-data) and legit traces at 150-200 % sensitivity and with angle snapping.

## Red team: smoothing shapes and sensitivity (2026-12-20, issue #43)

`KillAuraSimulation.SmoothShape` adds three shapes to the share-of-the-angle assist, and two kinds of noise, all played
out over the frames (bit-exact mouse arithmetic): `LINEAR` (a capped constant speed), `EASED` (a cubic ease-in-out
path to the moving target over `1/share` ticks, then planned again), `MOMENTUM` (a share plus part of the last turn),
`smoothNoiseCorr` (noise correlated from tick to tick: a smooth wander of the aim point) and `smoothNoiseCounts`
(whole counts added at random). Red team: `aim-smoothing-linear`, `-eased`, `-momentum`, `-jitter`. Sessions of 20
with a confirmed Aim/KillAura violation (`AimSmoothingShapesTest`):

| Setting | 2 min | 10 min |
|---|---|---|
| linear, 5.5 degrees a tick, smooth noise | 5 | 18 (AimM) |
| eased, 4-tick path, smooth noise 2.4 degrees | 0 | 4 |
| momentum, share 1, momentum 0.24, smooth noise | 4 | 17 (AimM, KillAuraI) |
| share 0.88, smooth noise, 4 counts | 2 | 19 (AimM) |

A smoothed aura towards a wandering aim point is AimH's second rule since 2026-12-22 (sessions of ten minutes; two
minutes hold too few turns). Research notes on what is left are private.

**AimD at high sensitivity (false flag, fixed).** At 150-200 % sensitivity one mouse step is 0.33-0.61 degree, so
AimD's "turns of half a degree" are one or two counts, and a hand tracking a target turns by the same few counts tick
after tick: `AimSensitivityTest` (legit hand, 10 sensitivities x 5 frame rates, 3-minute long fights) confirmed AimD
up to 498 times per profile at 200 %, 139-297 at 180 %, 10-51 at 150 %. Since 2026-12-20, once KillAuraD's learnt
step is 0.25 degree or more (about 130 % and up) AimD counts only turns of 8 steps or more; below that nothing changed
(every corpus player is at 87 % or lower, the simulator baseline and the red-team holes are unchanged). Left at high
sensitivity: AimD 2-13 confirmed with cinematic camera in fights or 20 FPS, more with a zoom that scales the mouse in
fights; AimH also rises with sensitivity on the simulated hand (its slack is one mouse step), but that hand is
exponential by construction (AimH's own pattern), so it needs a real trace. Wanted: a legit trace at 150-200 %
sensitivity.


## AimN: statistical acceleration over combat windows

AimN works on consecutive eligible moving ticks expressed as whole mouse counts using the sensitivity already learned
by `RotationCheck`. Fractional or uncertain turns, forced rotations, camera/spectator spans, riding, pitch clamps, and
sensitivity changes cannot provide evidence. A transition in the fight/calm context breaks the consecutive pair.
A combat window contains 256 paired turns; the comparison is the same player's latest calm sample (64–128 pairs).
No judgement from a window without movement on both axes. Pitch being frozen is not AimN evidence.

Each window keeps fixed histograms of the normalized two-dimensional acceleration and of whole-count magnitudes,
plus the sums for lag-one speed autocorrelation. Normalized acceleration is the length of the difference of two
turn vectors divided by the sum of their lengths, in [0,1]. It looks for low acceleration entropy relative to the
calm sample, with positive speed autocorrelation. Count entropy is a diagnostic only; it is not a second verdict.
The default entropy-drop margin is 0.10 nats. A fail weighs 2, the buffer threshold is 3.5 and pass decay is 0.1 per
judged window. No automatic ban or mitigation.

Local validation: 210 simulated vanilla-hand runs (10 sensitivity levels × 5 frame rates, plus cinematic and scaled
zoom controls, 3 seeds each) with zero AimN failures. Nine extra simulated low-FPS/protocol controls (8, 15, 20 FPS;
protocols 4, 5 and 47) also had zero failures; these are not real 1.7 clients. A separate assist profile newly
confirmed in all three seeds, with no confirmations from AimA–M. Local replay/simulator and allocation guard tested;
real live detection evidence and broader variation in hand movement are still needed. Statistical signals are not
proof of a physically impossible input. New check is alert/log only.

## 1.9+ clients (2026-12-22)

AimA-O judge 1.9+ clients (ViaVersion) as version branches with the tick gap of each flying packet, the crosshair half
width 0.3 and the release's eye heights, only flags. AimD needs 7 equal turns in 20 from 1.13 to 1.20.4 (a turn per
cursor event); AimK and AimL judge up to 1.12.2. Facts, rules and the per-release measurements: `docs/CLIENT-1.9.md`,
"Aim".
