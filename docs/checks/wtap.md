# WTap / NoStop

Sprint reset modules (WTap, SprintReset, NoStop) reset the sprint after every hit, so the next hit gives extra
knockback. A 1.8 server only gives the sprint bonus on the first hit after `START_SPRINTING` (the hit turns off the
server's sprint flag), so players release W and press it again. Five checks cover it:

| Check | Catches | Rule |
|---|---|---|
| BadPacketsF | NoStop that sends STOP+START at once | Two sprint (or two sneak) packets in the same tick. `onUpdateWalkingPlayer` compares `isSprinting()` with the last sent state once per tick and sends at most one. Exact. |
| SpeedC | NoStop that sends STOP and keeps the sprint speed | A tick the client reported as "not sprinting" moved with more input than walking. See `speed.md`. |
| WTapB | NoStop that keeps sprint on and sends START again after hits | The same sprint packet twice in a row (START after START). Exact. |
| WTapC | NoStop that really stops the sprint a few ticks after the hit but keeps W down (Slinky Sprint Reset "NoStop") | A `STOP_SPRINTING` in a tick that the movement prediction proves ran with the forward key down, with no hit, wall, sneak, item, hunger, sprint timer or server echo to stop it. Exact. |
| WTapA | WTap modules that really stop for one tick | 6 of the last 10 resets after a sprint hit stopped at most 1 tick after the hit and started again the tick after. |

## SpeedC: details

`EntityPlayerSP.onLivingUpdate` sets the sprint state (and so the speed attribute) before the movement, and
`onUpdateWalkingPlayer` reports it after. On the ground, the tick's own sprint packets are therefore the state the
movement used: input at most `0.1 x (1 + 0.2 x Speed) x 0.16277136 / 0.546^3` instead of sprint's `0.13 x ...`. In the
air the input is `jumpMovementFactor`, which `EntityPlayer.onLivingUpdate` sets *after* the movement: there the
previous tick's state applies (the first version without that failed 1 tick after every STOP in the air on legit
traces; fixed). The sprint jump boost is not allowed in a non-sprint tick. Same model, collision rules and exceptions as
SpeedA; only judged once a sprint packet has shown the state (not when a trace starts in the middle of a session).

## WTapB: details (NoStop)

`EntityPlayerSP.onUpdateWalkingPlayer` only sends `START_SPRINTING` when `isSprinting() != serverSprintState` and then
sets `serverSprintState`; the same for STOP. One player entity therefore always alternates START, STOP, START. The hit
(`attackTargetEntityWithCurrentItem`) turns off the server's sprint; a NoStop client keeps its own sprint on and sends
START again (after the hit, before the next), so the server gives sprint knockback on every hit without a STOP coming
that WTapA, BadPacketsF or SpeedC can see. Every repeated sprint packet fails (+1, threshold 2.5: the third is
confirmed); an alternating one subtracts 0.05.

A new entity (`S01` join, `S07` respawn/dimension, proxy server switch) starts with `serverSprintState = false`, and
packets from the old one may still be on the way. So the last packet is forgotten until the client has answered a
transaction written after the join/respawn; the first known packet after that is not judged. Sprint packets are not
sent while riding, but `serverSprintState` persists, so the order holds. Native 1.8 clients only (like WTapA).

Measured 2026-11-28 (`SprintRepeatStatsTest`, `-Dsprintrepeat=<folder>`): 146 project traces + 120 corpus traces,
23,963 sprint packets, **0 repeated** (not around the 2 respawns either). No NoStop trace yet.

## WTapC: details (NoStop with W held)

`EntityPlayerSP.onLivingUpdate` turns the sprint off only when `moveForward < 0.8` (no W, sneaking x0.3, an item in use
x0.2), the last move hit a wall (`isCollidedHorizontally`), the food is 6 or less (without `allowFlying`), or 600 ticks
after `setSprinting(true)`. The client's own hit on a player also stops it (`attackTargetEntityWithCurrentItem`), and the
server's echo of the player's own flag byte (`S1C`, index 0) overwrites the flag without `setSprinting`, so a client that
does not hold the sprint key then sends STOP with W held. Slinky's Sprint Reset "NoStop" calls `setSprinting(false)`
200-300 ms after the hit while the player keeps running: the STOP is not in the hit tick (WTapA), alternates with START
(WTapB), comes alone (BadPacketsF) and the player really walks (SpeedC).

- Network thread (`PredictionChecks.stopUnexplained`): a STOP is a candidate unless the client is 1.7, the tick is
  before the answer to a join/respawn, the tick resolved a hit, the sprint started 599+ ticks ago (`sinceStart`, the
  600-tick timer), the confirmed or pending food is 6 or less, or a sprint-off echo may have been processed in that
  tick.
- Echo, exact (`SprintEchoes`, from 2026-12-19): the plugin reports every own `S1C` flag byte
  (`ConnectionEvents.serverSelfFlags`, trace record 66; every trace starts with a -1 marker) and writes a transaction
  right after a sprint-off echo. An echo written after transaction `j` is processed between the answers to `j` and
  `j + 1`: only the tick with `acked >= j` and the previous tick's `acked <= j` may stop for it.
- Echo, guessed (older traces without the marker): KeepSprintA's rule. Every flag packet that may change the server's
  flags while it may sprint (hit, STOP, sneak, item), if the client still sprinted after it, may be echoed within 3
  transactions.
- Main thread (`MovementPredictor`): the tick before the stop was judged strict and exact, and the box swept from its
  start to its end, grown by 1e-4 + slack sideways, holds no block collision box (`PlayerPhysics.sweepFree`: no input
  that ends there hit a wall). The stop tick is judged strict and exact on land (not water, lava, ladder, flying),
  without sneaking or an item in use, its best input has the forward key, and no input without it (every start,
  velocity, slowdown, jump, strafe) lands within the tolerance (`notForward`).
- Each such stop fails (+1, threshold 2.5: the third is confirmed; a passing judged stop subtracts 0.05; margin 0).

Measured 2026-12-19 (`PredictionTraceTest`, `-Dprediction.traces=<folder>`), all 200 project + corpus traces: 6,597
sprint stops, 1,883 in a hit tick, 1,591 in a guessed echo window, 159 stops judged by the prediction (42 traces with
blocks; without recorded blocks the prediction rarely judges a stop), **0 failures** (41 legit traces, 34 judged legit
stops). Simulator (`MovementSimulationTest`): 16 + 8 hub legit seeds 0 failures; `Cheat.NO_STOP` (sprint off 1-3 ticks
with W held every 30-70 ticks) flagged 14, 8 and 10 times in 6,000 ticks on seeds 11-13. `SprintStopTest`: every stop
reason above passes, the stop one tick before the 600-tick timer fails. No NoStop trace yet.

## WTapA: details

Client ticks are counted from tick-ending flying packets, so ping and jitter do not move them. A reset = STOP after at
least one hit while the client was sprinting, then START. *Fast* = STOP at most 1 tick after the first sprint hit and
START the tick after STOP. When 6+ (7+ before 2026-12-04) of the last 10 resets are fast, every new fast reset fails
(+1); a slow one subtracts 1; threshold 2.5.

Blockhit is not judged (from 2026-11-29): if a `C08` (item use, e.g. sword block) comes after the sprint hit and before
START, the reset is the block's. `EntityPlayerSP.onLivingUpdate` multiplies input by 0.2 while an item is used, so the
sprint stops in the blocking tick, and START comes when the block is released. That is fast and regular for any
blockhitter (Vape BlockHit 100 % gave many WTapA flags in test replay 24/25), but it is not a W-tap. The reset is
counted neither as fast nor as slow. A vanilla client cannot hit while blocking, so the block always comes after the
hit.

## Measured (2026-11-17, all 136 project traces + corpus)

| Trace | Fast of 10 (max) | WTapA | SpeedC | BadPacketsF |
|---|---|---|---|---|
| Legit (pvp-a/b, player-*, highping, vel-legit, noslow-legit, keepsprint-slinky-trace6) | ≤ 4 | 0 | 0 | 0 |
| Cheat traces played by humans (backtrack/fakelag/reach, Drip/Vape) | ≤ 5 | 0 | 0 | 0 |
| Vape KeepSprint, Reset sprint ON (retain 0.6 / 0.65-live2 / 0.7 / 0.8) | 9-10 | 9/7, 14/10, 10/6, 17/14 (from 2026-11-29: 14/12, 14/10, 10/6, 19/17) | 0 | 0 |
| Vape KeepSprint retain 0.65 / 1.0 | 7 / 5 | 1/0, 0 | 0 | 0 |
| Velocity cheat traces test3, test8.1 (alfa/Charli) | - | 0 | 2/1 each | 0 |

No legit trace has two sprint packets in one tick. SpeedC: simulator (`SpeedChecksTest`) 160 legit runs with random
sprint, sneak, jump, sprint hits and Speed effects: 0 failures; a NoStop client is confirmed (28/24 and 26/21 in 60 s).

## Known gaps and false positives

- WTap with a random delay (2-4 ticks) or pauses looks like a fast human W-tapper and is not caught.
- A legit player who W-taps 1 tick right after 6 of 10 hits would flag; the highest measured legit is 4 of 10, humans
  with other cheats 5 of 10.

**Tightened 2026-12-04 (7 -> 6 of 10).** 0 new flags on any trace. Vape Reset sprint first confirmation: retain 0.7
44.6 -> 28.2 s, 0.65-live2 29.3 -> 11.7 s, 0.6 17.0 -> 16.0 s, 0.8 12.4 -> 11.9 s.
- A WTap module that also blocks after every hit is not judged by WTapA; the block itself gives the sprint reset.
- SpeedC: none known. Plugins that raise walk speed are not known to the model (like SpeedA).
- WTapB: no known false positives. A NoStop that sends STOP+START in the same tick instead is caught by BadPacketsF;
  one that only keeps sprint locally without sending START gives no extra knockback (the server's sprint is off).
- WTapC: NoStop with no delay (the stop in the hit tick) is excused by the hit; Sprint Reset "Sneak" mode is excused by
  the sneak. A stop in the one tick an echo of a real sprint hit may land in passes (at 1 transaction per tick that is
  one tick per hit). Only judged where the prediction is exact on land, so live (real blocks) far more than in traces.
  A client mod that calls `setSprinting(false)` on its own with W held (none known) would fail.
- Alerts only (ban-vl 0); SpeedC, WTapA, WTapB and WTapC have `mitigate: false`.
