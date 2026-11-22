# ChestStealer

## ChestStealerA: første klik efter kisten åbnede

**Regel.** Platformen skriver en transaktion lige efter `S2D OpenWindow`. Klienten håndterer vinduet og svarer på
transaktionen i samme frame og læser musen i `runTick` bagefter (som AutoFishA). Første klik (`C0E`) i vinduet højst
1 klient-tick og højst 110 ms efter svaret fejler: et menneske skal se vinduet og flytte musen til et felt (150 ms+).

**Buffer.** Et hurtigt første klik lægger 1 til, et langsommere trækker 1 fra. Tærskel 2,5: tredje hurtige vindue i
træk bekræftes. Ét enkelt hurtigt klik kan være et klik trykket lige før vinduet kom frem (LWJGL gemmer det).

**Kun container-blokke.** Kun et vindue, serveren åbner højst 1 s efter et blokklik (`C08` med side: kiste, ovn, hopper ...), dømmes. Plugin-menuer fra NPC'er (`C02` interact), kommandoer eller items i luften har intet blokklik og åbner straks, så et hurtigt første klik dér er intet bevis (falsk flag på en NPC-menu, the owner 2026-11-22).

**Ikke dømt:** klik før klienten beviseligt håndterede vinduet (svaret kom en frame senere), egen inventory (vindue 0), vinduer uden blokklik lige før.

**Kendt rest:** en plugin-menu åbnet ved højreklik på en blok (fx et skilt) dømmes stadig.

## ChestStealerB: shift-klik-burst

**Regel.** 4 eller flere shift-klik (`mode 1`) på forskellige felter i ét klient-tick. En hånd flytter musen mellem
felterne; butterfly-klik giver højst to tryk i et tick (legit-trace: maks 2 forskellige felter). Den eneste vanilla-burst
er shift + dobbeltklik (`GuiContainer.mouseReleased`: alle felter med samme item i samme inventory, i én frame, når andet
tryk slippes). To shift-klik på samme felt inden for 6 ticks undskylder derfor næste burst (én gang). `margin` lægger
felter til de 4.

**Buffer.** En fejl vejer 2, tærskel 3,5: anden burst bekræftes.

## Falske positiver og traces

Ingen kendte. Ingen af de 257 traces har en kiste åbnet (ingen `S2D`), så ChestStealerA er kun unit-testet
(`ChestStealerChecksTest`: reaktioner 3-6 ticks, dobbeltklik-burst, butterfly). ChestStealerB: 0 fejl på 135 klik i
egen inventory i traces. Kun alerts (ban-vl 0).

**Mangler:** legit-trace af hurtig kiste-tømning (shift-klik så hurtigt som muligt, også shift-dobbeltklik) og
ChestStealer-traces (Vape/Drip/Slinky, delay 0 og fx 50-100 ms).

**Kendte huller.** En ChestStealer med 150 ms+ start-forsinkelse og ét klik pr. tick eller langsommere fanges ikke.
