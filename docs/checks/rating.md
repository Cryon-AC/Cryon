# Snyd-vurdering (cheat rating)

Hvor sikker anticheatet er på, at en spiller snyder, 0-100 %. Kun til staff: vises i alle alerts, i `/ac info`,
`/ac lookup` og skrives i `violations.log` og historikken. Bruges **aldrig** til straf (auto-ban har sin egen
`BanTracker`). Kode: `core/.../rating/` (`CheatRating`, `Severity`, `LinkQuality`, `CheckProfile`) og
`CheckService.onViolation`.

## Alert

```
[AC] Spiller failed TimerA x40 ! høj 2.02x (tick 61ms ahead of real time) ping 80ms ±12 | 99%
[AC] Spiller failed BlinkA x2 grænse (mulig målefejl) (...) ping 140ms ±45 lagger nu (3 spikes) | 4%
[AC] Spiller vurderes nu 82% (sandsynlig snyd): Reach 72%, KillAura 40%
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
- **Vurdering** efter flaget, farvet grøn < 20 %, guld < 50 %, rød < 80 %, mørkerød derover. Når den stiger forbi
  50/80/95 % kommer en ekstra linje med de familier, der bærer den (`rating.alerts`).

## Model

Hvert flag giver evidens til sin familie:
`pålidelighed × (bekræftet ? 1 : 0,2) × alvor (0,3/0,7/1,0/1,3) × forbindelse`.

| Pålidelighed | Checks | Loft for én familie |
|---|---|---|
| 1,0 | Eksakte (ban-weight 25): Reach, HitboxA, KillAuraA/B, CriticalsA/B, FlyA, PingSpoof, BadPacketsA, FastPlaceB, TimerA | 99 % |
| 0,6 | Statistiske (ban-weight 15) | 90 % |
| 0,3 | Log-only/umålte (ban-weight 0): KnockbackDisplace, BlinkA, Step, FastPlaceA, AutoClickerD, Scaffold | 60 % |

Familiens andel = `loft × (1 − e^(−evidens/1,5))`; familier kombineres som uafhængige beviser:
`1 − ∏(1 − andel)`. Al evidens halveres hvert `rating.half-life-minutes` (standard 5). En spiller glemmes, når
vurderingen er under 1 %.

**Forbindelses-vægt**: Checks, som lag alene kan udløse (TimerB, BlinkA, FakeLagA/B, BacktrackB, KnockbackDelay,
Velocity, KeepSprint, BadPacketsB, CriticalsC/D), vejer 0,25 på en forbindelse med 3+ tidligere spikes, 0,5 ved 1-2
spikes eller jitter > 40 ms, og 0,75 hvis der kun lagger lige ved flaget. Andre checks vejer 0,85 på en meget ustabil
forbindelse. BlinkB/C/D, FakeLagC og BacktrackA/C beviser selv, at forbindelsen virkede, og nedvægtes ikke.

## Målt på corpus (`CorpusTest`, standard-config)

- 21 legit-traces (inkl. 200 ms ping i 25 min, lag 75-340 ms, packet drop): **0 %**.
- Cheat-traces: Reach/Hitbox/KillAura 99-100 %, Timer 99 % (Vape 1.01x: 79 %), Backtrack 88-98 %, Blink 63-98 %,
  FakeLag 90-100 %, KnockbackDelay 90-99 %, KeepSprint 58-97 %, FastBreak 84-90 %, KnockbackDisplace og
  AutoClicker alene 60 % (log-only-loft).
- Timer-hastighed: Vape 2.0 → 2.02x, Drip 5.0 → 5.04x, Vape 10 → 10.02x, Vape 1.01 → 1.03x.

## Kendte begrænsninger

- Blink der holder pakker gentagne gange, tæller selv som lag-spikes, så BlinkA/FakeLagA/B nedvægtes efter nogle
  gentagelser. BlinkB/C/D og FakeLagC bærer vurderingen i de tilfælde.
- Vurderingen kender kun denne session (og rejoins inden den er decayet); `/ac lookup` viser seneste og højeste
  gemte vurdering for offline spillere.
- Forbindelses-vægten er ikke målt live endnu: kræver legit-traces fra en spiller med rigtig ustabil Wi-Fi.
