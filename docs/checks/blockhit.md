# BlockHit

## BlockHitA: blokering holdt på serveren via tilbageholdte pakker

**Snydet.** Serveren halverer skaden på en spiller, der blokerer med sværd, og afgør det, når slaget lander. En klient
der blokerer og så holder sine egne pakker tilbage (Blink/FakeLag timet til blokeringen), står som "blokerende" på
serveren hele holdet, mens den slår videre på egen skærm. Når pakkerne kommer ud, kommer release og slag i ét burst.
En vanilla 1.8.9-klient kan ikke slå, mens den blokerer (angrebstasten ignoreres, mens brug-tasten holdes), så den
skal altid slippe først.

**Episode.**
1. Serverens view: klienten blokerer (`C08` med sværd, ingen release endnu), da dens flying-pakker stopper i 150 ms-2 s.
2. Serverens knockback for mindst ét slag på spilleren blev skrevet i det hul.
3. Transaktions-svarene i burstet ligger over 150 ms over den hurtigste nylige round trip, og den er højst 80 ms (en
   stabil forbindelse, ellers dømmes ikke).
4. Inden for 3 ticks efter hullet kommer release og derefter et slag.

Hver episode lægger 1 til; hvert tick trækker 0,002 fra (0,04 i sekundet). Tærskel 2,5: den tredje episode inden for
cirka 25 s bekræftes.

**Målt (2026-11-17).** 0 fejl på alle 136 project-traces og corpus. Kun få traces har blokeringer med kendt item
(`traceItemUse`), og ingen har snydet, så checket er kun simuleret (`BlockHitChecksTest`: holdt blokering gennem slag
bekræftes; lag-spike uden release+slag og vanilla blockhitting passerer).

**Kendte falske positiver (teoretisk).** En legit blockhitter på en forbindelse, der stopper begge veje i 150 ms+ tre
gange inden for ~25 s, lige mens han blokerer og bliver slået, og som slipper og slår lige bagefter. Kravet om en
stabil floor (≤ 80 ms) og tre episoder gør det sjældent; derfor kun alerts (ban-vl 0, `mitigate: false`).

**Trace-tip.** En trace med klienten, der gør det (`/ac trace <spiller>` mens du bliver slået og blokerer), kan
validere grænserne og afgøre, om checket kan stå alene.
