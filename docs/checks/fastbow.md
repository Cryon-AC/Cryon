# FastBow

## FastBowA: bue spændt med ticks ud over realtid

**Hvorfor timer.** 1.8-serveren tager buens spænding fra sin egen brugstæller (`ItemBow.onPlayerStoppedUsing`: 72000
minus det resterende), som tælles ned én gang pr. flying-pakke. FastBow på 1.8 sender ekstra flying-pakker mellem `C08`
og `C07 RELEASE_USE_ITEM` for at skyde en fuldt spændt pil med det samme: et timer-burst.

**Regel.** En slip af buen (`USE_BOW`) fejler, hvis mindst ét tick under spændingen fejlede TimerA (plus `margin`).
Kræver TimerA. `mitigation.timer-drop` dropper de ekstra ticks, så pilen får vanilla-kraft.

**Buffer.** Som FastEatA: fejl vejer 2, ren slip −0,5, tærskel 3,5. Ban-vl 0.

**Falske positiver.** 0 fejl på 37 skud i alle project-traces. Ingen FastBow-traces; simuleret i `FastBowChecksTest`.

## FastBowB: silent bue-aimbot

**Hvorfor det er eksakt.** I 1.8.9 sender `Minecraft.runTick` `C07 RELEASE_USE_ITEM`, før tickets flying-pakke. Serveren
skyder derfor pilen med rotationen fra den forrige flying-pakke. En silent bow aimbot (BowAimbot/Silent i Vape, Drip,
Raven m.fl.) sender ét tick med sigtet på målet og slipper buen, mens kameraet bliver, hvor det var: næste ticks
rotation er tilbage, hvor den var tickket før.

**Regel.** En slip af buen (`USE_BOW`) fejler, når rotationen i tickket før slippet sprang mindst 20° (største af yaw-
og pitch-ændring, yaw wrappet) fra tickket før det, og rotationen i slip-tickket er højst `margin` (2°) fra den
oprindelige. Tilbagevejen måles på rå yaw (klientens yaw wrappes aldrig), så en kamera-spin på 180° pr. tick lander
360° væk og ikke "tilbage". Samme regel som AutoPotB, bare for slippet. Ikke dømt, mens kameraet kan være på en anden
entity, efter en server-rotation (S08) eller i creative/spectator.

**Buffer.** Fejl vejer 2, tærskel 2,5, så anden fejl bekræftes; et slip med spring ≥20° uden fejl giver −0,5. Ban-vl 0.

**Målt.** 49 forskellige slip med buen i alle project-traces og corpus (alfa water/fall, bow-switch, blink-eat, legit-bow-switch):
ingen af dem havde et spring på 20° i tickket før, så 0 fejl. Over hele trace-samlingen (146 traces) er der 5.099
ticks med et spring ≥20°; to menneskelige vendte tilbage inden for 2° tickket efter (0,33° i
`legit-highping-200ms-25min`, 1,30° i `backtrack-drip-delay100`), fire var en 180°/tick-spin i
`autoclicker-held-alfa-01`, som rå yaw udelukker. Et legit flick-og-tilbage skal altså ramme lige præcis tickket før
et slip, og to gange, før det bekræftes.

**Falske positiver.** Et menneske, der flicker ≥20° og tilbage inden for 2° i præcis tickket før slippet (sjældent, se
ovenfor). Ingen silent-bow-traces endnu; simuleret i `FastBowAimTest`. Ikke-silent bue-aim (kameraet følger målet)
fanges ikke her.
