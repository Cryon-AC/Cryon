# CLAUDE.md

Server-side anticheat til PaperSpigot 1.8.8 med 1.8.9-klienter (protokol 47) og 1.7.10 via ViaRewind (protokol 4/5,
1.7.10's regler, `docs/CLIENT-1.7.md`). 1.9+ via ViaVersion får kun Reach/Hitbox/Misplace, Wall, Timer, Velocity, KillAura,
AutoClicker, AutoBlock, KeepSprint, Criticals (A, B, D, E), Aim, PredictionA, lag-familierne (Backtrack,
FakeLag, Blink, TickBase, PingSpoof, KnockbackDelay), KnockbackDisplace, GroundSpoof/Jump/Sprint/FastLadderA,
Phase, NoSlow, Scaffold, Tower, FastPlace, FastBreak, AutoTool, Interact, Nuker, BadPackets, PacketOrder,
inventar-familierne (InventoryWalk A/B, ChestStealer, Refill, AutoPot, FastBow), WTap, BlockHit,
HitSelect, AutoFish, HorseJump og AntiFireball (som versionsgrene, kun flag: `CheckService.VIA_FLAG_ONLY`;
sværdblok: `C/version/SwordBlocking`; attack charge: `C/combat/AttackCharge`; blokvalg: `C/version/BlockPick`;
blokformer: `C/check/wall/RayShapes`; PredictionA og PhaseC/D kun på blokke `C/movement/ModernBlocks` modellerer;
`Session.fullChecks()`; Via på proxyen: `C/check/LateViaCombat`, `C/check/LateVersion`), med versionens egen
geometri (`C/version/Protocols`, `AttackGeometry.setVersion`; fakta fra
dekompilerede klienter i `docs/CLIENT-1.9.md`); ticks uden flying-pakke følges af `C/tracking/SkippedTicks` og
`IdleSkips` (hvert angreb dømmes, `docs/checks/reach-hitbox.md`). GPL-3.0.
Versionen: PacketEvents (Via på serveren) eller proxyen (`P/ClientVersions`: `vv:proxy_details`/Cryon-Proxy;
violations holdes til da). Protokolnumre og navne: `C/version/Protocols`.
Læs dette kort i stedet for at læse kernefilerne i fuld længde; find resten med `rg` og læs kun linjeintervaller.
Samarbejde mellem holdene (roller, labels `team-1` til `team-4`, claims, review, privacy): `AGENTS.md`.
Repos: `Cryon-AC/Cryon` (offentligt) og `Cryon-AC/Cryon-data` (privat: rå traces, uploads, åbne huller).

## Byggeramme
- `spigot-api:1.8.8-R0.1-SNAPSHOT` (compileOnly), PacketEvents 2.14.0 shadet og relocated i jaren
  (`com.rajozost.anticheat.libs.*`, Shadow-plugin; egen instans: `AntiCheatPlugin.onLoad/onEnable/onDisable`).
- Plugin-navn `Cryon` (før `AntiCheat189`: `plugins/AntiCheat189` flyttes ved første start, `anticheat.*` er aliaser i
  plugin.yml); kommando `/cryon` (alias `/ac`, `P/CryonCommand`), permissions `cryon.*` (`P/Permissions`).
- Java 8-bytecode (`options.release = 8`), server på Java 8, CI på JDK 17. Gradle Kotlin DSL, `./gradlew build`.
- Moduler (`settings.gradle.kts`): `geometry`, `core`, `replay`, `platform-spigot18`, `proxy-protocol`, `platform-proxy`,
  `live-test`.

## Moduler
| Modul | Indhold |
|---|---|
| `geometry/` | Vanilla-matematik: sinustabel, look-vektor, AABB, ray-afstand. |
| `core/` | Platform-uafhængig model + alle checks. Ingen Bukkit. |
| `replay/` | Trace-format/writer/reader, `ConnectionEventsTee`, `ReplayRecorder`, `TraceReport`, corpus + alle replay-tests. |
| `platform-spigot18/` | Bukkit-plugin: PacketEvents-bro, `CheckService`, `/ac`, menu, `config.yml`, viewer. |
| `proxy-protocol/` | BlinkG-proxyens wire-format + HMAC (`ProbeProtocol`). |
| `live-test/` | Live-test (`docs/LIVE-TEST.md`): protokol-47-bots (`Bot`, `script/`), `TestServer` (Paper 1.8.8), `LiveServerTest`, `LivePerfTest`. |
| `platform-proxy/` | `Cryon-Proxy`: BungeeCord (Java 8) + Velocity (source set `velocity`, Java 11; lokalt kun med `-Pvelocity`, API'et ligger på repo.papermc.io). |

Stier: `C = core/src/main/java/com/rajozost/anticheat/core`, `P = platform-spigot18/src/main/java/com/rajozost/anticheat/spigot`.

## Pakke-pipeline og tråde
```
PacketEvents (netty-tråd)
  P/InboundBridge (C→S) ─┐
  P/OutboundBridge (S→C) ┴─> Session (én pr. forbindelse) ─> ConnectionEventsTee ─> PlayerContext ─> listeners ─> checks
                                                                 └─> ReplayRecorder (.actrace)     violations ─> ViolationSink
P/MainTick (main-tråd, én scheduler-opgave pr. tick, i rækkefølge, P/ParallelDrain over lanes):
  P/Pinger (transaktioner, én netty-opgave pr. event loop) → P/WallService: drain() af Phase, Prediction, Wall,
  Interact, Velocity, KeepSprint, NoSlow mod Bukkit-verdenen (BukkitBlockView, BukkitPredictionWorld, BukkitMotionView)
  → P/ReplayService: blokke om flaggede spillere (P/TraceBlocks, læst i lanes).
```
- `P/ViaInputTap`: Netty-handler lige foran ViaVersions `via-decoder` (kun Via på serveren, 1.21.2+): læser
  `PLAYER_INPUT` (taster), før Via smider den væk → `Session.clientInput`; ser to bytes pr. frame, sender alle videre.
- `C/ConnectionEvents`: pakke-kontrakten. `client*` = inbound, `server*` = outbound, `trace*` = kun til traces.
  Positioner i fixed-point (1/32; moderne servere: `serverEntitySpawn/Delta/Position`). `nanos` = `System.nanoTime()` ved læsning/skrivning. Alt, et check skal bruge,
  skal komme ind her (samme kontrakt optages og afspilles). Nye metoder: `default` + ny record i trace-formatet.
- Single writer: alle `ConnectionEvents`-kald på forbindelsens netty-tråd i wire-rækkefølge. Andre tråde må kun læse
  felter dokumenteret som sikre (atomic/volatile). `SubCheck` er ikke trådsikker.
- Checks, der kræver verdenen: fang data på netty-tråden, dom i `drain(...)` på main-tråden, mens main venter på
  `ParallelDrain` (verden ændrer sig ikke; scratch pr. lane, ingen allokering). Entity-scans i lanes kun via
  `P/EntityScans` (Spigots entity-lister tåler ikke to samtidige læsere, #144).
- Al main-tråd-arbejde tælles i `/ac perf` (`C/perf/Perf.Part`): per-tick-arbejde via `MainTick.add`, andre
  Bukkit-opgaver via `MainTick.timed(Part, Runnable)`. Ny main-tråd-opgave: brug en af dem.
- `ViolationSink.onViolation` kaldes på netty-tråden og må ikke blokere. `CheckService.onViolation` → alerts,
  `violations.log` (egen skrivertråd, bounded kø, flood droppes), mitigation, ban; alt Bukkit via `runTask`.
- `Session.check(XChecks.class)` henter en sessions check-instans (null hvis ikke registreret).

## PlayerContext (`C/PlayerContext.java`, ~1660 linjer: læs ikke i fuld længde)
Alt kernen ved om én forbindelse. Implementerer `ConnectionEvents`. Dele (alle `final`, én pr. kontekst):
| Felt | Klasse | Indhold |
|---|---|---|
| `latency` | `C/latency/LatencyTracker` | Transaction/KeepAlive-ping, acked sekvens, jitter (`CalmJitter`, `KernelRto`). |
| `self` | `C/self/SelfState` | Egen position, rotation, onGround, sprint/sneak. |
| `gameMode` | `C/self/GameModeTracker` | Spiltilstand med transaction-skift. |
| `entities`, `mobs` | `C/tracking/EntityTracker` | Klientens syn af spillere/mobs (`TrackedPlayer`, `MobSizes`) pr. transaction. |
| `fireballs` | `C/tracking/Fireballs` | Ildkugler, som klienten flyver dem (AntiFireballA/B), alle mulige positioner pr. transaction. |
| `riding` | `C/tracking/RidingTracker` | Køretøj/hest. |
| `attacks` | `C/AttackQueue` | C02 køes og løses ved næste Flying (rotationen fra den), før entities rykkes. |
| `teleports` | `C/TeleportQueue` | S08 og svarene på dem. |
| `answers` | `C/TransactionAnswers` | Transaction-svar set i strømmen. |
| `evidence` | `C/combat/CombatEvidence` | `AttackResult` (geometri, swung, afterEntityAction, pakkeorden). |
| `serverRotations`, `window`, `life`, `removed` | `ServerRotations`, `WindowState`, `LifeState`, `RemovedPlayers` | S08-rotationer, åbne vinduer, død/respawn, fjernede spillere. |
| `listeners` | `C/ContextListeners` | Én `CopyOnWriteArrayList` pr. listener-interface, i registreringsrækkefølge. |
- Listener-interfaces (indre i `PlayerContext` + `C/combat/AttackListener`): Attack, Tick (`onClientTick`),
  Transaction, KeepAlive, Flag, Motion, ItemUse, Dig, Place, Fish, Window, Health, Death, TeleportAnswer, Vehicle,
  Status, Interact, PacketField, EntityMove.
- `legacyClient()` = 1.7-klient. Pakkeorden-fakta (C0A før C02, C0B senere i ticket, svar kun i starten af en
  frame) står i `docs/reference/client-1.8.9.md`; de er fakta til checks, ikke domme.
- Øvrige kernepakker: `C/movement/` (1.8.9-fysik: `PlayerPhysics`, `BlockShapes`, `MovementPredictor`, bruges af
  PredictionA; `InputRule`: de input, klienten selv aldrig laver (NoSlow, inventar, sprint, spring, KeepSprint), også
  PredictionA, `docs/checks/input-rules.md`), `C/rating/` (CheatRating, Severity), `C/profile/` (CombatProfile, MarginBoard), `C/punish/`
  (BanRules, Escalation, BanWave), `C/shield/` (Anti-ESP: Pseudonyms, Equipment/MetadataSpoof), `C/history/`,
  `C/alt/`, `C/perf/` (`ParallelDrain`, `Perf`), `C/util/IntObjectMap`, `C/util/LongIntMap`.

## Et check
- Placering: `C/check/<familie>/<Familie>Checks.java`, tests i `core/src/test/java/.../check/<familie>/`.
  Reach/Hitbox/Misplace: `C/check/CombatChecks.java` + `HitValidator` (block-hit-trefpunkter: `AttackQueue.enqueueHitPoint` → `InteractListener.onHitPoint`); ét snyd flagger i én familie (`C/check/CombatAttribution`, de andre buffer stille). Dokument: `docs/checks/<familie>.md`.
- Ejeren ser 24 checks (`C/check/Check.java`, `docs/CHECKS.md`): menu, alerts, `violations.log`, config, kommandoer. Hvert
  består af regler = `CheckType`, som dømmer hver for sig og beholder deres ID i traces, telemetri, historik og docs.
  Navn i alerts: `Check.label(type)` = `Reach (A)` / `Reach (MisplaceA)`; i `violations.log`: `Reach(A)`.
- ID = familie + bogstav (`ReachA`, `TimerB`). Et udgivet ID skifter aldrig betydning; ny algoritme = nyt bogstav.
- Skabelon (`C/check/CheckFamily` har config, sink, `SubCheck` pr. regel og `failures/violations/buffer(type)`):
  ```java
  public final class FastBowChecks extends CheckFamily implements PlayerContext.TickListener {
      private final SubCheck check = sub(CheckType.FASTBOW_B);
      public FastBowChecks(Supplier<CheckConfig> config, ViolationSink sink) { super(config, sink, CheckType.FASTBOW_B); }
      public void onClientTick(PlayerContext player, long nanos) {
          CheckSettings s = settings(CheckType.FASTBOW_B); ... check.pass(s) / .fail(...) / .failWeighted(...)
      }
  }
  ```
- `C/check/SubCheck`: al buffer-logik. Fejl lægger `1 + min(1, magnitude/0.25)` (eller egen vægt) til, cap
  `2*threshold`, pass trækker `decay` fra (pr. hændelse, ikke tid), bekræftet ved `buffer >= threshold`. Ingen egen
  buffer-kode i checks. `C/check/CheckSettings` = immutable værdier for ét check.
- Registrering:
  1. Konstant i `C/check/CheckType.java`: `FAMILIE_X("Familie", "X", "beskrivelse")`.
  2. Standarder i `CheckConfig.defaultSettings(CheckType)`. Nyt check: med i `CheckService.NO_BAN` og `NO_MITIGATE`
     (evt. `LOG_ONLY`).
  3. `session.register(new XChecks(...))` i `CheckService.attach(Session)` (P/CheckService.java ~l. 1115); kobles på
     alle listener-lister, klassen implementerer, i kaldsrækkefølge.
  4. Ny familie: med i præcis ét `Check` (et enkelt ID der vinder over sin families; `CheckTest` kræver det) + rækken i
     `docs/CHECKS.md`. Tal i `InfoCommand.show` (`/ac info`); engelsk tekst i `P/menu/CheckMenu.CHECK_TEXT`.
  5. `docs/checks/<familie>.md` (målte resultater, kendte falske positiver, kørte legit-traces med ping/jitter/loss)
     + `STATUS.md`.
- Nye checks: kun flag/log (alert + `violations.log`), ingen kick/ban. `punishment` er ikke aktiv.

## Config
- `platform-spigot18/src/main/resources/config.yml`: `checks: {}` + sektioner (client, alerts, rating, mitigation,
  anti-esp, guard-clone, blinkg-proxy, drain-threads, history, alts, punishment, discord, migrations, ...).
- `config.yml` gemmer kun serverejerens afvigelser (`P/CheckFileValues`: `checks.<Check>.<key>` for hele checket,
  `checks.<Check>.rules.<regel>.<key>` for én regel; gamle `checks.<id>` flyttes ved start); standarder står kun i koden. `C/check/CheckConfig` er immutable og udskiftes samlet ved reload.
- Skift af en standard: gammel værdi i `CheckService.RETIRED_DEFAULTS`. Presets: `P/menu/Preset`, `C/check/ClaudeConfig`.
- Strenghed: margins så tæt på vanilla, som corpus tillader (0 legit-fejl); løsn kun ved legit-traces med FP.

## Traces
- `/ac trace <spiller>` slår til/fra (`cryon.admin`; offline spiller: starter ved næste join).
- Format: binært `.actrace`, `replay/.../TraceFormat.java` (magic `ACTR`, v1, big-endian). Record-listen og hvornår
  hver kom til står dér. Ny record: også i viewerens `REC`-tabel + parser (`TraceViewerTest`).
- Fil: `plugins/Cryon/traces/<nr>_<spiller>-<tid>.actrace`. Ejeren omdøber (`legit`/`cheat`, klient,
  settings), zipper og uploader; Claude sorterer i `/mnt/project-files/traces/` → corpus
  (`replay/src/test/resources/corpus/` + `corpus.tsv`) eller arkiv (`.../archive/` + `archive.tsv`); navn og UUID
  pseudonymiseres først (`TracePrivacyTest`, `-Dtraces.pseudonymize=true`). `docs/TRACING.md`.
- Testere (`cryon.report`): `/cryon report [grund]` gemmer de sidste `report.minutes` af egen trace pseudonymiseret
  (`TraceAnonymizer`) i `reports/` og sender den til `report.upload-url` (`P/ReportService`, `docs/REPORT.md`).
- Automatisk upload (`upload.*`, `docs/TELEMETRY.md`): færdige traces, replays og telemetri-dage gzippet til det
  private repo `Cryon-AC/Cryon-data` (`<server>/traces/...`); ejeren skriver i chatten, hvad en trace var.
- Telemetri: `plugins/Cryon/telemetry/<dag>.tsv` (pr. check: fejl, flag, flag/1.000 spillerminutter, andel
  flaggede sessioner, hale af legit-maksima); `./gradlew :replay:thresholds -Dtelemetry=<mappe>` foreslår grænser.
- Læsning i fix-threads: først `./gradlew :replay:traceSummary -Dsummary=<fil|mappe> [-Dsummary.check=ReachA]`
  (flag ±10 ticks, `docs/TRACE-SUMMARY.md`); fuld trace kun hvis nødvendigt.
- Staff-afspiller: `platform-spigot18/src/main/resources/viewer/viewer.html`, `/ac view <nr>` (`docs/VIEWER.md`).

## Tests
- JUnit 5. Kør lokalt kun relevante tests (`./gradlew :core:test --tests '*TimerChecks*'`); CI kører alt.
- `CorpusTest`: afspiller alle rigtige traces (også under ClaudeConfig-preset).
- `SimulatorTest` (`docs/SIMULATOR.md`): corpus + arkiv + syntetiske mønstre mod
  `replay/src/test/resources/simulator/baseline.tsv`; fejler ved nye FP eller tabte detektioner. Bevidst ændring
  eller ny trace: `./gradlew :replay:test --tests '*SimulatorTest*' -Dsimulator.update=true` og commit baselinen.
- Human model (`docs/HUMAN-MODEL.md`): `HumanHand`/`HumanClicks` (testFixtures `sim/`) fittet pr. legit-trace,
  `HumanModelTest` validerer mod corpus (også AimM's regression og AutoClickerG's excess), legit-scenarier i
  `SimScenarios.humans` (`KillAuraSimulation.Profile.human`, `NetworkSimulation.Clicker.HUMAN`); refit `HumanFitTool`.
- `RedTeamTest` (`./gradlew :replay:redTeam`, eget CI-job, `docs/REDTEAM.md`): søger hver snydetypes indstillinger mod
  simulatoren efter den stærkeste, intet check flagger (hulkort); fejler, hvis et hul vokser mod
  `replay/src/test/resources/redteam/holes.tsv`. Bevidst ændring: `-Dredteam.update=true` og commit filen.
- `GrimBenchmarkTest` (`./gradlew :replay:grimBenchmark`, eget CI-job, `docs/GRIM-BENCHMARK.md`): samme traces og
  red team-angreb mod vores checks og en port af Grims (`replay/src/test/.../grim/`, kun testkode); fanget, tid,
  falske pr. familie; fejler, hvis en familie falder bag Grim mod `grim/baseline.tsv`. Bevidst ændring: `-Dgrim.update=true`.
- Fysik-orakel (`./gradlew :live-test:oracleTest`, CI: live-test-jobbet, `docs/PHYSICS-ORACLE.md`): Mojangs vanilla
  1.8.8-bevægelseskode (omdøbt med Spigots BuildData, kører i test-JVM'en, committes aldrig) mod `PlayerPhysics` på
  alle overflader, tick for tick (1E-9), og som legit 1.8.9-klient end-to-end gennem PredictionA, dens slægtninge og
  Timer (`VanillaClientTest`: 0 fejl, 0 flag; en 3 % hurtigere klient skal fanges). Nyt fysik-fund: scenarie i
  `live-test/src/oracle/.../Scenario.java`.
- `VanillaRecordingsTest`: pakker og positioner fra 11 rigtige klienter (1.12.2-1.21.11, `core/src/test/resources/vanilla/`,
  ingen Mojang-kode) afspillet i `VanillaClientRun`: vanilla = 0 flag, ændrede klienter fanges (`docs/CLIENT-1.9.md`).
- Køretøjs-orakel (`./gradlew :live-test:oracle20Test`, Java 17, `docs/checks/vehicle.md`): Mojangs 1.20.1-båd, -hest,
  -gris og -strider med en rytter mod VehicleA-C (kun moderne servere; fakta i `docs/CLIENT-VEHICLES.md`).
- `PacketFuzzTest` (`docs/FUZZ.md`; 24 seeds i `:replay:test`, `./gradlew :replay:fuzz` 300 i eget CI-job): seed-baseret
  1.8.9-klient (frames, fps-skift, ping, TCP-tab, serverlag, kamp, byg, grav, inventar) gennem alle checks: vanilla = 0
  flag (undtagen `notModelled` og `KNOWN`, der har et loft pr. 300 seeds og ikke må vokse), chaos (også tabte, dobbelte
  og byttede pakker) = ingen exception/hænger, hukommelse begrænset. Fejl: `-Dfuzz.seed=<n>`, trace i `replay/build/fuzz/`.
- `PerfGuardTest`, `ServerLoadTest` (`SERVER_LOAD=1`, 200 spillere, CPU/tick, allokering, heap; `docs/PERFORMANCE.md`).
- JMH (`replay/src/jmh/`, `./gradlew :replay:jmh --args="ReplayBench -p family=Wall"`): ns og B pr. client-tick pr.
  checkfamilie; `:replay:jmhBudget` (CI-job JMH-budget) fejler ved +10 % tid/allokering mod base-committet,
  som CI måler først på samme runner (tid rå, og kun over i to målinger i træk; allokering målt med
  `-XX:-DoEscapeAnalysis`, så den er eksakt); uden base kun allokering mod
  `jmh-budget.properties` (`-Pbudget=update` efter bevidst ændring). Ny check-klasse: også i `BenchSession`.
- Live-test (`LIVE_TEST=1`, `docs/LIVE-TEST.md`): rigtig Paper 1.8.8 + plugin, 45 scriptede 1.8.9-bots
  (legit = 0 flag, hver cheat fanget; kendte falske flag i `LiveServerTest.KNOWN`), og `LivePerfTest` (platformens CPU
  med/uden plugin, `-Dlive.scenario=perf`), `LivePacketEventsTest` (`-Dlive.scenario=packetevents`: alene og ved siden af
  standalone PacketEvents, handlers præcis én gang, 3× `/reload` uden ekstra tråde/handlers), `LiveModernServerTest`
  (`-Dlive.scenario=modern -Dlive.modernJava=<Java 21>`: Paper 1.21.11 med `ModernClient`).
- `ServerApiGuardTest` (`docs/design/multi-server-version.md`): hver Bukkit-type/-metode, plugin-klasserne bruger, mod
  Spigot API 1.17.1 og 26.4.1; 1.8-only brug (mangler, legacy-only, klasse↔interface) kun i klasserne i
  `server-api/legacy-only.tsv` (må kun skrumpe) eller i `spigot.engine.legacy`. Bevidst ændring: `-Dserverapi.update=true`.
- `RegistrationConsistencyTest`: fejler ved check-værdier i `config.yml`, en `RETIRED_DEFAULTS` = nuværende standard,
  eller et check uden flise i menuen. `CheckFileValuesTest`: gammel lang config (`src/test/resources/migration/`) → nul
  check-værdier.
- Dækning: `./gradlew test jacocoReport` → `build/reports/jacoco/`.

## CI og levering
- `.github/workflows/build.yml`, parallelle jobs: Jar (artifact `Cryon-build<run>-<sha7>`: jar
  `Cryon-0.1.0-build<run>-<sha7>.jar` + `Cryon-Proxy-0.1.0-build<run>-<sha7>.jar`; lokalt
  `0.1.0-SNAPSHOT`), Unit-tests, Corpus og simulator (summary + PR-kommentar med flyttede flag mod `main`),
  Testdækning (`coverage-build<run>`), Belastningstest, Live-test (`live-test-build<run>`: rapporter, server-log,
  violations.log, traces). Kompilering fra Gradles build-cache; tests kører altid, dog springer en PR uden ændringer i
  `geometry`/`core`/`replay`/byggefiler Red team og JMH-budget over (`.github/scripts/heavy-needed.sh`); `main` kører alt.
- Versionen vises i startup-log (`Build: ...`), `/ac version` og menuen. Installationsvejledninger (dansk) nævner
  den præcise fil; ligger i `/mnt/project-files/builds/<emne>/INSTALLATION.md`.
- Hver ændring: egen branch fra opdateret `main`, egen PR; merges selv, når buildet er grønt.
- Release (`docs/RELEASING.md`): tag `vX.Y.Z` på et grønt `main`-commit → `.github/workflows/release.yml` bygger
  `Cryon-X.Y.Z.jar` (`RELEASE_VERSION`) + changelog (`.github/scripts/changelog.py`, dev-loggens regler) som draft-release;
  ejeren publicerer. Uden tag (hånd-kørsel): dry run som artifact.
- Discord #dev-log (offentlig, engelsk): `.github/workflows/devlog.yml` (dagligt + ved tags), stil og regler i
  `docs/DEVLOG-STYLE.md`. PR-titler på engelsk, eller en `Devlog: <engelsk sætning>`-linje i PR-teksten.
- Discord test-builds (`.github/workflows/testbuild.yml`, `.github/scripts/testbuild*`): højst ét om dagen, lige efter
  det daglige dev-log: nyeste grønne build af `main` med begge jars vedhæftet (springes over, hvis det allerede er
  postet); hånd-kørsel poster altid. Webhook kun fra secret `DISCORD_TESTBUILD_WEBHOOK`. Rolle-ping: Tester
  (`DISCORD_TESTER_ROLE_ID`) ved det daglige opslag (manuelt `ping=always` til betaer), Dev Log
  (`DISCORD_DEVLOG_ROLE_ID`) ved hvert dev-log-opslag.

## Regler
- 1.8.9-protokol og -fysik som udgangspunkt. 1.7-klienter følger 1.7.10-koden; 1.9+-klienter (Via) følger deres
  egen versions kode som versionsgrene i samme motor (`C/version/Protocols`, `docs/CLIENT-1.9.md`), aldrig ved at slå
  checks fra.
- Performance: ingen allokering pr. tick/pakke i hot paths, bounded buffere, billig matematik, aldrig blokering af
  main- eller netty-tråd.
- Kopieret kode fra GPL-kompatible anticheats (fx Grim) er ok som base: kun den oprindelige copyright-linje i filen,
  al kredit og forklaring i `CREDITS.md` (linket fra README).
- Moderne servere (Paper 1.20.5-26.x, plan og faser: `docs/design/multi-server-version.md`, #307): én `ServerEngine`
  pr. server, valgt én gang ved opstart (`P/engine/ServerEngines`; 1.8.8: `P/engine/legacy/LegacyEngine`; moderne:
  source set `modern`, Java 17, `ModernEngine`, egne `ModernIn/OutboundBridge`, kun med `-Dcryon.modernServer=true`;
  checks i `CheckService.attachModern`, kun flag; `/tick rate`: `C/latency/TickRate`; egen rækkevidde, størrelse og
  positur: `C/self/ModernSelf`, andres: `serverEntityPose/Attribute` → `TrackedPlayer`, positioner i 1/4096 og doubles;
  serverens rotationer uden teleport: `C/ServerTurns`; blokke: `C/movement/BlockTable` (serverens egne former, id fra 4096),
  hvad klienten ser: `C/tracking/ClientBlocks` ← `P/BlockFeed`, læst i `P/BlockService.drain` gennem `C/tracking/ClientWorld`
  (= `BlockView` + `PredictionWorld`); fuzzer: `PacketFuzzTest.modernServer`, broerne `ModernBridgeFuzzTest`); serverens protokol når kernen som `serverVersion` (trace-record, fraværende = 1.8.8, `PlayerContext.serverProtocol()`, læses når
  checks kobles på, aldrig pr. pakke); 1.8.8 bit-identisk og lige så hurtig.
- Netværksopsætninger (direkte, egen proxy, klassisk TCPShield, Sentry Tunnel) og hvilke lag-checks de bevarer:
  `docs/NETWORK.md`.
- Øvrige docs: `docs/REPLAY.md`, `docs/reference/client-1.8.9.md`, `docs/research/`.
