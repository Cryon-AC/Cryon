# Sprint (SprintA, SprintB)

| Check | Fanger | Hvordan |
|---|---|---|
| SprintA | OmniSprint (sprint sidelæns/baglæns), sprint med 6 eller mindre i mad | Fysikmotoren (PredictionA) og sult bekræftet via transaktioner |
| SprintB | Sprint, der fortsætter efter et væg-stød, og sprint-start med Blindness | Fysikmotoren beviser væg-stødet; Blindness bekræftet via transaktioner |

## Regel (1.8.9 `EntityPlayerSP.onLivingUpdate`)
Før bevægelsen i hvert tick stopper klienten sprinten, hvis `moveForward < 0.8` (ingen fremad-tast, eller sniger/bruger
et item), hvis den kolliderede vandret, eller hvis maden er 6 eller mindre (og den ikke må flyve). Stoppet (`C0B STOP`)
sendes i samme tick før flying-pakken. Et tick, klienten meldte "sprinter", havde altså fremad-tasten nede og over 6 i
mad.

**OmniSprint:** PredictionA prøvede sprintfart med alle taster, så sprint sidelæns/baglæns passerede. Nu: i et strengt
tick (tilstand kendt, tolerance 1E-5), der sprinter og ikke sniger, og hvor den valgte input ikke har fremad-tasten,
køres samme tick igen med kun fremad-taster (fremad, fremad+venstre, fremad+højre) og alle andre input (hop, item,
sprint-slag, velocity, Fast Math). Ender ingen inden for tolerancen, fejler SprintA. Ticks, hvor serverens S20 kan have
skiftet sprint-modifieren (`speedEither`), dømmes ikke.

**Sult:** serverens `S06` er bundet til transaktionen skrevet efter den. Når klienten har svaret på den, har den maden
(klienten sænker selv maden ved exhaustion, men hæver den aldrig, så den har højst serverens tal). Sprint i et tick
med bekræftet mad ≤ 6 fejler, men kun når intet `S06` med mere mad (spisning) er undervejs. Ved respawn/join starter
den nye spiller med 20, så intet dømmes før dens eget `S06` er behandlet. Undtaget: må flyve (`S39`), creative,
riding, død.

En fejl lægger 1 til, et bestået sprint-tick trækker 0,02 fra; bekræftet ved 3. Kun alerts (ban-vl 0, ingen mitigation).

## SprintB (2026-11-22)
Samme metode (`EntityPlayerSP.onLivingUpdate`), to regler mere:

**Væg:** stop-testen bruger `isCollidedHorizontally` fra sidste tick og kommer efter start-reglerne, så et tick lige
efter en bevægelse, en væg klippede, er aldrig "sprinter". Cheats med Sprint/"keep sprint on collide" og mange
OmniSprint-moduler bliver ved. Fysikmotoren gemmer, hvor meget af den ønskede vandrette bevægelse væggen tog
(`PlayerPhysics.clipH`). Et tick tæller kun som væg-stød, når det var strengt (tolerance 1E-5), landede præcist,
ingen anden input endte samme sted (`spread` 0), intet var usikkert, og **ingen input, der ikke ramte en væg, ender
inden for tolerancen** (at trykke ind i en væg og gå langs den kan ende samme sted). Klip under 1E-6 dømmes ikke. Næste
tick fejler, hvis det meldes sprintende og også er præcist. Et `S1C`-ekko kan ikke snyde reglen: ekkoet sætter
sprint før næste stop-test, som så stopper igen.

**Blindness:** start-reglerne kræver ingen Blindness. `S1D`/`S1E` for effekt 15 er bundet til transaktionen efter
dem; et `START` (falsk→sand), mens Blindness er bekræftet og ingen ændring er undervejs, fejler. En sprint, der kørte
før blindheden, må fortsætte. Efter et `STOP` kan serverens egen metadata (`S1C`) sende den gamle sprint-tilstand
tilbage og sætte klientens flag uden start-reglerne, så et `START` dømmes først, når klienten har svaret på en
transaktion skrevet efter stoppet. Respawn/join nulstiller (ny spiller uden effekter), også når `S1D`/`S06` kommer før
første tick.

Samme buffer som SprintA (fejl +1, bestået sprint-tick -0,02, bekræftet ved 3), alerts, ban-vl 0.

**Modelrettelser fundet undervejs** (simulatorens legit-klient stopper nu sprint ved vægge, hvilket gav nye baner):
- Et præcist tick, motoren missede, får nu cobweb-flaget fra klientens rigtige position (`PlayerPhysics.webAt`), ikke
  fra den forudsagte (kunne give en forkert hop-højde lige ved et spindelvæv).
- Et snigende tick på jorden, motoren missede, kan være holdt ved en kant, som den korrigerede bevægelse ikke rammer:
  bevægelsen bag er ukendt, så tilstanden regnes som kant-holdt (ikke strengt, slack 0,15).
- Ingen af dem ændrer et eneste tal på de 255 traces.

## Målt
- SprintB, simulator: en klient, der sprinter ind i vægge, fanges i 256 af 396 sprint-ticks lige efter et væg-stød
  (resten er ticks, hvor væg-stødet ikke var bevist). Legit-klienten (stopper ved vægge): 0 af 73.145 strenge ticks
  over 40 seeds. `SprintBlindTest`: start med Blindness fejler, effekt/fjernelse undervejs 0, sprint fra før 0,
  start lige efter stop (ekko) 0, respawn 0.
- SprintB på alle 255 traces (55 legit, 77 cheat): 0 fejl. Ingen af dem har en væg-sprint-cheat.
- Simulator (`MovementPredictorTest`): OmniSprint 3.182 af 3.239 strenge sidelæns/baglæns sprint-ticks fanget
  (PredictionA fangede 0). Legit-klienten: 0 af 73.093 strenge ticks over 40 seeds.
- `SprintHungerTest`: sprint over 6 mad 0, sprint efter behandlet sult fejler, ubehandlet sult og mad undervejs 0,
  respawn 0.
- Alle traces (corpus + 145 project-traces, inkl. 27 legit og alle KeepSprint/WTap/velocity-traces): 0 fejl. Ingen
  af dem har OmniSprint, og kun traces fra 2026-11-19 har `S06`.

## Kendte falske positiver
Ingen kendt. Mulige: blokke, fysikmotoren ikke kender endnu (så er tickket usikkert og dømmes ikke), og en server-
plugin, der sætter maden uden `S06`. Mangler live-test og en OmniSprint/Sprint-trace (Vape Sprint "Omni", Raven
Sprint "All directions", sult-bypass). SprintB: en server, der fjerner Blindness uden `S1E`
(fx et plugin der sender pakker selv), og et klip ved afrundingsgrænsen (dømmes ikke under 1E-6). Mangler en trace
med Sprint-modul, der holder sprint mod vægge (fx Vape Sprint med "Keep sprint", Raven "Ignore collisions").
