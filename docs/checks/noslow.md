# NoSlow: NoSlowA, NoSlowB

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

Speed is the client's own movement speed attribute, followed from the `S20`s by transaction (`SpeedFollower`, shared
with PredictionA). It can hold the sprint modifier while the client blocks: an `S20` the server wrote before it saw the
sprint stop puts the modifier back, and a client that uses an item never calls `setSprinting`, so its input stays x1.3
until it sprints again. Until the client has processed its first `S20` (a trace started mid-session, or from before
S20 was recorded) the Speed effect (1 + 0.2 per level) and a factor learned from plain ground moves without an item in
use (at most 1.6, forgotten after 60 s) stand in. A jump adds no horizontal boost because the sprint is already off.

**Sneaking at an edge.** `Entity.moveEntity` shortens the move of a sneaking player on the ground in steps of 0.05 so
it stays on the block, and leaves the motion as it was. The next move then carries more than the displacement shows.
The kept motion lies between the displacement and what the move before carried plus the sneaking input (0.3 x 0.98 per
key), per axis. A tick that fails the plain sum and touches such a move is tried again with that range: explained, it
is neither passed nor failed (`edgeTicks`); otherwise it fails by what is left. Without an edge nothing changes. A
client that only claims to sneak gains little: the range ends at a sneaking walk's own motion (0.09 a tick), and
PredictionA and SprintC judge the claimed sneak itself.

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
| `C08` with food at hunger 19 | not judged: the client may still see 20 and not eat (also at 18 or less until it has answered past the `S06` that made it hungry) |
| `C08` with anything else (rod, snowball, block, splash potion, empty bow) | not in use |
| `C07` release, `C09` to another slot, `S09` to another slot, respawn | ended |
| `S09` to the slot in hand | nothing by itself; a use before it is not sure any more (a switch of the client's own just before it is never reported) |
| `C07` drop (Q) | nothing by itself: `EntityPlayerSP.dropOneItem` only sends the packet, the client keeps using the item until the server's `S2F` for the smaller stack replaces it (next row). Eat + jump + drop is full speed from that tick on, not before (2026-11-18) |
| `S2F` for the held hotbar slot, `S30` | ended: the client compares the stack in hand by identity and stops when it is replaced |
| `S2F` for any hotbar slot while the held slot is unknown, `S2F` in another window | may have ended: not judged until the next use |
| `S2F` for a slot the client switches to before it arrives | ends a use of that slot when it arrives |

`C08` uses without a `traceItemUse` record (traces before this check) are never judged.

**Race rule.** A server end (`S09`, `S2F`, `S30`, respawn) only reaches the client after it answered the transaction
written before it. Until that answer the client has certainly not processed the end, so the use goes on and is judged
(1.7 and 1.8 clients, from 2026-12-22); from the answer on it is over. The same holds for a `C08` that arrives while such
an end is still in flight (`racedUses`): it is judged up to the oldest end under way. The typical case is the `S2F` for
sword durability right after a hit, followed by a block-hit. 1.9+ clients: a server end counts from when it is written.

**Slot switch.** A number key or the mouse wheel changes the slot during `runTick`'s input; `EntityPlayer.onUpdate`
then sees another stack in hand and stops using the item before that tick's move, sprint included. The `C09` is only
sent by `updateController` at the start of the next tick, after that move's flying packet. Every tick is therefore
judged only when the next flying packet arrives, and dropped when a `C09` to another slot came before it
(`switchedTicks`). `runTick` handles the wheel and the number keys before the use click, so in the tick of the `C08`
itself only a pick block click (middle button) can still change the slot: that is taken once in 40 ticks, and a tick with
a new use is otherwise judged whatever `C09` follows it (1.7 and 1.8 clients). A `C09` to the same slot keeps the stack and the item use, on the server and in the check.

Trace records (from this build): `traceItemUse` (42) right before each `C08` item use, `S2F` (39) and `S30` (43).

**1.9+ clients** (from 2026-12-22, flag only; `docs/CLIENT-1.9.md`, "NoSlow"). `SureUse` holds the use for both checks: a
window click that may move the stack in use and a drop end it too (from #390 not a click elsewhere or without effect), and so does the server's own flag byte without the use bit, which ViaVersion turns into
a stop on the client. The byte with the bit starts the use, so a use that raced with an earlier end is judged again once
the client answered past it. That byte also makes the sword block of 1.9-1.21.3 sure, whether or not ViaVersion's shield is
there.

## What is not judged

Walls, ice, slime, liquids, ladders and webs around the moves, also at the position the first move started from (since
2026-12-22: a move that ends on slime is slowed there, all versions); velocity and explosions (that tick and the next, each
of several within one round trip);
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

- 2026-12-22 (#41): 1.8.9 clients on the exact physics, all three failing before the fix. Sword blocks while sneaking on
  and off at the edges of a platform and on a one block path (`VanillaMovementTest`), Speed renewed every second while
  sprinting and blocking, and explosions two ticks apart (`NoSlowLagTest`, 0-500 ms, 54 runs of 2 min each): 0 failed
  ticks. Fuzzer: 0 of 1,300 vanilla seeds (2 before). NoSlow in the same harness, Speed 0-II and explosions, 0-450 ms:
  confirmed more than 100 times a minute.

- 2026-12-22 (#369): `NoSlowLagTest` with a sword that wears every 3-13 ticks and pick block clicks, 0-500 ms, 54 runs of
  2 min: 0 failed ticks. NoSlow in a fight (the sword worn every 5 ticks) at 150 ms: over 500 judged ticks in 2 min, 266
  before. Corpus, simulator and 300 vanilla fuzz seeds: no new failure.

- 2026-12-22, 1.9+ (`ModernItemUseTest`): clients of 13 releases that draw, eat and block with taps, holds and slot
  changes, 50-200 ms ping with jitter, knockback, sneaking at edges, skipped idle ticks, and the flag byte starting and
  stopping their uses. 816 legit runs of 6,000 ticks (48 seeds each): 0 failures. The first 408 found one, a motion kept
  through a sneak edge on 1.21.4 (fixed: the first tick of the shift key). NoSlow flagged by NoSlowA and by NoSlowB on
  every release. No trace of a real 1.9+ client yet.

## Known false positives (to verify with traces)

- Replays without blocks (CorpusTest, TraceReport) only judge "a component that stopped at 0" as a wall. A move cut short
  by a wall without stopping fails there: `keepsprint-vape-retain0.6` (Vape KeepSprint, no NoSlow) has 1 such tick
  (sword block in the air against the wall at x = -12, buffer 1.6 of 6, no flag). On the server `MotionView.clear` sees
  the wall and skips the tick.

- A plugin that changes the item in hand without a packet the client sees as a new stack.
- Traces without `S20` records: movement speed changed by a plugin above x1.6 without a learned plain-ground move.
- Sneaking at the edge of ice: the kept motion decays slower there than the plain floor's friction says.
- A server where the client's hunger lags more than one point behind the server's.

## NoSlowB: the same rule through the prediction

Code: `PredictionChecks.noSlowTick` and `MovementPredictor.itemOnly`. NoSlowA skips everything a plain friction sum
cannot explain (walls, ice, slime, liquids, ladders, webs, knockback). The prediction (PredictionA's engine) explains
all of those, but until now it only knew "the item may or may not be in use" and so accepted a NoSlow move with the
no-item input.

NoSlowB marks a tick as **surely in use** on the network thread with NoSlowA's rules: a `C08` of a judged kind (sword,
bow with arrows, food at hunger 18 or less, drink), ended by `C07`, a server end (`S09`, `S2F`, `S30`, respawn) or a
slot switch, both with its race rule and slot-switch rule; food and drink only for 30 answered
transactions; never with a window open. The slot-switch tick is cleared from the queue when its `C09` arrives after
the flying packet (the prediction runs 3 ticks behind).

On a strict tick (state settled, tolerance 1E-5) that the prediction reached with an input **without** the item, every
input **with** the item's x0.2 is tried again from the same start: Depth Strider, on-ground alternatives, velocity
(new and older), 0-8 sprint-hit slowdowns, all three sine tables, attribute and Jump Boost alternatives, jump, all nine
key combinations. The tick fails when the closest of those ends further than the tolerance (+ `margin`, default 0).
A failure adds 1-2 to the buffer (full weight at 0.05 blocks), a pass removes `decay`. Flight is not judged. Alerts
only (`mitigate: false`, ban-vl 0).

Cost: the extra search runs only on strict ticks surely in use whose best input had no item, i.e. only for a cheat
(legit ticks in use pick the item input and never run it). No allocations.

### Measured (2026-12-10)

- `VanillaMovementTest`: legit sword blocks (runs of 5-40 ticks) in the open, on ice, in water, on stairs and slabs,
  and with knockback into walls; 6 seeds x 60 s, 0-250 ms ping: 0 flags on every movement check.
- NoSlow (no x0.2, sprint kept) in the same harness, 3 seeds each: open 712-837 NoSlowB flags (NoSlowA 723-847), ice
  713-822 (NoSlowA 426-567), water 755-799 (NoSlowA 121-207), knockback into walls 716-757 (NoSlowA 455-483).
- Real traces: the corpus, the archive and every trace in the project folder (232 traces) through
  `PredictionTraceTest`: 1,659 ticks surely in use judged, 0 failed. Legit traces with item records: eating, jumping
  and dropping (`legit-eat-jump-drop-alfa-01/02`), water (`legit-water-fall-alfa-01`), bow switch, block-hit + W-tap
  (186 ticks). Ping 15-200 ms.
- No cheat trace with item records yet: a Slinky/Vape NoSlow trace (sword, bow, food) recorded with this build is
  needed to confirm it live.

### Known false positives (to verify)

- Those of NoSlowA's item rules (a plugin replacing the stack in hand without a packet, hunger lagging more than a
  point). Movement speed is the prediction's (`S20`, effects), not learned.
