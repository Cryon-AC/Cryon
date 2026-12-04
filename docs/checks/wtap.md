# WTap / NoStop

Sprint-reset-moduler (WTap, SprintReset, NoStop) nulstiller sprinten efter hvert slag, så næste slag giver ekstra
knockback. En 1.8-server giver kun sprint-bonussen på det første slag efter `START_SPRINTING` (slaget slukker serverens
sprint-flag), så spillere slipper W og trykker igen. Fire checks dækker det:

| Check | Fanger | Regel |
|---|---|---|
| BadPacketsF | NoStop der sender STOP+START på én gang | To sprint- (eller to sneak-) pakker i samme tick. `onUpdateWalkingPlayer` sammenligner `isSprinting()` med sidst sendte tilstand én gang pr. tick og sender højst én. Eksakt. |
| SpeedC | NoStop der sender STOP og beholder sprintfarten | Et tick, klienten meldte "ikke sprint", bevægede sig med mere input end gang. Se `speed.md`. |
| WTapB | NoStop der holder sprint på og sender START igen efter slag | Samme sprint-pakke to gange i træk (START efter START). Eksakt. |
| WTapA | WTap-moduler der faktisk stopper i ét tick | 6 af de sidste 10 resets efter et sprint-slag stoppede højst 1 tick efter slaget og startede igen tick'et efter. |

## SpeedC: detaljer

`EntityPlayerSP.onLivingUpdate` sætter sprint-tilstanden (og dermed speed-attributten) før bevægelsen, og
`onUpdateWalkingPlayer` melder den efter. På jorden er tickets egne sprint-pakker altså den tilstand, bevægelsen brugte:
input højst `0.1 x (1 + 0.2 x Speed) x 0.16277136 / 0.546^3` i stedet for sprintens `0.13 x ...`. I luften er input
`jumpMovementFactor`, som `EntityPlayer.onLivingUpdate` sætter *efter* bevægelsen: der gælder forrige ticks tilstand
(første version uden det fejlede 1 tick efter hvert STOP i luften på legit-traces; rettet). Sprint-hop-boost tillades
ikke i et ikke-sprint-tick. Samme model, kollisionsregler og undtagelser som SpeedA; dømmes først, når en sprint-pakke
har vist tilstanden (ikke ved trace-start midt i en session).

## WTapB: detaljer (NoStop)

`EntityPlayerSP.onUpdateWalkingPlayer` sender `START_SPRINTING` kun når `isSprinting() != serverSprintState` og sætter
derefter `serverSprintState`; det samme for STOP. Én player-entity skifter altså altid START, STOP, START. Slaget
(`attackTargetEntityWithCurrentItem`) slukker serverens sprint; en NoStop-klient holder sin egen sprint på og sender
START igen (efter slaget, før næste), så serveren giver sprint-knockback på hvert slag uden at der kommer en STOP, som
WTapA, BadPacketsF eller SpeedC kan se. Hver gentagen sprint-pakke fejler (+1, tærskel 2,5: tredje bekræftes); en
skiftende trækker 0,05 fra.

En ny entity (`S01` join, `S07` respawn/dimension, proxy-serverskift) starter med `serverSprintState = false`, og
pakker fra den gamle kan stadig være på vej. Derfor glemmes sidste pakke, indtil klienten har svaret en transaction
skrevet efter join/respawn; den første kendte pakke derefter dømmes ikke. Sprint-pakker sendes ikke mens man rider,
men `serverSprintState` består, så rækkefølgen holder. Kun native 1.8-klienter (som WTapA).

Målt 2026-11-28 (`SprintRepeatStatsTest`, `-Dsprintrepeat=<mappe>`): 146 project-traces + 120 corpus-traces, 23.963
sprint-pakker, **0 gentagne** (heller ikke omkring de 2 respawns). Ingen NoStop-trace endnu.

## WTapA: detaljer

Klient-ticks tælles fra tick-afsluttende flying-pakker, så ping og jitter flytter dem ikke. Et reset = STOP efter
mindst ét slag mens klienten sprintede, så START. *Hurtigt* = STOP højst 1 tick efter første sprint-slag og START tick'et
efter STOP. Når 6+ (7+ før 2026-12-04) af de sidste 10 resets er hurtige, fejler hvert nyt hurtigt reset (+1); et langsomt trækker 1 fra;
tærskel 2,5.

Blockhit dømmes ikke (fra 2026-11-29): kommer der en `C08` (item-brug, fx sværdblokering) efter sprint-slaget og før
START, er resettet blokeringens. `EntityPlayerSP.onLivingUpdate` ganger input med 0,2, mens et item bruges, så sprinten
stopper i blokerings-tick'et, og START kommer, når blokeringen slippes. Det er hurtigt og regelmæssigt hos enhver
blockhitter (Vape BlockHit 100 % gav mange WTapA-flag i test-replay 24/25), men det er ikke et W-tap. Resettet tælles
hverken som hurtigt eller langsomt. En vanilla-klient kan ikke slå, mens den blokerer, så blokeringen kommer altid efter
slaget.

## Målt (2026-11-17, alle 136 project-traces + corpus)

| Trace | Hurtige af 10 (maks) | WTapA | SpeedC | BadPacketsF |
|---|---|---|---|---|
| Legit (pvp-a/b, player-*, highping, vel-legit, noslow-legit, keepsprint-slinky-trace6) | ≤ 4 | 0 | 0 | 0 |
| Cheat-traces spillet af mennesker (backtrack/fakelag/reach, Drip/Vape) | ≤ 5 | 0 | 0 | 0 |
| Vape KeepSprint, Reset sprint ON (retain 0.6 / 0.65-live2 / 0.7 / 0.8) | 9-10 | 9/7, 14/10, 10/6, 17/14 (fra 2026-11-29: 14/12, 14/10, 10/6, 19/17) | 0 | 0 |
| Vape KeepSprint retain 0.65 / 1.0 | 7 / 5 | 1/0, 0 | 0 | 0 |
| Velocity-cheat-traces test3, test8.1 (alfa/Charli) | - | 0 | 2/1 hver | 0 |

Ingen legit-trace har to sprint-pakker i ét tick. SpeedC: simulator (`SpeedChecksTest`) 160 legit-runs med tilfældig
sprint, sneak, hop, sprint-slag og Speed-effekter: 0 fejl; NoStop-klient bekræftes (28/24 og 26/21 på 60 s).

## Kendte huller og falske positiver

- WTap med tilfældig forsinkelse (2-4 ticks) eller pauser ligner en hurtig menneskelig W-tapper og fanges ikke.
- En legit spiller, der W-tapper 1 tick lige efter 6 af 10 slag, ville flagge; højeste målte legit er 4 af 10, mennesker
  med andre cheats 5 af 10.

**Strammet 2026-12-04 (7 -> 6 af 10).** 0 nye flag på nogen trace. Vape Reset sprint første bekræftelse: retain 0.7
44,6 -> 28,2 s, 0.65-live2 29,3 -> 11,7 s, 0.6 17,0 -> 16,0 s, 0.8 12,4 -> 11,9 s.
- Et WTap-modul, der også blokerer efter hvert slag, dømmes ikke af WTapA; blokeringen giver selv sprint-resettet.
- SpeedC: ingen kendte. Plugins der hæver walk-speed er ikke kendt af modellen (som SpeedA).
- WTapB: ingen kendte falske positiver. En NoStop, der i stedet sender STOP+START i samme tick, fanges af BadPacketsF;
  en der kun holder sprint lokalt uden at sende START giver ingen ekstra knockback (serverens sprint er slukket).
- Kun alerts (ban-vl 0); SpeedC, WTapA og WTapB har `mitigate: false`.
