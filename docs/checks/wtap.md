# WTap / NoStop

Sprint-reset-moduler (WTap, SprintReset, NoStop) nulstiller sprinten efter hvert slag, så næste slag giver ekstra
knockback. En 1.8-server giver kun sprint-bonussen på det første slag efter `START_SPRINTING` (slaget slukker serverens
sprint-flag), så spillere slipper W og trykker igen. Tre checks dækker det:

| Check | Fanger | Regel |
|---|---|---|
| BadPacketsF | NoStop der sender STOP+START på én gang | To sprint- (eller to sneak-) pakker i samme tick. `onUpdateWalkingPlayer` sammenligner `isSprinting()` med sidst sendte tilstand én gang pr. tick og sender højst én. Eksakt. |
| SpeedC | NoStop der sender STOP og beholder sprintfarten | Et tick, klienten meldte "ikke sprint", bevægede sig med mere input end gang. Se `speed.md`. |
| WTapA | WTap-moduler der faktisk stopper i ét tick | 7 af de sidste 10 resets efter et sprint-slag stoppede højst 1 tick efter slaget og startede igen tick'et efter. |

## SpeedC: detaljer

`EntityPlayerSP.onLivingUpdate` sætter sprint-tilstanden (og dermed speed-attributten) før bevægelsen, og
`onUpdateWalkingPlayer` melder den efter. På jorden er tickets egne sprint-pakker altså den tilstand, bevægelsen brugte:
input højst `0.1 x (1 + 0.2 x Speed) x 0.16277136 / 0.546^3` i stedet for sprintens `0.13 x ...`. I luften er input
`jumpMovementFactor`, som `EntityPlayer.onLivingUpdate` sætter *efter* bevægelsen: der gælder forrige ticks tilstand
(første version uden det fejlede 1 tick efter hvert STOP i luften på legit-traces; rettet). Sprint-hop-boost tillades
ikke i et ikke-sprint-tick. Samme model, kollisionsregler og undtagelser som SpeedA; dømmes først, når en sprint-pakke
har vist tilstanden (ikke ved trace-start midt i en session).

## WTapA: detaljer

Klient-ticks tælles fra tick-afsluttende flying-pakker, så ping og jitter flytter dem ikke. Et reset = STOP efter
mindst ét slag mens klienten sprintede, så START. *Hurtigt* = STOP højst 1 tick efter første sprint-slag og START tick'et
efter STOP. Når 7+ af de sidste 10 resets er hurtige, fejler hvert nyt hurtigt reset (+1); et langsomt trækker 1 fra;
tærskel 2,5.

## Målt (2026-11-17, alle 136 project-traces + corpus)

| Trace | Hurtige af 10 (maks) | WTapA | SpeedC | BadPacketsF |
|---|---|---|---|---|
| Legit (pvp-a/b, player-*, highping, vel-legit, noslow-legit, keepsprint-slinky-trace6) | ≤ 4 | 0 | 0 | 0 |
| Cheat-traces spillet af mennesker (backtrack/fakelag/reach, Drip/Vape) | ≤ 5 | 0 | 0 | 0 |
| Vape KeepSprint, Reset sprint ON (retain 0.6 / 0.65-live2 / 0.7 / 0.8) | 9-10 | 9/7, 14/10, 10/6, 17/14 | 0 | 0 |
| Vape KeepSprint retain 0.65 / 1.0 | 7 / 5 | 1/0, 0 | 0 | 0 |
| Velocity-cheat-traces test3, test8.1 (alfa/Charli) | - | 0 | 2/1 hver | 0 |

Ingen legit-trace har to sprint-pakker i ét tick. SpeedC: simulator (`SpeedChecksTest`) 160 legit-runs med tilfældig
sprint, sneak, hop, sprint-slag og Speed-effekter: 0 fejl; NoStop-klient bekræftes (28/24 og 26/21 på 60 s).

## Kendte huller og falske positiver

- WTap med tilfældig forsinkelse (2-4 ticks) eller pauser ligner en hurtig menneskelig W-tapper og fanges ikke.
- En legit spiller, der W-tapper 1 tick lige efter 7 af 10 slag, ville flagge; højeste målte legit er 5 af 10.
- SpeedC: ingen kendte. Plugins der hæver walk-speed er ikke kendt af modellen (som SpeedA).
- Kun alerts (ban-vl 0); SpeedC og WTapA har `mitigate: false`.
