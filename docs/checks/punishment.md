# Punishment: annullér slag, setback og auto-ban

Kun **bekræftede** overtrædelser (buffer ≥ threshold) straffes. Koden ligger i `CheckService.punish` (netværks-tråd,
O(1), ingen allokering før et ban), `WallService.guard` (setback på main-tråden) og `Punishments` (indstillinger pr.
check).

## Pr. check (`checks.<id>`)

| Nøgle | Standard | Virkning |
|---|---|---|
| `mitigate` | `true` | Kamp-checks: spillerens slag droppes i `mitigation.cancel-hits-ms`. Bevægelses-checks: setback. |
| `ban-vl` | `20` | Simpel mode: bekræftede overtrædelser (eller alle flags med `punishment.simple.count-flags`) af checket før ban. 0 = aldrig. |
| `ban-weight` | `25`/`15`/`0` | Avanceret mode: point pr. bekræftet overtrædelse. 25 for eksakte checks (Reach, HitboxA, KillAuraA/B, CriticalsA/B, FlyA, PingSpoof, BadPacketsA, FastPlaceB, TimerA), 0 for log-only/uden ban (KnockbackDisplace, BlinkA, Step, FastPlaceA, Scaffold), ellers 15. |

Setback: TimerA, SpeedA/B, FlyA/B, NoSlowA, InventoryWalkA, BlinkA/B. Ingen mitigation: FastBreakA (bruddet er sket).
Alle andre (Reach, Hitbox, KillAura, Wall, Backtrack, FakeLag, TimerB, Velocity, AutoClicker, Criticals, KeepSprint,
KnockbackDelay/Displace, PingSpoof, BadPackets): annullér slag.

## Globalt

| Nøgle | Standard | |
|---|---|---|
| `mitigation.cancel-hits` | `true` | Slå slag-annullering til/fra for alle checks. |
| `mitigation.cancel-hits-ms` | `2000` | Hvor længe slag droppes efter seneste bekræftede kamp-check. |
| `mitigation.cps-cap` | `false` | CPS-grænse: et slag, der er klik nr. `cps-cap-limit`+1 eller mere inden for det seneste sekund klient-tid (20 klient-ticks, så lag og pakke-bursts aldrig hæver tallet), droppes, og spilleren får "Dine hits tæller ikke over N CPS - klik under N CPS" i chatten (højst hvert 3. s). Ikke et check: intet flag. Kun 1.8-klienter. Rammer legit spillere, der klikker hurtigere end grænsen (legit corpus max 18,6 klik/s over 5 s) - det er meningen. |
| `mitigation.cps-cap-limit` | `17` | Grænsen (5-40). Menu: Indstillinger → CPS-grænse (klik til/fra, højreklik +1, shift-klik -1). |
| `mitigation.setback` | `true` | Slå setback til/fra for alle checks. |
| `punishment.auto-ban` | `false` | Auto-ban til/fra. |
| `punishment.mode` | `simple` | `simple` eller `advanced` (se nedenfor). |
| `punishment.simple.count-flags` | `false` | `true`: hvert flag (hver alert) tæller mod `ban-vl`, ikke kun bekræftede. |
| `punishment.advanced.ban-score` | `100` | Ban ved denne score. |
| `punishment.advanced.half-life-minutes` | `10` | Scoren halveres så ofte. |
| `punishment.advanced.flag-factor` | `0.0` | Andel af `ban-weight` et ubekræftet flag giver. |
| `punishment.advanced.combo-bonus` | `0.25` | Ekstra pr. anden check-familie i scoren (højst 3). |
| `punishment.memory-minutes` | `30` | Tællere og score huskes på tværs af rejoins, til spilleren har været uden flag så længe. |
| `punishment.ban-minutes` | `15` | Auto-ban varer så mange minutter (Bukkits banliste med udløb). 0 = permanent via `ban-command`. Bruges når `escalation` er tom. |
| `punishment.escalation` | `[]` | Minutter for 1., 2., 3. ... auto-ban af samme spiller; sidste værdi gælder alle senere, 0 = permanent. Tidligere bans tælles fra historikken (ellers denne oppetid). Fx `[60, 1440, 10080, 0]`. |
| `punishment.ban-command` | `ban {player} [AntiCheat] Unfair advantage ({check})` | Permanent ban. `{player}`, `{check}`, `{vl}` (antal eller score), `{detail}` (seneste bevis, fx `ray 3.412 > 3.0`), `{reason}` (fx `score 104: ReachA 60, KillAuraD 44`). |

## Auto-ban: simpel og avanceret (`BanTracker`, core)

- **Simpel:** et check, der når sin `ban-vl`, banner. Fx ReachA `ban-vl: 10` = ban ved 10. bekræftede Reach (eller
  10. Reach-flag med `count-flags: true`).
- **Avanceret:** én score pr. spiller. Bekræftet overtrædelse: `+ban-weight`; ubekræftet flag:
  `+ban-weight * flag-factor`. Scoren halveres hver `half-life-minutes`, så spredte flag aldrig bliver til et ban,
  mens et udbrud gør. Et flag fra en anden familie end dem, der allerede er i scoren (≥ 1 point), tæller
  `1 + combo-bonus` pr. anden familie (højst 3): snyd rammer sjældent kun én familie. Standard: 4 bekræftede Reach
  inden for sekunder = ban; 7 statistiske (fx Velocity) = ban, men kun 5, hvis de kommer fra tre familier.
- Begge: tællere/score huskes pr. UUID på tværs af rejoins (`memory-minutes`) og nulstilles efter et ban. Kun når
  auto-ban er til. O(1) pr. flag i simpel, O(antal checks) i avanceret, ingen allokering før et ban; trackere for
  spillere uden flag i `memory-minutes` fjernes, når nogen logger ud.
- Eskalering: ved ban slås spillerens tidligere bans op i historikken (off main-thread), og længden vælges fra
  `escalation`. `anticheat.bypass` tjekkes først.
- Ban-beskeden viser modens årsag (`ReachA 10 VL` eller `score 104: ReachA 60, KillAuraD 44`), nummer
  (`2. auto-ban`) og seneste bevis. `/ac info <spiller>` viser score/tællere og eskalering.

`anticheat.bypass` (standard ingen): aldrig ban eller setback; slag annulleres stadig.

## Ban-waves

`punishment.ban-wave.enabled` (standard fra). En auto-ban-dom udføres ikke med det samme, men sættes i kø; alle i køen
bannes samlet ved næste wave. Snyderen kan ikke se, hvilket check eller hvilket øjeblik der fangede dem, og samler mere
bevis indtil da. Mitigation (annullerede slag, setback) kører som normalt i ventetiden.

- Tidsplan: næste wave = forrige + `interval-minutes` (60) + tilfældig 0..`random-minutes` (30). Et ban, der kom i kø
  under `min-queue-minutes` (10) før wavet, venter til det næste.
- Én post pr. spiller: en ny dom, mens spilleren står i kø, opdaterer kun grunden (ikke kø-tiden).
- Eskalering (antal tidligere bans) og `anticheat.bypass` læses ved selve wavet.
- Køen og tiden for næste wave gemmes i `plugins/AntiCheat189/banwave.txt` (skrives på log-tråden, temp-fil + rename)
  og overlever genstart. Slås ban-waves fra, beholdes køen og køres stadig ved næste wave. Højst 1000 i kø; derover
  bannes med det samme.
- `/ac banwave` (kø og næste wave), `run` (alle nu), `cancel <spiller>`, `add <spiller> [grund]` (manuelt, kører ved
  næste wave), `clear`, `on|off`. Menu: Indstillinger → Ban-waves (klik til/fra, shift-klik kør nu).

## Discord-webhook

`discord.enabled` + `discord.webhook-url` (standard fra). Én daemon-tråd poster; spil- og netværkstråde lægger kun en
streng i en begrænset kø (40 alerts, 32 ban-beskeder; overløb tælles og nævnes).

- Alerts: samme linje som chat-alerten (efter `alerts.cooldown-ms`), samlet i én besked hver `batch-seconds` (10).
  `confirmed-only` (standard til) og `min-player-percent` filtrerer. Vurderings-stigninger sendes også.
- Bans: embed ved kø-sætning, ved hvert ban (grund, sidste flag, ban nr.) og ved hver wave (navne).
- Rate-limit: højst én post pr. 2 s; HTTP 429 pauser i `retry_after`. 401/403/404 stopper posting til `/ac reload`.
- `allowed_mentions` er tom: et spillernavn kan aldrig pinge @everyone. Kun https-URL'er.
- `/ac discord` (status), `test`, `on|off`. Menu: Indstillinger → Discord-webhook.

## Setback

- Sikker position: hvert server-tick, når spilleren står på jorden (klientens onGround), ikke flyver, ikke rider, og
  intet bevægelses-check har fejlet (bekræftet eller ej) i 1 s. Bevægelses-checks dømmes i samme tick før positionen
  flyttes, så en fejlet bevægelse aldrig bliver sikker. Et onGround-spoof fejler FlyB og holder positionen.
- Setback: teleport til den sikre position med spillerens nuværende yaw/pitch (S08 med absolutte koordinater nulstiller
  klientens motion). Kun i samme verden; uden sikker position sker intet.
- Én genbrugt `Location` pr. tick; et setback allokerer én.

## Kendte falske positiver og test

- Corpus (`CorpusTest`): 0 fejlede (og derfor 0 bekræftede) overtrædelser på alle legit-traces (ping 0-340 ms, jitter,
  Clumsy-tab) for alle checks undtagen TimerA/B, WallA og WallC, som ikke afspilles på legit-traces. SpeedB og FlyB
  kræver blokke og er kun testet med simulator: start med `mitigate` fra på dem, hvis live viser fejl.
- Auto-ban er fra som standard. Testspillere med cheats skal have `anticheat.bypass` eller have auto-ban slået fra.
- Avanceret mode med `flag-factor > 0` tæller også ubekræftede flag; corpus har 0 legit-flag på alle checks, der
  afspilles (Timer, WallA/C, SpeedB og FlyB afspilles ikke på legit).
- Mangler live-test.
