# Margins (`/ac margins`)

Not a check. Shows for every measured value how close the server's players have come to the check's limit **without
failing the check**, over all sessions and across restarts. A value close to the limit warns about a false positive
before it happens; a value far below says the limit could be tightened.

## How it is measured

Every 30 s and when a player logs out, each session offers its highest values (`MarginService`). A session that has
failed the check offers nothing for that check, so the number only comes from players who never failed. The highest
value and who it came from are stored in `plugins/Cryon/margins.properties` (`MarginBoard`).

| Value | Check | Limit |
|---|---|---|
| `reach.ray` shortest ray at a hit within 3.0 | ReachA | 3.0 blocks |
| `reach.point` closest point at a hit within 3.0 | HitboxA | 3.0 blocks |
| `prediction.offset` largest offset on an accepted tick | PredictionA | (the tolerance varies per tick) |
| `fly.miss` largest FlyA offset in open air | FlyA | `margin` |
| `knockback.hold` longest hold after knockback | KnockbackDelayA | 21 ms + `margin` |
| `cps.5s` / `cps.1s` highest click rate over 5 s / clicks in one second | AutoClickerA | `margin` (5 s) |
| `ping.excess` game ping above network ping | PingSpoofC | `margin` |
| `ping.hold` longest hold after kernel ACK | PingSpoofD | `margin` |
| `movefix.window` most MoveFix key switches of 16 | KillAuraH | 9 |
| `steal.1s` most clicks on a new slot in 20 ticks (any window) | ChestStealerC | 15 + `margin` |

`/ac margins` colours a value green below 80 % of the limit, yellow from 80 % and red from 95 %. `/ac margins reset`
resets (e.g. after a config change).

## Known limitations

- Only players who never failed the check count. A legit player with a false positive therefore disappears from the
  number; it shows in `violations.log` instead.
- Cheaters below the limit (closet) count too. A red value means "look at this player", not necessarily that the limit
  is too tight.

## Offline audit (`MarginAuditTest`)

`/ac margins` shows the live side. The offline side: `./gradlew :replay:test --tests '*MarginAuditTest*'
-Dmargins.audit=true [-Dmargins.audit.match=<regex on the check id>] [-Dmargins.audit.shard=i/n]
[-Dmargins.audit.out=<path without extension>]` moves every non-zero default margin towards strict, one check at a
time, over corpus, archive and simulator patterns, and writes the strictest value with no new legit/pending failure
and the cheat failures it gains (`build/margin-audit.md` / `.tsv`, about 10 min for 16 checks with
`-Dmargins.audit.threads=4`). `-Dsimulator.humanSeeds=n` plays every fitted human scenario (`docs/HUMAN-MODEL.md`) with
n seeds. Not in CI. Last runs and their reading: `docs/research/margin-audit-2026-12-22.md` (Aim, KillAura, AutoClicker,
with the human model) and `docs/research/margin-audit-2026-12-20.md` (every check).
