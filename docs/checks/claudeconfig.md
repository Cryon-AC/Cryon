# ClaudeConfig

Preset with the strictest settings the corpus allows. Applied with `/ac preset ClaudeConfig` or the star under
"All detections" in `/ac menu` (shift-click). Writes everything to `config.yml` (one save) and reloads. Auto-ban on/off
is not touched. Code: `core/.../check/ClaudeConfig.java`.

| Part | ClaudeConfig | Default |
|---|---|---|
| ReachA/B, HitboxA/B | threshold 2.01 (2 failed hits), decay 0.01 (a failure is remembered ~100 hits), margin 0 | same (default from 2026-12-04) |
| Other checks | threshold 2.1, decay 40 % of default, margin = default | 2.5 / default |
| NoSlowA, SpeedB, FastBreakA | threshold kept (6 / 4 / 2.05), decay 40 % | |
| Log-only (KnockbackDisplace, BlinkA, Step) | unchanged | |
| Auto-ban | advanced: score 100, half-life 15 min, flag factor 0.1, combo 0.25, memory 60 min | simple, ban-vl 20 |
| Escalation | 1 h, 1 day, 7 days, permanent | 15 min every time |
| ban-vl (if you switch to simple) | Reach/Hitbox 10, others 20, log-only 0 | 20 |
| Cancel impossible hits / lag hits | on | on (from 2026-12-16; off before) |

Margins are not tightened: they already sit at the vanilla limit (Reach exactly 3.0) or at the measured legit maximum.
Click limits (AutoClicker) are not tightened, because the corpus has no butterfly/jitter clickers (legit max 18.6 cps
against the limit 22).

## Test

`CorpusTest.corpusClaudeConfig` replays the whole corpus under ClaudeConfig on every build: 0 failed legit
attacks/ticks and all cheat traces raised. Examples (confirmed ReachA, default → ClaudeConfig): Vape 3.25 15 → 16,
Vape 3.25 lag75 20 → 24; HitboxB Vape 0.07 32 → 33.

## Reach 3.01 (measured 2026-11-09)

Reach cannot go closer to 3.0: the limit is already exactly 3.0 (margin 0). Legit maximum over all 21 legit traces
(0-340 ms ping, Clumsy, packet loss): favourable ray 2.9917, closest point 2.9924 (backtrack/fakelag traces at the same
level). The model reads every hit as favourably as a legit client could have seen it (interpolation, rotation,
latency), so a hit at exactly 3.0 often measures 0.005-0.008 shorter.

Simulator (`VanillaCombatSimulation`, 16 runs of 3,000 ticks, ping 0-150 ms):

| Cheat reach | Hits in total | Hits really > 3.0 | Measured > 3.0 (flag) | Max measured |
|---|---|---|---|---|
| 3.000 (legit) | 23,904 | 0 | 0 | 2.9928 |
| 3.005 | 23,959 | 43 | 0 | 2.9991 |
| 3.01 | 23,982 | 80 | 4 | 3.0038 |
| 3.02 | 23,953 | 150 | 28 | 3.0135 |
| 3.05 | 24,420 | 347 | 147 | 3.0433 |

So Reach 3.01 gives about one flag per 6,000 hits: it cannot be caught reliably by this or any other server-side model
without false flags. A limit of 2.995 would give 14 flags per 24,000 hits at 3.01 and only 0.003 block of air above the
legit maximum, so it is not done. The simulator hits from all distances; a player who deliberately hits from max
distance flags more often (3.05: 130 of 349 hits). With ClaudeConfig a check is confirmed when two flags come within
about 100 hits, so 3.05+ from max distance is confirmed during a fight, while 3.01-3.02 only gives the odd flag (alerts
and `violations.log`).
