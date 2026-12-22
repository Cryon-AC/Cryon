# FastEat

## FastEatA: eating with ticks beyond real time

**Why timer.** A 1.8 server counts an item use down in `EntityPlayer.onUpdate`, which `PlayerConnection` runs once
per flying packet (`EntityPlayerMP.onUpdateEntity`), not once per server tick. 32 ticks of eating are therefore 32
flying packets, and FastEat on 1.8 means sending extra flying packets while eating: a timer burst.

**Rule.** TimerA proves every extra tick against the client's clock (transactions), and `mitigation.timer-drop` drops
them before the server counts them (so FastEat does not work while timer-drop is on). FastEatA names the module: a use
of food, drink or milk (`traceItemUse` CONSUME/UNCLEAR) that the server finishes (S2F) fails if at least one of its
ticks failed TimerA (plus `margin`). Requires TimerA to be on. A use the client stops itself (release, slot switch)
gains nothing and is not judged.

**Buffer.** A failure weighs 2, a clean meal subtracts 0.5; threshold 3.5: a second FastEat within a few meals is
confirmed. Ban-vl 0: TimerA itself can ban.

**False positives.** Inherits TimerA's model (0 legit failures on the corpus). 0 failures on 54 meals in all project
traces. No FastEat cheat traces yet; simulated in `FastEatChecksTest` (25 extra packets are caught, normal eating passes).

## 1.9+ clients (2026-12-22)

Judged for every 1.9+ client: it reads TimerA's extra ticks, which judges them as a version branch. They include
flying packets that are no tick of the client but tick the player on the server: idle packets beyond ViaVersion's own
and position-and-look packets of a use while it already eats (`docs/checks/timer.md`). Another use of the same item
does not start the count again.
Details and sources: `docs/CLIENT-1.9.md`, "Inventory checks". Only flags for 1.9+ (`CheckService.viaFlagOnly`).
