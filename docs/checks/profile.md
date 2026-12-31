# Combat profile (`/ac profile <player>`)

Not a check: a long-term profile per player for staff, collected over all sessions and compared with the server's
other players. It never gives alerts, kicks or bans. A closet cheat that stays under every limit in each session still
moves its shares away from the rest of the server over time.

## What is counted (per session, `CombatProfile`)

- **Hits and range:** every judged hit in survival (`AttackResult` OK) with the shortest legitimate ray distance, in
  the buckets <2.0, 2.0-2.5, 2.5-2.8, 2.8-2.9, 2.9-3.0 and >3.0. The headline number is the **share of hits at 2.8+
  blocks**.
- **Accuracy in combat:** hit packets per left click (without digging and placing swings) in up to 40 ticks after a
  hit. An aura hits almost every click.
- **Aim at hit:** the angle between the hit's yaw and the direction to the target's centre (measured at 1.5-6 blocks),
  in the buckets <1°, 1-3°, 3-10° and 10°+. The headline number is the **share under 1°**.
- **Clicks in combat:** left clicks per second in the 40 ticks after a hit.
- **Knockback taken:** for every settled horizontal knockback (`JumpResetChecks`), how large a part of it the client moved
  along it in the best-fitting tick (0-150 %). The average over all knockbacks.

When the session ends, the numbers are added to the player's totals in `plugins/Cryon/profiles.dat` (one file,
about 400 bytes per player; files of every earlier version are still read, written by the history
thread every 30 s and on stop). Players older than `history.retention-days` are deleted.

**Normal ping (from 2026-11-23):** every session with at least 600 transaction answers (about a minute) stores its
median ping. The average over the player's sessions is loaded on join and shown in alerts from Backtrack, FakeLag,
Blink, PingSpoof and KnockbackDelay as `ping 240ms ±12 (normally 45ms)`: a player suddenly far above their own normal is
suspicious; one who always has high ping is not. Sessions without combat are now stored too (only the ping).

**Fights a little late (from 2026-12-27, version 8, 25 bytes):** what the player's fights showed of small holds over its
sessions, for BacktrackJ. Suspicion only, no ping and no address: see "Between sessions" in
[lag-evidence.md](../design/lag-evidence.md). `/ac profile` shows it in points: one is ten times as likely with a hold as
without.

**Even fast clicks (from 2026-11-23, version 4):** the number of click windows (100 intervals) at 12.5+ CPS and how
many of them have at most 2 deviating gaps. AutoClickerF judges the share over all sessions (see `autoclicker.md`);
`/ac profile` shows it red above the limit (from 600 windows).

**Outcome (from 2026-12-19, version 5, F7):** what the fights gave, whatever the method. Fight clicks (40 ticks after a
hit on a player) and the attacks among them, sorted by the opponent's horizontal distance (<2.5, 2.5-3.2, 3.2+), its
speed (fast from 0.15 blocks/tick) and the angle off the crosshair (wide from 10°). Built for FFA: a click without an
attack is put on the player nearest the crosshair within 6 blocks, not on the last one hit; nothing depends on who hit
first or on combos (in FFA knockback does not say who dealt it). Three ratios, each against the player's own level:
far / close, fast / slow and wide / narrow hit rate (200+ clicks in both buckets).

`/ac profile` shows the rates and an **outcome score** 0-100: the mean percentile of the ratios among the other stored
players in the same ping band (under 60, 60-120, 120+ ms; all players when the band has fewer than 10), shown with 2+
ranked ratios. A hand loses accuracy with distance, speed and angle; a reach cheat or aura does not. Staff
information, never a check.

Measured per trace (178 traces; single traces are short, so these are rough):

| Ratio | Legit (14 traces) | Cheats |
|---|---|---|
| far / close | 0.08-0.24 (0.73 at 200 ms ping, hence the ping bands) | hitbox-cheat-01 / -02 0.68-0.79, killaura-cheat-01 1.00, reach-cheat-03 0.29 |
| wide / narrow | 0.19-0.77 | KillAura 2 targets / low angle 0.8-1.37, reach traces 0.66-1.67 |
| fast / slow | 0.67-1.28 | 0.25-1.43: does not separate on single traces, kept for the long-term profile |

**Reflexes (from 2026-12-26, version 7):** the score of every AimP window (400 fight ticks, `aim.md`), added up over all
sessions, each at most 5 either way. `/ac profile` shows the mean and, from 50 windows (about an hour of fights), how many
of the other players are lower. An aim assist too weak for AimP in any one fight lifts it: a tenth of the angle a tick by
0.2 to 2.0, on 14 fitted hands that lie between -1.1 and 0.6 without one. No flag comes from it: where real players lie is
not known yet, the legit traces hold too few windows.

## Comparison

`/ac profile` shows the distribution, the share at 2.8+ and the accuracy, and what percentage of the server's other
players (with at least 300 hits) is lower. 95 %+ is shown yellow, 99 %+ red. Under 300 hits the numbers are marked as
uncertain. An online player's current session counts too.

## Measured on the corpus

Share of hits at 2.8+ blocks per trace with at least 100 hits:

| Group | Share 2.8+ |
|---|---|
| Legit (28 traces, 4,201 hits) | 10 % overall, 6-25 % per trace (25 % at 200 ms ping) |
| Reach cheats (6 traces) | 29 % overall; 3.25 reach 17-24 %, 3.36+ 28-59 % |
| killaura-cheat-01 / hitbox traces | 66-72 % |

The share at 2.9-3.0 alone does not separate (legit at 200 ms ping 22 %), so 2.8+ is used. Closet reach (3.1-3.25) sits
in the same range as legit with high ping: the profile is a hint for choosing whom staff should look at or trace, never
proof. High ping gives longer hits, so compare with the ping in `/ac lookup`.

### Aim, clicks and knockback (2026-11-22, all 144 traces)

| Number | Legit | Cheats |
|---|---|---|
| Hits under 1° from the centre | 11-27 % (68-99 % against a target standing still) | killaura-cheat-01 6 %, reach 9-27 % |
| Clicks in combat | 9-12.5 CPS | autoclickers 14-24 CPS, with a FakeLag 15 |
| Knockback taken | 60-73 % (the player walks towards the opponent); ~100 % when standing still | velocity cheats 1-28 % |

Aim does not separate alone: the recorded aura does not aim at the centre. It is shown because an aura without randomisation
sits close to 100 %, but it is the weakest of the numbers. The knockback share is the strongest: under 40 % over 50+
knockbacks has not been seen legit. Only the 15 traces with knockback have a number (older traces have no S12).
