# CLAUDE.md

## Formål
Server-side anticheat-plugin til Minecraft 1.8.8-servere med 1.8.9-klienter (protokol 47) og 1.7.10-klienter via
ViaRewind (protokol 4/5, alle checks med 1.7.10's regler, se `docs/CLIENT-1.7.md`): Reach, Hitbox, KillAura,
Backtrack/FakeLag/Blink, Timer, Velocity, KeepSprint, KnockbackDelay, KnockbackDisplace, AutoClicker, InventoryWalk
samt Anti-ESP.

## Teknisk ramme
- Server: PaperSpigot 1.8.8 (`spigot-api:1.8.8-R0.1-SNAPSHOT`, compileOnly).
- Pakker: PacketEvents 2.14.0 (installeres som eget plugin, `depend: [packetevents]`).
- Java: alt kompileres til Java 8-bytecode (`options.release = 8`); serveren kører Java 8. CI bygger med JDK 17.
- Build: Gradle Kotlin DSL (`./gradlew build`). CI: `.github/workflows/build.yml` uploader jarren som artifact
  `AntiCheat189-build<run>-<sha7>` (fil `AntiCheat189-0.1.0-build<run>-<sha7>.jar`, plus proxy-pluginet
  `AntiCheat189-Proxy-0.1.0-build<run>-<sha7>.jar`; lokalt `0.1.0-SNAPSHOT`).
  Versionen ses i startup-loggen (`Build: ...`), `/ac version` og menuen. Installationsvejledninger nævner den
  præcise fil.
- Tests: JUnit 5. `CorpusTest` afspiller alle rigtige traces ved hvert build. `SimulatorTest` (replay-simulator,
  `docs/SIMULATOR.md`) afspiller corpus + syntetiske legit/cheat-mønstre og fejler ved nye falske flag eller tabte
  detektioner mod `replay/src/test/resources/simulator/baseline.tsv` (også arkiv-traces). På en PR poster CI en kommentar med
  alle flag, der har flyttet sig mod `main`. Ændrer et check bevidst sine flag, eller kommer
  en ny trace i corpus: `./gradlew :replay:test --tests '*SimulatorTest*' -Dsimulator.update=true` og commit baselinen.
  `ServerLoadTest` (eget CI-trin, `SERVER_LOAD=1`) kører 200 simulerede spillere side om side og måler CPU pr. server-tick,
  allokering og heap (`docs/PERFORMANCE.md`).
  Testdækning: `./gradlew test jacocoReport` (JaCoCo, alle moduler samlet) → `build/reports/jacoco/`; CI viser
  tabellen pr. pakke i build-summaryen og uploader rapporten som artifact `coverage-build<run>`.
  `RegistrationConsistencyTest` (platform-spigot18) fejler, hvis `config.yml` indeholder check-værdier, en
  `RETIRED_DEFAULTS`-værdi er den nuværende standard, eller menuen (Tile, `FAMILY_TEXT`, `CHECK_TEXT`) mangler en familie.
  `CheckFileValuesTest` beviser, at den sidste lange `config.yml` (`src/test/resources/migration/`) migreres til nul
  check-værdier, altså samme opførsel.

## Mappestruktur
| Modul | Indhold |
|---|---|
| `geometry/` | Vanilla-matematik: sinustabel, look-vektor, AABB, ray-afstand. |
| `core/` | Platform-uafhængig model og alle checks. `ConnectionEvents` er pakke-kontrakten. |
| `core/.../core/check/<familie>/` | Checks pr. familie, fx `timer/TimerChecks.java`, `fastbreak/FastBreakChecks.java`. Reach/Hitbox ligger i `check/CombatChecks.java`. |
| `core/.../core/movement/` | 1.8.9-bevægelsesmotor: `PlayerPhysics` (ét tick), `BlockShapes` (kollisionsbokse), `MovementPredictor` (alle input, følger klienten). Bruges af PredictionA. |
| `replay/` | Trace-format, writer, reader, `TraceReport`. Corpus: `replay/src/test/resources/corpus/` + `corpus.tsv`. |
| `platform-spigot18/` | Bukkit-plugin: PacketEvents-bro, `/ac`-kommandoer, menu, `config.yml`. |
| `proxy-protocol/` | BlinkG-proxyspørgsmålets wire-format og HMAC (`ProbeProtocol`), delt af backend og proxy. |
| `platform-proxy/` | `AntiCheat189-Proxy`: ét jar til BungeeCord (Java 8) og Velocity (source set `velocity`, Java 11). Velocity-API'et ligger på repo.papermc.io, som kun CI når: lokalt bygges Velocity-delen kun med `-Pvelocity`. |
| `docs/checks/` | Ét dokument pr. checkfamilie med målte resultater. |

Nye checks: `core/src/main/java/com/rajozost/anticheat/core/check/<familie>/<Familie>Checks.java`, tests i
`core/src/test/java/.../check/<familie>/`.

## Navngivning og registrering
- ID = familie + bogstav: `ReachA`, `TimerB`, `AutoClickerC`, `InventoryWalkA`. Et udgivet ID skifter aldrig betydning;
  en ny algoritme får et nyt bogstav.
- Registrering af et nyt check:
  1. Tilføj en konstant i `core/.../check/CheckType.java` (`FAMILIE_X("Familie", "X", "beskrivelse")`).
  2. Implementér i `<Familie>Checks`; buffer, tællere og rapportering via `SubCheck` (`pass`/`fail`/`failWeighted`,
     ingen egen buffer-kode); standardværdier i `CheckConfig.defaultSettings`, ingen ban i `CheckService.NO_BAN`,
     ingen mitigation i `CheckService.NO_MITIGATE`. Standarder står kun i koden (se `CheckFileValues`).
  3. Opret i `CheckService.attach(Session)` med `session.register(new XChecks(...))`: den tilknytter checket til hver
     listener-liste, klassen implementerer (i kaldenes rækkefølge); resten af pluginet læser det med `session.check(XChecks.class)`.
  4. Ingen afsnit i `config.yml` (den indeholder kun serverejerens egne ændringer); vis tal i `InfoCommand.show` (`/ac info`); ikon i en `Tile`
     i den rigtige kategori i `CheckMenu.CATEGORIES` (Combat, Movement, Lag, Spiller) og dansk tekst i
     `FAMILY_TEXT`/`CHECK_TEXT` for en ny familie.
  5. Dokumentér i `docs/checks/<familie>.md` og opdatér `STATUS.md`.

## Trace-systemet
- Start/stop: `/ac trace <spiller>` (samme kommando slår til og fra, kræver `anticheat.admin`). For en spiller, der
  ikke er online, arms tracen og starter ved næste join fra første pakke (fra 2026-11-18).
- Gemmes: den normaliserede pakkestrøm for spilleren (Flying, Attack, Swing, EntityAction, Transaction, KeepAlive,
  Digging, BlockPlace, egen død (S19 status 3 / egen S1C helbred 0 fra 2026-11-29 / S06 helbred 0), bid på egen fiskekrog (`serverFishBite`) + hvad det holdte item gør (`traceItemUse`), inventory-pakker inkl. S2F/S30 og serverens
  spawn/move/teleport/velocity/effekt-pakker) plus et snapshot af
  synlige spillere ved start midt i en session, blok-id og værktøj for hvert START/FINISH-brud
  (`digTarget`) og blokposition + cursor for hvert blokklik (`placeTarget`). Fra 2026-11-17 også blokkene omkring
  spilleren (`traceBlock`: serverens blok-state i ±4 vandret, -3..+4 lodret, hvert tick; kun nye/ændrede celler),
  egne `S39`-abilities og `S20` movement speed. Fra 2026-11-19 også `S06` helbred og mad (`serverHealth`). Fra 2026-11-22 også hestehop (`C0B` RIDING_JUMP), styring (`C0C`) og højreklik på entities (`C02` INTERACT/INTERACT_AT med hit-punkt) samt respawn (`C16` PERFORM_RESPAWN) og abilities (`C13`). Fra 2026-11-23 også serverliste-pingen før join (`statusPing`, record 55) og det item, hvert inventory-klik bærer (`clientClickedItem`, record 56) og login-pingen (`joinPing`, record 57, keep-alive lige efter JoinGame) og klik-nummeret på hvert inventory-klik (`clientClickAction`, record 58) og de rå felter i `C07`/`C08`/`C0B` (`clientRawFields`, record 59). Fra 2026-11-24 også hvad serveren sender om spillerens egen fiskekrog: lyde og partikler inden for 3 blokke, krogens `S12` og hvert lokkemad (`serverFishSignal`, record 60). Fra 2026-11-29 også slag på entities, kun klienten har (agn, vagtklon, probe-vagt; `clientHiddenAttack`, record 61). Fra 2026-12-11 også mobs' spawn (`S0F`, `serverSpawnMob`, record 62), så Reach/Hitbox på mobs kan afspilles. Fra 2026-12-13 klientens protokol, når den ikke er 47 (`clientVersion`, record 63, første record), så 1.7-traces afspilles med 1.7-reglerne. Fra 2026-12-16 også spillerens flag, mens tracen/auto-replayen optager (`traceFlag`, record 64; checks ignorerer den ved afspilning), så staff-afspilleren viser dem. Ældre traces har ingen blokke.
- Format: binært `.actrace`, se `replay/.../TraceFormat.java` (magic `ACTR`, version 1, big-endian).
- Placering: `plugins/AntiCheat189/traces/<nr>_<spiller>-<tidspunkt>.actrace`.
- Tilbage til Claude: omdøb filen (`legit`/`cheat`, klient, settings), zip og upload i projekt-chatten. Se
  `docs/TRACING.md`. Claude sorterer dem i `/mnt/project-files/traces/` og lægger brugbare i corpus, resten i
  `replay/src/test/resources/archive/` (`archive.tsv`), så alle indsamlede traces køres af `SimulatorTest` på hver PR.
- Automatisk upload (fra 2026-12-16, `upload.*`, `docs/TELEMETRY.md`): færdige traces, replays (også test-mode) og
  telemetri-dage sendes gzippet til det private repo `rajozost/anticheat-189-data` (`<server>/traces/...`). The owner
  skriver blot i chatten, hvad en trace var.
- Telemetri (`docs/TELEMETRY.md`): `plugins/AntiCheat189/telemetry/<dag>.tsv` pr. check fejl, flag, flag pr. 1.000
  spillerminutter, andel flaggede sessioner og halen af legit-maksima; `./gradlew :replay:thresholds
  -Dtelemetry=<mappe>` foreslår grænser ved et valgt FP-niveau (F6).
- Staff-afspiller: `platform-spigot18/src/main/resources/viewer/viewer.html` (én offline HTML-side, 3D, tidslinje,
  reach-linjer, klientens syn af målet). `/ac view <nr>` / `/ac view trace <nr>` skriver en side med tracen indeni til
  `plugins/AntiCheat189/viewer/`. Ny record-type: tilføj den i viewerens `REC`-tabel og parser (`TraceViewerTest`
  fejler ellers). Se `docs/VIEWER.md`.
- Læsning: fix-threads kører først `./gradlew :replay:traceSummary -Dsummary=<trace eller mappe>` (flag + ±10 ticks
  pr. flag, se `docs/TRACE-SUMMARY.md`) og åbner kun den fulde trace, hvis summaryen ikke er nok.

## Regler
- Kun 1.8.9-protokol og -fysik (Flying, Position, Look, Transaction, KeepAlive). Ingen logik fra nyere versioner.
  Undtagelse: 1.7-klienter (`PlayerContext.legacyClient()`) følger 1.7.10-klientens kode, hvor den afviger.
- Nye checks starter som flag/log (alert + `violations.log`) uden auto-kick eller ban. `punishment` er ikke aktiv.
- Standard er utroligt strict: margins så tæt på vanilla-fysikken, som corpus tillader (0 legit-fejl), ikke med
  sikkerhedsluft. Skift du en check-standard, gælder den automatisk alle servere, der ikke selv har sat
  værdien (`config.yml` gemmer kun afvigelser, `CheckFileValues`). Tilføj den gamle værdi til
  `CheckService.RETIRED_DEFAULTS`, så en ældre fil, der stadig har den, også følger med.
- Hvert check-dokument nævner kendte falske positiver og hvilke legit-traces der er kørt (ping, jitter, packet loss).
- Nye checks startes fra opdateret `main` på egen branch med egen PR.
- Kode fra GPL-kompatible anticheats (fx Grim) må kopieres som base og forbedres. Kredit og forklaring (hvad er taget,
  hvad er inspireret af) står kun i `CREDITS.md` (linket fra README); i koden kun den oprindelige copyright-linje i
  filer med kopieret kode, ingen andre kredit-kommentarer. Pluginet udgives som GPL-3.0.
