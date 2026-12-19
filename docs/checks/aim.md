# AimA-AimJ (aim heuristics and AimAssist)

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
| AimD | 6 of the last 20 combat yaw turns of 0.5+ degree are the exact same float | 4 | fixed-speed rotations |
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

## Known false positives and risks

None in the traces. Risks: cinematic camera / OptiFine zoom smoothing turns towards a target (exponential-like, AimB);
a player strafing in a perfect circle around a still target (AimC). Both need the exact float pattern 4 ticks in a
row. Wanted: Slinky KillAura smooth (S5/S6), AimAssist from other clients against a moving target, and a legit
trace with cinematic camera in combat.

## AimF: crosshair that never crosses through the target (2026-11-30)

A hand that moves the crosshair towards a player's centre now and then carries on through it and leaves the hitbox
through the far edge; an aim assist pulls towards the centre while the crosshair is near the player, so it slides in
and stays. Code: `OvershootCheck`; unit tests `AimAssistTest`.

**Approach.** In combat (an attack within 20 ticks), the attacked player 1-6 blocks away (client view, first branch),
the yaw at least 4 degrees off the centre of the player (at close range that is still inside the hitbox). It ends
within 11 ticks when the yaw is within the hitbox (`atan(0.4 / distance)` of the centre) or has crossed the centre.
Only slow ends are judged: the yaw turned less than half a hitbox half-width in that tick (a fast flick crosses for
anyone). It **crosses through** if, in that tick or the 7 after it, the yaw lies more than a hitbox half-width past
the centre on the other side. A server rotation, another target, riding, spectator or an unknown look drops it.

**Rule.** Of the last 30 judged approaches, at most 1 crosses through: failure (the window starts over). Otherwise
each approach passes. Buffer as AimA-E (a failure weighs 2, threshold 3.5): the second failed window is confirmed.

| Trace (2026-11-30, `AimRun` harness over `/mnt/project-files/traces` + corpus) | Crossed through, % of slow approaches | Least in any 30 | AimF |
|---|---|---|---|
| 15 `legit-*` traces with fights (alfa, delta002, Charli, Bravo1, ping 15-340 ms, loss) | 19-49 % | 2 | 0 failures |
| `aimassist-vape-adaptive-closest` (speed 10, Closest) | 3 % | 0 | 1 failure |
| `killaura-vape-angle25-aimassist` | 3 % | 0 | 1 failure |

Tried and dropped: counting only approaches that start outside the hitbox leaves 2-4 approaches per Vape trace, too
few to judge; the signal is the crosshair resting off-centre inside the hitbox and never drifting out the far side.

**Unlabelled traces that fail.** 16 traces not named `legit` fail once: mostly alfa's Drip traces
(`velocity-drip-*`, `lagrange-drip-*`, `backtrack-drip-*`, `(test*)` of 2026-10-22) plus a few Vape KeepSprint/Hitbox
traces. The owner played many tests with AimAssist on; which ones is not recorded. These are **not** counted as legit
until confirmed. Wanted: the same player with and without AimAssist (list AA1-AA8 in
`/mnt/project-files/traces/AIMASSIST-TRACES.md`).

## AimG: sensitivity only changes in fights (2026-11-30)

`RotationCheck` (KillAuraD) learns the mouse step from calm pitch changes (no attack within 20 ticks). AimG learns a
second step from the pitch changes near fights (an attack within 20 ticks) with the same estimator (`MouseStep`) and
compares the two each time the fight's step is fitted: equal within the pitch rounding (3e-4 degrees, plus `margin`
times the step) passes, anything else fails. A mouse keeps its sensitivity in a fight; an aim assist that rounds its
turns to a mouse step of another sensitivity ("GCD fix" with a fixed or wrong sensitivity) moves the fight's step and
only there. A change of the calm step (the player changed sensitivity) restarts the fight's estimate. From 2026-12-06 a
fight step that is a whole multiple of the calm one passes too (the fight's window held no one-step change: the same
mouse, and its turns are whole calm steps anyway); a smaller step or one between multiples still fails. Known risk,
not seen in any trace: a zoom that scales the mouse used only while meleeing gives a smaller fight step.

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

**Not caught:** smoothing with a share that varies more than a mouse step's worth per tick, or a capped constant turn
speed (exact repeats of that speed are AimD).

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
untracked target or a target change breaks the run of consecutive ticks (the window keeps its sums). Buffer as
AimA-E (threshold 3.5): the second failed window confirms. Alerts only, ban-vl 0. Cost per tick: two `atan2` and 21
multiply-adds, no allocation.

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
