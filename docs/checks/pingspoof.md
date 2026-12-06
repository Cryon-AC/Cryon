# PingSpoofA, PingSpoofB, PingSpoofC

Code: `core/.../check/pingspoof/PingSpoofChecks` (`PlayerContext.KeepAliveListener`). Native 1.8.x clients only. New
checks: alerts and `violations.log` only, nothing is punished.

| Check | Fails | Targets |
|---|---|---|
| PingSpoofA | a keep-alive answered after a transaction the server wrote after that keep-alive | Ping spoof (keep-alive answers held back, so the server and tab list show a higher ping), and any cheat that holds keep-alives apart from the rest of the stream |
| PingSpoofB | a keep-alive answer whose id the server never sent, or already got an answer for | Made-up or repeated keep-alive answers (ping spoof that answers ahead, broken packet-cancel modules) |

## Model

Keep-alives and the anti-cheat's transactions (one per server tick) travel in the same TCP stream, so the client reads
them in the order they were written. The 1.8.9 client answers a keep-alive on its network thread the moment it reads
it (`NetHandlerPlayClient.handleKeepAlive` sends `C00` directly), while a transaction is queued to the game thread and
answered in a later frame. A client that handles both in its game thread still handles them in the order they came.
So no transaction written after a keep-alive can be answered before it. `LatencyTracker` records, for every pending
keep-alive, the last transaction written before it; when the keep-alive is answered, any later transaction already
answered is a failure. There is no timing in the rule, so jitter, packet loss and high ping cannot fail it: they delay
both answers alike and TCP keeps the order.

A ping-spoof module that holds keep-alive answers for more than about one server tick (the gap to the next
transaction) fails on every keep-alive. A module that holds the whole stream (FakeLag, Blink) keeps the order and does
not fail here; that is the lag checks' job.

PingSpoofB only judges once one keep-alive was matched (earlier ones may have been written before tracking began, e.g.
a trace started mid-session) and while no pending keep-alive was ever dropped (64 unanswered).

Several big anticheats list ping-spoof checks built on keep-alives versus transactions; this is our own implementation
of the order rule, no code copied.

## Buffer and cost

A PingSpoofA failure adds `1 + min(1, ahead / 20)` (`ahead` = later transactions answered first), a PingSpoofB failure
adds 2, an answer in order removes `decay`. Defaults: threshold 2.5, decay 0.05, margin unused. So the second failure is
confirmed.

Cost: one array slot per pending keep-alive (64 longs more per player) and O(1) work per keep-alive answer (one every
few seconds); nothing is allocated unless a failure is reported.

## Measured (2026-10-29)

All 224 traces in `/mnt/project-files/traces` and the corpus (legit, Clumsy lag 75-340 ms and drop, the 25-minute
200 ms trace, Backtrack, FakeLag, LagRange, Blink, Knockback Delay, timer cheats): **9,659 keep-alive answers, 0
failures** in PingSpoofA and PingSpoofB. `CorpusTest` asserts 0 failures on every corpus trace.

Synthetic (`PingSpoofChecksTest`): a keep-alive held 200 ms behind two later transactions fails every time and is
confirmed from the second; made-up and repeated ids fail PingSpoofB.

## Known false positives and gaps

- None measured. In theory: a modified client that answers keep-alives later than transactions on purpose, or a proxy
  that reorders one connection (no known one does).
- No ping-spoof cheat trace yet. Wanted: Vape/Drip/Slinky "Ping Spoof" (or similar) at a few delays.
- A spoof that holds keep-alives for less than one server tick is not seen (and changes the shown ping by < 50 ms).

## PingSpoofC: game ping above network ping (2026-11-19)

**Hole it closes.** A client that holds packets for a constant time from login on (Drip FakeLag Static 200, Vape
FakeLag Latency 300, a constant Backtrack, a ping spoof that delays everything) looks exactly like a player with that
much more ping: one-way delay cannot be measured, and every check judging holds works against the floor
(`backtrack-fakelag.md`, "Constant delay is ping").

**The proof.** The client's operating system acknowledges every TCP segment the moment it arrives, whatever the game
does with the data afterwards, so the kernel's round trip on the socket that talks to the client (`tcpi_rtt`) is the
network's own ping. The game's round trip (transaction written to answer read) is that, plus the proxy-backend hop,
plus at most one client frame (1.8.9 handles received packets at the start of every frame). A delay added inside the
client, in either direction, shows only in the game's round trip.

**Where it is read.** Spigot 1.8.8's Netty has no `TCP_INFO`, and behind BungeeCord the backend's peer is the proxy, so
AntiCheat189-Proxy reads it: once a second the backend sends `ac189:probe` type 3 on the player's connection
(`ProxyQueueProbe`), the proxy reads `tcpInfo().rtt()` of its epoll channels to the client and to that backend
(`TcpRtt`, by reflection through BungeeCord's `getCh().getHandle()` / Velocity's `getConnection().getChannel()`), and
answers at once, HMAC-signed like BlinkG (`ProbeProtocol.rttReply`, 35 bytes). Unknown (NIO/io_uring transport, a
peer that is not the client: HAProxy/TCPShield in front) is answered as `unknown` and never judged.

**The rule.** Each sample: `excess = fastest of the last 64 transaction round trips (~3 s) - client kernel rtt -
backend kernel rtt`. A sample with excess over `margin` (40 ms) extends a run; under it, the run restarts and the
buffer loses `decay`. A run of 20 samples (20 s) fails, then every 10 more; weight 1-2 (2 at 140 ms excess), threshold
2.5, so a constant 200 ms FakeLag is confirmed after ~30 s. Not judged while a transaction is stalled.

**Why legit cannot fail it.** Delayed ACKs (Linux up to 40 ms, Windows up to 200 ms) and network queues raise the kernel
value, never lower it; the game value is a minimum over ~60 answers, so frame waits and spikes vanish. The proxy-backend
hop is subtracted.

**Known false-positive risks.** Anything that acknowledges TCP for the client: a TCP-terminating VPN/"gaming
accelerator" or a satellite performance proxy between player and server (ExitLag-like services, if they terminate TCP;
not verified). Then the kernel times the accelerator. A client stuck under ~10 fps for 20 s (frame wait over 40 ms in
every answer) could come close. Alerts only, ban-vl 0, until a live test.

**Measured.** Traces carry no kernel samples, so only unit tests (`PingSpoofChecksTest`: constant 200 ms hold fails
and confirms; 250 ms real ping, delayed ACKs, 30 fps and a 15 s hold pass; `TcpRttTest`, `ProbeProtocolTest`). Needs a
live test behind the proxy: 2 min legit (also on wifi), then Drip FakeLag Static 200 and Vape FakeLag Latency 300.

## PingSpoofC uden proxy (2026-11-22)

En standalone Linux-server (ingen BungeeCord) læser nu selv en øvre grænse for kernens ping til klienten, uden native
kode og uden `ss`: `/proc/net/tcp`'s `rto`-kolonne. Linux sætter `RTO = srtt + rttvar`, og `tcp_rtt_estimator`
lader aldrig `rttvar` falde under `tcp_rto_min` (200 ms; `tcp_rto_min_us` læses, hvis kernen har den, 6.11+).
Kolonnen er i 10 ms-enheder, rundet ned. Så `srtt < (rto + 1) * 10 ms - 200 ms` (`KernelRto`). Grænsen er højst
~10 ms over den rigtige ping, når forbindelsen er rolig. Jitter, retransmission og en ny socket gør den kun større,
og det kan kun skjule en cheat, aldrig give en falsk alarm.

Samme regel som før (`kernelRtt`, backend-hop 0). `TcpQueueProbe` (som BlinkG allerede bruger) afgør, hvilke spillere
der har deres egen socket: ikke loopback, samme IP som spillerens spil-adresse (ikke TCPShield/HAProxy med
IP-forwarding foran) og ikke to spillere på én IP. Én læsning af tabellen i sekundet, kun mens sådanne spillere er
online.

**Risiko:** en route med `rto_min` under 200 ms (`ip route ... rto_min`) ville undervurdere ping. Viser en klient-
socket en RTO under minimum, opgives PingSpoofC til genstart med en advarsel i loggen. Ses det ikke (fordi alle
spillere har høj ping), er risikoen der stadig, men sådan en route er sjælden på Minecraft-hosts.

**Målt:** `KernelRtoTest` (grænsen er aldrig under srtt for 0,5-400 ms og højst +14 ms ved rolig forbindelse),
`PingSpoofChecksTest.standaloneBoundStillCatchesAConstantHold` (legit 20/80 ms passerer, et konstant 200 ms-hold
fejler og bekræftes). Mangler: et live-test på en standalone server (2 min legit, så Drip FakeLag Static 200).

## PingSpoofD: holdetid pr. transaktion (2026-11-22)

**Hul den lukker.** PingSpoofC dømmer på den hurtigste transaktion over ~3 s. En FakeLag, der kun er tændt i kampe
(Vape/Drip "only while fighting", dynamisk Backtrack), slipper derfor igennem.

**Beviset.** Mens en transaktion har ventet 100 ms (`D_PENDING_MS`), læser serveren sin TCP-tabel hver 100 ms.
Standalone sker det i `/proc/net/tcp` (samme læsning som BlinkG). Bag en proxy spørger serveren AntiCheat189-Proxy,
og det er samme spørgsmål som BlinkG. Er sendekøen tom, har klientens kernel kvitteret for alt, der blev skrevet før
læsningen (eller før spørgsmålet, for proxy-svar), minus 50 ms til flush.

Det første sådanne tidspunkt efter en transaktion kan ikke ligge før transaktionens ankomst plus ACK'ens vej tilbage.
Svaret går samme uplink, så `svar - bevis` er mindst den tid, spillet holdt den, minus ét frame og uplink-jitter.
Delayed ACK og et senere læsetidspunkt gør beviset senere og holdetiden mindre. Det kan altså kun skjule, ikke
anklage.

**Regel.** En transaktion tæller som holdt, hvis `svar - bevis > margin` (100 ms: et frame ved 10 fps plus jitter).
Et sekund med mindst 2 dømte transaktioner tæller som holdt, når mindst halvdelen af dem er holdt. 6 holdte sekunder
blandt de seneste 10 dømte giver en fejl, og hvert holdt sekund derefter giver én til. Hver fejl lægger 1 til, og
hvert rent sekund trækker 0,1 fra. Det bekræftes ved 2,5. Kun alerts.

**Begrænsning.** Køen er kun tom, når der er pause mellem serverens pakker. Ved ping over ~40-50 ms er der altid
noget undervejs, så PingSpoofD dømmer ikke de spillere (den er tavs, ikke falsk). Holdninger under ~250 ms ses
dårligt, fordi beviset tidligst kommer 100 ms efter skrivningen.

**Kendte falske-positiv-risici.** En klient, der svarer transaktioner sent, mens dens ticks flyder (kun mulig uden
for vanilla, fx en client, der svarer fra en anden tråd og hakker). Frysninger fejler ikke længere (se 2026-11-28).

**Målt.** Kun unit-tests: `PingSpoofChecksTest`.
- Legit ved 20 ms med frame-ventetid, én frysning på 400 ms og Windows delayed ACK (200 ms): 0 fejl.
- FakeLag 350 ms i 15 s: fejler og bekræftes.
- Ved 80 ms ping dømmes intet.

Traces har ingen kerneldata. Der mangler en live-test med Vape/Drip FakeLag "only while fighting" ved lav ping.

**Frysninger og serverpauser (2026-11-28).** the owner fik PingSpoofD x5 legit på mc-test (Oracle E2.1.Micro, 1 GB med
swap). Tracen `traces/oracle-lag/001_alfa-20261128-162056_legit_oracle-micro.actrace` viser, at spillet frøs ~300 ms
flere gange: keep-alives blev besvaret under frysningen (klientens netværkstråd), men transaktioner og ticks kom først
bagefter, svarene før frame'ets ticks. Kernen har kvitteret for transaktionen, spillet har ikke håndteret den, og det
er netop det, PingSpoofD måler. Serveren kørte samtidig kun ~10 TPS (én transaktion pr. 100 ms).

- En transaktion dømmes nu kun, når der er kommet en tick efter beviset og før svaret. Står hele uplinken stille
  (frysning, tabbet ud med få fps, eller udgående FakeLag/Blink), er det BlinkA-F og FakeLagA, der dømmer. PingSpoofD
  dømmer det, den er til: svar holdt, mens bevægelsen flyder (ping spoof, FakeLag på indgående).
- Holdetiden trækker serverens egen stilstand fra: huller på 150 ms+ mellem serverens egne transaktioner (tidsstemplet
  på netty-tråden, når de kodes) minus én tick (`LatencyTracker.serverPausedNanos`). Imens har svaret ligget ulæst på
  serveren.
- `repeatedClientFreezesPassPingSpoofD` (frys 300 ms hver 1,3 s i 20 s) gav 10 fejl før, nu 0.
  `serverPausesPassPingSpoofD` 0, `fakeLagDuringServerPausesStillFailsPingSpoofD` fejler stadig. FakeLag 350 ms i 15 s
  fejler stadig.

## Alle slags servere: hvem er spillerens egen forbindelse? (2026-11-22)

**Hul den lukker.** BlinkG, PingSpoofC og PingSpoofD læser kernens TCP-data for spillerens socket. Står der en maskine
foran serveren, som afslutter TCP (en hosts DDoS-proxy, TCPShield/HAProxy, en BungeeCord uden IP-forwarding), er
socketens modpart den maskine: den kvitterer for klienten, og dens ping er få ms. Før blev en sådan forbindelse kun
sorteret fra, når to spillere var online fra samme IP samtidig. En server bag en host med én spiller online (fx en
test) blev læst som direkte, og PingSpoofC kunne så fejle på almindelig ping.

**Regel (`PeerGuard`, delt af server og proxy).** En forbindelse læses kun, når alt dette holder:
- spil-adressen er socketens adresse (ellers IP-forwarding: TCPShield/HAProxy);
- adressen er ikke loopback, privat (10/8, 172.16/12, 192.168/16, fc00::/7), link-local eller CGNAT (100.64/10);
- adressen er ikke set med to forskellige konti, nu eller tidligere. Det huskes på tværs af genstarter i
  `plugins/AntiCheat189/shared-addresses.txt` som saltede SHA-256-hashes (ingen IP'er i filen, højst 4.096);
- på proxyen: kernens ping til klienten er mindst 1 ms. Under 1 ms er en maskine i samme datacenter, ikke en spiller,
  og adressen læses ikke igen;
- serveren har bevist, at spillere når den direkte: to konti online samtidig (inden for 10 s) fra hver sin offentlige
  adresse. En TCP-proxy foran uden forwarding får alle spillere til at komme fra dens adresse, så det kan den ikke
  give. Beviset huskes (`direct` i filen). Indtil da dømmes ingen, fx én person, der tester alene bag en host.

Hver regel kan kun fjerne spillere fra dømning, aldrig tilføje. En husstand med to konti på én IP mister BlinkG og
PingSpoofC/D, alt andet virker. `kernel-tcp: off` slår al læsning fra.
`local-network-test: true` (kun testserver, fx lokalt i WSL) springer alle disse værn over for BlinkG og PingSpoofC-F:
private adresser måles, og beviset med to IP'er kræves ikke. Intet gemmes i filerne under testen.

**Rest-risiko.** En host med flere proxy-adresser, hvor to spillere lander på hver sin, ligner direkte forbindelser,
indtil en adresse får sin anden konto. En TCP-afsluttende "gaming accelerator" (WTFast-lignende) med én bruger på en
node ligner en direkte spiller, indtil en anden bruger af samme node joiner. Standalone giver RTO-grænsen kun ~10 ms
opløsning, så 1 ms-reglen virker kun på proxyen. `/ac net` viser for hver spiller, om forbindelsen læses, og hvorfor ikke. Ser en admin "direkte" for en
spiller, der går gennem en host, sættes `kernel-tcp: off`.

**Pris.** Én opslag i et `HashMap` pr. spiller hvert 5. sekund (proxy: pr. spørgsmål, højst ~1/s). En adresse hashes
kun første gang, den ses, og når den markeres delt. Højst 8.192 adresser i hukommelsen og 4.096 hashes i filen.

**Målt.** `PeerGuardTest` (adresseklasser, ingen dømning før to spillere fra hver sin IP, to konti bag én proxy
bekræfter aldrig, delt IP og beviset huskes efter genstart, filen holder ingen IP, ødelagt fil starter forfra) og `ProbeServiceTest` (anden konto på samme IP gør begge ukendte, ping under 1 ms svares ukendt). Mangler en
live-test bag en host.

## PingSpoofE: serverliste-ping mod spil-ping, uden kernedata (2026-11-23)

**Hul den lukker.** Konstant FakeLag/Backtrack fra login ligner høj ping. PingSpoofC kan kun se det, når serveren kan
læse kernens TCP-data, og det kan den ikke bag TCPShield eller en host-proxy foran.

**Beviset.** Multiplayer-menuen pinger serveren på sin egen forbindelse: serveren skriver `S00`-svaret, og 1.8.9
(`ServerPinger.handleServerInfo`) sender `C01` ping på netværkstråden, så snart svaret er læst. Det sker, før spilleren
er i en verden, og lag-moduler holder kun spilforbindelsens pakker. Turen går hele vejen til spillerens pc, også
gennem TCPShield eller en host-proxy, for en proxy kan ikke svare `C01` for klienten. Serveren måler den fra `S00`
skrevet til `C01` læst. Kæmpe-favicon, TCP slow start og køer kan kun gøre den større, og det skjuler kun en cheat.

**Kobling til spilleren.** Målingen gemmes pr. adresse, som serveren ser den. Det er `NetworkManager`s adresse, som
TCPShield-pluginet sætter. Den mindste måling i 2 minutter gemmes (fra 2026-12-06; før den største, som en klient
kunne puste op med mange samtidige serverliste-pings, der står i kø bag hinanden). Ved join gives den til spilleren, men kun hvis
`PeerGuard` siger, at spillerens adresse er spillerens egen. Den må ikke være privat, ikke brugt af to konti, og to
spillere skal én gang have været online fra hver sin IP. Bag en host-proxy uden forwarding kommer alle fra samme IP,
og så bruges intet. Tilstanden gemmes i `shared-game-addresses.txt` (saltede hashes).

**Regel.** Fra første svar efter join gemmes det hurtigste transaktionssvar. Efter 60 s og mindst 600 svar, og igen
hvert 30. s til 180 s, fejler et hurtigste svar mere end `margin` (60 ms) over serverliste-pingen. Vægten er 1-2
(2 ved 160 ms over), threshold 2,5, så en konstant FakeLag 200 bekræftes ved anden dom (90 s). Det hurtigste af over
tusind svar har hverken frame-ventetid eller kø i sig. Et download eller chunk-loading kommer og går, og det hurtigste
svar finder hullerne.

**Hvor den ikke dømmer.** Spillere, der joiner med "Direct Connect" eller fra Lunars launcher (ingen ping fra
Minecraft). Bag BungeeCord/Velocity (proxyen svarer på serverlisten). Efter 180 s (målingen bliver gammel), så en
cheat, der først tændes senere, er BacktrackD/PingSpoofC's sag.

**Kendte falske-positiv-risici.** Spilleren skifter netværk mellem serverlisten og join (fx wifi til mobil-hotspot
inden for 2 minutter). Eller en linje, der er belastet *hele* første minut efter join uden et eneste roligt sekund
(fx en stor download startet lige efter serverlisten). Kun alerts, ban-vl 0, indtil live-test.

**Målt.** Unit-tests (`PingSpoofChecksTest`): legit 30 ms med 30 fps og 40 s download-kø på 50-300 ms passerer.
Konstant FakeLag 200 fejler 5 gange og bekræftes. Uden serverliste-ping dømmes intet. Traces før 2026-11-23 har ingen
serverliste-ping (record 55). Mangler: live-test med legit join fra serverlisten (også bag TCPShield) og
Drip FakeLag Static 200 / Vape FakeLag Latency 300 tændt i menuen før join.

## PingSpoofF: login-ping mod spil-ping, uden kernedata og uden serverliste (2026-11-23)

**Hul den lukker.** PingSpoofE kræver en serverliste-ping lige før join. En spiller, der joiner med Direct Connect
eller fra en launcher (Lunar), og som har konstant FakeLag/Backtrack fra login, blev ikke dømt bag TCPShield eller en
host-proxy, for der er heller ingen kernedata (PingSpoofC/D).

**Beviset.** Lige efter at `JoinGame` er skrevet, skriver serveren én keep-alive med eget id. 1.8.9 sender
`handleKeepAlive` ikke videre til main-tråden: svaret skrives på netværkstråden, så snart pakken er læst. `JoinGame`
er på det tidspunkt kun lagt i main-trådens kø, så klienten har hverken verden eller spiller endnu. Lag-moduler, der
kun virker i en verden (`thePlayer != null`), holder derfor intet. Skrevet til svaret er én tur på spilforbindelsens
egen vej, også gennem TCPShield. Køer og TCP slow start kan kun gøre den større, og det skjuler kun en cheat. Svaret
fjernes, før serveren eller PingSpoofB ser det.

**Regel.** Samme som PingSpoofE med login-pingen som reference: hurtigste transaktionssvar efter 60 s og 600 svar, og
igen hvert 30. s til 180 s. Den fejler, hvis svaret ligger mere end `margin` (60 ms) over login-pingen. Vægten er 1-2,
threshold 2,5, og kun alerts.

**Hvor den ikke dømmer.**
- Bag BungeeCord/Velocity (`bungeecord: true`), hvor proben er slået fra. Der svarer proxyen, ikke klienten.
- Ved Via-klienter (kun protokol 47).
- Når `PeerGuard` ikke kalder adressen spillerens egen (som E).
- Når en cheat også holder pakker uden verden. Så bærer referencen selv holdet, og der er intet at se. Den er tavs,
  ikke falsk.

**Kendte falske-positiv-risici.** Som E: netværket bliver varigt værre lige efter join (fx skift til mobil-hotspot)
eller en linje, der er belastet hele første minut uden et eneste roligt sekund.

**Målt.** Unit-tests (`PingSpoofChecksTest`):
- Legit 30 ms med 20 fps og 40 s download-kø på 50-300 ms passerer.
- Konstant FakeLag 200 fejler 5 gange og bekræftes.
- En login-ping, der selv er holdt, giver 0.

Traces fra før 2026-11-23 har ingen login-ping (record 57), så corpus giver 0. Mangler en live-test:
1. Legit join med Direct Connect, gerne bag TCPShield.
2. Drip FakeLag Static 200 / Vape FakeLag Latency 300, tændt før Direct Connect. Afgør om modulet holder keep-alive'en
   før verdenen.

## PingSpoofG: transaktionssvar holdt, mens keep-alives går igennem (2026-12-06)

**Hul den lukker.** Eksternt review (B2): en klient, der kun forsinker sine `C0F`-svar (fx 100 ms) og lader `C03` og
`C00` være, puster floor'en op. Lag-checks og hit-valideringens vindue bruger den. Over 80 ms slår floor-gaten hele
Backtrack/FakeLag/Blink-suiten fra, og slag dømmes mod en verden, der er 100 ms gammel: gratis backtrack uden lag i
spillet. PingSpoofC så det kun med kernedata, PingSpoofE/F kun i de første 3 minutter.

**Beviset.** 1.8.9 svarer på keep-alives på netværkstråden, så snart pakken er læst (`handleKeepAlive` venter ikke på
main-tråden). Transaktioner svares i starten af næste frame. Af hundreder af svar ankommer nogle lige før en frame, så
det hurtigste transaktionssvar og det hurtigste keep-alive-svar over 30 s er den samme tur. Køer, tab og wifi rammer
begge.

**Regel.** Hvert 5. sekund: hurtigste transaktionssvar i de sidste 30 s minus hurtigste keep-alive-svar i de samme
30 s (mindst 200 transaktioner og keep-alives i mindst 5 sekunder). Over `margin` (20 ms) fejler. Vægt 1-2 (2 ved
120 ms), threshold 2,5, en bestået dom trækker 1 fra, så tre fejl i træk (15 s) bekræfter. O(30) hvert 5. s, ingen
allokering, medmindre den rapporterer.

**Hvor den ikke dømmer.** En lag-modul, der holder keep-alives med (konstant FakeLag/Backtrack): det ligner ping og er
PingSpoofC/E/F's sag. Forsinkelser under 20 ms. Når serveren sender færre end 5 keep-alives på 30 s.

**Målt.** Alle 174 project-traces (inkl. Clumsy lag/tab, 150-340 ms ping, Vape/Drip FakeLag og Backtrack): højst
3,7 ms på legit, højst 8,7 ms i alt (Vape FakeLag Dynamic 300, som holder begge). 0 fejl. Unit-tests: 30 ms linje med
20 fps frame-ventetid og 40 s download-kø 0 fejl; tabbet ud ved 4 fps 0 fejl; kun `C0F` forsinket 100 ms fejler og
bekræftes; begge holdt 0 fejl. `CorpusTest` kræver 0 på alle traces. `AnswerGapStatsTest` (`-Danswergap=<mappe>`)
måler afstanden pr. trace.

**Kendte falske-positiv-risici.** En klient, hvis frames er låst i fase med serverens ticks ved lav FPS, så hver
transaktion venter lige længe. Ikke set i nogen trace. Kun alerts, ban-vl 0, indtil live-test.
