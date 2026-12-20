# Margin audit, 2026-12-20 (ai:claude-2, #44)

`MarginAuditTest` (`./gradlew :replay:test --tests '*MarginAuditTest*' -Dmargins.audit=true`, opt-in, not in CI) on
`main` at `d5e0489`: 270 traces (corpus, archive, simulator patterns). For each of the 37 enabled checks with a
non-zero default `margin`, the margin was moved towards strict one check at a time (the rest at their defaults) and
bisected (6 steps) for the strictest value with no failure on a legit or pending trace that the default does not
already have (`~Family` traces count as cheat for their family). "cheat" = failures / cheat traces with a failure.
The other 173 checks have margin 0 (exact rules or constants in the code) and are not covered by this knob.

## Result

| check | default | stricter | edge | headroom | cheat default | cheat at edge | first dirty | first new legit/pending failures |
|---|---|---|---|---|---|---|---|---|
| AimK | 0.8750 | smaller | 0.5742 | 34% | 0/0 | 0/0 | 0.5605 | 1 new on legit-drop4-delta002.actrace (1) |
| AimL | 300.0 | none | - | - | 0/0 | - | - | no effect on any trace between 0.5x and 2x |
| AimM | 0.1500 | none | - | - | 0/0 | - | - | no effect on any trace between 0.5x and 2x |
| AutoClickerA | 22.00 | smaller | 21.66 | 2% | 206/7 | 209/8 | 21.31 | 1 new on legit-highping-200ms-25min.actrace (1) |
| AutoClickerB | 0.1000 | larger | 0.1281 | 28% | 16/3 | 17/4 | 0.1328 | 1 new on legit-highping-200ms-25min.actrace (1) |
| AutoClickerC | 40.00 | smaller | 28.13 | 30% | 0/0 | 23/5 | 27.50 | 2 new on legit-highping-200ms-25min.actrace (2) |
| AutoClickerD | 0.8300 | smaller | 0.8170 | 2% | 558/18 | 585/18 | 0.8041 | 1 new on legit-sneak-ceiling-02.actrace (1) |
| AutoClickerF | 0.1200 | none | - | - | 0/0 | - | - | no effect on any trace between 0.5x and 2x |
| AutoClickerG | 0.1500 | larger | 0.6000 | 300% | 52/2 | 157/5 | - | clean at the extreme |
| AutoClickerH | 3.000 | smaller | 2.016 | 33% | 69/22 | 69/22 | 1.969 | 8 new on fakelag-drip-static200.actrace (5) |
| AutoClickerI | 9.000 | smaller | 9.000 | 0% | 341/19 | 341/19 | 8.859 | 6 new on legit-sneak-ceiling-02.actrace (2) |
| AutoClickerJ | 4.000 | smaller | 0.000 | 100% | 71/6 | 98/6 | - | clean at the extreme |
| AutoPotB | 2.000 | none | - | - | 0/0 | - | - | no effect on any trace between 0.5x and 2x |
| AutoPotC | 0.6000 | none | - | - | 0/0 | - | - | no effect on any trace between 0.5x and 2x |
| CriticalsC | 0.04000 | smaller | 0.02938 | 27% | 21/3 | 27/4 | 0.02875 | 2 new on legit-highping-200ms-25min.actrace (2) |
| FastBowB | 2.000 | none | - | - | 0/0 | - | - | no effect on any trace between 0.5x and 2x |
| HitSelectA | 18.00 | smaller | 0.000 | 100% | 0/0 | 4/2 | - | clean at the extreme |
| InventoryWalkA | 5.000 | none | - | - | 0/0 | - | - | no effect on any trace between 0.5x and 2x |
| KeepSprintB | 0.02000 | smaller | 0.01031 | 48% | 5/1 | 5/1 | 0.01000 | 1 new on keepsprint-slinky-trace4.actrace (1) |
| KillAuraG | 5.000 | none | - | - | 0/0 | - | - | no effect on any trace between 0.5x and 2x |
| KillAuraI | 3.000 | smaller | 0.000 | 100% | 30/7 | 83/9 | - | clean at the extreme |
| KnockbackDelayC | 6.000 | smaller | 0.000 | 100% | 65/4 | 75/5 | - | clean at the extreme |
| KnockbackDelayD | 6.000 | smaller | 0.000 | 100% | 0/0 | 118/5 | - | clean at the extreme |
| KnockbackDelayE | 6.000 | smaller | 3.281 | 45% | 40/2 | 46/2 | 3.188 | 1 new on archive/velocity-test2_Bravo1-20261022-154111.actrace (1) |
| KnockbackDisplaceA | 38.00 | smaller | 38.00 | 0% | 0/0 | 0/0 | 37.41 | 1 new on legit-player-lag150-330ms.actrace (1) |
| KnockbackDisplaceB | 38.00 | smaller | 29.09 | 23% | 151/4 | 152/5 | 28.50 | 1 new on fakelag-drip-static200.actrace (1) |
| KnockbackDisplaceC | 15.00 | none | - | - | 106/4 | - | - | no effect on any trace between 0.5x and 2x |
| PingSpoofC | 40.00 | none | - | - | 0/0 | - | - | no effect on any trace between 0.5x and 2x |
| PingSpoofD | 100.0 | none | - | - | 0/0 | - | - | no effect on any trace between 0.5x and 2x |
| PingSpoofE | 60.00 | none | - | - | 0/0 | - | - | no effect on any trace between 0.5x and 2x |
| PingSpoofF | 60.00 | none | - | - | 0/0 | - | - | no effect on any trace between 0.5x and 2x |
| PingSpoofG | 20.00 | none | - | - | 44/2 | - | - | no effect on any trace between 0.5x and 2x |
| TimerA | 50.00 | smaller | 7.813 | 84% | 11154/18 | 11280/23 | 7.031 | 1 new on legit-drop4-delta002.actrace (1) |
| TimerB | 300.0 | smaller | 42.19 | 86% | 2019/10 | 2133/10 | 37.50 | 1 new on archive/mc-test-prediction-0026_alfa-20261129-110621-SpeedA_SpeedB_FlyA_PredictionA.actrace (1) |
| TimerC | 20.00 | smaller | 0.000 | 100% | 12/5 | 12/5 | - | clean at the extreme |
| VelocityG | 6.000 | none | - | - | 0/0 | - | - | no effect on any trace between 0.5x and 2x |
| VelocityI | 6.000 | smaller | 0.000 | 100% | 2/1 | 41/4 | - | clean at the extreme |

## Reading

The corpus edge is a lower bound for a safe margin, not a proposal: one more legit trace can move it. A default moves
only where the edge is far away **and** the legit traces behind it cover the situation the margin is there for.

1. **At the edge (keep).** AutoClickerA (2 %), AutoClickerD (2 %), AutoClickerI (0 %), KnockbackDisplaceA (0 %),
   CriticalsC (27 %: the documented legit maximum 0.029 on `legit-highping-200ms-25min`, `docs/checks/criticals.md`).
   The audit reproduces the documented legit maxima; nothing to change.
2. **Headroom, no cheat gain (keep).** AutoClickerH (33 %), KeepSprintB (48 %), AimK (34 %), KnockbackDisplaceB
   (23 %, off by default). A stricter value catches nothing more in the corpus and only moves the margin towards the
   one legit trace that sets the edge.
3. **Headroom with cheat gain, but the legit side is not covered.**
   - AutoClickerC 40 → 28.1 (+23 failures, 0 → 5 cheat traces), AutoClickerG 0.15 → 0.6 clean (+105 failures,
     2 → 5 traces), AutoClickerJ 4 → 0 clean (+27 failures, same 6 traces). The corpus has no legit butterfly or drag
     clicking: the 7 legit corpus traces with fast clicks are `~AutoClicker` (light autoclicker on) and the fastest
     hand references never pass 12.5 CPS (`docs/checks/autoclicker.md`). Tightening here would be blind to the 15-20 CPS hands that must stay clean (work
     item 1). Needs legit butterfly/drag traces first.
   - KnockbackDelayE 6 → 3.3 (+6 failures, same 2 traces): the margin is a probability (10^-margin per held
     knockback); a corpus edge says nothing about the number of tests a busy server runs. Needs telemetry, not a
     corpus edge.
   - Timer (not this thread's module): TimerA 50 → 7.8 (84 %, 18 → 23 cheat traces), TimerB 300 → 42 (86 %), TimerC
     20 → 0 clean. Reported to the Timer owner.
4. **No legit evidence: clean even at the extreme.** HitSelectA (18 → 0), KillAuraI (3 → 0), KnockbackDelayC and D
   (6 → 0), TimerC, VelocityI (6 → 0), AutoClickerJ, AutoClickerG (×4). No legit trace in CI reaches the situation
   these margins guard. HitSelectA's documented legit maximum (16 of 20) is not reproduced by any trace in the
   repository. Such a margin cannot be tightened or defended from CI; the traces that set it belong in the archive.
5. **Not exercised: no change between 0.5× and 2×.** AimL, AimM, AutoClickerF, AutoPotB, AutoPotC, FastBowB,
   InventoryWalkA, KillAuraG, KnockbackDisplaceC, PingSpoofC-G, VelocityG. No trace (legit or cheat) is near these
   margins, so the corpus neither supports nor contradicts them.

## Too tight

No margin is too tight on the corpus (`CorpusTest` holds every legit trace at 0 failures). The legit/pending
failures the baseline accepts today are not margin-driven: AutoClickerH 1-2 on five `~AutoClicker` legit traces,
AutoClickerI/D on pending test-server traces, AutoRespawnA 1 on the test-server traces named after it, BacktrackE 5
on `sim-legit-net-300ms-loss`, WTapA 15 / NoSlowA 1 on pending `keepsprint-vape-retain0.6`.

## Traces needed

- Legit butterfly and drag clicking, 15-20 CPS, with and without fights (AutoClicker C/G/J, item 1).
- The traces behind HitSelectA's "highest legit 16 of 20".
- Legit fights with knockback under ping and loss (KnockbackDelay C/D/E, VelocityI).

## Applied (no new traces available, so vanilla math and the documented legit maxima)

- **KeepSprintB 0.02 → 0**, like KeepSprintA since 2026-10-25. Vanilla slows a sprint hit by exactly 0.6
  (`EntityPlayer.attackTargetEntityWithCurrentItem`: `motionX *= 0.6`), and the only tolerance A and B need is the
  position rounding they already allow. The audit's edge at 0.0103 was set by `keepsprint-slinky-trace4` (Slinky
  Retained 50, a cheat recording labelled pending); with that trace counted as cheat, 0 is clean on every legit and
  pending trace. Gain: 1 failure on Retained 50 (not confirmed); B's wall guards are unchanged, and walls cut far
  more than 0.02, so the old margin never covered them.
- **HitSelectA 18 → 17**: one above the documented legit maximum 16 of 20 (`keepsprint-vape-retain1.0-resetoff`, a
  hand deliberately hitting once per knockback; the trace is labelled cheat for KeepSprint). Measured with that trace
  counted as legit: it fails once at 16, nothing fails at 17. No HitSelect cheat trace in CI, so no measured gain:
  a module that times 17 of 20 on time is now caught where 18 were needed.

Grim (GPL-3.0) has no equivalents of these margins: its combat checks rely on the prediction engine, which applies
the same exact 0.6.
