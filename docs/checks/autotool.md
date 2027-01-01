# AutoToolA to AutoToolD: the item in hand changed by a program

| Check | Fails when |
|---|---|
| AutoToolA | the tool is taken in the tick digging starts, dig after dig |
| AutoToolB | the slot is changed in the tick of the hit, hit after hit |
| AutoToolC | a weapon is put away the same number of ticks after every hit |
| AutoToolD | an item (rocket, wind charge, pearl) is put away the same number of ticks after every use |

Code: `core/.../check/autotool/AutoToolChecks.java` (A, B; ported from PR #138, 2026-11-19, never merged, on 2026-12-16),
`WeaponSwapChecks.java` and `SwapBack.java` (C, D).

## Rule

The 1.8.9 client sends `C09` from `syncCurrentPlayItem` right before the `C07 START` of a click when the number key
or scroll came in the same tick. A hand mostly picks the tool a tick or more before it clicks; AutoTool hooks the dig
start and switches in that tick every time. Judged are fresh starts (no `ABORT` in the same tick: switching while
holding the button on a block aborts and restarts it) with a slot change in the last 20 ticks, not in creative. A
start counts as "switched in the same tick" when the switch came in its tick and the item it digs with (`digTarget`)
breaks the block faster than a hand (`BreakSpeed`). 12 such starts in a row fail, and every further one (2
before 2027-01-01); one start whose switch came earlier, or to no tool, ends the streak. `margin` = starts added to the 12.

**Buffer.** A failure weighs 1, decay 1, threshold 2.5: the third failure in a row is confirmed (the 14th same-tick
switch in a row). No mitigation; a confirmed one counts towards an auto-ban, where the owner turned that on. O(1) per packet.

## Measured (corpus + archive, 2026-12-16)

| Traces | Switched digs | Longest same-tick streak | AutoToolA |
|---|---|---|---|
| All legit (most switches in `fastbreak-legit-slotswitch`: 5 of 33 in the same tick, never twice in a row) | 33 | 1 | 0 |
| Cheat traces | - | - | no AutoTool trace exists |

## Key and button pressed together (2027-01-01, #999)

33 switched digs were too few for a limit of 2. The corpus's other switches show what a hand does: in
`noslow-bow-switch-legit` the first click after a switch comes in the switch's tick 11 times of 25, 4 in a row. With
those clicks as digs, AutoToolA failed 6 times and was confirmed. `fastbreak-legit-slotswitch` with its swings at the
air too: 3 in a row, 6 failures.

A hand that hits the key and the button at once is in one tick about half the time, and now and then the key comes a tick
after. So the streak is 12, and one of a kind: all in the START's tick or all a tick late, as a module's are.

| Simulated hand: button after key, ms; 400 sessions of 200 switched digs | In one tick | Sessions confirmed before | Now |
|---|---|---|---|
| 80 +- 40 | 9 % | 5 | 0 |
| 50 +- 30 | 22 % | 128 | 0 |
| 40 +- 20 | 27 % | 225 | 0 |
| 30 +- 30 | 39 % | 396 | 0 |
| 20 +- 20 | 54 % | 400 | 11 |
| 0 +- 20 | 68 % | 400 | 112 |

**Known risk:** the last two hands, more exact than any in the corpus. 16 in a row leaves 0 and 27. **Cost:** AutoTool is
confirmed at its 14th switched dig instead of the 4th. Wanted: a legit mining trace with quick tool switches, and AutoTool
cheat traces (with and without "switch back").

## One tick late (2026-12-22, #225)

An AutoTool that switches on the dig event instead of before it sends START with the old item, and in the next tick
C09 to the tool, ABORT and START at the same block (`PlayerControllerMP.clickBlock` restarts a block when the held
item changed). That restart was not judged, and its START (no switch in its tick) ended the streak, so the module
never failed. Now a fresh START without a switch is held one tick: a restart of the same block with a switch to a
faster item in the next tick counts as a dig switched at its start. A hand that notices the wrong tool switches 3+
ticks later (a reaction), which is not counted. `AutoToolChecksTest`: one tick late fails from the 12th dig; a hand
switching 3-6 ticks late 0 flags. Corpus and simulator unchanged.

## 1.9+ clients (2026-12-22, #303)

`docs/CLIENT-1.9.md`. From 1.14 `startDestroyBlock` does not sync the slot: a number key in the click's
tick sends its `C09` after START, and a switch while the button holds sends `C09`, ABORT, START, as on 1.8.9; both count
as the start's switch. A client that skips idle ticks may send a switch and a later tick's START between two flying
packets: such a start is not judged and takes the skipped tick (`SkipClock`, `docs/CLIENT-1.9.md`); with none left the
switch is the START's own.

**Modern servers (2026-12-29, #307).** AutoToolA asks the server which item is a tool for the block (`DugBlock.tool`), as
FastBreakA does ([fastbreak.md](fastbreak.md)). AutoToolB is off there: a mace or an axe is taken out for the hit by hand
too, which is AutoToolC's. Experimental.

## AutoToolB (2026-12-22, #265)

AutoWeapon and attribute or axe swap macros change the slot for the hit itself: `C09` and `C02` in one tick, hit after
hit. The hit takes the enchantments of the item it names and the attack damage of the item the server ticked with, so
two items work as one. For a 1.9+ client the switch also resets the attack charge.

**Rule.** The first hit of a tick on a player counts as switched when a `C09` to another slot came before it in its
tick, and no item of the slot it left was used, placed or dug with since the last hit (a rod, food or a block between
two hits is a reason to switch). `margin` (14) or more switched hits of the last 16 fail every further one; threshold
2.5, decay 0.25 per hit without a switch: the third failure is confirmed. Alerts and log only. A 1.9+ client that skips idle ticks: a switch counts only where the span to the hit is one tick
(`TickSpans.likelyGap`), otherwise the hit is left out. O(1) per packet, 16 booleans per player.

| Measured | Hits on players | In a switch's tick | Most of 16 |
|---|---|---|---|
| Every bundled and archived trace (372) | 53,232 | 21 | 3 |
| Simulated hand, 10 clicks and 7 random wheel notches a second for half an hour | 18,000 | 35 % | 13 |
| Module, every hit (weapon in, other item back in the same tick or the next) | - | all | 16 |

The hand on the wheel sets the margin: at 12 it was confirmed 6 times in that half hour. **Wanted:** a legit fight with
many quick weapon switches, and an AutoWeapon or attribute swap trace.

## AutoToolC (2026-12-28, #754)

Modern servers, 1.9+ clients. A mace, a breach sword or an axe is taken out for one hit and put away again. **By hand
that is a legitimate technique**, and so is switching in the tick of the hit (a slot key pressed up to a tick before the
click gives the same packets), so AutoToolB does not run there. What a macro does and a hand does not is put the weapon
away the same number of ticks after its hit, hit after hit.

**What a hand can do.** Read from the 1.20.6 and 1.21.11 clients (`Minecraft.tick`, `handleKeybinds`, `MouseHandler`,
`KeyMapping`):

| Fact | Consequence |
|---|---|
| The slot is sent at the start of a tick, the slot keys are read after that, then the clicks | A slot key after the hit is seen 2 ticks after it at the soonest, or with the next click |
| From 1.13 the wheel turns the slot between ticks, one slot per notch | It is seen in the very next tick; several slots have to fit between the hit's tick and the next |
| Both presses are cut to ticks | The same number of ticks again: 0.87 of the time at best for a hand 8 ms off (one standard deviation), 0.90 for one 6 ms off |
| A swing at nothing does not send the slot | The weapon of such a click comes a tick later; it is not judged |
| A key can have two functions (1.21.9+), and a held key repeats | The weapon's slot on the attack button and the sword's key held down put the weapon away 2 ticks after every hit. No click of that hand is with a slot before the weapon's, so 2 ticks count only after such a click |

**Rule.** For each weapon slot the check expects what it saw last: so many ticks to that slot. The same again speaks for
a macro (0.98 against 0.90 for a hand; in the next tick 0.88, 0.78 and 0.70 for 2, 3 and 4 slots, as the wheel of
AnchorAuraA). Anything else takes back what about 19 such hits gave. A fast hand also loses hits to the tick's end and
would look exact in those that are left, so these count against a macro too: a weapon put away without a hit, a hit that
lands with a slot the wheel passes or with the next one, and a wheel that turns on. `Evidence` decides: a million to
one for the first report, ten to one for each after it; two confirm. Only ticks that are certain speak for a macro
(`TickGrid`), and a slot the server set is not judged. O(1) per packet, no allocation. Alerts and log only.

**Who has the rest.** The weapon back in the tick of the hit, and axe and mace in one tick (stun slam): PacketOrderC, from
the second hit on. A fall made up for the smash (MaceKill) in the tick of the hit: PacketOrderF and TimerA
(`docs/checks/packetorder.md`), over several ticks PredictionA and GroundSpoofB (`docs/checks/prediction.md`): not a rule
of its own.

| Measured (`SwapSimulation`, `WeaponSwapChecksTest`) | Result |
|---|---|
| 18,000 fights of 5 minutes, every hand drawn at random: keys, wheel, stun slam, held key, 15-315 fps, up to 25 ms jitter; 4.0 million weapon swaps | 0 reports; most evidence 5.4 of the 13.8 a report needs |
| Macro, 3-5 ticks after every hit | confirmed after about 190 hits |
| Macro, in the next tick, 3 slots away | confirmed after about 70 hits |
| Stun slam macro, 2-4 ticks from hit to hit | confirmed after about 190 slams |
| Macro in the tick of the hit | PacketOrderC, second hit |
| The same fights as packets through the bridges, with world changes (`PvpBridgeFuzzTest`) | 0 reports; macros caught |

**Spears (2026-12-31, #956).** A stab (1.21.11+) counts as a hit with the item in hand, so a macro that takes a spear out
for one stab is judged as one with a mace is.

## AutoToolD (2026-12-31, #956)

The same rule for right clicks: a rocket while gliding, a wind charge, a pearl, armour put on from the hotbar. Taking one
out for a click and going back to the weapon is what every good player does, as fast as the hand likes. Putting it away the
same number of ticks after its use, use after use, is what a macro does. `SwapBack` holds the rule for both; AutoToolD
has its own evidence, so uses and hits do not mix. An item that is held in use (food, a bow, a shield) is not one click and
says nothing.

There is no limit in milliseconds: 100 ms from the rocket to the sword is a normal hand.

| Measured (`SwapSimulation`, `WeaponSwapChecksTest`) | Result |
|---|---|
| Hands by keys and wheel, as for AutoToolC, with uses in the air and on blocks | 0 reports |
| Macro, in the next tick, several slots away | confirmed after about 40 uses |
| Macro, 3-5 ticks after every use | confirmed after about 160 uses |

Alerts and log only. No allocation, O(1) per packet.

## Macros that click when a tick has ended (2026-12-31, #956)

Cart, spear and totem macros often run in a mod's hook for the end of a tick. The game itself clicks within a tick only, right
before the movement packet, so whatever delays such a macro draws, each of its clicks comes after its tick's movement:
BadPacketsK, and KillAuraA for a hit ([badpackets.md](badpackets.md)). Both are exact and need no rule here. From 2026-12-31 a stab
counts for K by itself too: a 26.4 client sends no swing with it.

| Measured (`ModernPacketsTest`, `SwapSimulation`) | Result |
|---|---|
| Hands, 25-275 fps, up to 40 ms jitter | 0 reports |
| Macro at the tick's end, random delays between its clicks, or 1 click in 20 the macro's | all confirmed, after about 2 s of play |
