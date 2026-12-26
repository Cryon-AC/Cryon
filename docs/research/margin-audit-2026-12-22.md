# Margin audit of Aim, KillAura and AutoClicker with the human model, 2026-12-22 (team-1, #311)

`MarginAuditTest` on the 16 enabled Aim, KillAura and AutoClicker checks with a non-zero default `margin`, over 415
traces: corpus, archive, simulator patterns and the 21 fitted human scenarios (`docs/HUMAN-MODEL.md`) at five seeds each
(`-Dsimulator.humanSeeds=5`). Each margin was moved towards strict alone and
bisected to its edge, as on 2026-12-20; the difference is a legit side that plays
with fitted hands and clicks instead of a few traces.

`./gradlew :replay:test --tests '*MarginAuditTest*' -Dmargins.audit=true -Dsimulator.humanSeeds=5
"-Dmargins.audit.match=(Aim|KillAura|AutoClicker)[A-Z]"` (about 10 min with `-Dmargins.audit.threads=4`)

| check | default | stricter | edge | headroom | cheat default (failures/traces) | cheat at edge | first dirty | first new legit/pending failures |
|---|---|---|---|---|---|---|---|---|
| AutoClickerA | 22.00 | smaller | 21.66 | 2% | 201/6 | 203/7 | 21.31 | 1 on `legit-highping-200ms-25min` |
| AutoClickerB | 0.1000 | larger | 0.1281 | 28% | 16/3 | 17/4 | 0.1328 | 1 on `legit-highping-200ms-25min` |
| AutoClickerC | 40.00 | smaller | 28.13 | 30% | 0/0 | 23/5 | 27.50 | 3, 2 of them on `legit-highping-200ms-25min` |
| AutoClickerD | 0.8300 | smaller | 0.8170 | 2% | 557/18 | 585/18 | 0.8041 | 1 on `legit-sneak-ceiling-02` |
| AutoClickerF | 0.1200 | none | - | - | 0/0 | - | - | no effect between 0.5x and 2x |
| AutoClickerG | 0.1500 | larger | 0.1570 | 5% | 52/2 | 52/2 | 0.1641 | 4, 2 of them on human `pvp-a-01` |
| AutoClickerH | 3.000 | smaller | 2.016 | (3 blocks either way) | 69/22 | 69/22 | 1.969 | 30, 5 of them on `fakelag-drip-static200` |
| AutoClickerI | 9.000 | smaller | 9.000 | 0% | 341/19 | 341/19 | 8.859 | 15, 3 of them on human `highping-200ms-25min` (network) |
| AutoClickerJ | 4.000 | smaller | 0.000 | 100% | 71/6 | 98/6 | - | clean at the extreme |
| KillAuraG | 5.000 | none | - | - | 0/0 | - | - | no effect between 0.5x and 2x |
| KillAuraI | 3.000 | smaller | 2.016 | (3 exits either way) | 30/7 | 30/7 | 1.969 | 12, 5 of them on human `player-lag75-190ms` |
| AimK | 0.8750 | smaller | 0.5742 | 34% | 0/0 | 0/0 | 0.5605 | 1 on `legit-drop4-delta002` |
| AimL | 300.0 | none | - | - | 0/0 | - | - | no effect between 0.5x and 2x |
| AimM | 0.1500 | smaller | 0.1477 | 2% | 0/0 | 0/0 | 0.1453 | 1 on human `lag75-delta002-02` |
| AimN | 0.1000 | none | - | - | 0/0 | - | - | no effect between 0.5x and 2x |
| AimO | 12.00 | smaller | 11.06 | 8% | 0/0 | 0/0 | 10.88 | 1 on human `pvp-b-01` |

What the human model changed since 2026-12-20: AutoClickerG went from clean at 4x to 5 %, KillAuraI from clean at 0 to
its default, AimM and AimO from "not exercised" to 2 % and 8 %. Those four now have a measured legit floor right at the
default.

## Hours of human clicking

The seven fitted clickers through the AutoClicker checks at their
defaults, 24 sessions of 5,000 clicks each (fights of 4-16 s, 1-7 s between them). The clickers are fitted to minutes,
so hours are an extrapolation.

| Clicker | Mean interval | Hours | Lowest B ratio | Most clicks in 10 ticks | Failures / confirmed |
|---|---|---|---|---|---|
| velocity-LEGITCPS029 | 68 ms | 5.3 | 0.83 | 9 | AutoClickerG 1105/838, AutoClickerH 20/0 |
| velocity-LEGITCPS034 | 150 ms | 8.7 | - | 4 | AutoClickerG 44/20, AutoClickerH 4/0 |
| keepsprint-slinky-trace6 | 65 ms | 5.3 | 0.68 | 9 | AutoClickerG 16/10, AutoClickerH 9/0 |
| legit-drop4-delta002 | 100 ms | 6.0 | 0.96 | 6 | 0 |
| legit-highping-200ms-25min | 55 ms | 3.9 | 0.16 | 11 | AutoClickerE 3/1, AutoClickerH 19/0, AutoClickerI 11/11 |
| legit-lag75-alfa-02 | 80 ms | 5.0 | 0.53 | 11 | 0 |
| legit-lag75-delta002-02 | 105 ms | 6.2 | 0.97 | 6 | 0 |

(2026-12-26: nobody knows whether an autoclicker was on in `keepsprint-slinky-trace6`; its row proves nothing.)

AutoClickerG confirms the steadiest hand about 160 times an hour, I the fastest about three times. Both checks are log and
alert only; whether real hands do it needs the long traces below. No margin was loosened for it: no legit trace fails.

The same hands sped up to 60 ms (not a player anyone recorded): the two steadiest reach B ratios
of 0.00-0.03 (B fails), and a hand with a spread of 40 % has runs of ten one-tick clicks (I fails) and at most 14
clicks in 10 ticks.

A copy of AutoClickerJ's rule over 200,000 clicks per setting: at most 2 shelf judgements in a row for the fitted
hands; for the 40 % hand 3 when it hesitates half as often and 7 when it never does (11 at 90 ms). J fails from 4.

## Hours of human aim, 1.8.9 and 1.9+

The 14 fitted hands, four 4-minute sessions each with fights of 2-12 s
(3.7 hours per version), at 40-150 ms and 60-240 fps. Failures / confirmed at the defaults, every Aim, KillAura and
AutoClicker check not named is at 0:

| Check | 1.8.9 (47) | 1.12.2 (340) | 1.16.5 (754) | 1.20.1 (763) | 1.21.1, 1.21.4, 1.21.8 (767, 769, 772) |
|---|---|---|---|---|---|
| KillAuraF | 1/0 | 2/0 | 5/0 | 4/0 | 3/0 |
| KillAuraG | 0 | 0 | 1/0 | 0 | 0 |
| KillAuraI | 5/3 | 0 | 0 | 9/7 | 9/7 |
| AimD | 0 | 1/0 | 0 | 0 | 0 |
| AimF | 29/1 | 3/0 | 3/0 | 11/0 | 9/0 |
| AimH | 0 | 0 | 0 | 1/0 | 1/0 |
| AimI | 2/0 | 3/0 | 0 | 4/0 | 4/0 |
| AimM | 18/8 | 1/0 | 1/0 | 25/14 | 24/12 |
| AutoClickerG | 63/43 | 11/6 | 25/17 | 36/21 | 36/21 |
| AutoClickerH | 11/1 | 0 | 2/0 | 4/0 | 4/0 |
| AutoClickerI | 1/1 | 0 | 0 | 0 | 0 |

The 1.9+ branches fail the same checks as 1.8.9 on the same hands, none of their own. AimM and KillAuraI are confirmed
on three hands each: a standing opponent leaves out the target's motion, which AimM fits and which makes a
hand miss (KillAuraI). Against the real targets of their traces the same hands stay under AimM's margin
(`HumanModelTest`), so this is the simulator's limit until its opponents move (#243), and a reason not to go stricter.

## Applied

- **AutoClickerC 40 → 34 clicks/s** (18 or more clicks in 10 ticks fail; before 21). Most seen in a legit trace: 14
  without a clicker, 16 with a light one; in 30+ hours of human model 11, sped up 14. The unit test's hand burst of 17
  still passes. C is the check for bursts too short for AutoClickerA's average. A hand that
  drag clicks over 34/s for half a second fails: the same server policy as AutoClickerA's cap of 22/s, raise `margin`
  to allow it.

## Kept

- **AimK stays at 28 of 32.** The corpus and the human scenarios reach 18, but they cover few sensitivities. The simulated
  hand at every slider step (10 runs of 2 minutes each, 60-240 fps) reaches 27 at 106, 187 and 200 % and once 28 at 189 % (1 of 75,171 windows; a flag needs two within 50), so 25 is not safe.
  Added instead: the window must lie four standard deviations over the player's own calm share on the fix's float.
- **At the legit edge:** AutoClickerA, D, G, H, I, KillAuraI, AimM, AimO. One step stricter fails a legit trace or a
  fitted hand.
- **Headroom in the traces, none in the model:** AutoClickerB (a steady hand at 14-16 clicks/s) and J (an uneven hand
  that rarely hesitates).
- **No legit or cheat trace near the margin:** AutoClickerF, KillAuraG, AimL, AimN. The model does not reach them
  either, so there is nothing to set them by.

## Traces wanted

- 5-10 minutes of a fast, steady clicker without a clicker (AutoClickerG and I in the table above).
- Legit butterfly and drag clicking (AutoClickerC).
