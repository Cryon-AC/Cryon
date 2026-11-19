# Regen

## RegenA: helbred tilbage med ticks ud over realtid

**Hvorfor timer.** 1.8 naturlig regeneration (`FoodStats.onUpdate`: 1 helbred pr. 80 opdateringer ved mad 18+) og
Regeneration-effekten kører begge i `EntityPlayer.onUpdate`, som serveren kører én gang pr. flying-pakke. Regen på 1.8
sender ekstra flying-pakker, mens spilleren er skadet: et timer-burst.

**Regel.** Platformen skriver `serverHealth` for hver `S06 UpdateHealth` (trace-record 50, fra 2026-11-19). Et heal på
højst 1,0 (ét regenerations-trin) fejler, hvis mindst ét af de sidste 80 klient-ticks fejlede TimerA (plus `margin`).
Større heals (instant health, /heal) dømmes ikke. Kræver TimerA. `mitigation.timer-drop` dropper de ekstra ticks.

**Buffer.** Som FastEatA. Ban-vl 0.

**Falske positiver.** Ældre traces har ingen S06, så RegenA er kun simuleret (`RegenChecksTest`: naturlig regen
passerer, 60 ekstra pakker pr. hjerte fanges). Mangler legit- og Regen-traces optaget efter 2026-11-19.
