# FastBreak: FastBreakA

Code: `core/.../check/fastbreak/FastBreakChecks` (judgement) and `BreakSpeed` (1.8 hardness and tool table); judged on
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
f *= 1 + 0.2 * Haste level;  Mining Fatigue: *0.3, *0.09, *0.0027, *8.1E-4
f /= 5 if not on ground (and in water without Aqua Affinity)
damage per tick = f / hardness / (canHarvest ? 30 : 100)
```

## Model

Each client tick between START and FINISH gets the **most** damage it could have dealt:

- the better of the items held at START and FINISH (a `C09` the main thread processed late), and the server reads the
  item in the slot the client holds in wire order as well as the server's own held item;
- on the ground if either of the last two flying packets said so; never in water (only makes legit slower);
- the highest Haste and lowest Mining Fatigue the client may have had: a change counts from when it is written, the
  old level until a later transaction is answered;
- the START tick only after a swing in that tick (`clickMouse` swings before `clickBlock`; holding the button sends
  START from `onPlayerDamageBlock`, which deals no damage that tick, and swings after it);
- after every FINISH, the next 5 ticks deal nothing (`blockHitDelay = 5`), assuming the button was held on a block in
  each of them (the delay only runs down then).

A break **fails** when the damage is below `(1 - 0.001) / (1 + margin)`, i.e. more than `1 + margin` times as fast as
vanilla. Not judged: creative (possibly, while a game mode change is pending), unknown or unbreakable blocks, blocks
that break at once, a different block or position at FINISH than at START, FINISH without START.

## Buffer

A failure adds `1 + min(1, speed - 1)`; a passed break removes `decay`. Defaults (strict): threshold 2.05, decay 0.1,
margin 0 (exactly vanilla; only the 0.001 float tolerance remains). Two failures flag. Until 2026-10-25 the defaults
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

Limits: speed up to x1.05 passes by design. A break delay of 200 ms (4 ticks) with speed 1x looks like a vanilla fresh
click (a new click damages in its START tick) and passes; 150 ms or less fails. With Efficiency V and Haste II many
blocks take 1-2 ticks, where a faster speed often rounds to the same tick count.

Vanilla held mining, fresh clicks, mining in the air, Haste removed while digging and a late slot change pass.

## Known false positives

- A block the client sees differently from the server (ghost block) that is softer on the client.
- A table error in `BreakSpeed` (a tool that is faster on a block in 1.8 than listed); unknown ids are never judged.

## Traces

Bravo1, 2026-10-25, ~15 ms, FastMine (corpus, `fastbreak-*`):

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
