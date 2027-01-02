# FastBreak: FastBreakA

Code: `core/.../check/fastbreak/FastBreakChecks` (judgement) and `core/.../movement/BreakSpeed` (1.8 hardness and tool table); judged on
the network thread from `PlayerContext.DigListener`, `TickListener` and `MotionListener` (own `S1D`/`S1E`). The
platform writes what each `C07` START and FINISH dug (`DigTargets`, contract record `digTarget`): block id at the
position in the server's world, held item id and its Efficiency level.

## Idea

FastMine (speed 1x-2x, break delay 0-250 ms) scales the damage the client adds per tick, or skips the 5-tick
`blockHitDelay` after a break, and sends FINISH early. A 1.8.9 client (`PlayerControllerMP.onPlayerDamageBlock`) adds
`getPlayerRelativeBlockHardness` once per tick while the button is held on the block and sends FINISH in the tick the
sum reaches 1. Ticks are counted from flying packets, so lag and jitter do not change the count (TCP keeps the order);
running ticks faster is TimerA's.

```
f = tool speed on the block (1 for a hand or a wrong tool; sword 1.5 on plants, 15 on web; shears 15/5)
if f > 1 and Efficiency e > 0:  f += e*e + 1
f *= 1 + 0.2 * Haste level
1.8.9 Mining Fatigue multiplies f by 0.3, 0.09, 0.0027 or 8.1E-4 (levels I, II, III and IV+)
1.7.10 Mining Fatigue multiplies f by 1 - 0.2 * level
26.3+ Mining Fatigue multiplies f by 0.3 for each level (an elder guardian's: ten times faster than before)
f /= 5 if in water without Aqua Affinity
f /= 5 if not on ground
damage per tick = f / hardness / (canHarvest ? 30 : 100)
```

## Model

Each client tick between START and FINISH gets the **most** damage it could have dealt:

- the better of the items held at START and FINISH, if the slot is still the one held when the START's tick ended
  (`clickBlock` sends START before `onPlayerDamageBlock` syncs the slot; the main thread may also move an item late).
  A slot changed later in the dig does not count: `isHittingPosition` compares the held item, so the client starts the
  dig again. The server reads the item in the slot the client holds in wire order as well as its own held item;
- on the ground if either of the last two flying packets said so (a 1.9+ client's teleport answers say nothing of it);
  never in water (only makes legit slower), but on modern servers (below);
- the highest possible Haste and lowest possible Mining Fatigue. A tick is credited at its flying packet or FINISH.
  Both clients process effect changes before clicks. Both old and new levels count until a later transaction is
  answered. The 1.7 estimate floors negative speed at zero so uncertain Haste cannot subtract progress.
- the START tick only after a swing in that tick (`clickMouse` swings before `clickBlock`; holding the button sends
  START from `onPlayerDamageBlock`, which deals no damage that tick, and swings after it);
- a tick with an attack deals nothing (2026-12-22, #323; 1.8.x, camera on the player): its one mouse-over was the entity, not the block;
- after every FINISH, the next 5 ticks deal nothing (`blockHitDelay = 5`), assuming the button was held on a block in
  each of them (the delay only runs down then).

The model follows `EntityPlayer.getToolDigEfficiency`, `Block.getPlayerRelativeBlockHardness` and
`PlayerControllerMP.onPlayerDamageBlock` in order. It adds one float to a float each damage tick. A break **fails**
below `1 / (1 + margin)`. Only if a faster tool first appears at FINISH does it estimate damage across the earlier
ticks, retaining the previous 0.001 tolerance for that estimate.

A creative click sends START and sets the held-button delay to five. A fresh click calls `clickBlock` directly.
Creative has no timed FINISH, so FastBreakA skips it, including pending switches into creative. Survival blocks
that break at START also have no FINISH. A missing START, an unknown or unbreakable block and a different block
or position at FINISH produce no verdict.

An ABORT does not always end the dig: when the crosshair leaves the block with the button held, the client keeps the
block, and back on it digs on from 0 without a new START (`isHittingPosition`). From an ABORT on, the ticks count anew
from the next one (from the ABORT's own tick on 1.9+), and a FINISH without a START is judged against them.
An instant START of another block (grass) starts the count over the same way: the server keeps the block it was
digging, the client drops it. Unit tests: FINISH right after an ABORT, one tick early after looking away and back (exact
time passes), an instant START in between, a tool taken out only for the FINISH.

## 1.9+ clients (2026-12-22, #303)

`docs/CLIENT-1.9.md`, Interact, FastBreak, AutoTool and Nuker. Damage per tick is 1.8.9's; where the
release's tool or hardness breaks faster (pickaxe on stone buttons and infested blocks, axe on wooden buttons, pickaxe
on pistons and hoe on leaves, sponge and hay from 1.16, shears on vines from 1.16.2; pistons 1.5 hard from 1.16) the
faster one counts (`BreakSpeed.modernStrength/modernHardness`). A 1.9+ client sends START before the click's swing and
damages in the START tick after it; every digging tick swings once. A break takes the skipped ticks it needs from the
client's clock (`SkipClock`, `docs/CLIENT-1.9.md`), the break delay first; what it did not need is left for the next
break, and a tick counts for one break only. Never more damage ticks plus delay ticks than swings since START (the
START's tick counts two, in 1.8.9's order too). A tick between two flying packets that are further apart was at any
time since the first of them, so it counts with the best Haste, Mining Fatigue and attributes the client had since then
(`DigDamage.endTick`): a player that stands still while the server slows the dig is no cheat. Unit tests
(`ModernFastBreakTest`):
skipping and tick-end vanilla digging pass, one tick early fails, a fast break across skipped ticks fails, swing spam
with a flying packet every tick fails, hoe on hay and pickaxe on pistons follow their release.

A 1.16+ dig during which ViaVersion may have dropped swings (a window the server opened is open in its view, before the
client has it: `Clicks.swingMayBeDropped`) is not judged: the missing swings would bound its ticks too low.

## A block replaced while it is dug (2026-12-29)

With lag a player goes on digging what the server has already replaced (a mine that fills up, a generator, somebody
else's block), as fast as that breaks. `DugCell` keeps the last 256 blocks the client was sent: a FINISH is timed only if
the client surely had the server's block from the START on (or from the last FINISH, without the air in between). The
same block sent again, as after a refused dig, is no change. A block that a plugin shows to one client alone is not
timed either; on a modern server also if that was more than 256 blocks ago (`ClientBlocks` still knows what it sees).
There what the client places itself counts as a block it was sent: a server that hangs may still have the one it dug out
before (`BlockFeed.usedOn`).

## Modern servers (2026-12-29, #307)

For 1.14+ clients. `BreakSpeed` holds 1.8's blocks and tools; here the server
itself tells what the player digs with what (`ConnectionEvents.digSpeed`, `DugBlock`): the block's hardness, the item's
speed on it and whether it is the right tool, from the same methods the client asks. `DigDamage` does the rest as the
client's `Player.getDestroySpeed`: Efficiency, Haste and Conduit Power, Mining Fatigue, `block_break_speed`,
`mining_efficiency` and the ground. Of two values the client may have at that moment the faster counts.

**In water** (2026-12-29) a dig goes a fifth as fast, by the 1.21+ attribute `submerged_mining_speed` (Aqua Affinity
makes it 1), before that by the client's helmet. The packets do not tell where water is, so a break is timed twice: with
dry eyes at once, and again a few ticks later, when the main thread has been through those ticks for PredictionA.
`EyesInWater` tells for each tick whether the client certainly had its eyes in water when it began, in every pose it
may have had and with the blocks it had; `WetDigs` keeps what the dig did in each tick until then. A tick that is not
certain counts as dry.

**A dig that goes on without a START.** A 1.14+ client keeps the block it broke and the damage it had:

- A block that breaks at once (a flower) in the middle of a dig has a START of its own, and the dig goes on after it.
  So it does when the button was up before that click: the dig goes on from the ABORT, from nothing.
- With the button held, a block that is back in the same place (a cobblestone generator, a break the server refused) is dug
  from nothing after the break delay, and only its FINISH is sent. It is timed from the last FINISH.

**A client of another release than the server's** (2026-12-29) digs the block and the tool it is shown (`ClientView`,
`ShownByVia`): ViaBackwards shows a client before 1.21.9 an iron pickaxe for a copper one, which digs a fifth faster. Of
the blocks and tools that two releases both have, only this differs (`ReleaseBlocks` compares Mojang's own clients):

| From | These need no tool any more, and break more than three times as fast without one (`ToolBlocks`) |
|---|---|
| 1.21 | trial spawner, vault |
| 1.21.4 | ender chest, bell, brewing stand, lanterns, iron and copper doors, the pressure plates that are not of wood |

And these were softer before: infested blocks broke at once up to 1.16.5, pistons took a third of the time up to 1.15.2
and end stone bricks a good quarter in 1.14.4.

A client before 1.21 reads Efficiency off its item, a later one is told an attribute; one before 1.20.5 knows none of
`block_break_speed`. On a 1.20.5/6 server ViaVersion
makes it, which `ViaAttributeTap` reads on its way to the client.

| Measured | Breaks | Failures |
|---|---|---|
| Mojang's own clients, 1.20.1 to 26.4.1 (`clientOracleTest`), blocks back at once, flowers, effects, attributes | 1,900, every one timed | 0 |
| 2,000 random digs per client with tools, effects and attributes (`ModernServerDigTest`) | every one timed | 0 |
| 1,000 digs per client during which effects and attributes change (`ModernServerDigTest`) | every one timed | 0 |
| The same clients saying that a block is broken at 70 % of its damage | | every release fails |
| The same clients on the bottom of a pool, digging in water as on land | | every release fails |
| Digs in and out of water, with and without Aqua Affinity (`WetDigTest`) | 3,200, all timed | 0; a tick short fails |
| Paper 1.21.1, 1.21.11 and 26.3 (`LiveModernMoveTest`), 1.21.1 and 1.21.11 runners that build and dig | | 0; the same cheat is confirmed |

Not judged: a block or an item the server could not read.

## Buffer

A failure adds `1 + min(1, speed - 1)`; a passed break removes `decay`. Defaults (strict): threshold 2.05, decay 0.1,
margin 0. Two or three consecutive failures flag, depending on their weight. Until 2026-10-25 the defaults
were 2.5 / 0.25 / 0.05; a `config.yml` still holding those values is migrated on start. On the corpus the stricter
defaults fail the same breaks (the passed cheat breaks were exactly vanilla speed) and confirm one break earlier in
two traces; legit stays at 0 failures. Loosen only if a legit trace shows a false flag.

## What it catches (unit tests, `FastBreakChecksTest`)

| FastMine setting | Block / tool | Vanilla ticks | Cheat ticks | Result |
|---|---|---|---|---|
| 2x, 0 ms | stone / iron pickaxe | 8 + 5 delay | 4 | every break fails |
| 2x, 0 ms | obsidian / diamond pickaxe | 188 | 94 | fails |
| 1.2x, 250 ms | stone / wooden pickaxe | 23 | 19 | fails |
| 1.2x, 250 ms | stone / iron pickaxe | 8 | 7 | fails |
| 1.2x, 250 ms | log / iron axe | 10 | 9 | fails |
| 1x, 0 ms | stone / iron pickaxe | 8 + 5 delay | 8 | fails (from the 2nd block) |
| 1x, 150 ms | dirt / diamond shovel | 2 + 5 delay | 2 + 3 | fails |

A speed multiplier can round to the same tick count as vanilla. Tests pin the exact tick counts for a hand and
all five pickaxe tiers, fresh and held clicks, Efficiency V with Haste II, effect changes around FINISH, both
versions of Mining Fatigue, airborne mining and a late slot change. DigTarget records neither water nor Aqua
Affinity of a 1.8 server. The two underwater controls verify that both legal times pass, using the dry speed as an upper
bound.

## Known false positives

- A softer block that the client itself put there and the server refused without telling it.
- A table error in `BreakSpeed` (a tool that is faster on a block in 1.8 than listed); unknown ids are never judged.

## Traces

~15 ms, FastMine (corpus, `fastbreak-cheat-*`):

| Trace | Setting | Tool / block | Breaks judged | Failed | Ticks (vanilla) |
|---|---|---|---|---|---|
| fastmine-2.0-0ms | 2.0, 0 ms | iron pickaxe / stone | 35 | 35 | 3-4 (8, + 5 delay) |
| fastmine-1.2-250ms | 1.2, 250 ms | iron and wooden pickaxe / stone | 18 | 18 | 7 (8), 19 (23) |
| fastmine-1.0-0ms | 1.0, 0 ms | iron pickaxe / stone | 30 | 26 | 8 with 1-4 delay ticks skipped |
| fastmine-1.0-150ms | 1.0, 150 ms | iron pickaxe / stone | 36 | 24 | 8 with 1 delay tick skipped (x1.07) |
| fastmine-1.5-100ms-eff5 | 1.5, 100 ms | diamond pickaxe Eff V / stone | 96 | 75 | 2 (2): speed rounds away, 2-3 delay ticks skipped |

Every cheat trace is confirmed from its second or third break. The passed breaks in the 1.0 traces were the first
after a pause, where no delay was skipped.

Legit (0 failures, 203 breaks): diamond pickaxe on stone, hand and diamond shovel on dirt, diamond axe on planks (94),
Haste II switched on and off while mining (43), Clumsy lag (46), Efficiency V (4), jumping (2), slot switch right
before breaks (14). The lowest damage of a legit break was 1.000 (dirt by hand, exactly vanilla) and 1.067 otherwise:
the model is tight, and with margin 0 a table error in BreakSpeed shows up as a false flag at once.

## Float and effect timing regression (#82)

The 119 corpus and 58 archive traces replayed with defaults and ClaudeConfig give 203 timed legitimate breaks,
minimum damage 1.0, zero legit or pending failures and 178 failures on 215 FastMine breaks. The archive adds
no timed breaks. The recorded mining set includes Clumsy lag. Jitter and packet loss are unspecified.

The focused red-team sweep measures whole ticks saved per block across six breaks, alternating fresh and held
clicks. A hand on stone improved from one tick saved to zero. Efficiency V with Haste II, airborne mining and
Mining Fatigue I stayed at zero. Each scenario passed its unmodified timing control.
