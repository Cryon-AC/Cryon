# Tower

## TowerA: op under sig selv hurtigere end et hop

**Regel.** En tower-placering er et klik på toppen af blok `(x, y, z)`, mens spillerens boks (sidst sendte position,
som klientens `canBlockBePlaced` ser den) overlapper søjlen, og fødderne er på eller over `y + 2` (toppen af den nye
blok). En kæde er placeringer i samme søjle, hver ét lag over den forrige. Spilleren skal være over hver ny blok, så
kæden stiger kun så hurtigt som et 1.8.9-hop:

```
fødder pr. lufttick: 0.42, 0.7532, 1.0013, 1.1661, 1.2492, 1.2522, 1.1767, 1.0247, lander på 1.0
```

Klikket i tick `t` bruger positionen fra tick `t-1`, så et lag kan sættes fra 3. luftticks klik til landings-tickets
klik, og næste hop starter tick'et efter landing: ét lag pr. hop, mindst 4 ticks mellem to placeringer og 8 mere for
hvert yderligere lag. Kæden fejler, når dens sidste 2, 3 eller 4 placeringer tog færre ticks (eksakt, `margin` ticks
trækkes fra kravet). Jump Boost I topper under 2 blokke med en længere bue, så grænsen holder; Jump Boost II+ dømmes
ikke. Klatring og svømning stiger kun langsommere. Ticks tælles, ikke tid: lag betyder intet.

**Højere end tårnet.** Et hop fra toppen af blokken under den nye løfter fødderne højst 0,2522 over den nye bloks top
(Jump Boost I: toppen af dens bue). Er spilleren højere ved kædens første klik, kom den fra en højere blok (en trappe,
den bygger op ad), ikke fra tårnet. Så kræves kun resten af stigningen (`lag - overskud`), så hurtigt et hop fra
start giver (0,42 / 0,7532 / 1,0013 / ... pr. tick, +8 ticks pr. blok ud over én bue); er resten 0, dømmes kæden ikke.

**Hvorfor.** PredictionA dømmer ikke ticks, mens en blok klienten selv satte ikke er bekræftet af serveren. Ved et
hurtigt tower er det hvert tick. TowerA lukker det hul.

**Ikke dømt (kæden starter forfra):** teleport, server-velocity/eksplosion indtil 40 ticks efter klienten fik den,
en stigning over et hop i ét tick (slime-bounce), riding, creative/spectator, flyvning tilladt (S39), Jump Boost II+.

**Buffer.** En fejl vejer 2, tærskel 3,5: andet for hurtige lag bekræftes. Ban-vl 0.

**Falske positiver.** Rettet 2026-11-29: sprint-bridging op ad en trappe på mc-test (`alfa`, ping 24-87 ms, ustabil
net): hoppet fra trinnet, klik på toppen af blokken under næste trin i 2. lufttick og på det nye trin i 3. 11 flag
("1 block in 1 ticks"); fødderne var allerede 0,75-1,42 over den første nye blok. Begge replays er nu tests
(`TowerTraceTest`, 0 fejl). Simuleret legit-tower med rigtige hop-buer (tidligst og senest mulige klik) 0 fejl
over 30 lag; tower-modul (hop igen i luften hver 3. tick) fanges. Ingen af de 257 traces tower'er, så der mangler
legit-traces (hurtigst mulige manuelle tower, også med Jump Boost I) og Tower-cheat-traces.

## Scaffold i øvrigt

ScaffoldA-C (`scaffold.md`) dømmer hvert blokklik geometrisk (side bag øjet, ingen stråle rammer, rækkevidde) og
FastPlaceA-C klik-takten. Fra 2026-12-08 dømmer ScaffoldD silent rotationer (sving til blokken kun i klik-tickets
look og straks tilbage) og ScaffoldE beregnet sigte (samme 1/16-punkt på hver ny blok, også i et tower, hvor øjet
står forskelligt i hop-buen). Begge gælder tower-klik. Der mangler stadig Scaffold/Tower-traces til at måle dem.
