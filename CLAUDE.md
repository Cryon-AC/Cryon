# CLAUDE.md

Server-side anticheat (GPL-3.0) til PaperSpigot 1.8.8 med 1.8.9-klienter (protokol 47) som det strengeste mål. 1.7.10
(ViaRewind) følger 1.7.10's egen kode (`docs/CLIENT-1.7.md`), 1.9+ (ViaVersion) sin egen versions kode som versionsgrene i
samme motor (`docs/CLIENT-1.9.md`), aldrig ved at slå checks fra. Moderne servere:
`docs/design/multi-server-version.md`.

Læs kun dette kort og filen om det, du arbejder på. Find resten med `rg`, og læs linjeintervaller, ikke store filer
(`PlayerContext` er 2.000 linjer). Samarbejde, claims, PR'er og privacy: `AGENTS.md`. Private data
(rå traces, åbne huller, red teams baseline): `Cryon-AC/Cryon-data`.

| Du arbejder på | Læs |
|---|---|
| et check | `docs/checks/<familie>.md`; oversigt: `docs/CHECKS.md` |
| 1.9+-klienter | `docs/CLIENT-1.9.md` (også hvor det står i koden) |
| moderne servere | `docs/design/multi-server-version.md` |
| tests, simulator, red team, fuzzer, orakler, JMH, live-test | `docs/TESTING.md` |
| traces | `docs/TRACING.md`, `docs/TRACE-SUMMARY.md`; alle spillere hele tiden: `docs/RECORDING.md`; pluginnet, der kun optager: `docs/RECORDER.md`; replays set igen i spillet: `docs/PLAYBACK.md` |
| config, kommandoer | `docs/CONFIG.md`, `docs/COMMANDS.md` |
| API til andre plugins | `docs/API.md` |
| ydelse | `docs/PERFORMANCE.md` |
| lag-checks og proxyer | `docs/NETWORK.md` |
| release, dev-log | `docs/RELEASING.md`, `docs/DEVLOG-STYLE.md` |

## Byg og moduler
Gradle Kotlin DSL, `./gradlew build`; Java 8-bytecode, CI på JDK 17. PacketEvents 2.15.1 er shadet ind i jaren. Plugin
`Cryon`, kommando `/cryon` (alias `/ac`), permissions `cryon.*`.

| Modul | Indhold |
|---|---|
| `geometry/` | Vanilla-matematik: sinustabel, look-vektor, AABB, ray-afstand. |
| `core/` | Platform-uafhængig model + alle checks. Ingen Bukkit. |
| `replay/` | Trace-format, optager, corpus, simulator, red team, benchmarks. |
| `platform-spigot18/` | Bukkit-plugin: PacketEvents-bro, `CheckService`, kommandoer, menu, `config.yml`, viewer. |
| `recorder/` | Et selvstændigt plugin, der kun optager kampe (`docs/RECORDER.md`): egen lille pakkelæser, ingen PacketEvents, ingen checks. |
| `live-test/` | Rigtig server med scriptede bots, og fysik-oraklerne. |

Stier: `C = core/src/main/java/com/rajozost/anticheat/core`, `P = platform-spigot18/src/main/java/com/rajozost/anticheat/spigot`.

## Pakke-pipeline og tråde
```
PacketEvents (netty-tråd)
  P/InboundBridge (C→S) ─┐
  P/OutboundBridge (S→C) ┴─> Session (én pr. forbindelse) ─> ConnectionEventsTee ─> PlayerContext ─> listeners ─> checks
                                                                 └─> ReplayRecorder (.actrace)     violations ─> ViolationSink
P/MainTick (main-tråd, én scheduler-opgave pr. tick, i rækkefølge, P/ParallelDrain over lanes):
  P/Pinger (transaktioner, én netty-opgave pr. event loop) → P/WallService: drain() af Phase, Prediction, Wall,
  Interact, Sprint mod Bukkit-verdenen (BukkitBlockView, BukkitPredictionWorld, BukkitMotionView)
  → P/ReplayService: blokke om flaggede spillere (P/TraceBlocks, læst i lanes).
  Blokke, der er i verdenen, men ikke hos klienten endnu: `ServerEngine.unsentBlocks` (ikke sendt), `P/SentMarks` (sendt, men
  ikke skrevet af netty-tråden: PredictionA's ticks venter til næste drain).
```
- `P/ViaInputTap`: Netty-handler lige foran ViaVersions `via-decoder` (kun Via på serveren, 1.21.2+): læser
  `PLAYER_INPUT` (taster), før Via smider den væk → `Session.clientInput`; ser få bytes pr. frame, sender alle videre.
  På moderne servere før 1.21.2 også; fra 1.21.6 læser den i stedet, hvornår en ældre klient (til 1.21.1) sniger, og fra
  26.3 en 1.21.2/3-klients svar på teleports. `P/ViaAttributeTap`, lige efter `via-encoder`: de attributter, Via selv
  laver til en 1.21+-klient på 1.20.5/6. `P/ViaPacketLimit` (1.17+): svar på vores egne pings tæller ikke med i ViaVersions
  pakkegrænse. Alle tre sættes ind af `P/ViaTaps`.
  Slutningen på hvert tick (`CLIENT_TICK_END`) læser den også → `P/ClientTicks` (et tick uden bevægelse får sin flying) → `clientTickDone`.
- 1.8-klient på en moderne server: `P/ClientWire` læser og skriver på klientens egen side af Via, så 1.8.8's bro, drains og
  checks dømmer den uændret (`P/OldClients`, `P/WireUser`; motoren `OldClientEngine`, `P/engine/NumericBlocks`):
  `docs/design/multi-server-version.md` 3.12.
- `P/WireBytes`: første Netty-handler hos hver spiller: tæller de bytes, socketen får. `P/SocketSampler` (egen tråd) læser
  kernens TCP-tabel → `ConnectionEvents.socketSample` → `C/latency/SocketAcks` (`player.socket()`): hvilke transaktioner
  klientens maskine har kvitteret for (BlinkG, PingSpoofC og D), og hvilke der måtte vente i serverens egen socket (`serverTransactionWaits`, BacktrackF).
- `C/ConnectionEvents`: pakke-kontrakten. `client*` = inbound, `server*` = outbound, `trace*` = kun til traces (`traceChunk` også til `Hangings`).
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
- `P/CheckService` samler det om checks, én klasse pr. ansvar: `CheckRegistry` (hvilke checks en klient får),
  `RuleSettings` (`checks:` og ban-regler), `ServerSettings` (resten af config.yml), `ConfigFile` (læs/gem),
  `ConfigMigrations` (engangsskift, `RETIRED_DEFAULTS`),
  `HitMitigation` (droppede slag), `Punisher` (setback, slag, auto-ban; `stops`: om en klient også stoppes, `mayBan`), `Alerts` (teksten: `AlertText`), `ViolationLog`.
- `watch-only`: Cryon kigger kun. Alt, der gør noget ved en spiller, spørger `P/WatchOnly.allows` lige før (tæller i `WatchReport`,
  gemt af `WatchFile`, vist af `WatchCommand`); nyt indgreb: spørg der, og skriv det i `WatchOnlyGuardTest`.
- `com.rajozost.anticheat.api`: det eneste, andre plugins må bruge; navne og betydning ændres aldrig. `P/ApiService` svarer,
  `P/ApiEvents` kalder events (main-tråd), `C/check/Exemptions` slår en spillers checks fra for en stund.
- `P/WallService` kører drains; `Setbacks` sætter tilbage, `BlockChangeListener` (blok-events → `RecentChanges`,
  `PistonCells`), `PlacementListener` (teleport, respawn, join) og `ObstacleListener` (hvem der står i vejen for et slag)
  giver det, pakkerne ikke fortæller.
- `P/SightService`: hvem en klient ikke får at vide står bag vægge (`anti-esp.behind-walls`): `C/sight/SightLine`, `EyeReach`
  dømmer i lanes sidst i ticket, `P/HiddenPackets` holder pakkerne tilbage, før kernen læser dem; serverens tracker: `P/engine/PlayerTracker`.
- `P/Session` = én forbindelse. Dele: `setback` (`SetbackState`), `penalties` (`SessionPenalties`: bekræftede fejl,
  droppede slag), `packets` (`OwnPackets`: transaktioner, probes; `PingLog`: hvilke pings er vores, og hvilke et andet anticheats), `recorders` (`SessionRecorders`: trace, replay).
- `/cryon`: `Diagnostics` finder kommandoen, én `P/<Navn>Command` svarer; navne og hjælp i `StaffCommands`, tab i `StaffTabs`.
- Menuen (`P/menu/`): `CheckMenu` (åbner sider, fordeler klik), én klasse pr. side (`CheckPages`, `BulkPage`,
  `CategoryPages`, `SettingsPages`, `ShieldPage`), `MenuItems` (udseende), `MenuTexts`, `Category` (seks grupper).
  `ShownRules` skjuler regler, som ingen på serverens version kan dømmes af (`C/check/RuleScope`, `menu.hide-unused`).
- `Session.check(XChecks.class)` henter en sessions check-instans (null hvis ikke registreret);
  main-trådens checks pr. tick står som felter i `Session.drained` (`DrainedChecks`).

## PlayerContext (`C/PlayerContext.java`)
Alt kernen ved om én forbindelse. Implementerer `ConnectionEvents`: hver pakke fordeles til de dele, den angår, og videre
til listeners. Checks spørger delen direkte (`player.spans().tickGap()`). Dele (alle `final`, én pr. kontekst):
| Felt | Klasse | Indhold |
|---|---|---|
| `latency` | `C/latency/LatencyTracker` | Vores transaktioner, svarene på dem og acked sekvens. Dele: `KeepAlives`, `RecentRtts` (median), `RoundTripSeconds` (floor), `SmoothedRtt` (jitter, lag-spikes), `ServerPauses`. Ved siden af: `CalmJitter`, `KernelRto`, vanillas langsomme timer efter et frys `FreezeDip`. |
| `socket` | `C/latency/SocketAcks` | Hvad serverens kerne ved om spillerens TCP-forbindelse: hvilke af vores transaktioner klientens maskine har, hvilke ticks spillet kørte uden dem (`TickDue`: hvornår et tick skulle køre efter klientens eget ur), og om noget ventede bag en tabt pakke, og om det er en anden maskine på vejen, der kvitterer (`relayed`) (`P/SocketSampler`, Linux, ikke bag proxy). |
| `leg` | `C/latency/ProxyLeg` | Spillerens egen del af ping bag en proxy, der afslutter TCP (TCPShield): floor minus vejen til proxyen. Hvem der har en: `P/NetRoute` via `P/TcpQueueProbe`, `docs/NETWORK.md`. |
| `self` | `C/self/SelfState` | Egen position, rotation, onGround, sprint/sneak. |
| `gameMode` | `C/self/GameModeTracker` | Spiltilstand med transaction-skift. |
| `entities`, `mobs` | `C/tracking/EntityTracker` | Klientens syn af spillere/mobs (`TrackedPlayer`: grene; dele: `UpdateQueue`, `EntityInterpolation`, `EntitySize`, `ViewHull`, `FreshView`) pr. transaction. |
| `fireballs` | `C/tracking/Fireballs` | Ildkugler, som klienten flyver dem (AntiFireballA/B), alle mulige positioner pr. transaction. |
| `boats()` | `C/tracking/Boats` | Både, som 1.8-klienten flytter dem (de eneste entities, der stopper dens spiller), pr. transaction. |
| `decoys()` | `C/EntityUpdates`, `C/DecoyHits` | Kopien af en vagt, som kun én klient ser (KillAuraL, `serverDecoy`), og dens slag på den; i pluginnet `P/LastHitService`, `P/LastHitCopy`. Den usynlige spiller under sigtet, som kun en triggerbot slår på (TriggerBotC): `P/TriggerBait`, `P/UnseenPlayer`. Ikke en vagt: den usynlige magma cube, som ender stregen for mods, der tegner pilens bane (`P/ArrowPathBlocker`, `docs/checks/arrow-path.md`). |
| `riding` | `C/tracking/RidingTracker` | Køretøj/hest. På moderne servere flytter klienten selv det, den styrer: `P/Vehicles` → `serverVehicle` → VehicleA-C. |
| `translation()` | `C/version/Translation` | Hvad ViaVersion/ViaBackwards gør ved serverens knockback, eksplosioner og teleports til en klient af en anden version. |
| `hand` | `C/HeldItem` | Slot og stak i hånden (C09/S09/S2F undervejs), item i brug, `StaleUse`. Sværdets slid, der venter på blokkens slutning: `C/self/SwordWear`, `P/WornSword`. Slag, der sikkert har Knockback: `C/self/KnockbackSlots`. Et brug, der viser, at klienten har fået sit nye sværd: `C/self/HandProof`. Flyttede ting og pile, som serveren ikke har endnu: `P/OwnItems`. |
| `digs` | `C/DigState` | Blokken der graves (`isHittingBlock`), `ResumedDig`, umulige ABORT/FINISH. |
| `clicks` | `C/Clicks` | Armsving, klik og angreb pr. tick, angreb uden sving. |
| `keys` | `C/KeyInput` | Taster fra 1.21.2+ (`clientInput`). |
| `ends` | `C/TickEnds` | Slutningen på hvert tick fra 1.21.2+ (`clientTickDone`): bevægelser i ticket, og om noget kom efter den. |
| `spans` | `C/TickSpans` | Hvor mange ticks klienten kørte mellem sine flying-pakker (`SkippedTicks`, `MoveProof`). |
| `uses` | `C/UseTicks` | Flying-pakker for item-brug (1.17+). |
| `order` | `C/ActionOrder` | Pakkeordenen i et tick (`ORDER_*`), handlinger som død eller med åben skærm. |
| `abilities`, `camera`, `fireballHits` | `C/Abilities`, `CameraView`, `FireballHits` | Må flyve; ser gennem anden entity; tickets slag på ildkugler. |
| `world` | `C/EntityUpdates` | Serverens pakker om andre entities → trackerne `entities`, `mobs`, `fireballs`, `boats`, `riding`, `hangings` (malerier og item frames: `C/tracking/Hangings`). |
| `respawns` | `C/RespawnState` | S07 undervejs, og om klienten stadig indlæser verdenen. |
| `attacks` | `C/AttackQueue` | C02 køes og løses ved næste Flying (rotationen fra den), før entities rykkes. Angriberens øje, look og rækkevidde: `Attacker`; tilbageholdte svar: `HeldAnswers`; højreklik med trefpunkt: `HitPointQueue`; grænser ved ankomst: `PickBounds`. |
| `teleports` | `C/TeleportQueue` | S08 og svarene på dem. |
| `answers` | `C/TransactionAnswers` | Transaction-svar set i strømmen. |
| (pr. angreb) | `C/combat/AttackResult` | Dommen til `AttackListener`: geometri, swung, afterEntityAction, pakkeorden. |
| `serverRotations`, `window`, `life`, `removed` | `ServerRotations`, `WindowState`, `LifeState`, `RemovedEntities` | S08-rotationer, åbne vinduer, død/respawn, fjernede spillere og crystals. |
| `listeners` | `C/ContextListeners` | Én `CopyOnWriteArrayList` pr. listener-interface, i registreringsrækkefølge, og én metode pr. hændelse, der kalder dem. |
- Listener-interfaces (i `C/PlayerEvents` og `C/ModernEvents`, skrives `PlayerContext.TickListener`; + `C/combat/AttackListener`): Attack, Tick (`onClientTick`),
  Transaction, KeepAlive, Flag, Motion, ItemUse, Dig, Place, Fish, Window, Health, Death, TeleportAnswer, Vehicle,
  Status, Interact, PacketField, EntityMove.
- `legacyClient()` = 1.7-klient. Pakkeorden-fakta (C0A før C02, C0B senere i ticket, svar kun i starten af en
  frame) står i `docs/reference/client-1.8.9.md`; de er fakta til checks, ikke domme.
- Øvrige kernepakker: `C/sight/` (hvilke blokke klienten så, og hvad de skjuler: `BlockView`, `WallGeometry`, `RayShapes`), `C/blocks/` (hver 1.8-klients egne blokke, `client-blocks`; i pluginnet `P/OwnBlocks`, `P/WorldCopies`: `docs/design/player-blocks.md`), `C/movement/` (motoren bag PredictionA: `MovementPredictor` er tickets trin, `PlayerPhysics` ét input;
  hvilken klasse der gør hvad, og hvor en ændring hører til: `docs/ENGINE.md`; `InputRule`: de input, klienten selv aldrig laver (NoSlow, inventar, sprint, spring, KeepSprint), også
  PredictionA, `docs/checks/input-rules.md`), `C/rating/` (CheatRating, Severity), `C/profile/` (CombatProfile, MarginBoard), `C/punish/`
  (BanRules, Escalation, BanWave), `C/shield/` (Anti-ESP: Pseudonyms, Equipment/MetadataSpoof), `C/history/`,
  `C/alt/`, `C/perf/` (`ParallelDrain`, `Perf`), `C/util/` (`IntObjectMap`, `LongIntMap`, laveste værdi over tid `MinWindow`,
  ringe af de sidste hændelser `RecentTimes`/`RecentFlags`, haler af fordelinger `Chance`, `Angles`, `Stamps`: brug dem
  i stedet for egne).

## Et check
- Placering: `C/check/<familie>/<Familie>Checks.java`, tests i `core/src/test/java/.../check/<familie>/`.
  Reach/Hitbox/Misplace: `C/check/CombatChecks.java` + `HitValidator` (block-hit-trefpunkter: `HitPointQueue` → `InteractListener.onHitPoint` → `C/check/HitPointRules`; BacktrackE: `HeldViewRule`; hvem der melder: `CombatReports`); ét snyd flagger i én familie (`C/check/CombatAttribution`, de andre buffer stille). Dokument: `docs/checks/<familie>.md`.
- Ejeren ser 25 checks (`C/check/Check.java`, `docs/CHECKS.md`): menu, alerts, `violations.log`, config, kommandoer. Hvert
  består af regler, én pr. slags snyd, og en regel af et eller flere tegn = `CheckType` (`C/check/RuleGroups.java`), som
  dømmer hver for sig og beholder deres ID i traces, telemetri, historik og docs. Ejeren ser kun reglen: én kontakt, ét
  tal, ét navn (`Check.label(type)` = `Wall (A)` også for WallC; i `violations.log`: `Wall(A) ... sign=WallC`).
- **Et nyt tegn på snyd, vi allerede har en regel for, lægges ind i den regel** (én linje i `RuleGroups`). En ny regel
  kun til snyd, ingen regel dækker.
- ID = familie + bogstav (`ReachA`, `TimerB`). Et udgivet ID skifter aldrig betydning; ny algoritme = nyt bogstav.
- Skabelon (`C/check/CheckFamily` har config, sink, `SubCheck` pr. regel og `failures/violations/buffer(type)`):
  ```java
  public final class FastBowChecks extends CheckFamily implements PlayerContext.TickListener {
      private final SubCheck check = sub(CheckType.FASTBOW_B);
      public FastBowChecks(Supplier<CheckConfig> config, ViolationSink sink) { super(config, sink, CheckType.FASTBOW_B); }
      public void onClientTick(PlayerContext player, long nanos) {
          ... check.pass() / .fail(player, magnitude, detail) / .failWeighted(...) / .settings().margin
      }
  }
  ```
- Blokklik (Scaffold, Interact): `C/check/ClickFamily` har klikkets øjne, rotationer og stråler; `C/check/LookReturns` finder den
  nøjagtige vej tilbage efter et klik.
- `C/check/SubCheck`: al buffer-logik. Fejl lægger `1 + min(1, magnitude/0.25)` (eller egen vægt) til, cap
  `2*threshold`, pass trækker `decay` fra (pr. hændelse, ikke tid), bekræftet ved `buffer >= threshold`. Ingen egen
  buffer-kode i checks. `C/check/CheckSettings` = immutable værdier for ét check.
- Registrering:
  1. Konstant i `C/check/CheckType.java` med alt om reglen: `FAMILIE_X("Familie", "X", "alert-tekst", "menutekst",
     Rule.of(threshold, decay, margin))`.
  2. Et nyt check kun alarmerer og logger; `.mitigates()` (hvad det gør: `Mitigation`, `.setsBack()`,
     `.cancelsItself()`), `.bans()`, `.exact()`/`.statistical()` (point mod ban), `.validated()`/`.proof()`,
     `.clearAt(...)`, `.lagSensitive()` giver det mere (`C/check/Rule.java`, også standarder flere regler deler).
  3. `host.add(new XChecks(...))` i `C/check/CheckSet` (`native18`: 1.8 og 1.7, `via`: 1.9+; også belastningstesten bruger den), på en moderne server i `C/check/ModernCheckSet` (`ModernGates`: hvilke en klient kan dømmes af; det, der kræver pluginnet, i `P/CheckRegistry.attachModern`); kobles på
     alle listener-lister, klassen implementerer, i kaldsrækkefølge.
  4. Et tegn på kendt snyd: ind i sin regels linje i `C/check/RuleGroups.java`. Ny familie: med i præcis ét `Check` (et enkelt ID der vinder over sin families; `CheckTest` kræver det) + rækken i
     `docs/CHECKS.md`. Flise i `P/menu/Category`.
  5. Linje i `platform-spigot18/src/main/resources/flags.properties`: navn og sætning til chatten i helt almindelige ord
     (`FlagTextsTest` kræver den). Tal i chatten: `P/FlagNumber`, der læser reglens `detail`.
  6. `docs/checks/<familie>.md` (målte resultater, kendte falske positiver, kørte legit-traces med ping/jitter/loss)
     + `STATUS.md`.
- Nye checks: kun flag/log (alert + `violations.log`), ingen kick/ban. `punishment` er ikke aktiv.

## Config
- `platform-spigot18/src/main/resources/config.yml`: `checks: {}` + sektioner (client, alerts, rating, mitigation,
  anti-esp, drain-threads, history, alts, punishment, migrations, ...).
- `config.yml` gemmer kun serverejerens afvigelser (`P/CheckFileValues`: `checks.<Check>.<key>` for hele checket,
  `checks.<Check>.rules.<regel>.<key>` for én regel; gamle `checks.<id>` flyttes ved start); standarder står kun i koden. `C/check/CheckConfig` er immutable og udskiftes samlet ved reload.
- Skift af en standard: gammel værdi i `ConfigMigrations.RETIRED_DEFAULTS`. Presets: `P/menu/Preset`, `C/check/ClaudeConfig`.
- Strenghed: margins så tæt på vanilla, som corpus tillader (0 legit-fejl); løsn kun ved legit-traces med FP.

## CI og levering
- Kør lokalt kun relevante tests (`./gradlew :core:test --tests '*TimerChecks*'`); CI (`build.yml`) kører resten på PR'en.
- JMH, 1.9+-/moderne live-test (`daily.yml`) og red team (Cryon-data) kører én gang i døgnet; start dem på din branch,
  når ændringen rører dem (`AGENTS.md`, "Daily checks").
- Nye flag eller tabte detektioner i `SimulatorTest` er en fejl, til det modsatte er vist. Bevidst ændring:
  `./gradlew :replay:test --tests '*SimulatorTest*' -Dsimulator.update=true`, og commit baselinen.
- Trace af en fejl: først `./gradlew :replay:traceSummary -Dsummary=<fil|mappe> [-Dsummary.check=ReachA]`.
- Hver ændring: egen branch fra opdateret `main`, egen PR på engelsk; merges selv, når buildet er grønt.
- Installationsvejledninger (dansk): `/mnt/project-files/builds/<emne>/INSTALLATION.md`, med den præcise fil.

## Regler
- Performance: ingen allokering pr. tick/pakke i hot paths, bounded buffere, billig matematik, aldrig blokering af
  main- eller netty-tråd.
- 1.8.8-stien forbliver bit-identisk og lige så hurtig, når moderne servere ændres.
- Kopieret kode fra GPL-kompatible anticheats (fx Grim) er ok som base: kun den oprindelige copyright-linje i filen,
  al kredit og forklaring i `CREDITS.md`.
