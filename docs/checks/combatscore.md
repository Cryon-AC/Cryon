# CombatScoreA

Code: `core/.../check/combatscore/CombatScoreChecks` (reads `core/.../combat/CombatEvidence`, which the combat checks
fill). Native 1.8.x clients only. New (2026-12-08): alert and `violations.log` only, no ban (`ban-vl: 0`).

| Check | Fails | Targets |
|---|---|---|
| CombatScoreA | 2+ independent combat measurements (aim, clicks, accuracy, knockback timing) near the edge of legit within about a minute, while each stays below its own check's limit | Closet cheats tuned to stay just under every single combat check (AimAssist, a randomized aura/clicker) |

Off by default (since 2026-12-20): turn it on with `/ac menu` or `checks.CombatScoreA.enabled: true` in
`config.yml`. A config.yml that still holds the old `enabled: true` default loses it once at startup
(`CheckService.RETIRED_DEFAULTS`). The corpus, simulator and red team still measure it.

## Model

LagScoreA adds up *failures*. A closet cheat does not fail at all, so CombatScoreA reads the *measurements* the checks
judge, also when they pass: each check offers its newest value to `PlayerContext.evidence()` (one array slot, no
allocation), and CombatScoreA turns it into a level, 0 at a typical player, 1 at the check's own limit, linear between:

| Signal | From | Level 0 | Level 1 | Group |
|---|---|---|---|---|
| Aim error spread over 20 hits on a moving target | AimI | 3.0° | 1.0° (AimI's limit) | aim |
| Slow approaches of 150 that crossed through the target | AimF | 22 (the lowest legit rate, 14.5 %) | 4 (AimF's limit) | aim |
| Click intervals of 100 that are exactly 1 tick | AutoClickerD | 55 % | 83 % (AutoClickerD's margin) | clicks |
| Attacks per click over the last 100 clicks in fights | CombatScoreA itself | 70 % | 100 % | accuracy |
| log10 chance of the hits in the knockback tick | VelocityG | -2 | -6 (VelocityG's margin) | kb timing |
| Landed hits of the last 20 followed by silence through ticks 1-9 and a click in tick 10-12 | CombatScoreA itself | 25 % | 90 % (HitSelectA's 18 of 20) | hit select |

**Near misses** (from 2026-12-11). A failure of a combat check that its buffer did not confirm is a sub-threshold
signal as well: it gives the check's group the level buffer / threshold (1 when confirmed), decayed like the
measurements. Groups: Aim and KillAura join *aim*, AutoClicker *clicks*, HitSelect *hit select*, Reach and Hitbox
*reach*, Velocity, KeepSprint, WTap, KnockbackDelay and KnockbackDisplace *knockback*. A group counts with its highest
level of any kind, so a near miss never adds to a measurement of the same hand. Fed every violation of those families
(`CheckService` and `CorpusTest`, like LagScoreA) from any thread; judged on the player's next client tick, so it
costs nothing until one of them fails. The alert names it (`ReachA near miss (0.80)`).

A level is halved every 60 s after its measurement. The two aim signals measure the same hand, so a group counts with
its highest level. On each new measurement CombatScoreA adds up the groups at 0.25 or more:

- fewer than 2 such groups: nothing (one group alone never fails it, however high; that is its own check's job);
- more than 1.5 + `margin`: a failure, at most one every 5 s. Threshold 2.5, decay 0.1 per passed judgement, so the
  second failure close after the first confirms.

The alert names the measurements and their levels (`combat measurements together 1.67: aim spread 1.30deg (0.85) even
clicks 78% (0.82)`). `/ac info` shows the highest score of 2+ groups. Costs O(signals) per new measurement, nothing per
packet.

## Measured (2026-12-08, `CombatScoreStatsTest`, corpus + all 175 project traces, 295 in all)

| Traces | Highest sum of all groups | CombatScoreA |
|---|---|---|
| 33 legit traces (incl. 200 ms 25 min, Clumsy lag 75-340 ms, drop 3-4, wifi downlink holds, butterfly clicking at 80 % 1-tick) | 0.93 (legit-sneak-ceiling-02: clicks 81 %, nothing else) | 0; never 2 groups at 0.25+ at once |
| Vape KillAura 360, AimAssist (angle 25, lag 75), Drip LagRange, Drip Backtrack 100, Vape Reach 3.25, Hitbox lag 75, WallB aura, Drip velocity H0, alfa snap aura, held autoclicker, 3 Charli/alfa velocity traces | 1.56-3.00 | 1-9 failures, confirmed on 12 |
| Simulator (21 synthetic, incl. 3 legit combat and 5 legit network patterns) | - | 0 on legit |

**2026-12-11 (near misses + hit select), same 295 traces:** no legit trace changed (highest 1.09, vel-legit-lag75,
unchanged and without a failure; margin 0.41). CombatScoreA now also fails on 13 cheat traces it missed before, among
them `velocity-drip-legit-alfa` (Drip Velocity "Legit": VelocityE near misses + hit timing), `keepsprint-slinky-trace3/5`,
`keepsprint-vape-retain0.65/0.7/0.8`, `walla-slinky-piercing` (only AimI=2 alone), `killaura-vape-lowangle-16ms`,
`killaura-vape-2targets`, `reach-vape-3.25-lag75`, `reach-vape-4.0` and `hitbox-vape-2x`, and confirms on 9 more.
Hit select reaches at most 15 % on legit (`legit-drop4-alfa`, 82 cycles) and 45 % on the owner's deliberately timed hits
in the KeepSprint traces (level 0.31).

Every cheat trace above is also caught by a single check: no trace yet holds a closet cheat that passes all of them.
CombatScoreA is the net for that case. Margin to legit: 0.57 (1.5 against 0.93).

### Measurements tried and dropped

- **Mean reach of the last 20 hits:** legit reaches 2.93-2.94 (200 ms ping, legit-player-02), Vape Reach 3.25 only
  2.76 (ReachA takes its long hits). No separation; closet reach is already judged exactly by ReachA/HitboxC.
- **Share of the last 20 hits beyond 2.9 blocks (2026-12-11):** legit 200 ms reaches 100 %, legit-player-02 75 %,
  Vape Reach 3.25 65 %. Reversed by ping.
- **Share of the last 20 hits on a held view (`heldNanos` > 30 ms):** legit lag75-drop3 100 %, lag-340ms 95 %, Vape
  FakeLag 90 %, Backtrack 100 ms 60 %. Legit lag dominates; BacktrackE judges the held hits exactly.
- **AutoClickerB rhythm ratio:** legit as low as 0.13 (200 ms) and 0.38, cheats 0.43-0.88. Reversed, useless here.

## Known false positives

None on the traces. Risk: a legit player who clicks evenly (80 %+ 1-tick, butterfly) *and* hits almost every click
in the same minute; the corpus has no such player (best accuracy of an even clicker 63 %). Tell Claude about any
CombatScoreA alert without another combat check confirmed, and trace the player.

## Research

`./gradlew :replay:test --tests '*CombatScoreStatsTest*' -Dcombatscore=<dir1>:<dir2> -Dcombatscore.out=<file>`: per
trace, every measurement (count, 10/50/90th percentile, most extreme) and CombatScoreA's failures.
