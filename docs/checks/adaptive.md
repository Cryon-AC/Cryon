# Adaptive strictness

Not a check: every player's checks get stricter as the player looks more suspicious (F9). Code:
`core/.../strictness/` (`AdaptiveStrictness` per player, `StrictnessPolicy` shared) and `CheckService.attach`
(each check of a session reads `AdaptiveStrictness.config()` instead of the server's config). `config.yml`: `adaptive:`.

## Suspicion and steps

Suspicion of a check family, 0-1, is the highest of:

- the cheat rating (`rating.md`) **without that family's own flags** (`CheatRating.withoutEach`): a check is made
  stricter only by other, independent families, never by its own failures, so it cannot feed itself;
- the stored history: the highest rating of earlier sessions, halved every `history-half-life-days` (7), at most
  `history-cap` (0.6);
- a confirmed ShiftA: `shift-boost` (0.6), halved every rating half-life (5 min).

Level = (suspicion - `start`) / (`full` - `start`) with `start` 0.25 and `full` 0.80, rounded down to one of 4 steps.
A player with `clean-sessions` (20) stored sessions and no confirmed flag ever starts `clean-bonus` (0.15) later
(loosened back towards normal, never looser than the configured settings).

## What tightens

At level L (step / 4):

| Setting | Change | At full level |
|---|---|---|
| threshold | `2.01 + (threshold - 2.01) x (1 - L x threshold-share)` | 2.01: two failures confirm, one never does (a failure weighs 1-2) |
| decay | `decay x (1 - L x decay-share)` | half: a failure is remembered twice as long |
| margin | only TimerA (50 -> 15 ms, never under the client's own frame + 10 ms), AutoClickerA (22 -> 19 /s), AutoClickerD (0.83 -> 0.81) | the most extreme legit values measured on the corpus |

Other margins mean different things (a cap, a share, a floor, a count) and stay as configured. Everything below
`start` (a rating under 25 %) is exactly the configured settings: every legit corpus trace stays there, and
`CorpusTest` fails if adaptive strictness ever tightens a legit trace.

## Cost

`config()` is a volatile read and an identity compare per settings lookup, no allocation. The steps are recomputed on
each flag and once a second (O(families x families with evidence)); a new config (one array, shared settings
objects) only when a step changes. The 5 variants of every check's settings are built once per config reload.

## Measured (simulator, 2026-12-19)

0 changes on legit and pending traces. More flags on cheat traces where another family already flagged:
`killaura-vape-360` AutoClickerA 0 -> 9, `sim-autoclicker-20cps` AutoClickerA 0 -> 48, TickBase/Timer bypass patterns
TimerA 0 -> 38 and 0 -> 8 (`sim-bypass-tickbase-future-1`, `sim-bypass-timerrange`; 0 and 3 since the frame floor of
2026-12-22, timer.md). `-Dadaptive.off=true` replays
without it.

## Known limitations

- A strong legit player wrongly flagged by two families at once is judged stricter while the flags last (5 min
  half-life). Bans are off by default, but a tightened check that mitigates (cancels hits, sets back) does so sooner; with bans on, a faster confirmation also reaches `ban-vl` sooner.
- The history prior uses the highest earlier rating, so one bad session counts for about a week.
