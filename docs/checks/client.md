# Client (ClientA-I)

Hvad klienten selv siger om sig selv i plugin-beskeder (`C17 CustomPayload`). Alt kan forfalskes af en cheat, så et
fund er et **indicium, ikke et bevis**: hvert fund rapporteres én gang (alert + `violations.log`), intet bekræftes
alene, ingen ban (`ban-vl 0`), ingen mitigation.

| Check | Hvad | Kilde |
|---|---|---|
| ClientA | Brandet indeholder et forbudt navn (`client.forbidden-brands`). | `MC\|Brand`, sendes én gang af `NetHandlerPlayClient.handleJoinGame`. Vanilla/OptiFine: `vanilla`, Forge: `fml,forge`. |
| ClientB | Forge-modlisten har en forbudt mod (`client.forbidden-mods`, del af mod-id). | `FML\|HS` ModList (discriminator 2), svar på vores probe. |
| ClientC | En forbudt kanal registreret (`REGISTER`) eller brugt (`client.forbidden-channels`). | `REGISTER` (NUL-adskilt) og kanalnavnet på hver besked. |
| ClientD | Brandet passer ikke til klienten. | Se nedenfor. |
| ClientE | Klienten joinede med en anden protokol end 1.8 (47) gennem ViaVersion/ViaRewind. Rapporteres én gang pr. join. | PacketEvents' klientversion ved login. |
| ClientF | Forge-versionen i modlisten hører til en anden Minecraft-version end protokollen, klienten joinede med. | `Forge <version>` i `FML\|HS` ModList mod protokollen. |
| ClientG | Indstillingspakken er ikke skrevet af 1.8.9, eller kom aldrig. | `C15 ClientSettings`, se nedenfor. |
| ClientH | Brandet nævner en klient (Lunar), hvis egen kanal aldrig kom: lånt brand. | `client.brand-channels` mod `REGISTER`. |
| ClientI | Fundene A-H tilsammen når `client.score-threshold` point: én alert med alle grunde, også til Discord. | Sum af point. |

ClientD-grunde (hver højst én gang pr. session):
- `vanilla` som brand, men `FML|HS` registreret (Forge, der skjuler sig).
- `fml,...` som brand, men `FML|HS` aldrig registreret 100 ticks efter brandet (falsk Forge-brand, fx ClientSpoofer).
  Forge 1.8.9 registrerer kanalen ved login success, altså før brandet.
- Vanilla stavet anderledes (`Vanilla`, `vanilla `): vanilla sender præcis `vanilla`.
- To forskellige brands i samme forbindelse. Klienten sender brandet ved hver JoinGame; en proxy (Velocity) sender
  JoinGame igen ved serverskift, så samme brand gentaget er legit og dømmes ikke (rettet 2026-11-28, Lunar bag proxy).
- Tomt, over 128 tegn, kontrol- eller farvetegn (`§`), eller ikke en gyldig 1.8-streng.
- Ingen brand 100 ticks efter første tick, kun for native 1.8-klienter (Via-klienter dømmes ikke).
- Ødelagt Forge-modliste (VarInt/strenge passer ikke, over 512 mods).

## Skjulte og forfalskede klienter (ClientG, ClientH, ClientI)
En cheat, der vil gemme sig for staff, sender et legit brand (`vanilla`, `lunarclient:...`) og ingen forbudte kanaler.
Det, den sjældent rammer præcis, er resten af det, den rigtige klient sender ved join. Kun 1.8-klienter (protokol 47)
dømmes af G og H; en Via-oversættelse skriver sine egne værdier.

ClientG-grunde (hver højst én gang pr. session):
- Locale er ikke en sprogkode: 2-3 bogstaver, `_`, 2-3 bogstaver (`en_US`, `fil_PH`, `qya_AA`; store/små ligegyldigt).
  1.8.9 sender koden fra sproglisten; tom eller fri tekst kommer kun fra en pakke, klienten ikke selv har bygget.
- View distance uden for slideren 2-32 (`GameSettings.Options.RENDER_DISTANCE`, 32 på 64-bit Java og OptiFine).
- Skin-parts med bit 7 sat: `EnumPlayerModelParts` har 7 dele (bit 0-6). Pluginet gemmer nu den rå byte.
- Ingen `C15` 100 ticks efter join: `NetHandlerPlayClient.handleJoinGame` sender altid indstillingerne lige før
  brandet. Pakker før sessionen findes, gemmes som plugin-beskederne.

ClientH: brand indeholder venstre side af et par i `client.brand-channels` (standard `lunarclient=lunar`), men ingen
registreret kanal indeholder højre side 100 ticks efter brandet. Lunar registrerer `lunar:apollo` (ældre
`Lunar-Client`/`lunarclient:pm`) ved hvert join; en cheat, der låner Lunars brand for at se legit ud, gør det ikke.

ClientI: point pr. fund (A/B/C/F 3, H 2, hver D- og G-grund 1, E 0). Ved `client.score-threshold` (standard 3) én
alert pr. session med alle grunde indtil da (højst 8). Den sendes til Discord (`discord.alerts`), også når
`discord.confirmed-only` er slået til. Ingen ban, ingen mitigation. `score-threshold: 0` slår ClientI fra.

Ikke med: GCD/sensitivitet som fingeraftryk af bestemte cheat-klienter (ingen målte data at sammenligne med; Aim-checksene
dækker selve rotationerne), og alt, der kræver at se klientens skærm eller proces. Injicerede cheats i en legit klient
sender præcis den legit klients pakker og fanges kun af adfærds-checksene.

## Version (ClientE, ClientF, `client-version.kick`)
Via-klienter (1.7 via ViaRewind, 1.9+ via ViaVersion) dømmes kun af ReachA/B og HitboxA/B, fordi resten bygger på
1.8.9-fysik og -pakker. Det er et hul: en cheat-klient med indbygget versionsskifter (ViaMCP i fx Rise, LiquidBounce og
Raven-forks) kan joine som 1.7 eller 1.9+ og slippe for alle andre checks.
- **ClientE** viser staff hver sådan join (alert + `violations.log`), så de kan se, hvem der spiller uden om checksene.
- **ClientF** fanger versionsskifteren på Forge-klienter: Forge sender sin egen version i modlisten (10.12/10.13 =
  1.7, 11.14/11.15 = 1.8, 12-14 = 1.9-1.12). En 1.8.9-Forge (11.15) på en 1.7- eller 1.9+-forbindelse er en
  1.8.9-klient, der udgiver sig for at være en anden version. Ukendt eller manglende Forge-version dømmes ikke.
  Kræver `client.forge-mod-list: true`.
- **`client-version.kick`** (standard fra): kicker alle klienter, der ikke er 1.8.x, med `client-version.kick-message`
  (`anticheat.bypass` undtaget). Det lukker hullet helt på en server, der kun er til 1.8.9.

Kendte falske positiver: ClientE er ikke snyd i sig selv (en legit 1.7- eller 1.20-spiller giver også ClientE); derfor
kun alert og ban-vl 0. ClientF kræver en modliste fra en anden version end forbindelsen, hvilket en legit klient ikke
sender.

## Forge-modlisten
Serveren starter aldrig Forge-handshaket, så Forge-klienten kører i vanilla-mode. Efter klientens første tick (join
game er håndteret) sender pluginnet `HandshakeReset` (-2) og `ServerHello` (0, protokol 2, dimension 0) på `FML|HS`,
kun til klienter, der registrerede `FML|HS`. Forge svarer med `ClientHello` og `ModList`. Ingen server-modliste
sendes bagefter, så FML sammenligner aldrig mods og kicker ikke; klienten venter bare på et handshake, der ikke
fortsætter. Slås fra med `client.forge-mod-list: false`. Kun beskedformatet fra Forge 1.8.9 `FMLHandshakeMessage`
(protokolfakta), ingen kode kopieret.

Beskeder, der kommer før spillerens session findes (Forge `REGISTER` ved login), gemmes (højst 16 pr. forbindelse) og
gives til checket med første pakke.

## Visning
- `/ac info <spiller>`: linjen `client:` med gæt (Vanilla/OptiFine, Forge, Lunar Client, LabyMod, Badlion, 5zig,
  Hyperium), brand, antal Forge-mods, kanaler og antal fund pr. check.
- Konsollen: `<spiller> client: ...` når brandet og når modlisten kommer.
- Alerts: hvert fund har hele klient-linjen med.

## Standardlister
Brands og mods er navne på kendte 1.8 cheat-klienter/-mods (wurst, liquidbounce, sigma, vape, xray, freecam, ...).
Kanaler: `wdl|` (World Downloader) og de samme cheat-navne. Injicerede cheats (Vape i Lunar/Forge) ændrer hverken
brand, mods eller kanaler, så de fanges af de andre checks, ikke her. Listerne er en start; tilføj det, serveren vil
forbyde.

## Kendte falske positiver
- ClientG view distance: en hånd-redigeret `options.txt` med `renderDistance:64` (klienten klemmer ikke værdien ved
  indlæsning). ClientG locale: en klient-mod, der sender sit eget sprogformat. Ikke set.
- ClientH: en Lunar-version, der ikke registrerer en kanal med "lunar", eller en proxy, der sluger `REGISTER`. Ret
  `client.brand-channels` eller fjern parret.
- En legit klient med et brand/mod-id, der indeholder et mønster (fx en mod med "cheat" i navnet). Ret listen.
- ClientD "ingen brand": hvis en proxy (BungeeCord) sluger brandet. Ikke set; slå ClientD fra, hvis det sker.
- Bag BungeeCord med `forge_support` håndterer proxyen selv Forge-handshaket; probe-svaret kan udeblive (ingen
  dom, kun "Forge mod list not answered" i info).

## Testet
- `ClientChecksTest`: ClientE (Via-klient én gang, 1.8 og ukendt version aldrig), ClientF (1.8.9-Forge som 1.7 og
  1.9.4, 1.7-Forge på 1.8, Forge af egen version 1.7/1.8/1.12 og ukendte versioner giver 0), vanilla, Forge med modliste, forbudt mod/kanal/brand, spoof-grundene, Via-klient uden brand,
  ødelagt modliste, Lunar-label.
- `ClientChecksTest` (2026-12-04): ægte sprogkoder, 2 og 32 chunks og alle 7 skin-dele giver 0; tom/fri locale,
  0/64 chunks og bit 7 giver hver én ClientG; manglende C15 kun for 1.8-klienter; Lunar med `lunar:apollo` 0, uden
  ClientH efter præcis 100 ticks; score (G+H, tre G-grunde, forbudt brand) giver én ClientI, aldrig to; Via-version
  alene giver 0 point; `score-threshold: 0` slår den fra.
- Traces gemmer ikke plugin-beskeder, så corpus kan ikke afspille checket. **Mangler live-test** med vanilla,
  OptiFine, Forge (med og uden mods), Lunar og Badlion: især at Forge-proben giver modlisten og ikke forstyrrer
  klienten.
