# Margins (`/ac margins`)

Ikke et check. Viser for hver målt værdi, hvor tæt serverens spillere er kommet på checkets grænse **uden at fejle
checket**, over alle sessioner og på tværs af genstarter. En værdi tæt på grænsen advarer om en falsk positiv, før den
sker; en værdi langt under siger, at grænsen kunne strammes.

## Sådan måles

Hver 30. s og når en spiller logger ud, tilbyder hver session sine højeste værdier (`MarginService`). En session, der
har fejlet checket, tilbyder intet for det check, så tallet kommer kun fra spillere, der aldrig fejlede. Den højeste
værdi og hvem den kom fra gemmes i `plugins/AntiCheat189/margins.properties` (`MarginBoard`).

| Værdi | Check | Grænse |
|---|---|---|
| `reach.ray` korteste ray ved et træf inden for 3,0 | ReachA | 3,0 blokke |
| `reach.point` nærmeste punkt ved et træf inden for 3,0 | HitboxA | 3,0 blokke |
| `prediction.offset` største afvigelse på et godkendt tick | PredictionA | (tolerancen varierer pr. tick) |
| `fly.miss` største FlyA-afvigelse i fri luft | FlyA | `margin` |
| `knockback.hold` længste hold efter knockback | KnockbackDelayA | 21 ms + `margin` |
| `cps.5s` / `cps.1s` højeste klikrate over 5 s / klik i ét sekund | AutoClickerA | `margin` (5 s) |
| `ping.excess` spil-ping over netværks-ping | PingSpoofC | `margin` |
| `ping.hold` længste hold efter kernel-ACK | PingSpoofD | `margin` |
| `movefix.window` flest MoveFix-tastskift af 16 | KillAuraH | 12 |

`/ac margins` farver en værdi grøn under 80 % af grænsen, gul fra 80 % og rød fra 95 %. `/ac margins reset` nulstiller
(fx efter en config-ændring).

## Kendte begrænsninger

- Kun spillere, der aldrig fejlede checket, tæller. En legit spiller med en falsk positiv forsvinder derfor fra tallet;
  det ses i `violations.log` i stedet.
- Cheatere under grænsen (closet) tæller med. En rød værdi betyder "se på denne spiller", ikke nødvendigvis at grænsen
  er for stram.
