# AutoFish

## AutoFishA: reaktion på et bid

**Regel.** I 1.8 spiller krogen lyden `random.splash` i det tick, fisken bider (`EntityFishHook.onUpdate`), og biddet
kan derefter fanges i 10-30 server-ticks. Platformen genkender den lyd ved spillerens egen krog (position inden for 1,5
blok af krogen fra `PlayerFishEvent` FISHING) og skriver `serverFishBite` (trace-record 49) plus en transaktion lige
efter. Klienten hører biddet, når den svarer på den transaktion. Musen læses i `runTick`, som sender `C08` (brug item)
før tickets flying-pakke, så antallet af klient-ticks fra svaret til `C08` er reaktionstiden: 0 = næste tick, 1 = tick
derefter.

Et menneske reagerer på en lyd på 150 ms eller mere (plus lydkortets forsinkelse). At hive stangen ind højst 1 tick efter svaret,
og hvor tick-pakken også kom højst 110 ms efter svaret, er en bot, der læser lydpakken eller krogens bevægelse.

**Buffer.** Hver hurtig indhivning lægger 1 til, hver langsommere trækker `decay` (1,0) fra. Tærskel 2,5: den tredje
hurtige i træk bliver bekræftet.

**Ikke dømt:** indhivning før klienten svarede (klikket før biddet blev hørt), slot-skift (krogen forsvinder), et andet item
i brug (sværd, bue, mad), og bid der ikke hales ind inden 40 ticks.

**Kendte huller.** AutoFish med tilfældig forsinkelse på 150 ms+ ligner et menneske og fanges ikke. En klient, der
fryser lige efter biddet, kører flere ticks på én gang; tidskravet (≤ 110 ms) holder den ude.

**Falske positiver.** Ingen kendte. Ingen traces med fiskeri endnu, så checket er kun simuleret
(`AutoFishChecksTest`): menneskelige reaktioner 3-8 ticks, frysninger, slot-skift og klik før biddet passerer. 0 fejl på
alle corpus- og project-traces (ingen af dem har bid). Kun alerts (ban-vl 0), indtil der findes legit- og
cheat-traces med fiskeri.

**Trace-tip.** `/ac trace <spiller>` under fiskeri med og uden AutoFish giver de traces, der kan stramme eller
validere grænsen.

## AutoFishB: lokkemad (et lydløst falsk bid)

**Regel.** 2-5 s efter et kast (højst hvert 20-40 s, tilfældigt), når krogen ligger stille i vand og spilleren holder
stangen, skriver serveren kun til den spiller et bid, som intet menneske kan opfatte:

- `S29 random.splash` ved krogen med **volumen 0**. 1.8.9's `SoundManager.playSound` springer en lyd med normaliseret
  volumen 0 over ("Skipped playing sound ..., volume was zero"), så intet høres. En AutoFish, der lytter på
  splash-pakken, ser den som et bid.
- `S12` for krogen med fart **(0; -1/8000; 0)**, det mindste trin pakken kan bære. Det flytter krogen under en tiendedel
  af en pixel. En AutoFish, der kigger på krogens bevægelse (fx "vandret fart 0 og lodret fart ikke 0"), ser et bid.

Bagefter en transaktion: når klienten svarer på den, har den behandlet lokkemaddet. Hives stangen ind (`C08` med
stangen) højst 10 klient-ticks efter, fejler det (+1). Lader den det ligge i 10 ticks, trækkes `decay` (1,0) fra.
Tærskel 2,5: tre taget i træk bekræftes.

**Hvorfor det er sikkert for legit.** Et menneske hiver ind på grund af noget, det ser eller hører. Lokkemaddet ses og
høres ikke, så et menneske kan kun ramme vinduet ved et tilfælde (fx et utålmodigt genkast). Med et genkast hvert
~30 s er chancen ~1-2 % pr. lokkemad, og tre i træk uden et ubesvaret imellem er ~1 ud af 100.000+. Ingen lokkemad
sendes, mens et ægte bid venter, og et ægte bid efter lokkemaddet annullerer det (indhivningen kan svare på det ægte).
Spilleren mister intet: en indhivning uden bid giver bare ingen fisk.

**Ikke dømt:** indhivning før klienten svarede på transaktionen, slot-skift, et andet item i brug og et ægte bid inden
indhivningen. Kun native 1.8-klienter (som AutoFishA).

**Kendte huller.** En AutoFish, der kræver lydstyrke over 0 eller en tydelig dyk-bevægelse (fx lodret fart under
-0,02), bider ikke på maddet; AutoFishA kan stadig tage den på reaktionstiden. En fiske-"notifier"-mod, der reagerer på
splash-pakken og selv viser et bid, bider også, og spilleren klikker på det: det er en hjælpe-mod, ikke vanilla.

**Falske positiver.** Ingen kendte; kun simuleret (`AutoFishChecksTest`). Ingen trace indeholder et lokkemad, så corpus
kan ikke måle det. Slået fra som standard (som KillAuraK), alerts og ban-vl 0.

**Live-test.** `/ac menu` → AutoFish → AutoFishB til, fisk med og uden AutoFish. `/ac info <spiller>` viser
`AutoFishB N baits sent, N judged, N taken`.

**Staff-test.** `/ac probe <spiller> autofish` sender ét lokkemad med det samme (når krogen ligger stille i vand) eller
2-5 s efter spillerens næste kast (venter 120 s), også når AutoFishB er slået fra. Resultatet kommer i chatten: TAGET
(med reaktionen i ticks), IKKE taget eller ugyldigt (ægte bid, slot-skift o.l.). Højst én pr. spiller hvert 15. sekund.
Et tvunget lokkemad giver kun et flag, hvis AutoFishB er slået til.

**Hvilket signal bruger AutoFish?** Lukkede klienter (Vape, Drip, Slinky) kan ikke læses; derfor sender lokkemaddet
begge signaler. De åbne 1.8-baser (Wurst-stil, LiquidBounce legacy) tjekker krogens fart: vandret præcis 0 og lodret
ikke 0, som 1/8000-nudget rammer. Forge-AutoFish-mods lytter typisk på `random.splash`. En klient med en tærskel på
krogens lodrette fart (fx under -0,02) bider ikke; det må en live-test med `/ac probe` vise.

**Varianter (fra 2026-11-24).** Vape V4's AutoFish bed ikke på det første lokkemad (lyd med volumen 0 + 1/8000-ryk).
Det automatiske lokkemad (`silent`) sender nu også et dyk (fart -0,12), som overskrives af rykket i samme flush: klienten
behandler begge pakker i samme frame, så intet tick ser dykket, men en AutoFish, der læser `S12`-pakken direkte, ser det.
Staff kan teste, hvilket signal en klient reagerer på, med `/ac probe <spiller> autofish <variant>`:

| Variant | Sender | Synlig | Tæller i AutoFishB |
|---|---|---|---|
| `silent` | splash vol. 0 + dyk på 0,06 holdt i ét tick + 1/8000-ryk (før 2026-11-24 aften: dyk -0,12 rettet i samme flush) | nej | ja |
| `move` | krogen 1/32 blok ned og op igen i samme flush (`S15`) | nej | ja |
| `dip` | krogens fart -0,12 (bliver stående) | ja | nej, kun svar |
| `splash` | splash med volumen 0,25 | ja (lyd) | nej, kun svar |
| `particles` | bobler og kølvand (6 + 6) | ja | nej, kun svar |
| `real` | splash + partikler + dyk | ja | nej, kun svar |
| `pulse [størrelse]` | krogens fart -størrelse i ét server-tick, så 1/8000-rykket | næsten ikke (afhænger af størrelsen) | nej, kun svar |

**Trace.** Traces fra 2026-11-24 indeholder record 60 (`serverFishSignal`): alle lyde og partikler inden for 3 blokke af
egen krog, krogens `S12` og hvert lokkemad. Med krogens bevægelser (entity-moves) og `C08` viser en trace, hvilken pakke
der kom lige før en AutoFish hev ind.

**Målt 2026-11-24 med Vape V4 AutoFish** (`/ac probe`, live): `silent` TAGET (0 ticks), `dip` TAGET (0 ticks), `real`
TAGET (0 ticks), `move` og `particles` IKKE taget. Det første lokkemad (kun lyd med volumen 0 + 1/8000-ryk) blev ikke
taget. Vape V4 reagerer altså på selve `S12`-dykket på krogen, ikke på lyd, partikler eller krogens position. Det dyk,
der rettes i samme flush (`silent`), ses ikke af et menneske, men Vape læser pakken og bider. Det automatiske lokkemad
er `silent`, så AutoFishB fanger Vape V4.

**Niveau-test (standard).** `/ac probe <spiller> autofish` (eller `... autofish levels`) prøver varianterne i rækkefølgen
`silent`, `move`, `pulse 0,08`, `pulse 0,06 i 2 ticks`, `pulse 0,10`, `splash`, `particles`, `dip`, `real` (fra 2026-11-24
aften; før kun seks niveauer uden pulse) med 2 s pause og stopper ved den første, der bliver taget.
Svaret er "fanget på niveau N (variant, synligt/usynligt)", altså det svageste signal klientens AutoFish bider på. Et
ugyldigt lokkemad (ægte bid, slot-skift) prøves igen op til 2 gange. En legit spiller kommer igennem alle seks niveauer;
de fire sidste kan ses eller høres. Kun de usynlige niveauer (`silent`, `move`) tæller i AutoFishB. `/ac probe <spiller>
autofish silent` sender kun det usynlige lokkemad.

**Silent er et kapløb (målt 2026-11-24).** Med Vape V4 blev `silent` taget i nogle forsøg og ikke i andre: i én
niveau-test gik den igennem `silent` og blev først fanget på `dip`, i den næste blev den fanget på `silent`, og AutoFishB
viste "1 of 7 baits taken". Dyk og ryk sendes i samme flush, men klientens netty-tråd lægger pakkerne i kø én ad gangen;
tømmer render-tråden køen mellem de to, kører et tick med dykket. Vape tjekker altså krogens fart pr. tick (ikke pakken),
og `silent` bliver kun set, når kapløbet falder ud til dykket.

**Pulse (fra 2026-11-24).** `/ac probe <spiller> autofish pulse 0,03` sætter krogens lodrette fart til -0,03, og ét
server-tick senere 1/8000-rykket: omtrent ét klient-tick ser dykket, uden kapløb. `... autofish pulse` uden størrelse
prøver 0,01, 0,02, 0,04, 0,05, 0,06, 0,08 og 0,12 (mindst først) og stopper ved den første, der bliver taget. Den mindste størrelse,
Vape bider på, afgør, om et ét-ticks dyk kan lægges i det automatiske lokkemad uden at kunne ses. Pulse tæller ikke i
AutoFishB.

**Andre klienter.** LiquidBounce legacy og FDPClient (læst i kilden 2026-11-24) hever ind, når krogens fart vandret er
præcis 0 og lodret ikke 0, tjekket hvert tick (`UpdateEvent`). Både `silent` og `pulse` slutter med 1/8000-rykket
(`S12` med x = z = 0), som opfylder det i alle følgende ticks. Et kommende `silent` med pulse beholder rykket, så de
åbne klienter fortsat bider.

**Vapes grænse og det nye `silent` (målt 2026-11-24).** Med Vape V4 og `pulse`: 0,04 og 0,045 IKKE taget; 0,05 og 0,08
TAGET (0,08 to gange, 0 ticks). Vape hiver altså ind, når krogens lodrette fart i et tick er under ca. -0,05. Et dyk på
0,05 i ét tick var "næsten umuligt at spotte" (the owner, live). `silent` sender derfor nu splash med volumen 0 og et dyk på
0,06 (lidt over grænsen), holdt i ét server-tick, og så 1/8000-rykket. Uden kapløb ser hvert klient-tick dykket, så Vape
bliver fanget hver gang; dykkets `S12` og rykket har begge x = z = 0, så LiquidBounce legacy og FDPClient bider stadig.

**Pulse over flere ticks (fra 2026-11-24).** `/ac probe <spiller> autofish pulse 0,08 2` holder dykket i 2 server-ticks
(1-5): dykket sendes igen hvert tick, så kommer 1/8000-rykket. Bruges til at finde, hvor stort og langt et dyk kan være,
før en spiller kan se det, så det automatiske lokkemad kan gå op i styrke inden for den grænse og fange klienter med en
højere grænse end Vape.

**Staff-test uden værdier (fra 2026-11-24).** To kommandoer dækker det hele:
- `/ac probe <spiller> autofish` (niveau-test): ni niveauer fra usynligt (`silent`, `move`), over stærkere ét- og
  to-ticks dyk, til et helt ægte bid. Svaret er det første niveau, klientens AutoFish bider på.
- `/ac probe <dig> autofish synlig` (synlighedstest, legit på egen krog): dykker krogen stadig mere hvert 4. s (0,03 i ét
  tick op til 0,08 i 3 ticks), hvert trin meldt 1,5 s før. Staff klikker **[Jeg så det]** (`... autofish saw`), så
  svarer testen "usynligt op til trin N". Intet bliver dømt.
