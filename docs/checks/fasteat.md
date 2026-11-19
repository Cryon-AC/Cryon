# FastEat

## FastEatA: spisning med ticks ud over realtid

**Hvorfor timer.** En 1.8-server tæller en item-brug ned i `EntityPlayer.onUpdate`, som `PlayerConnection` kører én gang
pr. flying-pakke (`EntityPlayerMP.onUpdateEntity`), ikke én gang pr. server-tick. 32 ticks spisning er altså 32
flying-pakker, og FastEat på 1.8 er at sende ekstra flying-pakker under spisningen: et timer-burst.

**Regel.** TimerA beviser hvert ekstra tick mod klientens ur (transaktioner), og `mitigation.timer-drop` dropper dem,
før serveren tæller dem (så FastEat virker ikke, når timer-drop er til). FastEatA navngiver modulet: en brug af mad,
drik eller mælk (`traceItemUse` CONSUME/UNCLEAR), som serveren afslutter (S2F), fejler, hvis mindst ét af dens ticks
fejlede TimerA (plus `margin`). Kræver TimerA slået til. Brug, klienten selv stopper (slip, slot-skift), vinder intet
og dømmes ikke.

**Buffer.** En fejl vejer 2, en ren spisning trækker 0,5 fra; tærskel 3,5: anden FastEat inden for få spisninger
bekræftes. Ban-vl 0: TimerA selv kan banne.

**Falske positiver.** Arver TimerA's model (0 legit-fejl på corpus). 0 fejl på 54 spisninger i alle project-traces.
Ingen FastEat-cheat-traces endnu; simuleret i `FastEatChecksTest` (25 ekstra pakker fanges, normal spisning passerer).
