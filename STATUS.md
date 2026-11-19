# Status

Oversigt over alle checks. Detaljer og målinger: `docs/checks/<familie>.md`.

**Om PR'erne:** Alt kode ligger i `main`. Det kom ind den 2026-10-24 via PR #17 (integration/testbuild), som samlede
#1, #2, #13-#16 og #18-#20. #3-#12 blev merget ind i branchen `phase2-reach-hitbox` (fra PR #2) og kom i `main` den vej.
På GitHub står #1-#16 og #18-#20 derfor som lukkede, ikke merget; kun #17 står som merget.

**Status:** Merged = koden er i `main`. Test-kolonnen: *Testet* = fanget på rigtige cheat-traces og 0 fejl på
legit-traces i corpus. *Mangler traces* = kun unit tests/simulator, eller cheat-traces fanger det ikke. *Ikke testet*
= kan ikke måles på traces. Ingen checks er live-testet på serveren endnu (pr. 2026-10-24); kun Anti-ESP og `/ac menu` er.

| Check | PR | Kode | Test | Note |
|---|---|---|---|---|
| ReachA | #2, #16, (denne PR) | Merged / PR | Testet | Vape/Drip reach-traces flagger. Lag-kompenseret via transactions (grene pr. vindue). Fra 2026-11-18: alle trig-varianter (vanilla, Fast Math, præcis) prøves eksakt, slack 0,005 -> 1E-6; legit max 2,9967, 0 legit-fejl. |
| ReachB | #2, #16 | Merged | Testet | |
| HitboxA | #2 | Merged | Testet | Fanger også Vape KillAura (lav vinkel, væg). |
| HitboxB | #87 | Merged | Testet | Lav Hitboxes-værdi (Vape 0.07: 32 flag, før 34 ReachA-fejl). 1 cheat-trace. |
| KillAuraA | #7, #9 | Merged | Mangler traces | Vape sender vanilla-rækkefølge; kun simulator. |
| KillAuraB | #7, #9 | Merged | Testet | Vape to mål: 230/230 ticks. |
| KillAuraD | #7, #9 | Merged | Mangler traces | Mangler trace af en aura der drejer kameraet. |
| KillAuraE | #87 | Merged | Mangler traces | Slag mens sværd/bue er i brug, i samme tick som en release, eller efter en C08 i samme tick (AutoBlock). Eksakt 1.8.9-regel (runTick dropper klik mens et item bruges). 0 fejl på 103 corpus + 136 project-traces (570+ legit blockhits). Ingen AutoBlock-trace endnu. Alerts, ban-vl 0. Fra 2026-11-17: "stadig blokerer"-reglen dømmes ikke i creative. |
| KillAuraF | | Merged | Testet | Aura-snap: 15+ grader på ét tick, lander inden for 0,15 grader af målets centrum og stopper, med slag. alfa-trace (aura gemt i en autoclicker-trace) 3 fejl / 2 bekræftet; 0 på 143 traces (4353 drej). Kun log/alert (ban-vl 0). Vape AimAssist kan ikke skelnes fra legit med de traces vi har. |
| WallA | #9 | Merged | Ikke testet | Traces har ingen blokke; kræver live-test. |
| WallC | #87 | Merged | Testet | Sigtet gennem væg (oven på muren/nedefra): the owner's trace 272/272 med væggen genskabt (WallA tog de 69 andre af 341). Traces har ingen blokke, så corpus kan ikke afspille den. |
| WallB | – | PR | Ikke testet | Slag gennem en anden spiller; corpus 0 fejl, ingen cheat-trace endnu. |
| TimerA | #4, #6, #8, #13, #16 | Merged | Testet | Vape/Drip timer-traces. |
| TimerB | #4, #6, #8 | Merged | Testet | |
| BacktrackA | #11, #15, (denne PR) | Merged / PR | Testet | Konstant forsinkelse kan ikke skelnes fra ping. Ens hold dømmes nu uden 5 s rolig tid: Drip Backtrack 100 (newkb) fanges efter 12 s (før 30 s). 0 legit. Fra 2026-11-18: lav-FPS-fix (åbent tick-hul), 10 s rolig tid, 3 standardafvigelser; alerts viser held-view-fordel. |
| BacktrackB | #87 | Merged | Testet | Indgående hold ≥1250 ms pr. 10 s, kun i kamp (slag eller knockback inden for 10 s, fra 2026-11-17 efter falske flag på dårlig wifi): Slinky Blink In 2 s fanget, 0,5 s uden kamp ikke længere, Vape Backtrack efter 56 s (før 165 s). 0 på legit (max 1036 ms). Fra 2026-11-18 med rolig baseline (20 s rolig tid, 3x den rolige andel): 0 på dårlig wifi i simulatoren. |
| BacktrackC | #87 | Merged | Testet | Korte indgående hold fra ét slag til det næste (PeterPleb, Delay 100, range 2,01-3,25): 7/6, bekræftet efter 25 s. 0 på alle 232 andre traces. |
| BacktrackD | (denne PR) | PR | Testet | Hurtigste ping pr. sekund 60 ms+ over det rolige niveau i 3 s, i 2 kampe inden for 5 min (konstant Backtrack kun i kamp). Simulator: Backtrack 100-400 fanget i alle seeds, også på dårlig wifi; 0 på alle legit-scenarier og alle legit-traces. Ingen ban endnu. |
| FakeLagA | #11, #15, (denne PR) | Merged / PR | Testet | Fra 2026-11-18: kræver 10 s rolig tid og 3 standardafvigelser over baseline (støj tidligt i kampe). |
| FakeLagB | #15 | Merged | Testet | 1 cheat-trace. |
| FakeLagC | (denne PR) | PR | Testet | Keep-alive besvaret før en transaktion skrevet før den, mens 3+ ticks kom imellem (Vape slipper keep-alives forbi sin kø). Vape FakeLag Dynamic 300 bekræftet efter 3,6 s (før 33 s), Vape Blink Out/Bi 4/8. 0 på alle 155 traces (legit maks 1 tick imellem). Ren rækkefølge, virker ved enhver ping. Ingen ban endnu, mangler live-test. Fra 2026-11-17: dømmer ikke, når et svar kom igennem under stilheden (lav FPS når tabbet ud gav ellers flag); frys/tab-out 0,3-20 s giver 0 på BlinkA-D. |
| BlinkA | #15 | Merged | Testet | Vape Blink 10/10. Log only fra 2026-11-09: kan ikke skelnes fra TCP-retransmission på dårligt net. |
| BlinkB | (denne PR) | PR | Testet | Vape Blink: 17 af 23 stalls offline (BlinkA tager 3 til), kun med serverens keep-alives hvert 2. s; live sender pluginnet prober hver 0,1 s. 0 på alle 121 andre traces. Live-traces med prober mangler. Fra 2026-11-09: beviset skal komme ≥1 s inde i stilheden (Vape Outgoing 7/6). Fra 2026-11-16: tilbage til 0,15 s (hitch og TCP-tab udelukkes af svar-placeringen og TCP-rækkefølgen), Vape Outgoing 8/7. |
| BlinkC | (denne PR) | PR | Testet | Gentagne hold ≥1 s af samme længde (±10 ms, 3 på 30 s) med fuld burst: Slinky Blink Both 2,95 s fanget (før 0), Slinky Out 1,95 s 6. 0 på alle 133 andre traces. Hold under 1 s kan ikke skelnes fra TCP. Fra 2026-11-09: holdene skal komme i træk (≤3 s spil imellem). |
| BlinkD | (denne PR) | PR | Testet | Korte hold 0,2-1 s af samme længde (±8 ms, 6 i træk, floor ≤80 ms): Slinky Out 0,5 s 24/22, Both 0,5 s 6/4, Out 0,25 s 4/2 (alle 0 før). 0 legit på 151 traces (legit maks 2 ens). Ingen ban endnu, mangler live-test. Fra 2026-11-17: dømmer ikke, når et svar kom igennem under stilheden (lav FPS når tabbet ud gav ellers flag); frys/tab-out 0,3-20 s giver 0 på BlinkA-D. |
| BlinkE | (denne PR) | PR | Testet | Ét langt blink ≥2 s (fx spawn → safezone) med fuld burst og ≥90 % af serverens transaktioner håndteret til tiden imens. Sætter tilbage til blinkets start ved hver fejl (også knockback/boost taget under blinket). Simulator Blink 3 s 6/6, legit-scenarier 0, alle 162 traces 0 legit. Ingen ban endnu, mangler live-test. |
| BlinkF | (denne PR) | PR | Testet | To stalls ≥0,7 s med fuld burst inden for 30 s ved floor ≤80 ms, uanset længde og retning. The owner's blink-trace (Both/Out, skiftende længder) 13/12 (før 3 af 19 med BlinkE, nu 16), Slinky Out 1,95 s 12, Both 2,95 s 6. 0 legit på alle traces og simulatoren. Ingen ban endnu, mangler live-test. |
| BlinkG | #112, proxy: (denne PR) | PR | Mangler live-test | Blink In: en transaktion ubesvaret ≥0,5 s over floor, selvom klientens maskine har kvitteret for den (tom TCP-sendekø i /proc/net/tcp), mens ticks flyder. Wifi-lag kan ikke give det (pakkerne er ikke nået frem, så intet er kvitteret). Kun Linux. Bag BungeeCord/Velocity med proxy-pluginet AntiCheat189-Proxy (læser proxyens kø til klienten, signeret svar, `blinkg-proxy.secret`); ikke bag TCPShield/HAProxy. Traces har ingen kernel-data, så kun unit-tests; the owner's Slinky In-trace (18 hold på 1,2-9,6 s) gav 0 på alle andre checks. Dropper slag under holdet, ingen ban. |
| VelocityA | #12, #19 | Merged | Mangler traces | Kun simulator; velocity-traces fra 2026-10-22 er ikke analyseret endnu. |
| VelocityB | #12, #19 | Merged | Mangler traces | Som VelocityA. |
| VelocityC | #19, (død-fix) | Merged | Mangler traces | Som VelocityA. Falsk flag ved død rettet: ingen dom fra død til respawn. |
| AutoClickerA | #10, #18 | Merged | Testet | 0 fejl på legit (max 18,6 klik/s). |
| AutoClickerB | #18 | Merged | Testet | Fanger Vape Normal; ikke Vape Extra/de fleste Drip-modes. |
| AutoClickerC | #18 | Merged | Mangler traces | Ingen 40+ CPS cheat-trace; drag-click-grænse uafklaret. |
| AutoClickerD | #87 | Merged | Testet | Over 83 af 100 klik-mellemrum præcis 1 tick (jævne 17-20 CPS): Drip 9/11 clickers, Vape Normal og Extra 002, Vape KillAura 360/vinkel 25+AimAssist/AimAssist lag75/gennem spiller (vinkel 25 nu bekræftet efter 10 s, før 34 s). 0 på legit (max 80). Kun log/alert (ban-vl 0). Mangler legit-trace af hurtig jitter-klik (17+ CPS). Fra 2026-11-17: 3 s pause nulstiller B/D, og D kræver at de nyeste 10 mellemrum også er jævne (gamle autoclicker-klik gav flag efter slukning). |
| InventoryWalkA | #20 | Merged | Mangler traces | Mangler InvWalk-cheat og legit-traces. |
| CriticalsA | #22 | PR åben | Mangler traces | Packet-crits indsat i legit-traces fanges alle; mangler Slinky-traces. |
| CriticalsB | #22 | PR åben | Mangler traces | Som CriticalsA. |
| CriticalsC | #22 | PR åben | Mangler traces | Slinky Timer (langsom på vej ned), strict margin 4 %; 0 fejl på legit, flagger nogle lag-cheats. |
| CriticalsD | #22 | PR åben | Mangler traces | Slinky Packets (holder bevægelse tilbage, lader slag gå igennem); 0 fejl på legit inkl. pakketab, simuleret fanget. |
| KeepSprintA | #23, #28 | Merged (margin 0 i #28) | Testet | Slinky 81/81; Vape 1,0/0,8/0,7/0,65: 24/24, 36/38, 68/79, 41/48 dømte hits; 0 fejl på 2.387 dømte hits uden KeepSprint. |
| KeepSprintB | #28 | Merged | Testet offline | Slinky Retained 0: 4/28 dømte hits fejler (x0,10, 3 bekræftet); 0 fejl på 1.625 dømte legit-hits. Retained 50 kan ikke skelnes. |
| NoSlowA | #26 | Merged | Delvist testet | NoSlow/NoItemRelease fanget i Slinky-traces (953/713 flags). Bue med slotskift rettet (legit bue-trace i corpus, 0 fejl); mangler legit sværd- og mad-traces med item-records. Q-drop under spisning afslutter først brugen ved serverens S2F (2026-11-18). |
| KnockbackDelayA | #25, #39 | Merged | Testet | Strict (21 ms): alle 6 Slinky/Vape KB-delay-traces bekræftet, også Slinky 25 ms; 0 fejl på 43 legit-traces. |
| KnockbackDelayB | #27, #39 | Merged | Testet | Strict (8 ms, 4 af 10): alle 6 KB-delay-traces bekræftet; 0 fejl på 43 legit-traces. |
| KnockbackDisplaceA | #25, #39 | Merged | Mangler traces | 0 fejl på 14.066 corpus-hits (legit max 37,7°, grænse 38°); kun simulator for cheat. Kun log som standard (falske flags på legit hitflick). Slået fra som standard fra 2026-11-17. |
| KnockbackDisplaceB | #30, #39 | Merged | Testet | Vape HitFlick (holdt flick 2-5 ticks): 4 traces, 29-51 fejl hver; 0 fejl på legit inkl. legit hitflick (delta002). Kun log som standard (falske flags på legit hitflick). Slået fra som standard fra 2026-11-17. |
| KnockbackDisplaceC | #87 | Merged | Testet | Flick som ikke er hele musetrin (GCD): en hånd drejer kun i hele trin, Vape lægger sin vinkel oveni. Vape HitFlick 90/delay200/blink/180: 28/35/15/24 bekræftet. 0 på alle 132 andre traces inkl. legit hitflick. Alerts til, ban-vl 0. Omgås af en klient med GCD-fix. Slået fra som standard fra 2026-11-17. |
| FastBreakA | #29 | Merged | Testet | FastMine 2.0/0, 1.2/250, 1.0/0, 1.0/150, 1.5/100 Eff V fanges; 0 fejl på 203 legit-brud (værktøjer, Haste, Clumsy). Strict standard: margin 0, threshold 2.05, decay 0.1. |
| FastPlaceA | #70 | Merged | Mangler traces | Klik-ticks (blokklik + luft-klik med blok i hånden) præcis 1 tick fra hinanden 8 gange i træk (holdt knap: hvert 4. tick). Delay 1-2 dømmes af FastPlaceC. 0 fejl i corpus; legit venstreklik når max 6 i træk. Ban-vl 0. Mangler legit bridging- og FastPlace-traces. |
| FastPlaceB | #70 | Merged | Mangler traces | To blokklik i samme tick på forskellige blokke/sider/punkter (én pick pr. tick). Eksakt. 0 fejl i corpus. Mangler Scaffold-traces. |
| FastPlaceC | – | PR | Mangler traces | Klik i fast takt hvert 2./3. tick 24/22 gange i træk (FastPlace delay 1-2 holdt). FastPlaceA tæller nu også luft-klik med blok i hånden. 0 fejl i corpus. |
| ScaffoldA | #72 | Merged | Ikke testet | Klik på en blokside, øjet er bag ved (eksakt geometri med cursor-punktet). Ingen traces har blokklik-data endnu. Ban-vl 0. |
| ScaffoldB | #72 | Merged | Ikke testet | Klik på et punkt, ingen stråle langs tickets look rammer (samme model som Reach: forrige yaw/live pitch). Ban-vl 0. |
| ScaffoldC | #72 | Merged | Ikke testet | Klik længere væk end 4,5 (creative 5,0). Ban-vl 0. |
| InteractA | (denne PR) | PR | Ikke testet | Kiste/knap/blok brugt eller gravet gennem en mur af hele blokke (ChestAura, GhostHand, freecam). Samme væg-model som WallA; kræver blokke, så kun live. Ban-vl 0. |
| InteractB | (denne PR) | PR | Mangler traces | Blok brugt eller gravet gennem en anden spiller (samme dækning som WallB). 0 fejl i corpus (45 grav med spiller tæt på). Ban-vl 0. |
| InteractC | (denne PR) | PR | Mangler traces | Gravning længere væk end 4,5 (Nuker, freecam). 0 fejl på 1.047 grav i corpus. Ban-vl 0. |
| InteractD | (denne PR) | PR | Mangler traces | Gravning af en blok, ingen stråle langs tickets look rammer (Nuker uden rotation). 0 fejl på 1.047 grav. Ban-vl 0. |
| SpeedA | #51 | Merged | Mangler traces | Vandret input efter friktion over vanilla-max (sprint 0,13 x Speed / luft 0,026 / +0,2 sprint-hop); vægge tåles. 0 fejl på 2.316 legit-ticks i corpus og ~21.000 ticks i velocity- og suspect-traces (inkl. 75 ms lag). Simulator: Speed, Bhop, OnGround, Strafe fanget. Ingen Speed cheat-traces endnu. Ender pearl-flag (live) rettet: 3 ticks pause efter teleport, bredere "inde i blok"-tjek, soul sand/cobweb og mobs tæt på springes over (denne PR). |
| SpeedB | #51, #66, (denne PR) | Merged | Ikke testet | Input-retning uden for de 8 tast-retninger (Strafe). Live falske flag rettet i to omgange: Fast Math (#66), derefter 1° tolerance, ingen dom ved sneak på jorden eller med mobs/både tæt på. Kun hvor ingen blok rører bevægelsen; traces har ingen blokke, så kun simulator. Kræver live-test. Falsk flag ved død rettet (død-fix): ingen dom fra død til respawn. |
| FlyA | (denne PR) | PR | Mangler traces | Tyngdekraft pr. tick (eksakt til 1E-7): 0 fejl på 36.223 luft-ticks i alle traces; simulator fanger hover, glide, airjump, fly op og stillestående hover. Mangler Fly-cheat-traces. |
| FlyB | (denne PR) | PR | Ikke testet | onGround uden blok under fødderne (ground spoof). Kræver blokke: kun live; simulator fanger ground-spoof-hover og airjump. |
| StepA | (denne PR) | PR | Mangler traces | Jord-til-jord-move over 0,6 op (step height). 0 fejl på 17.367 jord-moves i corpus (max +0,5). Ingen setback/ban som standard. |
| StepB | (denne PR) | PR | Mangler traces | Jord-til-jord-move ned mere end 0,0784 (ReverseStep). 0 fejl i corpus (min -0,0625). |
| PhaseA | #89 | Merged | Ikke testet | Ny position, hvis boks overlapper en hel blok, som boksen ved sidste sendte position ikke overlappede (1.8.9 moveEntity kan aldrig gå ind i en blok). Hver fejl bekræftes og giver setback; referencen bliver ude, så hvert tick inde i blokken fejler. Traces har ingen blokke: 0 fejl på >100.000 simulerede legit-moves (trapper, slabs, knockback, pearl ind i væg, blok placeret på spilleren). Ingen ban. Kræver live-test. |
| PhaseB | #89 | Merged | Ikke testet | Ét ticks move, hvor alle 1.8.9-veje (y-x-z eller step) går gennem en hel blok, ingen af enderne rører (VClip/HClip). Samme simulering, 0 fejl. Ingen ban. Kræver live-test. |
| PredictionA | #94 | Merged | Ikke testet | Wrong movement: hvert tick køres gennem 1.8.9-bevægelseskoden (alle blokformer, step, sneak-kant, vand/lava/flow, web, stige, slime, is, soul sand, effekter, S20-speed, knockback via transactions) med alle mulige input (taster, hop, item, sprint-hit, Fast Math); den sendte position skal være en af dem. Tolerance 1E-5, når tre positioner i træk er kendt. Simuleret legit-klient: 0 fejl på 90.144 dømte ticks (73.093 strenge, max afvigelse 5E-15); fanger speed, fly, step og strafe. Rigtige traces (uden blokke, gulv udledt): 0 fejl, max legit-afvigelse 1,4E-14. Setback ved bekræftet fejl kan slås til pr. check i `/ac menu` (standard fra, indtil legit traces med blokke er målt), ingen ban. Legit traces med blokke (5, 620 ticks): 0 fejl, efter rettelsen 2026-11-18 af en afrundingsfejl ved vægge (boksen genskabt fra positionen lå 1 ulp inde i væggen, alfa 004 flaggede 14 gange). Kræver flere traces med blokke og live-test. Spis-hop-drop (Q) rettet 2026-11-18: 2 legit-traces, 0 fejl (før 14). Fra 2026-11-19 (denne PR): motoren gennemgået linje for linje mod 1.8.9-klientens kilde; hegn/mure/ruder forbinder nu som klienten (soul sand, slime, packed ice, spawner, blade, glowstone m.fl.), kakao og stempelhoved modelleret, kaktus/kage/låger i float, skub ud af blokke modelleret eksakt. Blokke klienten selv ændrer ved klik (dør/låge/lem, placering, spand) dømmes ikke, før serverens svar er behandlet. 9 traces med blokke: 0 legit-fejl. Nærkamp, mobs tæt på og eksplosioner dømmes (#121). Egen gravning (inkl. cobweb med WorldGuard) dømmes med begge tilstande, blok eller luft (denne PR). |
| JumpA | #98 | PR | Testet | NoJumpDelay: 1.8.9 venter 10 ticks, før en holdt hop-tast hopper igen; et normalt hop er 12 ticks i luften, så det gælder kun under lavt loft og i hjørner. Et hop i første tick efter landing inden for forsinkelsen kræver, at tasten blev sluppet og trykket i luften. Kun hop, PredictionA har bevist (ingen input uden hop ender der), tæller. Fejl fra det 17. sådanne hop i træk. Legit space-spam under 2-blok-loft: højst 16 i træk, 0 fejl; NoJumpDelay: 82 i træk, 87 fejl, 85 flags; virker også med /fly slået til (ikke flyvende). Kun alert. Kendt risiko: hop bundet til scroll-hjulet. |
| GroundSpoofA | #123 | Merged | Mangler traces | onGround=true hvor PredictionA beviser, at den sendte position er i luften (NoFall Spoof, også én gang pr. fald). Eksakt: positionen er reproduceret strengt (1E-5), og intet input med klientens onGround ender inden for tolerancen. Simulator: 0 på 73.093 strenge legit-ticks; NoFall 5.256 fejl, NoFall én gang pr. fald 725/1.050 fald (PredictionA ser ingen af dem). 0 på alle traces (15.273 dømte ticks). Kun alerts. Fra 2026-11-19 (denne PR): `mitigate` ("Giv faldskade", standard fra) giver faldskaden for det rigtige fald ved den landing motoren beviser, via serverens egen faldskade (Feather Falling m.m. virker). |
| GroundSpoofB | #123 | Merged | Mangler traces | onGround=false hvor positionen beviseligt landede (NoGround, ground-spoof Criticals kun i slag-tick: 290/584). Samme regel og målinger som A. Kun alerts. |
| NoFall | – | – | Simulator | Spoof → GroundSpoofA (beviser det med fysikmotoren), NoGround → GroundSpoofB, Packet → FlyA/FlyB/PredictionA/TimerA. Mangler NoFall-traces. |
| PingSpoofA | #53 | Merged | Mangler traces | Keep-alive besvaret efter en senere transaktion (eksakt TCP-rækkefølge, ingen timing). 0 fejl på 9.659 keep-alive-svar i alle 224 traces (inkl. Clumsy, Backtrack, FakeLag, Blink). Mangler PingSpoof-cheat-traces. |
| PingSpoofB | #53 | Merged | Mangler traces | Keep-alive-svar med id serveren aldrig sendte/allerede fik svar på. 0 fejl i alle traces. |
| BadPacketsA | #54 | Merged | Mangler traces | Egne transaktioner besvaret ude af rækkefølge, sprunget over eller aldrig sendt (eksakt, ingen timing). 0 fejl på 578.465 svar i alle 224 traces. Mangler cheat-traces, der dropper transaktions-svar. |
| BadPacketsB | #61 | Merged | Mangler traces | Transaktion ubesvaret > 1000 ms over floor, mens klienten tickede jævnt ("transaction disabler"). 0 legit-fejl på alle traces (legit-maks 689 ms); Slinky Blink In 2,0 s fanges (11/10). Mangler disabler-traces. Fra 2026-11-09: grænse 10 s (falske flag ved langsom/tabsramt downlink); Slinky In tages af BacktrackB. |
| BadPacketsC | #87 | Merged | Mangler traces | Pitch over ±90, slot uden for 0-8, slag på sig selv. Eksakt. 0 fejl på alle traces. Alerts, ban-vl 0. |
| BadPacketsD | #87 | Merged | Mangler traces | Samme rotation eller samme slot sendt igen (klienten sender kun ændringer). Eksakt. 0 fejl på alle traces. Alerts, ban-vl 0. |
| BadPacketsE | #87 | Merged | Mangler traces | 21+ bevægelsespakker i træk uden position (Freecam, C03-pakker). Eksakt. 0 fejl på alle traces. Alerts, ban-vl 0. |
| AutoFishA | (denne PR) | PR | Mangler traces | Stangen hevet ind højst 1 tick (og ≤110 ms) efter klienten hørte biddet (splash ved egen krog), tre gange i træk. Menneskelig lydreaktion er ≥150 ms. Ingen fiske-traces endnu. Alerts, ban-vl 0. |
| BadPacketsF | (denne PR) | PR | Mangler traces | To sprint- eller sneak-pakker i ét tick (NoStop). Eksakt. 0 fejl på alle traces. Alerts, ban-vl 0. |
| SpeedC | (denne PR) | PR | Testet | Sprintfart i et tick, klienten meldte "ikke sprint" (NoStop). 0 legit-fejl (traces + 160 simulator-runs); 2 velocity-cheat-traces flagger. Alerts, ban-vl 0. |
| WTapA | (denne PR) | PR | Testet | 7 af 10 sprint-resets stopper ≤1 tick efter slaget og starter næste tick. Legit maks 5/10; Vape Reset sprint 9-10/10 bekræftes på 4 traces. Alerts, ban-vl 0. |
| BlockHitA | (denne PR) | PR | Mangler traces | Blokerede (server) gennem slag under et eget pakke-hold (150 ms-2 s, svar >150 ms over floor ≤80 ms), slap og slog i burstet; 3. episode inden for ~25 s bekræftes. 0 fejl på alle traces; kun simuleret. Alerts, ban-vl 0. |
| BadPacketsG | (denne PR) | PR | Mangler traces | Sprinter stadig ved tick-slut, mens den blokerer med sværd (1.8.9 stopper sprint i samme tick; kun C09/vindues-klik næste tick undskylder). Eksakt. 0 fejl på 191 traces (250 sværd/bue-brug). Fanger NoSlow der beholder sprint. Alerts, ban-vl 0. |
| BadPacketsH | (denne PR) | PR | Mangler traces | Slag, sving, grave eller klik i verden med et vindue bevist åbent (C16/klik efter sidste S2E). Eksakt. 0 fejl på 191 traces (1.738 ticks med åbent vindue). Inventory-KillAura/AutoArmor. Alerts, ban-vl 0. |
| ClientA-D | (denne PR) | PR | Mangler live-test | Brand (`MC\|Brand`) med forbudt navn (A), forbudt Forge-mod fra modlisten via FML-probe (B), forbudt plugin-kanal (C), brand passer ikke til klienten (D: vanilla med Forge-kanaler, Forge-brand uden, to brands, mangler). Klientens eget ord: indicium, ikke bevis. Kun alerts, ban-vl 0. Unit-tests; traces har ingen plugin-beskeder. |
| NukerA | (denne PR) | PR | Mangler traces | START/FINISH på 2+ forskellige blokke i ét tick (1.8.9 graver kun den valgte blok). Eksakt. 0 fejl på 257 traces (1.700+ grave-ticks inkl. FastMine/Haste/Eff V). Ingen Nuker-traces. Alerts, ban-vl 0. |
| ChestStealerA | (denne PR) | PR | Mangler traces | Første klik i en kiste ≤1 tick og ≤110 ms efter klienten håndterede den, 3 i træk. Ingen traces med kister endnu; kun unit-tests. Alerts, ban-vl 0. |
| ChestStealerB | (denne PR) | PR | Mangler traces | 4+ shift-klik på forskellige felter i ét tick (ikke shift-dobbeltklik). 0 fejl på traces (legit maks 2). Alerts, ban-vl 0. |

**Via-klienter (1.7 via ViaRewind, 1.9+ via ViaVersion):** får kun ReachA/B og HitboxA/B (bag `SteadyTickGate`).
Alle andre checks springes over for dem. Foxtrotplayer-trace (1.9+, 2026-10-26): ReachA 213 flags. Mangler legit
1.7- og 1.9+-traces.

Ikke checks, men i `main`:

| Funktion | PR | Kode | Test |
|---|---|---|---|
| Anti-ESP / anti-Nametags | #14 | Merged | Live-testet, virker |
| `/ac menu` | #3, #5 | Merged | Live-testet |
| Sværd-block-fix | #20 | Merged | Mangler traces |
| Annullér lag-slag (`mitigation.cancel-lagged-hits`, standard fra) | #55 | Merged | Replay: 0 legit-slag droppet i 224 traces; 5-385 slag droppet pr. Backtrack/FakeLag/LagRange-trace. Mangler live-test |
| CPS-grænse for slag (`mitigation.cps-cap`, standard fra, grænse 17) med chatbesked | (denne PR) | PR | Unit-tests; mangler live-test |
| Auto-ban (ban-VL pr. check, standard fra), annullér slag og setback ved bekræftet snyd (standard til) | (denne PR) | PR | Kun bekræftede overtrædelser; corpus: 0 bekræftede på legit. Mangler live-test |
| Violation-historik + `/ac lookup <spiller>` og Spillere-side i menuen (også offline) | (denne PR) | PR | Unit-tests; mangler live-test |
| Auto-ban simpel (ban-VL pr. check, bekræftede eller alle flags) og avanceret (point pr. check, halveringstid, kombinations-bonus), tempban-eskalering, huskes på tværs af rejoins | (denne PR) | PR | Unit-tests (`BanTrackerTest`); mangler live-test |
| Snyd-vurdering: flag-sikkerhed pr. alert (tier bevis/valideret/test × alvor × forbindelse) og spiller-% (høj kun når flere validerede checks er enige) i alerts, `/ac info`, `/ac lookup` | #88, (denne PR) | PR | Corpus: 0 % på alle 24 legit; én familie højst 75 %, test-checks højst 35-50 %, to validerede familier 94-97 %; timer-hastighed ±0,04x. Mangler live-test |
| Timer-mitigation: drop movement-pakker ud over realtid (`mitigation.timer-drop`, standard til) | (denne PR) | PR | Simulator: 1,02-3x timer beholder realtid, 0 legit droppet; corpus 0 TimerA-legit-fejl. Mangler live-test |
| Auto-replay ved bekræftet flag (`replay.*`, standard til, vurdering ≥50 %), `/ac replays`, menu | (denne PR) | PR | `ReplayRecorderTest`: udklip af rigtig trace afspilles med identiske slag; hukommelse begrænset. Mangler live-test |
| ClaudeConfig-preset (`/ac preset ClaudeConfig`, menu) | (denne PR) | PR | Hele corpus afspilles også under ClaudeConfig: 0 legit-fejl, alle cheats rejst. Mangler live-test |
| Ban-waves (`punishment.ban-wave`, standard fra): auto-bans i kø, udføres samlet hvert interval + tilfældig forsinkelse, gemt ved genstart; `/ac banwave`, menu. Discord-webhook (`discord.*`, standard fra): alerts samlet, bans og waves, rate-limited på egen tråd | (denne PR) | PR | Unit-tests (`BanWaveTest`, `DiscordPayloadTest`); mangler live-test |

Ikke startet (fra trace-listen, del B): Jesus, Spider, FastLadder, FastEat/FastBow, AutoArmor.
