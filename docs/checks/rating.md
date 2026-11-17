# Snyd-vurdering (cheat rating)

Hvor sikker anticheatet er på, at en spiller snyder, 0-100 %. Kun til staff: vises i alle alerts, i `/ac info`,
`/ac lookup` og skrives i `violations.log` og historikken. Bruges **aldrig** til straf (auto-ban har sin egen
`BanTracker`). Kode: `core/.../rating/` (`CheatRating`, `Severity`, `LinkQuality`, `CheckProfile`) og
`CheckService.onViolation`.

## To tal i hver alert

```
[AC] Spiller failed ReachA x6 ! høj (...) ping 40ms ±3 | flag 95% sikkert, spiller 77%
[AC] alfa failed KillAuraE x95 ! [test] middel (...) ping 16ms ±10 lagger nu (7 spikes) | flag 32% sikkert, spiller 24%
[AC] Spiller failed TimerA x2 grænse 1.02x (mulig målefejl) (...) | flag 15% sikkert, spiller 3%
```

- **Flag X % sikkert**: hvor sandsynligt det er, at netop dette flag er ægte snyd og ikke lag, målefejl eller en fejl
  i checket (`CheckProfile.flagTrust`):
  `tier × alvor × (bekræftet ? 1 : 0,6) × forbindelse × (lag-følsom ? 0,8 : 1)`.
- **Spiller Y %**: alle flag lagt sammen over tid (se Model). Høj kun når flere uafhængige, validerede checks er enige.

| Tier | Flag-loft | Familie-loft | Checks |
|---|---|---|---|
| Bevis | 95 % | 75 % | ReachA/B, HitboxA/B, KillAuraA/B, TimerA, PingSpoofA/B, BadPacketsA |
| Valideret | 80 % | 60 % | KillAuraD, TimerB, Backtrack, FakeLag, BlinkB/C/D, Velocity, AutoClickerA/B/C, KeepSprint, KnockbackDelay, FastBreakA |
| Test `[test]` | 40 % | 35 % | Alle andre, og alle nye checks indtil traces har målt dem (KillAuraE, BadPacketsB-H, WTap, SpeedC, AutoFish, BlockHit, Prediction, Phase, Wall, ...) |

Alvor: grænse 0,4, lav 0,75, middel 0,9, høj 1,0. Mønster-checks i test-tier kaldes aldrig "høj".

## Alert-felter

```
[AC] Spiller failed TimerA x40 ! høj 2.02x (tick 61ms ahead of real time) ping 80ms ±12 | flag 95% sikkert, spiller 75%
[AC] Spiller vurderes nu 94% (sandsynlig snyd): Reach 75%, Hitbox 75%
```

- **Alvor** pr. flag: `grænse` / `lav` / `middel` / `høj`, målt mod den størrelse, hvor checket selv giver et flag
  fuld vægt (dets `FULL_WEIGHT_AT`): under 10 % af den = `grænse (mulig målefejl)`, 10-40 % lav, 40-100 % middel,
  derover høj. Mønster- og protokol-checks (KillAuraA/B, Wall, BlinkC/D, ...) har ingen størrelse: middel før
  buffer-tærsklen, høj efter.
- **Timer-hastighed**: hvert TimerA-flag er ét ekstra tick, så flag pr. sekund / 20 = hvor meget hurtigere uret går
  (målt over 2-4 s). Afvigelse under 3 % = grænse, under 8 % lav, under 25 % middel, ellers høj.
- **Forbindelse** (fra egne transactions, O(1) pr. svar): `±` er jitter (middelafvigelse af RTT). En *lag-spike* er
  et svar mere end `max(75 ms, RTT/2)` over den udglattede RTT; svar inden for 1 s er samme spike. TCP mister aldrig
  pakker, så packet loss ses som netop sådan en spike (retransmit). `lagger nu` = spike inden for 3 s eller en
  transaction der venter længere end normalt; `ustabil` = tidligere spikes de sidste 1-2 min eller jitter > 40 ms.
- Farver: grøn < 20 %, guld < 50 %, rød < 80 %, mørkerød derover. Når spiller-% stiger forbi 50/80/95 % kommer en
  ekstra linje med de familier, der bærer den (`rating.alerts`).

## Model (spiller-%)

Hvert flag lægger sin flag-sikkerhed (bekræftet 1, ubekræftet 0,3 af den) til sin familie, holdt adskilt for
validerede checks og test-checks. Familiens andel = `familie-loft × (1 − e^(−evidens/3))`. Validerede familier
kombineres som uafhængige beviser `1 − ∏(1 − andel)`; test-familier tilsammen giver højst 50 %. Over 85 % kræver
mindst to validerede familier på 40 %+ hver. Al evidens halveres hvert `rating.half-life-minutes` (standard 5).

**Forbindelse**: lag-følsomme checks (TimerB, Blink A, FakeLagA/B, Backtrack, KnockbackDelay, Velocity, KeepSprint,
BadPacketsB, CriticalsC/D) tæller altid kun 0,8, og 0,25 på en forbindelse med 3+ tidligere spikes, 0,5 ved 1-2
spikes eller jitter > 40 ms, 0,75 hvis der kun lagger lige ved flaget. Andre checks 0,85 på en meget ustabil
forbindelse. Backtrack er lag-følsom, fordi dårlig Wi-Fi holder serverens pakker på samme måde
(legit-charli/alfa 2026-11-17).

## Målt på corpus (`CorpusTest`, standard-config)

- 24 legit-traces (inkl. 200 ms i 25 min, lag 75-340 ms, drop, alfa/Charli dårlig download 2026-11-17): **0 %**,
  og CorpusTest fejler hvis en legit-trace når over 20 %.
- To validerede familier enige: KillAura 360/2 targets 96-97 %, Hitbox 2x 94 %.
- Én familie alene: Reach 4.0 / Timer 2.0-10x / Hitbox 75 %, FakeLag/KeepSprint/FastBreak/KnockbackDelay 50-78 %,
  Backtrack 34-66 %, Blink 10-75 %. Test-checks alene (KnockbackDisplace, AutoClickerD, Wall) højst 35-42 %.
- Mest sikre enkelt-flag: Reach/Hitbox/Timer 95 %, Blink 68 %, Backtrack 16-58 %.
- Timer-hastighed: Vape 2.0 → 2.02x, Drip 5.0 → 5.04x, Vape 10 → 10.02x, Vape 1.01 → 1.03x.

## Kendte begrænsninger

- Blink der holder pakker gentagne gange, tæller selv som lag-spikes, så BlinkA/FakeLagA/B nedvægtes efter nogle
  gentagelser. BlinkB/C/D og FakeLagC bærer vurderingen i de tilfælde.
- Vurderingen kender kun denne session (og rejoins inden den er decayet); `/ac lookup` viser seneste og højeste
  gemte vurdering for offline spillere.
- Live-falske flag fra situationer corpus ikke har (fx KillAuraE i creative med sværd-bug) holdes nede af test-tier.
- Forbindelses-vægten er ikke målt live endnu: kræver legit-traces fra en spiller med rigtig ustabil Wi-Fi.
