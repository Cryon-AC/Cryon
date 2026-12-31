# AimH, AimM, AimP, AimQ, AimR (smoothing, smoothing without momentum, reflexes and frozen pitch, one point of the body, elytra)

Heuristics on combat rotations. AimH judges while the player attacked within the last 20 ticks; ticks with a server-set
rotation, spectator/camera spans and riding are skipped. Alerts and `violations.log` only (ban-vl 0). AimA to G, I to L,
N and O are gone (`docs/checks/removed.md`); their ids are not reused.

GCD (rotations that are not whole mouse steps of the player's sensitivity) is KillAuraD; one-tick snaps onto the
target are AimH; jump-to-target-and-back is KillAuraG (`docs/checks/killaura.md`).

## AimAssist ideas tested 2026-11-30, not built

Measured on the same traces (combat = an attack within 10 ticks):

- **Pitch held still while the yaw moves** (assists that only pull horizontally): the recorded assist 1.2-1.5 % of combat yaw turns,
  legit 1.4-33 %. No separation.
- **Small turns towards the centre** (1-2 mouse steps while near the target): towards the centre 56-64 % for the recorded assist,
  42-67 % for legit. No separation.
- **Share of tiny turns** (1-2 mouse steps of all combat turns): the recorded assist 10-19 %, legit 3-12 % (alfa at low sensitivity
  12 %). Promising only against the player's own calm baseline; needs traces with calm play and AimAssist from one
  player.
- **Sensitivity from the GCD in combat vs outside** for the recorded assist: identical (it adds whole mouse counts). No separation.

**Fitts' law (2026-12-17, not built).** Throughput of target acquisitions (index of difficulty per second): legit
6.1-9.1 bit/s, AimAssist 7.1 / 9.8 / 12.8 with only 5-19 acquisitions per trace (the assist keeps the crosshair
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
traces 4. AimAssist is not proportional (runs of 3). **Simulated** (`AimAssistTest`, player strafing at 0.15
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

**How often, not how many (2026-12-22, #331).** A run of 5 turns within one mouse step each fits any hand now and then,
and only a turn that no share explains took from the buffer, so long fights added runs up. Fourteen hands fitted to
the corpus (`docs/HUMAN-MODEL.md`), ten minutes against a strafing player, 42 sessions per sensitivity:

| Sensitivity | 70 % | 100 % | 120 % | 150 % | 200 % |
|---|---|---|---|---|---|
| Runs per 1,000 judged turns | 0.0 | 0.2 | 0.5 | 1.7 | 7.9 |
| Sessions confirmed before | 1 | 6 | 7 | 16 | 27 |
| Now | 0 | 0 | 0 | 0 | 0 |

Smoothing cheats make 4-34 runs per 1,000 at 100 %. So every judged turn that does not complete a run takes 0.01, a
run weighs 2 up to a step of 0.155 degree (about 102 %) and `2 x (0.155 / step)^2` above it, and the threshold is 4:
three runs within about 200 judged turns confirm. The cost, in 432 short simulated smoothing sessions of all
kinds: AimH confirms 77 instead of 97, some aim check 342 instead of 353. No red team hole grew. `AimSensitivityTest`.
A wider scan since (420 such fights over 140 sensitivities from 28 to 200 %): 4 confirmed, all of one hand
(`legit-player-lag75-190ms`) at 100-139 %.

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
move fails. A failure weighs 2.25 against AimH's threshold (4), and every other judged move takes its decay (0.01): the
second failure confirms. Alerts only, as AimH.

A move that brings the look back to where it was before it turned away from the player is left out as well (away for at
most 20 ticks, back to within half of the turn). Players hitflick: they turn away and back for the push of a hit, know
the way, and make it in a tick or two, at full speed as often as not. Hands with 55 ms strokes failed 23 of 28 simulated
fights of 200 such flicks, now 0 of 14 (2026-12-31). KnockbackDisplaceD weighs these turns
([knockback-displace.md](knockback-displace.md)).

A tick closer than 35 ms to the one before leaves the move out: below about 40 FPS a tick gets the mouse of one frame or
of two, and a hand can seem fastest at once. A server rotation, riding, spectator or an unknown look drops the move.

**Measured (2026-12-22, corpus + archive):**

| Moves | At full speed | Most in 12 | AimH |
|---|---|---|---|
| Real, 48 traces without an aim cheat (legit, network, reach and velocity tests) | 1 of 204 | 1 | 0 failures |
| Real, hitflick-cheat-04 / a snapping aura / AimAssist | 9 of 25 / 3 of 4 / 2 of 7 | 6 / 3 / 2 | 0 (short traces) |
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

**Wanted:** a legit fight at about 30 FPS, and a real aura or aim assist with a random share.

### Third rule: a turning speed with a ceiling (2026-12-24, #536)

Code: `TurnSpeedCheck` (own buffer, same `AimH` settings), run by `KillAuraChecks`; unit tests `TurnSpeedTest`.

**Idea.** Smoothing with a constant speed turns at most its setting per tick, however far off the opponent is. A hand has
no such ceiling. Most of its turns in a fight are small, it flicks many times faster when the opponent runs past it, and
even a slow hand turns faster the farther off he is.

**Rule.** The last 600 turns of 1+ degree within 20 ticks of an attack are judged together, every 100 turns. A window
fails on two signs at once:

1. All but 2 % of its turns are slower than 2.5 times the middle one (the *fast turn* is the one 2 % are faster than).
2. The speed did not grow with the distance. Of the turns that began at least 1.5 fast turns away from the opponent (40
   or more), the half that began farther away was less than 1.1 times as fast as the nearer half, although the opponent
   was at least 1.6 times as far off.

The second sign is there for a hand that follows an opponent round and round: its turns are much alike, but a larger lag
makes them faster. A hand that only shakes on a standing opponent has no turns that far off. A failure weighs 2.25
against the threshold (4): the second one confirms.

**Measured (2026-12-24):**

| Turns | Fast turn over the middle one | Growth with the distance | AimH |
|---|---|---|---|
| Real, every recording without an aim cheat that is long enough | 3.4 at least | not asked | 0 failures |
| The 14 fitted hands against moving opponents, 30 to 240 FPS, 448 sessions of 10 minutes | 2.5 or more | not asked | 0 failures |
| The same hands after an opponent who strafes round them, sensitivity 60 to 200 %, 224 sessions of 10 minutes | 1.7 at least | 1.18 at least | 0 failures |
| Simulated aura with a constant speed, with and without smooth noise | 1.1-2.3 | 0.7-1.0 | confirmed, half of them within 1.5 to 4 minutes of fighting |

A scripted bot of the live test that aims with a capped speed fails too. Its recording is marked `~Aim`.

**Wanted:** a long legit fight with a very low sensitivity, and one with a controller, whose stick has a highest speed.

## AimJ and AimO: now part of AimP (2026-12-22)

AimJ (2026-12-08) compared the correlation of the turn with the target's moves 0-1 and 3-5 ticks earlier over 400 combat
ticks. It saw strong assists that turn at once (AimAssist 0.44, limit 0.30, legit at most 0.27), but not weak or
delayed ones. AimO (2026-12-21, #123) was the yaw that tracks while the pitch stays frozen. AimP finds everything both
found and says it in one flag; see AimP below. The IDs are never reused.

**Generic distribution statistics measured first and not built.** On combat yaw turns over 200-tick windows (422
legit windows, 19 legit traces; aim cheats: KillAura/AimAssist, a snapping aura, an aura through walls):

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
(AimP's reflexes) separate.

## AimM: a share of the angle closed each tick, without a hand's momentum (2026-12-20)

Code: `CorrectionCheck`, run by `KillAuraChecks`; unit tests `CorrectionTest`.

**Idea.** A smoothing assist that plans each tick's turn from the angle
left to the target (a share of it plus noise) and plays its whole mouse counts out over the frames of the next tick
(`aim-smoothing-frames`, what an AimAssist that adds to the mouse delta of every frame does). Every turn is bit-exact
mouse arithmetic. What is left is the controller: the assist's turn depends on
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
| AimAssist (`aimassist-cheat-01`, `killaura-cheat-08`) | -0.22 / -0.23 | 0 (the hand keeps moving, the assist adds to it) |
| `reach-via-foxtrotplayer` (1.9+ client through ViaVersion; judged as 1.21.9 from 2026-12-22: 1 failure, `docs/CLIENT-1.9.md`) | 0.30 | 2 failures |
| `KillAuraSimulation` legit hand at every profile (stutters, cinematic camera, zoom, teleports, 400 FPS, 8-25 FPS with a stutter every 2 s, 10 seeds) | 0.05 (18 FPS), -0.31 at 120 FPS | 0 failures |
| `KillAuraSimulation` assist over the frames, share 0.25-1.0, noise 0-3 degrees | 0.25-0.94 | confirmed in 5/5 seeds within 69-105 s (share 0.3 without noise 4/5) |
| Same, once per tick and with a GCD fix (share 0.5) | | confirmed in 5/5 |

The share the fit finds is about 0.83 of the assist's own (the counts not yet played out when the next tick starts are
dropped), so the limit of 0.15 sits at a share of about 0.15-0.2 per tick.

**Tried and dropped.** The share alone (no momentum term): legit up to 0.48 in 200-tick windows (`legit-player-lag75-
drop3`, alfa's lagrange test), so the limit would sit at a share of about 0.6. Lag-1 autocorrelation of the turns or of
the error: legit windows come down to 0.02, the assist at full noise to -0.2 (no separation). Merging a tick without a
turn into the next turn instead of starting over: catches an assist that holds still every third tick, but a hand at
12-15 FPS (one frame covering 1-2 ticks) failed every window.

**The fitted hands against a strafing opponent (2026-12-28).** In `AimReflexTest.strafes` (an opponent who turns back every
0.3-1.5 s for ten minutes) 155 of 1,196 simulated sessions are confirmed, 150 of them by hands 7, 9, 10 and 12. We read
that as the model, not players: the faster the opponent moves, the more momentum the hands lose (median score -0.34
below 1 degree a tick, -0.14 at 3-4), while the players of the traces keep it (-0.47 to -0.37 at every speed, 123
windows of 150 ticks). In the fights of the legit traces the same hands fail 18 of 1,116 windows, twice in 1 of 629
sessions. The limit stays; more ticks of the opponent's motion in the fit (up to 9) did not help. A legit trace against
an opponent who strafes hard for minutes would settle it.

**Known risk:** a player whose hand has no momentum in fights at all and corrects fast (none of 51 traces comes within
0.35 of the limit); clients under 20 FPS are judged only in stretches with a frame before every tick (the simulated
hand at 15-18 FPS stays under 0.06).

## AimP: the aim follows the target like no hand can (2026-12-22, #331)

One check for aim that tracks without a hand: an aura, an aim assist alone, or one on top of the player's own hand.
Three signs fail into one buffer: the turn answers a move before a hand can have seen it, the pitch follows a jump faster
than a hand does, or the yaw turns while the pitch stays frozen. It replaces AimJ and AimO. Code: `ReflexCheck`,
`PitchReflexCheck` (both on `ReflexFit` and `RunningScore`) and `FrozenPitchCheck`; tests `AimReflexTest`,
`PitchReflexTest`, `AimReactionTest`, `AimEvasionTest`, `FrozenPitchCheckTest`.

### Reflexes

How much of the turn answers what was **new** in the target's move, in the client tick that applied it or within 100 ms
of the first frame that drew it? A person needs 150-250 ms.

**Rule.** Each fight tick k (an attack within 20 ticks, the attacked player 1-6 blocks away and at one exact position,
at most 30 degrees off) gives a row: a turn against the angle the target's move of tick k was worth, with 13 controls: a
constant, the last three turns, the target's four earlier moves, four of the player's own moves and the older error.
What the controls explain (a hand that follows a steady strafe, its own keys, its momentum) is not new and does not
count. Over 400 rows the regression gives a heteroscedasticity-robust t value, for four turns:

| Turn of | Shows | Used as |
|---|---|---|
| ticks k + 1 and k + 2 | an assist that turns with the frames | the **later** score |
| ticks k - 1 and k | foresight (a player who knows the strafe by heart, a repeating pattern) | its positive t is taken off the later score |
| tick k | an aura that aims in the client tick, before its flying packet | the **in-tick** score, times 1.25 |
| tick k - 1 | foresight again: half as sure there as in tick k, so it counts 3 times | its positive t is taken off the in-tick score |

An answer in tick k alone also shows in ticks k - 1 and k together, at 1 / sqrt(2) of its t value, so the in-tick score is
at most sqrt(2) times that one; a chance peak in one tick is not. For a hand both scores are close to normal with
standard deviation 1.5. A window fails when the sum of a score's last 1-12 values, over the root of their number, passes
`margin` (**5**), so a weak assist adds up over minutes. Weight 2 at the margin up to 3.5 at 1.75 times it, threshold
3.5: one clear window or two in a row confirm. Alerts only, ban-vl 0, no mitigation. 1.9+ clients too.

### Up and down (2026-12-30, #871)

An opponent who jumps, is knocked up or lands moves 5-15 degrees up or down on the screen in a few ticks, and no strafe
foretells it. An aura that aims at a point of the body, and an assist that turns both axes, answer that with the pitch
at once. People hardly do: they keep the crosshair at one height and let the opponent hop through it.

**Rule.** The same regression on the pitch, with these differences:

| | Yaw | Pitch |
|---|---|---|
| Rows in a window | 400 | 200 |
| The later turn | ticks k + 1 and k + 2 | ticks k + 1 to k + 3 |
| Tested against | no answer | what the quickest hands do: 0.6 degrees per degree of the move, 0.35 in tick k itself |
| Left out | error over 30, turn over 20, move over 15 degrees | yaw off by over 30 or turned by over 20, pitch move or turn over 45 |

Foresight is taken off in the same way, the last 1-12 windows add up in the same way, and `margin` (5), the weight and
the buffer are the same. Only the yaw's windows take from the buffer: an assist that leaves the pitch alone passes here.
A window counts rows and skips the ticks between them, so an opponent who jumps now and then fills one too.

How far people follow: over 282 hours of public recordings of 2,045 players the pitch answers 0.14 degrees within three
ticks (median window; 1 in 100 windows 0.7), an aura that closes half the angle per tick about 1. On the yaw the same
people answer 0.3-0.5 degrees within three ticks, so there the two ticks and the test against no answer stay.

### Frozen pitch

An aim assist that turns only the yaw can play its turns out as whole mouse counts, so the mouse checks see a mouse. A
hand that follows a player across the screen moves the mouse along a wobbling, slanted line, and the 1.8.9 client
applies every vertical count to the pitch (`EntityRenderer.updateCameraAndRender`, `Entity.setAngles`).

**Rule.** A run: consecutive ticks in a fight (an attack on the same player within 20 ticks) whose pitch is the exact
float of the tick before and not clamped at +-90. A tick of the run *tracks* when the player's horizontal bearing from the
eye (1-6 blocks away, client view, first branch) moved by at least 0.25 degree, the yaw turned the same way, and the yaw
now lies inside the player's box seen from the eye (`atan(0.4 / distance)` of the bearing). A tick whose yaw turned and
ended off the box (or with the target out of range) is *off*. Every *limit* tracking ticks of one run with at most half
as many off ticks fail with weight 2, so two failed runs, or twice the limit in one, confirm. A server rotation, riding,
spectator, an unknown look, another target, the end of the fight or any pitch change ends the run; ticks without a yaw
turn neither count nor end it. Only the reflex windows take from the buffer.

**Limit and the mouse step.** 12 tracking ticks, or 80 per degree of mouse step when that is more: a coarse step (0.61
degrees at 200 %) leaves a hand's small vertical wobble under one count for longer, and a flat 12 failed the simulated
hand there. The step is KillAuraD's calm step, raised to the run's smallest yaw turn (whole counts, so never below the
real step) up to twice the calm step and 0.6144. While no calm step is known, one is learnt from every pitch change of
the player (`MouseStep`); while neither is known the limit is 97. Limits: 12 at 100 % or below, 17 at 120 %, 31 at 160 %,
50 at 200 %.

**A full circle (2026-12-31, #925).** An assist at point blank drags the yaw along beside the box, where nothing tracks.
So the yaw turned in one run counts too, wherever the look is: 360 degrees over 12 or more ticks, with the opponent within
6 blocks, fail with weight 2, and so does every further circle. In 282 hours of public recordings of 2,219 players the
longest such stretch is 323 degrees (median 25, 99 in 100 players at most 185) and the rule fails nobody. Of the recorded
traces it fails two: an aim assist alone (7,944 degrees) and `legit-highping-200ms-25min` (2,679 degrees; every other trace
at most 328), whose client had an aim assist too. Nobody knows whether it was on (`?Aim` in `corpus.tsv`).

### Measured

Simulated cheats in the recorded fights of the corpus' legit players (`FightTracks`, moving opponents, 20 minutes a
session, 79 settings x 4 sessions; "before" is AimJ, AimO and the first AimP side by side):

| Cheat | Sessions | Confirmed before | Now | Median time |
|---|---|---|---|---|
| Aura, turns at once | 20 | 0 by the first AimP | 12 | 36 s |
| Smoothing aura (share, constant speed, eased, momentum) | 240 | 170 by the first AimP | 215 | 93 s |
| Yaw only | 24 | 23 by the first AimP | 24 | 64 s |
| Assist on a human hand, 0.35-0.5 of the angle a tick | 16 | 16 | 16 | 155-312 s |
| Assist on a human hand, 0.1-0.2 | 16 | 5 | 5 | 14-15 min |
| All | 316 | 254 by any of the three | **272**, none of the 254 lost | 97 s (before 167 s) |

Against opponents who stand still or walk in a line nothing changed (30 of 284 sessions, the yaw-only ones): there is
nothing new in such a target's move, and other checks judge those fights.

Legit: 14 fitted hands (`docs/HUMAN-MODEL.md`), 112 sessions of 20 minutes in recorded fights, 2,001 windows: highest
score 3.9, **0 failures**. Frozen pitch: 0 failures on 180 corpus and archive traces (longest run 6) and on the
simulated hand at 0-200 % sensitivity, cinematic, zoom and 8-400 FPS.

Up and down, 2026-12-30, on 56 sessions of 20 minutes in the same recorded fights (sessions confirmed, median seconds of
fighting to the first confirmation by any Aim or KillAura rule):

| Cheat | Before | Now |
|---|---|---|
| Assist on a human hand, both axes, 0.2 of the angle a tick | 28, - | 43, 667 s |
| The same, 0.3 | 52, 532 s | 56, 129 s |
| The same, 0.5 | 56, 169 s | 56, 41 s |
| Assist on a human hand, yaw only, 0.3 / 0.5 | 51, 398 s / 56, 173 s | 50, 427 s / 56, 173 s |
| Aura, a random 0.1-0.6 / 0.3-0.9 of the angle a tick | 56, 181 s / 56, 111 s | 56, 89 s / 56, 42 s |
| Aura, 0.2 / 0.5 / 0.8 of the angle a tick | 56, 245 s / 67 s / 56 s | 56, 224 s / 40 s / 34 s |
| Aura, at most 10 / 20 degrees a tick | 56, 82 s / 60 s | 56, 66 s / 38 s |
| Aura, eased path over 7 / 4 / 2 ticks | 56, 233 s / 161 s / 65 s | 56, 83 s / 58 s / 40 s |
| Aura with half its last turn as momentum, 0.2 / 0.4 | 56, 180 s / 93 s | 56, 90 s / 35 s |

Legit: 0 failures of the pitch rule on the fitted hands, on all corpus and archive traces (highest 1.5, and 4.4 on
`legit-player-lag75-190ms`, see below) and on the 2,219 players of the public recordings (54,762 windows, highest 4.8).
The AimAssist trace (`aimassist-cheat-01`) now fails both on the yaw and the pitch, and is confirmed.

Recorded traces, yaw: every legit trace stays at 3.8 or below except two of 2026-10, `legit-player-lag75-190ms` (6.7) and
`legit-player-lag150-330ms` (8.6), which fail one window each, unconfirmed (`?AimP` in `corpus.tsv`). Eight traces of
other cheats fail too (reach, backtrack, lag range, fake lag; three are confirmed), as does the AimAssist trace (7.7,
unconfirmed: it holds one window). On the two legit traces the turn answers 50-100 ms after the move, as on the
AimAssist trace; on every other legit trace after 200-250 ms. The clients used there had an aim assist, and it is not
known whether it was on, so **AimP only alerts until legit traces without a cheat client settle it**; those now hold 36
windows, too few to tell.

The score of every window also goes into the player's long-term profile (`profile.md`): shown to staff, never a flag.

**Cost.** Per fight tick five `atan2`, one `atan` and a write to two rings of floats; per 400 rows of the yaw and per 200
of the pitch four 14 x 14 solves. About 27 KB per player, allocated at the first fight. JMH (`ReplayBench -p family=KillAura`, two
runs each): time within the noise (3.8-4.2 against 3.7-4.1 microseconds per client tick with the bare context), 4 B per
tick more.

**Known risk.** A mouse with angle snapping (or a player who moves the mouse purely sideways) who also tracks a strafing
player for 12+ ticks at 100 % sensitivity or below, or turns a full circle in a fight.

**Needs.** Long legit traces of strafing fights by several players without a cheat client, also at 150-200 % sensitivity
and with angle snapping.

## AimQ: one exact point of the body (2026-12-31, #925)

An aura computes its aim: the eyes, the middle of the box. However far the look has to turn up or down, it lands on that
point to the centimetre. A hand that follows a player who jumps, or walks up to one, lands somewhere else each time. AimE
and AimI (`removed.md`) asked a similar question and flagged people, because whoever keeps the mouse still stays at one
height too. So here a look only counts when the pitch turned **3 degrees** since the last one that counted. Code:
`BodyPointCheck`; test: `BodyPointTest`.

**Rule.** In a fight (an attack within 20 ticks), with the opponent 1-4.5 blocks away at one exact position, at most 30
degrees off and the player's eye height certain (standing), every look that counts is laid through the opponent's middle.
It meets one of 62 layers of the body, each 6 cm thick and 3 cm apart, within 5 cm of the middle or not. For every layer
an `Evidence` adds up how much likelier that is for a module than for a hand:

| Sign | Hand at most | Module | Finds |
|---|---|---|---|
| the layer, in the middle | 10 % | 90 % | an aura that turns at once |
| the same | 10 % | 40 % | one that needs a few ticks to get there |
| the layer, anywhere beside the middle | 35 % | 90 % | one that aims beside the middle |
| the layer, in the middle, of hits alone | 10 % | 90 % | a silent aura that turns for its hits only |

Both the eye at the end of the last tick and the one after the player's own move are tried, since auras differ in when
they aim. A failure is evidence of a million to one over all 496 kinds together, weight 2, at most one a second; the second
confirms. Alerts only. The same rule on 1.8.9, 1.7.10 and 1.9+ clients.

**People.** 282 hours of public recordings, 2,219 players, 4.9 million looks that counted: at most 4.9 % of a player's
looks met their best layer in the middle, 11.9 % beside it. **0 failures**; the most evidence any of them gave is 4.8 of
the 13.8 that fail, and it is no higher when the opponent is shifted by 50 or 100 ms. 0 failures on every legit trace, on
scripted fights of 121 minutes and on 48 simulated hands of ten minutes each (highest 0.4).

**Modules.** Simulated sword fights on 1.20.4 to 26.2 clients with weapons that charge (24 sessions of two
to five minutes each, median seconds to the first confirmation; hits in the first charged tick):

| Aura | AimQ | Quickest other rule |
|---|---|---|
| eyes / middle, turns at once | 2 / 1 | 39 / 20 (AimP) |
| up to 0.3 blocks beside it, a new point every tick | 4 / 3 | 46 / 22 (AimP) |
| 60 to 100 % of the way a tick | 16 / 16 | 38 / 22 (AimP) |
| at most 10 or 20 degrees a tick | 2 | 20-42 (AimP) |
| 1 degree of noise | 10 | 35 / 20 (AimP) |
| the hand aims, the aura turns for its hits alone | 15 / 17 | 59 / 80 (KillAuraG) |
| the same, hitting 0 to 3 ticks late | 18 / 19 | 58-174 (KillAuraG, not all) |

**What it leaves to the others.** An aura at 2.5 degrees of noise, one that closes at most half the way a tick, and one that
draws a new point beside the middle and closes a fixed share: AimP and AimH confirm those in 20-46 seconds.

**Not built.** The share of turns with an exactly still pitch: one in a hundred players has 12 %, one has 34 %, more than
many yaw-only assists. AimP asks for a long stretch instead.

**Cost.** Only a tick whose pitch turned 3 degrees in a fight costs more than a comparison: two layers of the body, 496
additions. 7 KB per player from the first fight on, no allocation after it.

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

## 1.9+ clients (2026-12-22)

AimH, M, P and Q judge 1.9+ clients (ViaVersion) as version branches with the tick gap of each flying packet, the
crosshair half width 0.3 and the release's eye heights. Facts, rules and the per-release measurements: `docs/CLIENT-1.9.md`,
"Aim".

## AimR: on the other player again in the next tick (2026-12-31, #956)

Modern servers, while the client surely glides. On elytra both players move blocks in a tick. A module that aims turns to where
the other one is, or will be, every tick (elytra target, with rotations the player does not see); a hand needs some ticks to see that the
other one turned away.

**Which ticks count.** Those in which the other player went at least 3 hit widths from where it was seen a tick before, and is
at least 2 of them off both a look that stays where it is and one that goes on turning as it did. A hand that waits for it to
cross, or follows it round in a steady turn, says nothing. The player followed is the one nearest to the look a tick
before, 1.5 to 64 blocks away.

**What speaks for a module.** The look is on that player: at its body, or up to 5 ticks of its flight ahead (11 leads), seen from
where the player's tick began or ended (2 eyes), within 0.2 or 0.35 blocks of the body's middle line (2 hit widths). Each of these 44 is
one kind of `Evidence`: a module is on it in 0.8 of the ticks, a hand in at most 0.4. A million to one, times 44, for the first
report; two confirm; at most one report in 100 ticks.

**What says nothing, on purpose.** A critical hit while gliding and a hit right after a rocket are both possible for the vanilla client,
so neither is judged.

| Measured (`GlideFightSimulation`, `GlideAimTest`) | Result |
|---|---|
| Hands of every speed in the hand model and two better than anybody's, aiming up to three ticks ahead, on good and bad lines, round players on foot | 0 reports; most evidence 5.4 of the 13.8 or more a report needs |
| Module that turns at once, exactly or 0.2 blocks beside, at the body or ahead | confirmed in every session |

On the network thread, no allocation unless it reports. Alerts and log only. Code: `GlideAimCheck`.
