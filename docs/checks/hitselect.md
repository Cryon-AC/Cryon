# HitSelect

## HitSelectA: stille i hele skade-pausen, slag præcis når den slutter

**Snydet.** En 1.8-server giver kun skade og knockback, når målets `hurtResistantTime` er nede på 10 (halvdelen), så
de næste 9 ticks efter et slag, der lander, er klik spildt. Et HitSelect-modul (Slinky Burst, Raven) aflyser alle klik i
den periode (hele klikket, intet sving) og lader det næste igennem. Resultat: klienten er helt stille i 9 ticks efter
hvert slag, mens målet er inden for rækkevidde, og første klik kommer i tick 10-12.

**Sample.** Et slag lander (klientens egen model, som modulets): et angreb på et mål, hvis sidste landede slag fra
spilleren er 10+ klient-ticks gammelt. Det tæller kun, mens målet med sikkerhed (alle lag-grene) er inden for 3 blokke af
øjet i tick 1-9, så en klikker ville have haft noget at slå. Første klik eller slag afgør det: *tidligt* før tick 10,
*til tiden* i tick 10-12, ellers sent.

**Dom.** Når de seneste 20 samples ikke har ét tidligt og mindst `margin` (18) til tiden, fejler hvert 5. sample
(vægt 1, threshold 2,5, decay 0,5 pr. sample der ikke holder): bekræftet efter ca. 30 landede slag i træk (~15 s kamp).
Ticks tælles fra flying-pakker, så ping og jitter flytter dem ikke.

**Målt (2026-11-23).** 0 fejl på 5.188 samples i alle project-traces og corpus. Højeste legit: 16 af 20
(`keepsprint-vape-retain1.0-resetoff`, the owner der bevidst slog én gang pr. knockback for at måle sprint). Hænder, der
klikker, rammer dødtiden næsten altid (spam-klik: tidligt i 1-2 ticks); hænder, der timer bevidst, rammer tick 9 eller
13+ nu og da. Simuleret HitSelect over 12 CPS clicker og over en hånd på 8 CPS: bekræftet. Ingen HitSelect-trace endnu.

**Ikke fanget.** Modulets "Use server attack time" (venter på serverens S19, så pausen bliver 10 + ping ticks) og
Criticals-mode (venter til man falder) giver første klik senere end tick 12; begge er stadig stille i hele pausen.
Kræver traces for at sætte en ping-afhængig grænse uden falske positiver. Moduler, der kun dropper slag-pakken og
sender svinget, kan ikke dømmes eksakt endnu: serverens sigte-model gav sving uden slag midt på målet (1,5 blok inde)
i legit-traces.

**Kendte falske positiver (teoretisk).** En hånd, der bevidst slår præcis én gang pr. knockback og aldrig er for
tidlig i 20 slag i træk. Kun alerts (ban-vl 0).
