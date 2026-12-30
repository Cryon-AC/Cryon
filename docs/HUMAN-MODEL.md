# Human model for aim and clicks (simulator)

The simulator's own legit hands (`KillAuraSimulation`'s exponential approach with Ornstein-Uhlenbeck noise, the
network simulator's chance clicker) were built to drive the packet order, not to look like players: replayed against
the target directions of the legit corpus they turn in almost every tick (rest share 0.00-0.06 against 0.06-0.69 for
the players) and their per-tick turn distributions are far off (two-sample KS 0.08-0.72). Aim and click checks tested
against them were tested against a machine. `HumanHand` and `HumanClicks` (`core/src/testFixtures/.../sim/`) are
hands fitted to the legit corpus, one per trace, and validated against it.

## Aim: `HumanHand`

Frame by frame, from the target's direction and the client's view, whole mouse counts at the player's sensitivity (so
every turn is `counts x 0.15 x 8 f^3` exactly as `EntityRenderer` makes it, and the GCD of the player's turns is
vanilla's).

| Part | Model | Parameters |
|---|---|---|
| Perception | the target's direction `delayMs` late, its turn rate over the last 50 ms extrapolated over the delay by `prediction` | `delayMs`, `prediction` |
| Aim point | wanders over the body (Ornstein-Uhlenbeck), `pitchBiasDeg` above or below its middle | `offsetSdDeg`, `offsetTauMs`, `pitchBiasDeg` |
| Submovements | intermittent control: once the error against where the movements under way will end passes `deadZoneDeg` and the last one started at least `refractoryMs` (0.6-1.4 x) ago, a minimum-jerk movement of `gain` x the error (pitch x `pitchGain`) with signal-dependent noise (`motorNoise`) and a constant part (`aimNoiseDeg`), lasting `moveMs` x (0.6 + 0.5 log2(1 + amplitude / 2 deg)) x 0.8-1.2 (Fitts). Movements overlap (up to 4) | `deadZoneDeg`, `refractoryMs`, `gain`, `pitchGain`, `motorNoise`, `aimNoiseDeg`, `moveMs` |
| Arm | follows the commanded position with a first-order lag (inertia) | `inertiaMs` |
| Tremor and drift | tremor oscillates around the arm (15 ms time constant, mostly lost to whole counts); drift is a slow random walk the next submovement corrects | `tremorCounts`, `driftCounts` |
| Glances | a look 20-90 deg away for 150-550 ms | `glancesPerSecond` |

Not modelled: aim fatigue (only the clicks tire), a target that leaves the screen.

## Clicks: `HumanClicks`

Press times in ms; the client sends them at its next tick.

| Part | Model | Parameters |
|---|---|---|
| Interval | log-normal | `meanMs`, `cv` |
| Hesitation | an extra exponential pause on a share of the intervals (a look, a re-grip) | `hesitationShare`, `hesitationMs` |
| Bounce | a second press 15-40 ms after the first (two presses in one tick) | `doubleShare` |
| Fatigue | the mean grows by `fatiguePer10s` per 10 s of clicking, recovers with 8 s while not clicking, and stops at `fatigueMax`: the most it grew while the fitted model clicked through the trace's own series, so longer sessions are not extrapolated | `fatiguePer10s`, `fatigueMax` |

Nobody knows whether an autoclicker was on in `keepsprint-slinky-trace6` (2026-12-26): its clicks still fill the fights of
the simulator, but prove nothing for or against an AutoClicker check (`HumanClicks.UNKNOWN`).

`legit-drop4-alfa` is left out: its slow clicks come in fast pairs (a third of its intervals 0-2 ticks, the rest
3-10), which one log-normal does not reproduce (total variation 0.30).

## Fit

Per trace, from the fight ticks (up to 40 ticks after a hit on a player, the target 1.5-6 blocks away) as the server
saw them: random search with local refinement (`HumanFitTool`), each candidate replayed through the trace's own target
directions with 8 seeds. Objective: the mean KS distance of the per-tick |yaw turn|, |pitch turn|,
|yaw error| and |pitch error| (plus any of them over 0.2), the rest share, the share of direction changes, AimM's
controller fit (share and momentum, below) and the ticks that fit can use (runs of turns) under 80 % of the player's. Sensitivities come from the smallest turns of each trace (0.141, 0.211,
0.406, 0.437). Clicks: tick-interval histogram within series and the rate per third of the trace.

The first fit (per-tick distributions only) matched every distribution and still failed AimM in the simulator in 7 of
15 scenarios: its turns depended on the error alone (share 0.05-0.50, momentum 0.07-0.46), while every player carries
the last turn on (momentum 0.23-0.69, share 0.03-0.27). A per-tick distribution does not show timing; AimM's fit does.
Overlapping submovements, the arm's inertia and that fit as a target fixed it: a model has to match the statistic each
check judges, not only the marginals. Motor noise is held at 5 % of a movement or more: the fight ticks hold too few
large turns to fit it, and without it a glance's 45-degree return landed within 0.04 degrees of the target's centre.

## Validation (`HumanModelTest`, in every CI run)

Hold-out replay: the hand gets the target's direction as the player saw it, tick by tick, at 120 fps (15 % frame
jitter) with seeds the fit never saw; its ticks are compared with the player's in the same ticks. Report
`replay/build/human-model.md`. AimM's fit is judged for every player with 100 fit ticks: each of 8 replays needs a
finite fit over at least half the player's ticks, or the comparison fails rather than dropping out
(`correctionComparisonNeedsCoverage` holds that contract).

| | Hand (14 traces, 293-1,971 fight ticks) | Old simulator hand (same replay) |
|---|---|---|
| KS per-tick yaw / pitch turn | 0.04-0.13 / 0.05-0.17 | 0.08-0.70 / 0.18-0.72 |
| KS yaw / pitch error | 0.05-0.26 / 0.09-0.20 | |
| Rest share (model / players) | 0.01-0.64 / 0.06-0.69, within 0.07 | 0.00-0.06 |
| Direction changes per tick | within 0.04 | |
| AimM's fit, share minus momentum (mean of 8 replays / player; 100+ ticks) | -0.65 to -0.04 / -0.53 to 0.00, within 0.15 plus twice the replays' spread | |

Limits per trace: KS at most 0.25 plus `1.2 sqrt(2/n)`, mean of the four at most 0.13 plus the same. The loosest:
`keepsprint-slinky-trace6` (yaw error KS 0.26 on 293 ticks; its replays reach 71 of the player's 142 AimM ticks,
just the half required), the rest share of the lag-test players (model 0.01-0.03
against 0.08-0.10) and `legit-drop4-alfa`'s AimM fit (-0.35 against 0.00: this player closes more of the error per
tick than any hand the model makes while keeping its distributions).

| | Clicks (7 traces, 197-933 intervals) |
|---|---|
| Tick-interval histogram (total variation) | 0.03-0.11 |
| Rate within series (model / player) | 5.5-13.9 / 5.4-14.5 CPS, within 15 % |
| Fatigue (last third over first, model / player) | within 0.25 |
| AutoClickerG's lowest excess over 100 intervals at 5-10.5 CPS | `velocity-LEGITCPS029` 0.32 / 0.48 (the only one near G's margin 0.15); no run of steady windows in either |

## In the simulator

- `KillAuraSimulation.Profile.human(hand, clicks)` (opt-in, null by default; own random streams, so every other
  profile draws exactly as before): the hand aims in fights in place of the default hand, the clicks replace `cps`.
- `NetworkSimulation.Clicker.HUMAN` with `Config.humanClicks`: the fitted clicks over the exact lag model.
- `SimScenarios.humans`: every fitted hand with its own trace's clicks where it has them (otherwise another player's),
  at 40/80/150 ms and 60-240 fps with 2-12 s fights; every fitted clicker over `NetworkSimulation` with 6-15 s
  fights. Scope: Aim, KillAura, Reach, Hitbox, Misplace,
  AutoClicker (`HUMAN_SCOPE`) and the network scope.

Result (2026-12-22, `SimulatorTest`): no confirmed flag in scope in any of the 21 scenarios. Two single, unconfirmed
failures are registered as `known` (the baseline keeps them from growing; `SimScenarios.humanKnown`): AimM once each
(windows at 0.18 and 0.21 against the margin 0.15; with the target's motion missing, the fit sees more of the error).
KillAuraI's is gone since 2026-12-28: it took the break between two fights for a triggerbot (`docs/checks/killaura.md`).

A 10-minute session (fights of 10-25 s) with `velocity-LEGITCPS029`'s clicks, the steadiest in the corpus, failed
AutoClickerG 37 times (variance 0.14 over the whole-tick minimum at 8.5 CPS over 170-200 intervals) and AimF 4 times.
That player's trace has 197 intervals and reaches the tired 9 CPS only at its end, so the session is beyond what was
measured and is not kept as a scenario; it is evidence for AutoClickerG's documented risk (a steady hand at 5-10 CPS
for 17+ s, `docs/checks/autoclicker.md`). A long legit trace of a fast, steady clicker settles it.

**Margins against the model.** `-Dsimulator.humanSeeds=5` with `MarginAuditTest` moves every margin towards strict until a
fitted hand or a legit trace fails. Results and the defaults they moved: `docs/research/margin-audit-2026-12-22.md`.

## Moving opponents

`KillAuraSimulation.Profile.track` plays a fight in which both players move: a `Track` holds, per client tick, where the
player stands and where the client should show the opponent. The server sends the moves that lead there every other tick,
each between two transactions (the exact position is known, as from the plugin's `Pinger`), and the client interpolates
them over three ticks; the hand sees the frames' positions.

- `FightTracks` (replay tests) cuts the tracks from the legit corpus: every run of ticks on one opponent, back to back
  with a short walk between; 20 minutes over the 14 traces. `AimReflexTest.strafes` draws random ones for `core`.
- `Profile.assistShare` puts an aim assist on top of the hand: a share of the angle left per tick, spread over the
  frames in whole mouse counts, for the yaw and with `assistPitch` the pitch. `assistSpeed` caps its turn (degrees per
  tick), `assistFree` lets go near the middle of the box, `assistDelayMs` aims at where the target was (`HandAssist`).
- `SimScenarios` `sim-legit-fight-*`: every hand in 10 minutes of these fights, judged by
  the Aim, KillAura, Reach, Hitbox and Misplace families. The red team's
  `aim-assist-hand` searches the assist's strength on them, `clicker-human-model` the clicks' rate, spread, double
  clicks and hesitation without fatigue.

A hand keeps its crosshair on the opponent 40 % of the fight time here (it hits standing opponents almost always).

## Limits

- The scenarios of "In the simulator" have opponents that stand still, so the target's direction changes only by the own
  strafe: slower than in the fights the hands were fitted on.
- Against an opponent who strafes hard the hands lose momentum that players keep (`docs/checks/aim.md`, AimM): a failure
  of AimM there is no evidence against its limit.
- Short traces fit loosest: `keepsprint-slinky-trace6` (293 fight ticks) and `legit-highping-200ms-25min` (69 ticks
  for AimM's fit).
- Seven clickers and fourteen hands from a handful of players; more legit traces (`/cryon trace`, any skill) widen it.
  Refit: `./gradlew :replay:test --tests '*HumanFitTool*' -Dhumanfit=all` (or trace names; `-Dhumanfit.refine=true`
  near the current values), paste the printed lines and the clickers' `fatigueMax`, then run `HumanModelTest` and the
  simulator.
