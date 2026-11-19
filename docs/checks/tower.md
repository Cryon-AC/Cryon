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

**Hvorfor.** PredictionA dømmer ikke ticks, mens en blok klienten selv satte ikke er bekræftet af serveren. Ved et
hurtigt tower er det hvert tick. TowerA lukker det hul.

**Ikke dømt (kæden starter forfra):** teleport, server-velocity/eksplosion indtil 40 ticks efter klienten fik den,
en stigning over et hop i ét tick (slime-bounce), riding, creative/spectator, flyvning tilladt (S39), Jump Boost II+.

**Buffer.** En fejl vejer 2, tærskel 3,5: andet for hurtige lag bekræftes. Ban-vl 0.

**Falske positiver.** Ingen kendte. Simuleret legit-tower med rigtige hop-buer (tidligst og senest mulige klik) 0 fejl
over 30 lag; tower-modul (hop igen i luften hver 3. tick) fanges. Ingen af de 257 traces tower'er, så der mangler
legit-traces (hurtigst mulige manuelle tower, også med Jump Boost I) og Tower-cheat-traces.

## Scaffold i øvrigt

ScaffoldA-C (`scaffold.md`) dømmer hvert blokklik geometrisk (side bag øjet, ingen stråle rammer, rækkevidde) og
FastPlaceA-C klik-takten. En Scaffold med korrekte (silent) rotationer pr. klik passerer dem; der mangler
Scaffold-traces for at måle rotationsmønstre, før et nyt check kan være strengt uden falske flag.
