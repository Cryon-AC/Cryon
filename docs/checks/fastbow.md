# FastBow

## FastBowA: bue spændt med ticks ud over realtid

**Hvorfor timer.** 1.8-serveren tager buens spænding fra sin egen brugstæller (`ItemBow.onPlayerStoppedUsing`: 72000
minus det resterende), som tælles ned én gang pr. flying-pakke. FastBow på 1.8 sender ekstra flying-pakker mellem `C08`
og `C07 RELEASE_USE_ITEM` for at skyde en fuldt spændt pil med det samme: et timer-burst.

**Regel.** En slip af buen (`USE_BOW`) fejler, hvis mindst ét tick under spændingen fejlede TimerA (plus `margin`).
Kræver TimerA. `mitigation.timer-drop` dropper de ekstra ticks, så pilen får vanilla-kraft.

**Buffer.** Som FastEatA: fejl vejer 2, ren slip −0,5, tærskel 3,5. Ban-vl 0.

**Falske positiver.** 0 fejl på 37 skud i alle project-traces. Ingen FastBow-traces; simuleret i `FastBowChecksTest`.
