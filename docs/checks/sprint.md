# Sprint (SprintA)

| Check | Fanger | Hvordan |
|---|---|---|
| SprintA | OmniSprint (sprint sidelæns/baglæns), sprint med 6 eller mindre i mad | Fysikmotoren (PredictionA) og sult bekræftet via transaktioner |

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

## Målt
- Simulator (`MovementPredictorTest`): OmniSprint 3.182 af 3.239 strenge sidelæns/baglæns sprint-ticks fanget
  (PredictionA fangede 0). Legit-klienten: 0 af 73.093 strenge ticks over 40 seeds.
- `SprintHungerTest`: sprint over 6 mad 0, sprint efter behandlet sult fejler, ubehandlet sult og mad undervejs 0,
  respawn 0.
- Alle traces (corpus + 145 project-traces, inkl. 27 legit og alle KeepSprint/WTap/velocity-traces): 0 fejl. Ingen
  af dem har OmniSprint, og kun traces fra 2026-11-19 har `S06`.

## Kendte falske positiver
Ingen kendt. Mulige: blokke, fysikmotoren ikke kender endnu (så er tickket usikkert og dømmes ikke), og en server-
plugin, der sætter maden uden `S06`. Mangler live-test og en OmniSprint/Sprint-trace (Vape Sprint "Omni", Raven
Sprint "All directions", sult-bypass).
