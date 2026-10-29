# Punishment: annullér slag, setback og auto-ban

Kun **bekræftede** overtrædelser (buffer ≥ threshold) straffes. Koden ligger i `CheckService.punish` (netværks-tråd,
O(1), ingen allokering før et ban), `WallService.guard` (setback på main-tråden) og `Punishments` (indstillinger pr.
check).

## Pr. check (`checks.<id>`)

| Nøgle | Standard | Virkning |
|---|---|---|
| `mitigate` | `true` | Kamp-checks: spillerens slag droppes i `mitigation.cancel-hits-ms`. Bevægelses-checks: setback. |
| `ban-vl` | `20` | Bekræftede overtrædelser af checket i én session før ban-kommandoen køres (auto-ban til). 0 = aldrig. |

Setback: TimerA, SpeedA/B, FlyA/B, NoSlowA, InventoryWalkA, BlinkA/B. Ingen mitigation: FastBreakA (bruddet er sket).
Alle andre (Reach, Hitbox, KillAura, Wall, Backtrack, FakeLag, TimerB, Velocity, AutoClicker, Criticals, KeepSprint,
KnockbackDelay/Displace, PingSpoof, BadPackets): annullér slag.

## Globalt

| Nøgle | Standard | |
|---|---|---|
| `mitigation.cancel-hits` | `true` | Slå slag-annullering til/fra for alle checks. |
| `mitigation.cancel-hits-ms` | `2000` | Hvor længe slag droppes efter seneste bekræftede kamp-check. |
| `mitigation.setback` | `true` | Slå setback til/fra for alle checks. |
| `punishment.auto-ban` | `false` | Bannér én gang pr. session, når et check når sin `ban-vl`. |
| `punishment.ban-minutes` | `15` | Auto-ban varer så mange minutter (Bukkits banliste med udløb, spilleren kickes og kan joine igen bagefter). 0 = permanent via `ban-command`. |
| `punishment.ban-command` | `ban {player} [AntiCheat] Unfair advantage ({check})` | `{player}`, `{check}`, `{vl}`, `{detail}` (beviset, fx `ray 3.412 > 3.0`). |

`anticheat.bypass` (standard ingen): aldrig ban eller setback; slag annulleres stadig.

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
- Mangler live-test.
