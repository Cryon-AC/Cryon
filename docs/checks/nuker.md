# Nuker

## NukerA: flere blokke i ét tick

**Regel.** 1.8.9-klienten graver kun den blok, sigtekornet valgte i starten af tick'et (`objectMouseOver` i
`Minecraft.runTick`). Et nyt venstreklik (`clickMouse`) og den holdte knap (`sendClickBlockToController`) bruger
samme valg: `PlayerControllerMP.clickBlock` sender ABORT for den gamle blok og START for den valgte (instant break sker
her, uden FINISH), og `onPlayerDamageBlock` sender FINISH, når skaden når 1, og venter så 5 ticks. Derfor nævner alle
START- og FINISH-pakker i ét tick samme blokposition. To eller flere forskellige positioner i ét tick fejler (eksakt,
ingen margin). ABORT tælles ikke. Positionen kommer fra `digTarget` (trace-record 41).

**Overlap med Interact.** InteractC (gravning over 4,5) og InteractD (ingen stråle rammer blokken) fanger en Nuker, der
graver uden for rækkevidde eller uden at dreje. NukerA fanger den, der drejer pr. blok og holder sig inden for 4,5, men
graver flere blokke pr. tick.

**Buffer.** En fejl vejer 2, tærskel 3,5: anden Nuker-tick inden for få dømte ticks bekræftes.

**Ikke dømt:** ticks hvor kameraet kan have været på en anden entity (`S43`, ingen flying-pakker, så flere ticks
smelter sammen).

**Kendte huller.** En Nuker, der graver én blok pr. tick (20 blokke/s instant-break), ligner en spiller, der fejer
over højt græs. FastBreakA dømmer ikke-instant blokke.

**Falske positiver.** Ingen kendte. 0 fejl på alle 257 traces (corpus + project-traces, 1.700+ ticks med gravning,
inkl. FastMine, Haste, Efficiency V, værktøjsskift, Clumsy-lag). Unit-tests: græs pr. tick, ABORT+START, FINISH.
Ingen Nuker-cheat-traces endnu. Kun alerts (ban-vl 0).
