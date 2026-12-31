# Tests and tools

Run only the tests your change touches; CI runs the rest. `build.yml` runs on every PR, `daily.yml` once a day
and the red team three times a week ([AGENTS.md](../AGENTS.md), "Daily checks"). JUnit 5; coverage: `./gradlew test jacocoReport` →
`build/reports/jacoco/`.

| Test | Command | What it holds | Details |
|---|---|---|---|
| Unit tests | `./gradlew :core:test --tests '*TimerChecks*'` | One check's rules | |
| `CorpusTest` | `:replay:test --tests '*CorpusTest*'` | Every real trace replayed, also under the ClaudeConfig preset | [TRACING.md](TRACING.md) |
| `SimulatorTest` | `:replay:test --tests '*SimulatorTest*'` | Corpus, archive and synthetic patterns: no new false flag, no lost detection. Update: `-Dsimulator.update=true` | [SIMULATOR.md](SIMULATOR.md) |
| `ReplayBlocksTest` | `:replay:test --tests '*ReplayBlocksTest*'` | PredictionA and Phase on every trace with blocks, read through the plugin's own block model (`client-blocks`) | [design](design/player-blocks.md) |
| `HumanModelTest` | `:replay:test --tests '*HumanModelTest*'` | Legit hands and clicks fitted per trace; refit with `HumanFitTool` | [HUMAN-MODEL.md](HUMAN-MODEL.md) |
| Packet fuzzer | `:replay:fuzz` (24 seeds in `:replay:test`) | Vanilla streams flag nothing, chaos throws nothing, bounded memory. One seed: `-Dfuzz.seed=<n>`, trace in `replay/build/fuzz/` | [FUZZ.md](FUZZ.md) |
| Grim benchmark | `:replay:grimBenchmark` | We catch at least what Grim catches. Update: `-Dgrim.update=true` | [GRIM-BENCHMARK.md](GRIM-BENCHMARK.md) |
| Red team (three times a week) | `:replay:redTeam` | No check gets weaker | [REDTEAM.md](REDTEAM.md) |
| JMH budget (daily) | `:replay:jmhBudget` | Time and allocation per tick within 10 % of the base. A new check class also goes in `BenchSession` | [PERFORMANCE.md](PERFORMANCE.md) |
| `PerfGuardTest`, `ServerLoadTest` | `SERVER_LOAD=1 ./gradlew :replay:test --tests '*ServerLoadTest*'` | 200 players: CPU per tick, allocation, heap | [PERFORMANCE.md](PERFORMANCE.md) |
| Live test (1.9+ and modern: daily) | `LIVE_TEST=1 ./gradlew :live-test:test [-Dlive.scenario=...]` | A real server with scripted bots: legit 0 flags, every cheat caught. Known false flags: `LiveServerTest.KNOWN` | [LIVE-TEST.md](LIVE-TEST.md) |
| Physics oracle | `:live-test:oracleTest`, `oracle17Test` | `PlayerPhysics` equals vanilla 1.8.8 and 1.7.10 tick for tick (1E-9). New finding: a scenario in `Scenario.java` | [PHYSICS-ORACLE.md](PHYSICS-ORACLE.md) |
| Client oracle (daily) | `:live-test:clientOracleTest -Doracle.java21=<java> -Doracle.java25=<java>` | `PlayerPhysics` equals Mojang's own 1.17.1 to 26.4 clients tick for tick on a modern server's blocks; PredictionA, told their packets over a delayed line, flags none of them and catches each of `Cheats`. New finding: a scene in `Scenes.java` | [PHYSICS-ORACLE.md](PHYSICS-ORACLE.md#real-1171-to-264-clients) |
| The real game (daily) | `:live-test:gameTest -Doracle.java21=<java> -Dlive.modernJava=<java>` | Mojang's own 1.21.11 and 26.4.1 with their window, two of them playing against each other on Paper with Cryon, one over a bad line: nothing may be flagged | [LIVE-TEST.md](LIVE-TEST.md#the-real-game-livegametest) |
| `VanillaRecordingsTest` | `:core:test --tests '*VanillaRecordingsTest*'` | Recorded packets of 11 real clients (1.12.2-1.21.11) flag nothing, changed ones are caught | [CLIENT-1.9.md](CLIENT-1.9.md) |
| `ServerApiGuardTest` | `:platform-spigot18:test --tests '*ServerApiGuardTest*'` | 1.8-only Bukkit API stays in the classes of `server-api/legacy-only.tsv`, which may only shrink. Update: `-Dserverapi.update=true` | [design](design/multi-server-version.md) |
| `CodeRulesTest` | `:platform-spigot18:test --tests '*CodeRulesTest*'` | At most 500 lines per file and 60 per method, and a check family's classes used by that family alone, but for the exceptions in `code-rules.tsv`, which may only shrink. Update: `-Dcoderules.update=true` | [CONTRIBUTING](../CONTRIBUTING.md) |
| `RegistrationConsistencyTest`, `CheckFileValuesTest` | `:platform-spigot18:test` | No check values in `config.yml`, every check has a menu tile, old configs migrate | [CONFIG.md](CONFIG.md) |

## Traces

- Format: `replay/.../TraceFormat.java` (magic `ACTR`, v1, big-endian) lists every record and when it was added. A new
  record also goes in the viewer's `REC` table and parser (`TraceViewerTest`).
- Files: `plugins/Cryon/traces/<nr>_<player>-<time>.actrace`. Named and sorted ones go to the corpus
  (`replay/src/test/resources/corpus/` + `corpus.tsv`) or the archive (`.../archive/` + `archive.tsv`), always
  pseudonymized first (`TracePrivacyTest`, `-Dtraces.pseudonymize=true`).
- Read a trace: `./gradlew :replay:traceSummary -Dsummary=<file|folder> [-Dsummary.check=ReachA]`
  ([TRACE-SUMMARY.md](TRACE-SUMMARY.md)); a whole folder of recordings through every check:
  `./gradlew :replay:recordings -Drecordings=<folder>` ([RECORDING.md](RECORDING.md#report)); in the browser: `/ac view <nr>` ([VIEWER.md](VIEWER.md)).
- Reports from testers: [REPORT.md](REPORT.md). Upload and telemetry, and limits from it
  (`./gradlew :replay:thresholds -Dtelemetry=<folder>`): [TELEMETRY.md](TELEMETRY.md).

## CI artifacts

`Cryon-build<run>-<sha7>` (the jar; a local build is `0.1.0-SNAPSHOT`), `live-test-build<run>-<part>`, `live-test-daily<run>`
and `live-test-versions-daily<run>` (reports, server logs, `violations.log`, traces), `coverage-build<run>`, `grim-benchmark-build<run>`. The simulator
comments on the PR with every flag that moved against `main`. The test build (`testbuild.yml`) goes out at most once a
day after the dev log: the newest build that passed the daily checks, or the newest green one
when those have failed for two days.
