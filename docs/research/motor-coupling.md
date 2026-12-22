# Click/mouse coupling, click timing and Fitts' law (2026-12-17)

Items F3 (coupling between the clicking and the aiming hand), C6 (Vape Extra/Extra+ and Slinky butterfly) and F4
(Fitts' law for aim) of the improvement list. Measured on every trace we have: corpus, archive, the project's trace
folder and all uploaded zips, 213 distinct traces after removing duplicates. **Result: no check built.** None of the
signals separates hands from clickers (or aim assist from aim) with a margin; the one hand signature found shows up
in only two players. What would unblock each item is listed at the end.

Tools: `MotorDumpTest` (every client tick: clicks as `AutoClickerChecks` counts them, attacks, raw look floats, eye
position, the last attacked player, client view, first branch), `SwingTimingDumpTest` (arrival time of every flying,
swing, attack, dig and place packet) and `motor-coupling.py` (all tables below; run line in its header).

## Groups

| Group | Traces | Note |
|---|---|---|
| Hand | delta002 (5 PvP traces + LEGITCPS), Charli LEGITCPS, the owner ~7 CPS | the only traces noted as own clicks |
| Clicker in fights | alfa's corpus `legit-pvp-*`, `legit-player-*`, `legit-highping-*`; Charli velocity test1; Bravo1 velocity test2 | the trace notes say an autoclicker was used |
| Clicker bench | Vape 001-007, Drip 001-011, Slinky jitter/butterfly 14 | mostly clicking in the air without moving the mouse |
| Aim assist | `aimassist-vape-adaptive-closest`, `killaura-vape-angle25-aimassist`, `killaura-aimassist-lag75` | |

Two labels are weaker than the docs assumed. Charli's velocity tests 3 and 6 click at 10.8-11.1 CPS with half 1-tick
and 40 % 2-tick gaps, the same profile as his velocity test1, which is noted as "autoclicker used"; AutoClickerF's
"true hands at 12.5+ CPS (Charli)" may be his clicker. `legit-pvp-a-01` was recorded on the same account and day as
`reach-vape-3.25`, `reach-vape-4.0` and `hitbox-vape-2x` and has their profile (12.9-14.4 CPS, 71-75 % 1-tick gaps).
So there is **no hand trace above 11 CPS**.

## F3: does a click move the mouse?

A 1.8.9 client applies mouse motion per frame and sends the look in the tick's flying packet; the click of that tick
is sent just before it. A click that jerks the mouse would show as a rotation in the click tick or the one after.

| Measure (fight ticks: an attack within 20 ticks, clicking within 5) | Hand | Clicker in fights | Separates? |
|---|---|---|---|
| Mouse still for 2 ticks, then: P(rotation in a click tick) / P(rotation in a tick without click) | delta002 0.059/0.057, the owner 0.079/0.075, Charli 0.270/0.255 | 0.04-0.45 / 0.08-0.49, no consistent difference | no: a click does not move a still mouse |
| corr(click, log(1+\|rotation\|)) at lag 0 | -0.03 to +0.00 | -0.01 to +0.07 | no |
| Same at lags -1 and +1 minus lag 0 ("mouse slows at the click") | **+0.05 to +0.09** (delta002 5 traces, Charli LEGITCPS) | -0.03 to +0.02; Charli velocity 3/6 -0.01/+0.03; all 25 other alfa/Drip/Vape fight traces -0.06 to +0.04 | only two players; see below |
| Click rate when turning fast (top 10 % of turns) / medium turns | 0.78-1.18 | 0.92-1.15 | no |
| Click rate with the crosshair 3+ half-widths off the attacked player / on it | 0.82-1.06 | 0.91-1.13 | no |
| Swings arriving under 2 ms before the flying packet of their tick | 0.69-0.96 | 0.70-1.00 (bench 0.59-0.96) | no: every client clicks inside `runTick` |

The physical premise of F3 (a click moves the mouse) does not hold at mouse-count resolution: a still mouse stays
still when its owner clicks, for all three hand players. Press and release fall in the same 50 ms tick for most
clicks, so any push and spring-back cancel inside the tick.

The one coupling found is the opposite effect: delta002 and Charli turn less in the click tick than in the ticks
around it (they steady the aim to click). An autoclicker's clicks are independent of the mouse, so they lack it.
It cannot be a check yet: it would fail every player whose hand does not steady at the click, and only two players
show it (one of them in a single trace at 6 CPS). Per trace it needs about 2,000 fight ticks with clicking (100 s)
for a standard error of 0.02-0.03, and the closest clicker trace (`hitbox-vape-lag75`, +0.043) sits next to the
lowest hand trace (+0.050).

## C6: Vape Extra/Extra+ and Slinky butterfly

AutoClickerH (2026-12-15) now catches Vape Extra+ 004/006 and Slinky butterfly/jitter 14. Still not caught: Vape
Extra+ 003 and 007 and alfa's light clicker in fights. 003 and 007 were recorded with a still mouse, so no coupling
measure can judge them; alfa's clicker runs at 11-15 CPS, and with no hand trace above 11 CPS (above) every interval
statistic that flags it is untested against a human at that rate. Lowering AutoClickerF's 600 windows has the same
problem: its hand reference at 12.5+ CPS may be a clicker.

## F4: Fitts' law

An acquisition starts with the yaw 2+ hitbox half-widths (`atan(0.4 / distance)`) off the attacked player and ends
inside its box within 30 ticks; index of difficulty `log2(D / W + 1)` with `D` the largest error and `W` the box
width, movement time from the largest error to the box. Throughput = bits per second.

| Traces | Acquisitions per trace | Median throughput |
|---|---|---|
| Hand (delta002, Charli) | 8-87 | 7.0-8.1 bit/s |
| Legit aim with a clicker (alfa, Charli, Bravo1) | 17-76 | 6.1-9.1 bit/s |
| `aimassist-vape-adaptive-closest` | 5 | 7.1 |
| `killaura-aimassist-lag75` | 14 | 9.8 |
| `killaura-vape-angle25-aimassist` | 19 | 12.8 |
| Every other trace with 20+ acquisitions (43) | | up to 10.0, one unlabelled suspect 12.5 (`suspects-echoplayer`) |

The aim assist keeps the crosshair near the player, so its traces hold only 5-19 acquisitions, and the pure
AimAssist trace sits inside the legit range. Movement time against difficulty (the Fitts slope) varies from 0.8 to
4.8 ticks per bit between delta002's own traces. The time of peak speed within an acquisition (human:
mid-movement) is 0.33-0.86 of the movement for legit and 0.33-0.83 for the aim assist. Not built; AimF (overshoot)
and AimP (reflexes; AimJ until 2026-12-22) remain the aim-assist checks.

## What would unblock it

- **F3 and C6:** the same player, same mouse and sensitivity, two traces each: 2 min PvP clicking by hand as fast as
  they normally fight (12-16 CPS if they can), then 2 min with Vape Extra+ (and Slinky butterfly) at the same CPS.
  From at least three players besides delta002, including one jitter clicker and one butterfly clicker. That tests
  whether "mouse slows at the click" holds for every hand and gives the first hand references above 11 CPS.
- **F4:** the AimAssist pairs AA1-AA4 in `/mnt/project-files/traces/AIMASSIST-TRACES.md` (same player with and
  without assist, low speed), plus fights where the target leaves the crosshair often (strafing, distance changes).
