# Kampprofil (`/ac profile <spiller>`)

Ikke et check: en langtidsprofil pr. spiller til staff, samlet over alle sessioner og sammenlignet med serverens andre
spillere. Den giver aldrig alerts, kicks eller bans. En closet-cheat, der holder sig under alle grænser i hver enkelt
session, flytter stadig sine andele væk fra resten af serveren over tid.

## Hvad tælles (pr. session, `CombatProfile`)

- **Træf og rækkevidde:** hvert dømt slag i survival (`AttackResult` OK) med den korteste legitime ray-afstand, i
  spandene <2,0, 2,0-2,5, 2,5-2,8, 2,8-2,9, 2,9-3,0 og >3,0. Hovedtallet er **andel træf på 2,8+ blokke**.
- **Træfsikkerhed i kamp:** slag-pakker pr. venstreklik (uden grave- og place-sving) i op til 40 ticks efter et slag.
  En aura rammer næsten hvert klik.

- **Sigte ved træf:** vinklen mellem slagets yaw og retningen til målets midte (målt på 1,5-6 blokke), i spandene
  <1°, 1-3°, 3-10° og 10°+. Hovedtallet er **andel under 1°**.
- **Klik i kamp:** venstreklik pr. sekund i de 40 ticks efter et slag.
- **Knockback taget:** for hver afgjort vandret knockback (VelocityChecks) hvor stor en del af den, klienten flyttede sig
  langs den i det bedst passende tick (0-150 %). Gennemsnittet over alle knockbacks.

Når sessionen slutter, lægges tallene til spillerens totaler i `plugins/AntiCheat189/profiles.dat` (én fil, ca. 160 bytes
pr. spiller, version 3 siden 2026-11-23; version 1- og 2-filer læses stadig, skrevet af historik-tråden hver 30. s og ved stop). Spillere ældre end `history.retention-days` slettes.

**Normal ping (fra 2026-11-23):** hver session med mindst 600 transaction-svar (ca. et minut) gemmer sin median-ping.
Gennemsnittet over spillerens sessioner hentes ved join og står i alerts fra Backtrack, FakeLag, Blink, PingSpoof og
KnockbackDelay som `ping 240ms ±12 (normalt 45ms)`: en spiller, der pludselig ligger langt over sin egen normal, er
mistænkelig; en, der altid har høj ping, er det ikke. Sessioner uden kamp gemmes nu også (kun pingen).

**Jævne hurtige klik (fra 2026-11-23, version 4):** antal klikvinduer (100 intervaller) på 12,5+ CPS og hvor mange
af dem der højst har 2 afvigende huller. AutoClickerF dømmer andelen over alle sessioner (se `autoclicker.md`);
`/ac profile` viser den rød over grænsen (fra 600 vinduer).

## Sammenligning

`/ac profile` viser fordelingen, andelen på 2,8+ og træfsikkerheden og hvor mange procent af serverens andre spillere
(med mindst 300 træf) der ligger lavere. 95 %+ vises gult, 99 %+ rødt. Under 300 træf står tallene som usikre. En online
spillers nuværende session tæller med.

## Målt på corpus

Andel træf på 2,8+ blokke pr. trace med mindst 100 træf:

| Gruppe | Andel 2,8+ |
|---|---|
| Legit (28 traces, 4.201 træf) | 10 % samlet, 6-25 % pr. trace (25 % ved 200 ms ping) |
| Reach-cheats (6 traces) | 29 % samlet; 3,25-reach 17-24 %, 3,36+ 28-59 % |
| KillAura 360 / Hitbox | 66-72 % |

Andelen på 2,9-3,0 alene skiller ikke (legit med 200 ms ping 22 %), derfor bruges 2,8+. Closet-reach (3,1-3,25) ligger
i samme område som legit med høj ping: profilen er et indicium til at vælge, hvem staff skal se på eller trace, aldrig et
bevis. Høj ping giver længere træf, så sammenlign med pingen i `/ac lookup`.

### Sigte, klik og knockback (2026-11-22, alle 144 traces, `ProfileStatsTest`)

| Tal | Legit | Cheats |
|---|---|---|
| Træf under 1° fra midten | 11-27 % (68-99 % mod et mål, der står stille) | Vape KillAura 360 6 %, Drip/Vape reach 9-27 % |
| Klik i kamp | 9-12,5 CPS | autoclickere 14-24 CPS, Vape fakelag 15 |
| Knockback taget | 60-73 % (spilleren går mod modstanderen); ~100 % når man står stille | velocity-cheats 1-28 % |

Sigtet skiller ikke alene: Vapes aura sigter ikke på midten. Det vises, fordi en aura uden randomisering ligger tæt på
100 %, men er det svageste af tallene. Knockback-andelen er den stærkeste: under 40 % over 50+ knockbacks er ikke set
legit. Kun de 15 traces med knockback har et tal (ældre traces har ingen S12).

