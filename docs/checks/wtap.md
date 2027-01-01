# WTap / NoStop

Sprint reset modules (WTap, SprintReset, NoStop) reset the sprint after every hit, so the next hit gives extra
knockback. A 1.8 server only gives the sprint bonus on the first hit after `START_SPRINTING` (the hit turns off the
server's sprint flag), so players release W and press it again. These checks cover it:

| Check | Catches | Rule |
|---|---|---|
| BadPacketsF | NoStop that sends STOP+START at once | Two sprint (or two sneak) packets in the same tick. `onUpdateWalkingPlayer` compares `isSprinting()` with the last sent state once per tick and sends at most one. Exact. |
| SpeedC | NoStop that sends STOP and keeps the sprint speed | A tick the client reported as "not sprinting" moved with more input than walking. Removed: PredictionA and its NoStop rule catch it. |
| WTapB | NoStop that keeps sprint on and sends START again after hits | The same sprint packet twice in a row (START after START). Exact. |
| WTapA | WTap modules that really stop for one tick | 12 of the last 16 resets after a sprint hit stopped in the hit tick and started again the tick after (a start the server's echo may explain is not judged unless a stop 1+ ticks after a hit proved the sprint key). |
| WTapD | WTap modules that stop in the hit tick and start 1-3 ticks later (random hold) | 18 of the last 20 resets after a sprinting hit on a player stopped in the hit tick itself and started again without a double tap or the server's echo to explain it. |
| WTapE | WTap modules with a fixed "delay after attack" (in ticks) on every hit | 40 resets in a row stopped the same number of ticks (1+) after the hit. |
| WTapF | WTap modules with a random delay and hold on every hit | 80 resets in a row stopped 0-3 ticks after the hit and started again 1-3 ticks later. |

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

Measured 2026-11-28: 146 project traces + 120 corpus traces,
23,963 sprint packets, **0 repeated** (not around the 2 respawns either). No NoStop trace yet.

## WTapA: details

Client ticks are counted from tick-ending flying packets, so ping and jitter do not move them. A reset = STOP after at
least one hit while the client was sprinting, then START. *Fast* = STOP in the tick of the first sprint hit and START
the tick after STOP: W let go with the click and up for one tick. When 12+ of the last 16 judged resets are fast, every
new fast reset fails (+1); a slow one subtracts 1; threshold 2.5. Before 2026-12-21: STOP at most 1 tick after the hit,
6 of the last 10 (7 of 10 before 2026-12-04).

**The server's echo (from 2026-12-21).** The echo of the own flag byte (`S1C`, sprint bit on) starts the sprint only of
a client that does not hold the sprint key: with the key held, a START the tick after the STOP needs W pressed again
(the key alone would have kept the sprint), and with W still up `onLivingUpdate` stops the echo's sprint in the same
tick. A double-tap sprinter (no key) who holds W has its sprint stopped by every sprinting hit on a player
(`attackTargetEntityWithCurrentItem`), and an echo of its last START arriving the tick after sends START with no key:
a fast reset without any W-tap. Such a client's stops are all in the hit tick, so one stop 1+ ticks after a sprinting
hit on a player (no item use) among the last 20 resets proves the key. Without that proof, a fast reset whose START the
echo may explain (WTapD's window: exact with echo reports, 3 transactions guessed in older traces) is not judged
(neither fast nor slow, like a blockhit), so a module that always stops in the hit tick is judged on the starts no echo
explains. With the key proven the echo excuses nothing.

Blockhit is not judged (from 2026-11-29): if a `C08` (item use, e.g. sword block) comes after the sprint hit in the tick
of the STOP, the reset is the block's (from 2026-12-22; before, any `C08` until START excused it). An item that is not
kept in use (a block, a rod, `USE_NONE`) slows nobody and excuses nothing, and a `C08` after the STOP did not cause it: a
START the tick after is judged, a later one is not (the use may have kept the sprint off). `EntityPlayerSP.onLivingUpdate` multiplies input by 0.2 while an item is used, so the
sprint stops in the blocking tick, and START comes when the block is released. That is fast and regular for any
blockhitter (BlockHit 100 % gave many WTapA flags in test replay 24/25), but it is not a W-tap. The reset is
counted neither as fast nor as slow. A vanilla client cannot hit while blocking, so the block always comes after the
hit.

**Why these margins (2026-12-21, issue #171).** 6 of 10 is a per-window rule judged on overlapping windows; over a long
session a hand that W-taps after every hit reaches it (the 30-minute rhythmic stress hand failed 28 times, the plain
corpus hand in 10 of 20 seeds). Measured on every bundled and project trace:
- Hands (33 traces with 20+ resets): fast under the old definition up to 21 % of a trace (`legit-pvp-b-01`, 12 of 57);
  5 of those 12 stopped the tick after the click. In the hit tick: 12.3 % at most (7 of 57), next 12 % and 9.5 %.
- The recorded sprint reset module (6 traces): every fast reset stops in the hit tick, none the tick after; 39-77 %
  of its resets. So the narrower definition halves the hands and keeps all of the module's.
- Model (as WTapD's): each reset repeats the last with chance rho, else is drawn fresh. Monte Carlo, 40,000 sessions,
  share of sessions with any WTapA failure (no echo excuse counted, so as at low ping):

| Hand | Resets | 6 of 10 | 8 of 10 | 11 of 14 | 12 of 16 (chosen) | 13 of 16 |
|---|---|---|---|---|---|---|
| highest measured, 12.3 % fast, independent | 1,000 / 3,000 | 19 % / 46 % | 0.13 % / 0.41 % | 3E-5 / 5E-5 | 3E-5 / 3E-5 | 0 / 0 |
| highest measured, rho 0.15 | 1,000 / 3,000 | 62 % / 95 % | 4.2 % / 12 % | 0.21 % / 0.68 % | 0.15 % / 0.44 % | 7E-5 / 6E-4 |
| stress: 27 % in the click tick, half W up one tick (13.5 %), rho 0.2 | 1,000 / 3,000 | 83 % / 99.6 % | 11 % / 30 % | 1.0 % / 3.1 % | 0.71 % / 2.0 % | 0.12 % / 0.33 % |
| old definition, 21 % fast, rho 0.15 | 1,000 / 3,000 | 99.6 % / 100 % | 34 % / 72 % | 5.3 % / 15 % | 4.3 % / 13 % | 0.88 % / 2.7 % |

  13 of 16 loses keepsprint-cheat-08 (one failure, never confirmed); 12 of 16 keeps all four detections. The stress
  row is above every measured hand (27 % comes from 8 of 30 resets, rho 0.2 above the 0.15 measured at most).
- Bundled cheat traces: keepsprint-cheat-10 8 failures, -13 7, -08 3, -07 14 (all confirmed; before: 15, 19, 13, 20);
  keepsprint-cheat-09's 2 unconfirmed failures are gone.
- Simulator, 20 seeds each, 30 minutes: the rhythmic stress hand best 11 of 16 (without any echo excuse; the hands prove
  the key), the steady-delay hand 7, the corpus hand 6: 0 failures. A perfect module (W up one tick after every hit, 9
  CPS, 40 ms, echo reported): caught on 20 of 20 seeds. The echo may explain 60 % of its starts there; counting those
  as slow instead of leaving them out drops it to 40 % fast and most seeds.

## WTapD and WTapE: details (2026-12-21, issue #97)

Same resets as WTapA, but only after the first sprinting hit on a **player** since the last START
(`EntityOtherPlayerMP.attackEntityFrom` returns true, so the client's `attackTargetEntityWithCurrentItem` runs
`setSprinting(false)`; a mob's returns false on the client) and only when no item use after the hit came in the tick of the
stop (a blockhit: see below). WTapD keeps a ring of the last 20 resets, WTapE the current run; O(1) per packet.

**What a 1.8.9 hand can send** (`EntityPlayerSP.onLivingUpdate`, `onUpdateWalkingPlayer`; tick order C02 → C0B sprint
→ C0B sneak → C03):
- **Sprint key held** (or a toggle-sprint mod that holds it): the hit's `setSprinting(false)` is undone in the same
  tick (not sprinting, forward ≥ 0.8, fed, not using an item, key down), so no packet. A stop in the hit tick needs W
  let go in that very tick, together with the click.
- **No sprint key** (double-tap sprinting): every sprinting hit on a player stops the sprint in its tick. The sprint
  only comes back with a double tap: on the ground and not sneaking at the end of the last tick, W up then and down
  now, and the toggle timer (7, counted down at the start of each tick) still running from a first press `P <= E - 2`
  (which needed the ground, no sneak and W up in `P - 1`, no sprint and no timer running). WTapD gives the double tap
  the benefit of the doubt whenever one fits, but a W let go in the hit tick itself (`P - 1` or `E - 1` = the stop)
  is as locked as a key holder's: so a start 1-3 ticks after a stop in the hit tick is never a double tap.
- **The server's echo** (`S1C`, the own flag byte, `EntityTrackerEntry` sends it to the player too): an echo with the
  sprint bit on, processed while the client is not sprinting, sets the flag, and `onUpdateWalkingPlayer` sends START
  with no key. With echo reports (`serverSelfFlags`, live since 2026-12-19): possible in a tick that answered the
  transaction before it but not the one after. Without (older traces, the simulators): guessed from every START, echoed
  within 3 transactions after the one written before it.

**WTapD** (*locked*): stop in the hit tick, start explained by neither. When `margin` (18) of the last 20 resets are
locked, every further locked one fails (weight 1, threshold 2.5, decay 1 per other reset).

**WTapE** (*fixed delay*): the stop the same number of ticks (1-15) after the hit in `margin` (40) judged resets in a
row; every further reset at that delay fails (threshold 2.5, decay 1). A module's "delay after attack" counted in
ticks on every hit gives one run; the longest run of any bundled trace is 5. Delay 0 is WTapD's (a double-tapper's
stops are all at delay 0).

**Why these margins (session, not window).** The windows overlap and a long fight has thousands of them, so a
per-window chance says little; and a hand may have a rhythm, so resets are not independent. The margins are chosen
against the most regular legit hands measured, over whole sessions of 1,000 resets (about 20 minutes of fighting:
the busiest bundled hands judge 2,900-3,400 resets an hour):
- Measured on the human hands (33 traces with 20+ resets, 2,969 resets, no item and no sprint cheat): 7.6 % of all
  resets are locked; the highest trace 27 % (8 of 30; 16 % on the longest ones). Lag-1: a locked reset is followed by
  a locked one 8.1 % of the time, an unlocked one 7.6 %; a delay repeats 12.7 % against 12.1 % for independent draws
  (pooled), 2x at most in one trace (lag-1 correlation about 0.15). The most regular delay: 46 % at 2 ticks (19 of 41,
  `backtrack-cheat-07`; upper bound 62 %).
- Model: each reset repeats the last one with chance rho, else is drawn fresh. Counted without the echo and double-tap
  excuses (so above what the check sees). Monte Carlo, 20,000 sessions each, for WTapD; exact for WTapE's run:

| Hand (1,000 resets) | WTapD 13 of 20 | 16 of 20 | 18 of 20 (chosen) | WTapE 18 of 20 (a window) | 40 in a row (chosen) |
|---|---|---|---|---|---|
| locked 27 %, independent | 12 % | 1E-3 | < 5E-5 | | |
| locked 27 %, rho 0.15 | 42 % | 1.1 % | 3E-4 | | |
| locked 27 %, rho 0.2 | 54 % | 2.6 % | 7E-4 | | |
| one delay 46 %, independent / rho 0.15 | | | | 1.8 % / 12 % | 2E-11 / 8E-9 |
| one delay 62 %, independent / rho 0.15 | | | | 76 % / - | 2E-6 / 5E-5 |

  So the first margins (13 of 20 locked, 18 of 20 at one delay, from a per-window binomial) were not safe for a whole
  session of the most regular hands; 18 of 20 and a run of 40 are. The simulator replays the same stress hands for 30
  minutes (`sim-legit-wtap-hand-rhythmic`, `sim-legit-wtap-hand-steady-delay`; 20 seeds each: WTapD best 13 of 20,
  WTapE longest run under 40, 0 failures).
- What no margin covers: a hand that lets go of W in the very tick of the click on purpose, with about 20 ms precision
  (a release within the same 50 ms tick as the click about 70 % of the time). No bundled hand comes near (27 % at
  most); a module that randomises a quarter of its stops to the next tick looks the same.

**Measured (2026-12-21, 181 bundled traces):**

| Traces | WTapD most locked of 20 | WTapE longest run at one delay |
|---|---|---|
| Legit and humans with other cheats (all but the rows below, 163) | ≤ 7 (`velocity-cheat-02`; next 6, then ≤ 4) | ≤ 5 (legit-labelled ≤ 3) |
| keepsprint-cheat-10 / -13 / -07 / -09 / -08 | 18 / 17 / 17 / 14 / 13 (WTapD fails 3 on -10; WTapA confirms all but -09) | ≤ 3 |
| keepsprint-cheat-06 (slow resets) / no sprint resets | 8 / 0 | ≤ 1 |

These traces predate the echo reports: their echoes are guessed, which excuses some of the module's starts.

Simulator (`KillAuraSimulation.SprintReset`, the server's echo reported as live, 5 min each unless noted): a hand
W-tapping after half its hits (9 and 12 CPS), a double-tap sprinter (exact toggle timer), a blockhitting hand and the
two 30-minute stress hands above: 0 WTapD/WTapE failures, the first four also as 1.7 clients. A module with W up 1-3
ticks: WTapD 9 failures (caught in 20 of 20 seeds, best 18-20 of 20; WTapA 46 before 2026-12-21); the same in a trace
without echo reports: WTapD best 13-16, and WTapA judges only the starts no guessed echo explains (a third fast): open.
A module with a fixed 2-tick delay on every hit: WTapE 495 (20 of 20 seeds).

## WTapF: details (2027-01-01, issue #1008)

WTapD wants the stop in the tick of the hit, WTapE one fixed delay. WTapF counts the resets in a row that stay inside
narrow limits, whatever they are in between: the stop 0-3 ticks after the first sprinting hit on a player, the start 1-3
ticks after the stop. A module that draws both at random never leaves them. A hand now and then does not reset at a hit
(the stop then comes after a later one), is late, or holds W up longer. One such reset ends the run. From `margin` (80) in
a row every further one fails (weight 1, threshold 2.5, decay 1 per other reset), so 82 in a row confirm.

The resets are WTapD's (`BoundedResets`, O(1) per reset): no item use in the tick of the stop, on 1.9+ only charged hits
with every tick proven. Two differences:
- A reset counts only while the sprint key is proven (a stop 1+ ticks after a hit among the last 20). Without the key
  every hit stops the sprint in its tick, so a quick double tap looks bounded: without this, a simulated
  1.21.11 double-tap hand reached 192 in a row.
- A reset left out because ticks may be missing still ends the run when it is longer than the limits.

**Why 80 in a row.** Share of resets inside the limits, 53 recordings of hands with 8+ resets (3,066 resets, without the
sprint reset cheats): 26 % of all, 56 % in the highest trace (`legit-pvp-a-01`, 53 of 95); after one inside 37 %. So a
window of 20 is not safe (14 of 20 measured), a long run is:

| Player | Longest run |
|---|---|
| The 53 recordings | 7 |
| The 41 with 30+ resets, each drawn out to 300 sessions of 1,000 resets (blocks of 10, which keep the rhythm) | 14 |
| Simulated hand, W-tap after every hit, 252 sessions of 10 minutes | 18 |
| Simulated stress hand, 27 % in the hit tick, rhythm 0.2, 84 sessions | 26 |
| Simulated stress hand, 62 % at 2 ticks, rhythm 0.15, 252 sessions | 51 |
| Double tap sprinter, blockhitting hand, 84 and 42 sessions | 0 |

Measured with the rule as it is: 0 failures on 191 bundled traces (3,586 resets; longest run of a hand 7, of the recorded
sprint reset module 14, which WTapA judges). Simulated fights on recorded movement (`FightTracks`), 10 minutes, 42 each:
modules with a delay of 0-2, 1-2 or 1-3 ticks and W up 1-2 or 1-3 on every hit are confirmed in 42 of 42, after 1.6-1.9
minutes (median; at most 3.2), and WTapA, D and E see none of them. 1.9, 1.14.4, 1.21.1 and 1.21.11 at 40-250 ms:
`ViaResetSimulationTest`; nine releases from 1.9 to 1.21.11 at 20-210 ms: `ModernWTapTest` (the longest run of a hand 9).

Alerts only. No recording of a module with a random delay exists yet, and no long one of a hand that W-taps every hit on
purpose: see "Known false positives".

## Measured (2026-11-17, all 136 project traces + corpus)

| Trace | Fast of 10 (max) | WTapA | SpeedC | BadPacketsF |
|---|---|---|---|---|
| Legit (pvp-a/b, player-*, highping, vel-legit, noslow-legit, legit-sprint-held-01) | ≤ 4 | 0 | 0 | 0 |
| Cheat traces played by humans (backtrack/fakelag/reach) | ≤ 5 | 0 | 0 | 0 |
| keepsprint-cheat-10 / -13 / -08 / -07 | 9-10 | 9/7, 14/10, 10/6, 17/14 (from 2026-11-29: 14/12, 14/10, 10/6, 19/17) | 0 | 0 |
| keepsprint-cheat-09 / -06 | 7 / 5 | 1/0, 0 | 0 | 0 |
| Velocity cheat traces test3, test8.1 (alfa/Charli) | - | 0 | 2/1 each | 0 |

No legit trace has two sprint packets in one tick. SpeedC: simulator (`SpeedChecksTest`) 160 legit runs with random
sprint, sneak, jump, sprint hits and Speed effects: 0 failures; a NoStop client is confirmed (28/24 and 26/21 in 60 s).

## 1.9+ clients (from 2026-12-22)

WTapA-F judge 1.9+ clients (ViaVersion) by their release's `LocalPlayer.aiStep` (facts: `docs/CLIENT-1.9.md`, "Sprint
resets"). The rules above stay; what differs:

- **Which hits stop the sprint.** Only one the attack charge surely let through (`AttackCharge` FULL). After a weaker
  hit a client without the sprint key runs on until the server's echo stops it, the same number of ticks after every
  hit: that is no module's delay, so WTapD and WTapE start only from charged hits.
- **Double tap.** Seven ticks (1.21.9+: an option, 0-10, counted as 10). Up to 1.21.4 on the ground, 1.13+ also with the
  eyes in water; from 1.21.5 anywhere. WTapD takes a start a double tap may explain as the hand's.
- **Crouched hits, 1.14+.** A crouched player keeps a sprint but cannot start one, so a crouched hit stops it until the
  player stands: not judged by WTapD and WTapE. The same goes for the server's echo of the hit (sprint bit off) when it
  reaches a player who crouched since: the stop comes a round trip after the hit, every time. Measured with a hand that
  crouches 2-4 ticks before most of its hits (speed 4, 90 ms): over 40 stops at one delay in a row before this rule
  (a false WTapE flag), at most 7 with it.
- **A stop without a reason** is PredictionA's NoStop rule (`input-rules.md`), with each release's own reasons.
- **Skipped ticks.** WTapA leaves out a fast reset with room for a skipped tick; WTapD and WTapE judge a reset only when
  every tick from the hit to the start is proven or the player slid on through it (`TickSpans.likelyGap`: a tick
  without a packet moves less than the threshold, and a player who moved well over it slides on). A module that holds
  its packets back at each hit so that ticks seem skipped is caught as without: 0, 35, 60 and 90 ms late on 1.9, 1.12.2,
  1.16.2 and 1.21 (`modulesWithDelayedHitsFail`).

Measured: `ModernWTapTest`, 9 releases from 1.9 to 1.21.11 (1.21.2+ with and without the tick end), ViaVersion's attack
speed 20 and the default 4, pings of 20, 90 and 210 ms with a quarter of it as jitter, 5 minutes each. Hands (key held
with W-taps, double tap, crouching through hits, W only): 0 failures on 77,049 resets judged by WTapA, 4,883 left out for
skipped ticks; at most 6 of 16 fast (12 fail) and 13 of 20 locked (18 fail). Caught everywhere: a one-tick reset (WTapA), 1-3 ticks at random (WTapD), a fixed delay (WTapE), repeated
starts (WTapB). Five legit 1.8 traces replayed as 1.21 and 1.21.2+: 0 failures.

The one real 1.9+ trace (1.21.9+, a reach cheat): WTapA, B, D and E 0. The NoStop rule fails 12 times: the client starts its sprint
around its hits and stops it a tick later with W down. 6 of the 12 stops come 9 or more ticks after the last packet that
could have turned the server's flag off, so no echo of the client's own packets explains them; for the other 6 one might,
because the trace is older than echo reports. A plugin that turns the sprint off would look the same in this trace. Live,
every echo is reported. No legit 1.9+ trace yet.

## Modern servers

WTapA-F judge 1.16.2+ clients on servers from 1.20 on as above. The attack charge is real there: only a hit of a charged
weapon stops the sprint, so a sword gives one reset to judge every 12.5 ticks at the most and the rules need longer fights.

Measured: `ModernWTapTest` with 1.20.6, 1.21.1, 1.21.11 and 26.4 servers (`SimClient.modern`): hands 0 failures, every module
caught. A real Paper: `LiveModernDuelTest` in [LIVE-TEST.md](../LIVE-TEST.md).

## Known false positives

- WTapD, theoretical false positive: a player who does not hold the sprint key and starts the sprint with the sprint
  key (one press, not held) 1-3 ticks after 18 of 20 hits, or who lets go of W in the very tick of the click, on
  purpose and precisely (see above). The highest measured is 7 of 20.
- WTapF, theoretical: a hand that resets at every single hit, always within 3 ticks and never with W up for more than 3,
  82 times in a row. The highest measured is 7. A long legit trace of a hand that W-taps every hit would settle it.
- WTapA: remaining session risk for the most regular hand modelled: 0.7 % of 1,000-reset sessions (table above).
  Long legit traces of hands that W-tap every hit would settle it.
- A legit player who lets go of W in the click tick and presses it the next tick after 12 of 16 hits would flag; the
  most measured is 12 % of a trace's resets (3 of 16 at most in a window).

**Tightened 2026-12-04 (7 -> 6 of 10).** 0 new flags on any trace. First confirmation of the sprint reset traces: keepsprint-cheat-08
44.6 -> 28.2 s, 0.65-live2 29.3 -> 11.7 s, 0.6 17.0 -> 16.0 s, 0.8 12.4 -> 11.9 s.
- SpeedC: none known. Plugins that raise walk speed are not known to the model (like SpeedA).
- WTapB: no known false positives. A NoStop that sends STOP+START in the same tick instead is caught by BadPacketsF.
- NoStop with W held is PredictionA's (`input-rules.md`).
- Alerts only (ban-vl 0); SpeedC and WTapA, B, D, E, F have `mitigate: false`.
