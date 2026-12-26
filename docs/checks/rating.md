# Cheat rating

How sure the anticheat is that a player is cheating, 0-100 %. Staff only: shown in every alert, in `/ac info`,
`/ac lookup` and written to `violations.log` and the history. **Never** used for punishment (auto-ban has its own
`BanTracker`). Code: `core/.../rating/` (`CheatRating`, `Severity`, `LinkQuality`, `CheckProfile`) and
`CheckService.onViolation`.

## Two numbers in every alert

In chat, in plain words (`flags.properties` has the name and the sentence of every rule; the sentence comes along once
a minute per player and kind of flag):

```
[Cryon] Player: Reach 3.13 blocks (max 3.0) x4 - 64% sure
  » Hit something further away than the game allows.
```

The hover text adds the player's rating and the technical line below. The console always has that line, and
`alerts.technical: true` puts it in chat instead:

```
[AC] Player failed ReachA x6 ! high (...) ping 40ms ±3 | flag 95% certain, player 77%
[AC] alfa failed KillAuraE x95 ! [test] medium (...) ping 16ms ±10 lagging now (7 spikes) | flag 32% certain, player 24%
[AC] Player failed TimerA x2 border 1.02x (possible measurement error) (...) | flag 15% certain, player 3%
```

- **Flag X % certain**: how likely it is that this very flag is real cheating and not lag, a measurement error or a
  bug in the check (`CheckProfile.flagTrust`):
  `tier × severity × (confirmed ? 1 : 0.6) × connection × (lag-sensitive ? 0.8 : 1)`.
- **Player Y %**: all flags added up over time (see Model). High only when several independent, validated checks
  agree.

| Tier | Flag cap | Family cap | Checks |
|---|---|---|---|
| Proof | 95 % | 75 % | ReachA/B, HitboxA/B, KillAuraA, TimerA, PingSpoofA/B, BadPacketsA |
| Validated | 80 % | 60 % | KillAuraD, TimerB, Backtrack, FakeLag, BlinkB/C/D, Velocity, AutoClickerA/B/C, KeepSprint, KnockbackDelay, FastBreakA |
| Test `[test]` | 40 % | 35 % | All others, and all new checks until traces have measured them (KillAuraE, BadPacketsB-H, WTap, AutoFish, BlockHit, Prediction, Phase, Wall, ...) |

Severity: border 0.4, low 0.75, medium 0.9, high 1.0. Pattern checks in the test tier are never called "high".

## Alert fields

```
[AC] Player failed TimerA x40 ! high 2.02x (tick 61ms ahead of real time) ping 80ms ±12 | flag 95% certain, player 75%
[Cryon] Player now has a cheat rating of 94% (likely cheat): Reach 75%, Hitbox 75%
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
- Colours: green < 20 %, gold < 50 %, red < 80 %, dark red above. When the player % rises past 50/80/95 % an extra line
  comes with the families carrying it (`rating.alerts`).

## Model (player %)

Every flag adds its flag certainty (confirmed 1, unconfirmed 0.3 of it) to its family, kept separate for validated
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
- The rating only knows this session (and rejoins before it has decayed); `/ac lookup` shows the latest and highest
  saved rating for offline players.
- Live false flags from situations the corpus does not have (e.g. KillAuraE in creative with the sword bug) are kept
  down by the test tier.
- The connection weight has not been measured live yet: needs legit traces from a player with really unstable Wi-Fi.
