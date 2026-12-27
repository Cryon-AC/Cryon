# Cheat rating

How much a player's flags say together, 0-100 %. Internal: adaptive strictness ([adaptive.md](adaptive.md)) and
`replay.min-rating` ([REPLAY.md](../REPLAY.md)) use it, and staff see no percentages. **Never** used for punishment
(auto-ban has its own `BanTracker`). Code: `core/.../rating/` (`CheatRating`, `Severity`, `LinkQuality`,
`CheckProfile`) and `CheckService.judge`.

## An alert

In chat, in plain words (`flags.properties` has the name and the sentence of every rule; the sentence comes along once
a minute per player and kind of flag):

```
[Cryon] Player: Reach 3.13 blocks (max 3.0) x4
  » Hit something further away than the game allows.
```

The hover text has the technical line. The console always has it, and `alerts.technical: true` puts it in chat instead:

```
[Cryon] Player failed Reach (A) x6 ! high (...) ping 40ms ±3
[Cryon] alfa failed KillAura (E) x95 ! [test] medium (...) ping 16ms ±10 lagging now (7 spikes)
[Cryon] Player failed Timer (A) x2 border 1.02x (possible measurement error) (...)
```

## Two numbers behind it

- **Flag trust**: how likely it is that this very flag is real cheating and not lag, a measurement error or a
  bug in the check (`CheckProfile.flagTrust`):
  `tier × severity × (confirmed ? 1 : 0.6) × connection × (lag-sensitive ? 0.8 : 1)`. Under 30 % the alert says "This
  can be a mistake".
- **Player rating**: all flags added up over time (see Model). High only when several independent, validated checks
  agree.

| Tier | Flag cap | Family cap | Checks |
|---|---|---|---|
| Proof | 95 % | 75 % | ReachA/B, HitboxA/B, KillAuraA, TimerA, PingSpoofA/B, BadPacketsA |
| Validated | 80 % | 60 % | KillAuraD, TimerB, Backtrack, FakeLag, BlinkB/C/D, Velocity, AutoClickerA/B/C, KeepSprint, KnockbackDelay, FastBreakA |
| Test `[test]` | 40 % | 35 % | All others, and all new checks until traces have measured them (KillAuraE, BadPacketsB-H, WTap, AutoFish, BlockHit, Prediction, Phase, Wall, ...) |

Severity: border 0.4, low 0.75, medium 0.9, high 1.0. Pattern checks in the test tier are never called "high".

## Alert fields

```
[Cryon] Player failed Timer (A) x40 ! high 2.02x (tick 61ms ahead of real time) ping 80ms ±12
```

- **Severity** per flag: `border` / `low` / `medium` / `high`, measured against the size at which the check itself
  gives a flag full weight (its `FULL_WEIGHT_AT`): under 10 % of it = `border (possible measurement error)`, 10-40 %
  low, 40-100 % medium, above that high. Pattern and protocol checks (KillAuraA, Wall, BlinkD, ...) have no size:
  medium before the buffer threshold, high after.
- **Timer speed**: every TimerA flag is one extra tick, so flags per second / 20 = how much faster the clock runs
  (measured over 2-4 s). A deviation under 3 % = border, under 8 % low, under 25 % medium, otherwise high.
- **Connection** (from own transactions, O(1) per answer): `±` is jitter (mean deviation of the RTT). A *lag spike* is
  an answer more than `max(75 ms, RTT/2)` above the smoothed RTT; answers within 1 s are the same spike. TCP never
  loses packets, so packet loss shows up as exactly such a spike (retransmit). `lagging now` = a spike within 3 s or a
  transaction waiting longer than normal; `unstable` = earlier spikes in the last 1-2 min or jitter > 40 ms.

## Model (player rating)

Every flag adds its trust (confirmed 1, unconfirmed 0.3 of it) to its family, kept separate for validated
checks and test checks. The family's share = `family cap × (1 − e^(−evidence/3))`. Validated families are combined as
independent evidence `1 − ∏(1 − share)`; test families together give at most 50 %. Above 85 % needs at least two
validated families at 40 %+ each. All evidence halves every `rating.half-life-minutes` (default 5).

**One cause, one proof** (from 2026-12-24): Reach, Hitbox and Misplace all judge where the client showed the target, so
one wrong target position fails all three. Together they give the largest of their shares, not one each. Measured by
losing packets on purpose in the legit traces (`FaultInjectionTest`): with the target's moves lost for 5 s now and then
a legit player was rated up to 94 %, now 76 %; no other measured check fails from it, and the test names one that
starts to. Of the other packets, one lost now and then rates nobody above 25 %. Adaptive strictness still counts the
three apart: it only tightens within what legit play measured.

**Connection**: lag-sensitive checks (TimerB, Blink A, FakeLagA/B, Backtrack, KnockbackDelay, Velocity, KeepSprint,
BadPacketsB, CriticalsC/D) always count only 0.8, and 0.25 on a connection with 3+ earlier spikes, 0.5 at 1-2 spikes
or jitter > 40 ms, 0.75 if it only lags right at the flag. Other checks 0.85 on a very unstable connection. Backtrack is
lag-sensitive because bad Wi-Fi holds the server's packets in the same way (legit-charli/alfa 2026-11-17).

## Measured on the corpus (`CorpusTest`, default config)

- 24 legit traces (incl. 200 ms for 25 min, lag 75-340 ms, drop, alfa/Charli bad download 2026-11-17): **0 %**, and
  CorpusTest fails if a legit trace goes over 20 %.
- Two validated families agree: KillAura 360/2 targets 85-93 %. Hitbox 2x 75 % (94 % while Reach counted beside it).
- One family alone: Reach 4.0 / Timer 2.0-10x / Hitbox 75 %, FakeLag/KeepSprint/FastBreak/KnockbackDelay 50-78 %,
  Backtrack 34-66 %, Blink 10-75 %. Test checks alone (KnockbackDisplace, AutoClickerD, Wall) at most 35-42 %.
- Most certain single flags: Reach/Hitbox/Timer 95 %, Blink 68 %, Backtrack 16-58 %.
- Timer speed: Vape 2.0 → 2.02x, Drip 5.0 → 5.04x, Vape 10 → 10.02x, Vape 1.01 → 1.03x.

## Known limitations

- A blink that holds packets repeatedly itself counts as lag spikes, so FakeLagA is weighted down after a few
  repeats. BlinkB/C/D and FakeLagC carry the rating in those cases.
- The rating only knows this session (and rejoins before it has decayed); adaptive strictness also gets the highest
  one saved in the history.
- Live false flags from situations the corpus does not have (e.g. KillAuraE in creative with the sword bug) are kept
  down by the test tier.
- The connection weight has not been measured live yet: needs legit traces from a player with really unstable Wi-Fi.
