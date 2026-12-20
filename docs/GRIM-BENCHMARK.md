# Benchmark against GrimAC

`GrimBenchmarkTest` runs the same inputs through Cryon's checks and through a port of the GrimAC checks that judge
them, and writes per check family how many cheats each catches, how fast, and how many legit players each falsely
alerts. It answers "do we beat Grim, and where not" with numbers, and fails CI when a family falls behind.

```
./gradlew :replay:grimBenchmark                              # traces + red team, about 1 min
./gradlew :replay:grimBenchmark -Dgrim.redteam=false         # traces only, about 10 s
./gradlew :replay:grimBenchmark -Dgrim.match='clicker.*'     # some red-team attacks
./gradlew :replay:grimBenchmark -Dgrim.update=true           # rewrite grim/baseline.tsv after an intended change
```

Output: `replay/build/grim-benchmark/report.md` (Danish, also the CI job summary and artifact
`grim-benchmark-build<run>`) and `baseline.tsv`.

## What runs on the Grim side

`replay/src/test/.../replay/grim/` (test code, never in the plugin jar) ports GrimAC (GPL-3.0, credited in
[CREDITS.md](../CREDITS.md)) at commit `509db82` (2026-12-19), with Grim's default `config.yml` and the alert thresholds
of its default `punishments.yml`:

| Grim | Port | Alert |
|---|---|---|
| `Reach`, `Hitboxes` | `GrimReach`: attack queued, measured on the next flying packet or transaction answer; rays from both 1.8 eye heights along the current look and (last yaw, current pitch) (1.7: current look only), `3 + 3` long, box grown by 0.0005 + `0.1f` + 0.03 (movement before last without position) | Reach at 1, Hitboxes at 5 violations |
| `CompensatedEntities`, `LegacyEntityInterpolation`, `ReachInterpolationData` | `GrimEntity`: a move starts on the answer to the transaction before it and is confirmed by the next; old and new 3-step interpolation boxes, union until confirmed | - |
| `Timer`, `TimerLimit`, `NegativeTimer` | `GrimTimer`: 50 ms per tick packet against the transaction-proven clock, drift 120 ms; TimerLimit's 1000 ms cap; Timer cancels the packets it flags (Grim then drops them unhandled); NegativeTimer (1200 ms, reset on 0.03 movement) is experimental and off by default | Simulation group at 100 |
| `TransactionOrder`, `BadPacketsO`, `max-transaction-time` | `GrimReference`: skipped transaction answers (after 5 s), keep-alive ids never sent, no answer for 60 s (a kick, counted as an alert) | Misc 10, BadPackets 20 |

Violations expire after 300 s, as in the default punishment groups. Grim's verbose/log level ("flag") is reported next
to its alert level.

Where the replay knows less than Grim, the port gives Grim the benefit of the doubt: it takes the better of vanilla and
OptiFine fast math for the look (Grim's `TrigHandler` picks one from movement), hangs two moves of one entity that
share a transaction on the same answer (Grim would insert a transaction), matches teleport answers by position, and
applies gamemode and vehicle changes when the server sends them.

Not ported, so not compared: Grim's `Simulation` (prediction), knockback and explosion handling, aim checks, and its
1.9+ branches. Traces from 1.9+ clients are skipped. Families where open-source Grim has no check (autoclicker,
backtrack, fake lag, blink, shift) are compared anyway: Grim's reach model and transaction timeout still run there, so a
Grim catch in them is real, and a miss is what a server running Grim would see.

## What is compared

- **Traces**: every corpus and archive trace (legit and cheat, pending skipped) and every `SimScenarios` pattern. The
  `sim17-` patterns are skipped: they put a 1.7 version record in front of the 1.8 generator, so they aim as 1.8 does
  (MC-67665), which Grim judges by its 1.7 rule; Grim's port flagged 4 of them for reach, an artifact of the scenario.
- **Families**: Reach (Reach, Misplace), Hitbox, Timer (Timer, TickBase), Lag (Backtrack, FakeLag, Blink), PingSpoof,
  AutoClicker, Shift. A cheat trace belongs to the family of its first expected check (or its name for synthetic
  bypass patterns); cheats of other families (KeepSprint, Velocity, FastBreak, ...) are not counted.
- **Caught**: Cryon: a confirmed violation in a compared family. Grim: any punishment group reaching its `[alert]`
  threshold. **Time**: seconds from the trace's first record to that.
- **False**: legit traces with an alert in the family (any flag in parentheses).
- **Red team**: `RedTeam`'s search with Grim as the judge (raw flags, the same strict criterion the red team uses for
  us), for every attack that is not aim, velocity or movement. Our hole comes from `redteam/holes.tsv`, which
  `RedTeamTest` keeps current. Server-lag attacks are legit players: there more is better.
- **Kun Grim alerter**: every trace where Grim alerts and we have no confirmed violation in a compared family: leads
  for review (a Grim false alert on a cheat trace, or something we miss).

## Baseline and CI

`replay/src/test/resources/grim/baseline.tsv`: per family the counts above, per red-team attack both holes. The run
fails when a family that was level with or ahead of Grim falls behind it (fewer caught, more false alerts, a larger
red-team hole by more than 5 %), or when our own numbers get worse than the baseline. Gains pass and show in the
report. CI job "Grim-benchmark" runs it on every push.

## Result, 2026-12-20

225 traces (62 legit, 163 cheat), 59 red-team attacks.

| Family | Cheat traces | Cryon caught | Grim caught | Median time Cryon / Grim | False alerts Cryon / Grim (62 legit) |
|---|---|---|---|---|---|
| Reach | 13 | 13 | 12 | 5.1 s / 3.2 s | 0 / 0 |
| Hitbox | 12 | 12 | 10 | 3.9 s / 2.6 s | 0 / 0 |
| Timer | 20 | 19 | 8 (experimental on: 9) | 7.6 s / 37.2 s | 0 / 0 |
| Lag | 42 | 38 | 10 | 20.9 s / 25.3 s | 1 / 0 |
| PingSpoof | 5 | 5 | 1 | 15.0 s / 33.7 s | 0 / 0 |
| AutoClicker | 29 | 27 | 1 | 13.4 s / 3.4 s | 0 / 0 |
| Shift | 1 | 1 | 1 | 245 s / 245 s | 0 / 0 |

Red team (largest advantage with no flag): level on reach (0 at 40 ms, 0.006 blocks at 150 ms for both) and on
`ackhold-reach` (0.69 blocks for both); ahead on hitbox and misplace at 150 ms, slow timer (1.2 % vs the whole range),
timer pulses (0 vs 145 ms per pulse), every backtrack, fake lag (253 vs 607-649 ms), blink (171/456 vs 1066/1113 ms),
ping spoof and every clicker (Grim has none). Both survive every server-lag attack in the searched range.

Where Grim is ahead:

- **Time to the first reach/hitbox alert**: Grim alerts on the first Reach violation (threshold 1); our checks wait for
  the buffer. 1.3-1.9 s faster in median, at the same 0 false alerts.
- **Fast timer, raw flags**: Grim's balance flags any surplus beyond its 120 ms drift (red-team hole 0 vs our
  0.078 %), but it alerts only at 100 violations, which is why it catches 8 of 20 timer traces against our 19.
- **False alerts in Lag**: our one is `sim-legit-net-300ms-loss` (BacktrackE, documented as known in `SimScenarios`).
- **Grim-only alerts** (leads, not yet judged): Hitboxes on `keepsprint-vape-retain1.0` (12 violations) and on the two
  Slinky WallA archive traces, where none of our compared checks confirms.
