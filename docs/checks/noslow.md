# NoSlow: NoSlowA

Code: `core/.../check/noslow/NoSlowChecks`; judged on the main thread from `WallService` through `BukkitMotionView`
(`clear` for the space around the moves, `plainFloor` for the block under the feet). Item use comes from
`PlayerContext.ItemUseListener`; what the held item does is reported by the platform (`ItemUseKinds`) as the trace
record `traceItemUse` right before each `C08` item use.

## Idea

`EntityPlayerSP.onLivingUpdate` multiplies both movement inputs by 0.2 while `isUsingItem()` (sword block, drawn bow,
eating, drinking) and stops the sprint in the same tick, before the move. `EntityLivingBase` then multiplies the inputs
by 0.98, and `Entity.moveFlying` only normalises inputs longer than 1, so even a diagonal keeps 0.196 x sqrt 2 = 0.277
of the acceleration.

| Part | Value |
|------|-------|
| Previous displacement times friction (chosen from onGround *before* that move) | 0.91 in the air, 0.6 x 0.91 on a plain floor |
| Times 0.6 per hit in the same tick (attack, then use, both in one `runTick`) | the slowest explanation is taken |
| Components under 0.005 zeroed | exact |
| Input with an item in use, any direction | 0.0277 x speed on the ground, 0.0055 in the air |

Speed is the higher of the Speed effect (1 + 0.2 per level) and a factor learned from plain ground moves without an
item in use (plugins, traces started mid-session; at most 1.6, forgotten after 60 s). A jump adds no horizontal boost
because the sprint is already off.

A tick in use **fails** when the input it needed is more than `margin` (default 0, only the float tolerance of 0.002;
legit traces peak 0.0003 below it) beyond that; it **passes** when it is within.
NoSlow skips the 0.2 (and usually keeps the sprint): about 4-5x the allowed input on the ground. **NoItemRelease** stops
using the item on the client without sending `C07 RELEASE_USE_ITEM`; the server (and the check) still see the item in
use while the client moves at full speed.

## When the client uses its item

| Event | Effect |
|---|---|
| `C08` face 255 with a sword | in use until ended |
| `C08` with a bow and an arrow in the inventory (or creative) | in use until ended |
| `C08` with food (hunger 18 or less; golden apple always), drinkable potion, milk | in use for the next 30 transactions the client answers (the server finishes after 32 ticks and only then sends `S19`) |
| `C08` with food at hunger 19 | not judged: the client may still see 20 and not eat |
| `C08` with anything else (rod, snowball, block, splash potion, empty bow) | not in use |
| `C07` release, `C09` to another slot, `S09`, respawn | ended |
| `C07` drop (Q) | nothing by itself: `EntityPlayerSP.dropOneItem` only sends the packet, the client keeps using the item until the server's `S2F` for the smaller stack replaces it (next row). Eat + jump + drop is full speed from that tick on, not before (2026-11-18) |
| `S2F` for the held hotbar slot (any hotbar slot while the held slot is unknown), `S2F` in another window, `S30` | ended: the client compares the stack in hand by identity and stops when it is replaced |

`C08` uses without a `traceItemUse` record (traces before this check) are never judged.

**Race rule.** A server end (`S09`, `S2F`, `S30`, respawn) only reaches the client after it answered the transaction
written before it. A `C08` that arrives while such an end is still in flight may be ended by it on the client, so the
use is not judged (`racedUses`). The typical case is the `S2F` for sword durability right after a hit, followed by a
block-hit.

**Slot switch.** A number key or the mouse wheel changes the slot during `runTick`'s input; `EntityPlayer.onUpdate`
then sees another stack in hand and stops using the item before that tick's move, sprint included. The `C09` is only
sent by `updateController` at the start of the next tick, after that move's flying packet. Every tick is therefore
judged only when the next flying packet arrives, and dropped when a `C09` to another slot came before it
(`switchedTicks`). A `C09` to the same slot keeps the stack and the item use, on the server and in the check.

Trace records (from this build): `traceItemUse` (42) right before each `C08` item use, `S2F` (39) and `S30` (43).

## What is not judged

Walls, ice, slime, liquids, ladders and webs around the moves; velocity and explosions (that tick and the next);
teleports; riding; creative and spectator; an open window (InventoryWalkA's case);
unknown own entity id (velocity unknown); the death: from the transaction before `S19` status 3 / `S06` health 0 until one after the respawn (`EntityPlayer.onDeath` sets the motion to 0.1 up and 0.1 sideways, input is blocked, the box is 0.2).

Players and mobs close by do not count: the 1.8.9 client never pushes its own player away from them
(`collideWithNearbyEntities` runs only on the server), so close combat is judged since 2026-11-19.

## Counted, not judged

A 1.8.9 client never attacks, sends a new `C08` or starts sprinting while it uses an item (`Minecraft.runTick`,
`EntityPlayerSP.onLivingUpdate`). `/ac info` counts all three while the item should still be in use
(`attacksWhileUsing`, `reusesWhileUsing`, `sprintsWhileUsing`): the NoItemRelease and autoblock pattern, but also what
a missed server end looks like. Ending the use on them made NoItemRelease invisible in the simulator, so they stay
counters. The sword block fix (`mitigation.sword-block-fix`) already ends blocks after an attack on the server.

## Measured

- Simulator (`NoSlowChecksTest`): 80 legit runs of 60 s (sword blocks, food finished by the server, attacks before
  uses, jumps, sprint, 10-400 ms jittery ping): 0 failures. NoSlow and NoItemRelease: confirmed at 10 ms and 100+120 ms.
- Corpus (traces before this check, no item records): by assuming every `C08` use was a sword, the 191 use segments
  that ended with a `C07` release (a real item use; traces with a known own entity id) all passed, 0 failed ticks.
  Segments that ended with another `C08` (the client was not using: rod, blocks, held right click) moved at full speed,
  which is why unknown uses are never judged.
- The owner's traces of 2026-10-25 (recorded before this build, so no item or `S2F` records; analysed by assuming the
  item per trace):

  | Trace | Content | Failed ticks | Flags |
  |---|---|---|---|
  | 1.1 | legit, sword block-hits | 0 | 0 |
  | 1.2 | legit, sword block-hits | 4 | 2 |
  | 2 | legit, eating, dropping the food while eating | 145 | (assumption wrong: blocks, full hunger, other slots) |
  | 3 | legit, bow | 9 | 0 |
  | 4 | legit, ice, stairs, water | 50 | (no blocks in the trace; the server's `MotionView` excludes these) |
  | 5 | Slinky NoSlow | | 957 |
  | 6 | Slinky NoItemRelease | | 713 |

  The fails in 1.2 are `C08` followed by a sprint start the tick after: most likely a durability `S2F` race that the
  race rule covers once the trace has the records. A Slinky trace of hitting while blocking (trace 7) is missing.
- Legit traces with real item records: `noslow-bow-switch-legit` (corpus, 2026-10-25): bow drawn, switched to another
  slot without shooting, 43 uses. Before the slot-switch rule 22 failed ticks, each one the switch tick (with a sprint
  start before its flying packet); after it 550 passed, 0 failed. The cheat traces above are unchanged (NoSlow 953,
  NoItemRelease 713 flags).

## Known false positives (to verify with traces)

- Replays without blocks (CorpusTest, TraceReport) only judge "a component that stopped at 0" as a wall. A move cut short
  by a wall without stopping fails there: `keepsprint-vape-retain0.6` (Vape KeepSprint, no NoSlow) has 1 such tick
  (sword block in the air against the wall at x = -12, buffer 1.6 of 6, no flag). On the server `MotionView.clear` sees
  the wall and skips the tick.

- A plugin that changes the item in hand without a packet the client sees as a new stack.
- Movement speed changed by a plugin above x1.6 without a learned plain-ground move.
- A server where the client's hunger lags more than one point behind the server's.

## Ideas, not built

- NoSlowB: `C08` use and `C07` release in the same tick. A vanilla client either releases or clicks in one `runTick`,
  never both; NCP-style NoSlow sends `C07` before and `C08` after each movement packet, which NoSlowA cannot judge.
