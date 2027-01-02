# PredictionA

Code: `core/.../movement/` (the engine: `PlayerPhysics`, `BlockShapes`, `MovementPredictor`, `ClientSpeed`, `FastMath`)
and `core/.../check/prediction/PredictionChecks` (the check: ticks recorded on the network thread, predicted on the
main thread by `WallService` against `BukkitPredictionWorld`). 1.8.x and 1.7 clients; 1.9+ clients (ViaVersion) from
2026-12-21 with their release's movement code as version branches (`docs/CLIENT-1.9.md`, "PredictionA and
VelocityD"). No ban (`ban-vl: 0`) until live play has measured it.

**Setback** (`mitigate`, on from 2026-12-04; toggle per check in `/ac menu`, globally with "Setback on cheating" /
`mitigation.setback`, and "Setback on first failure" / `mitigation.setback-first-fail`): every failure (or only a
confirmed one, with setback-first-fail off) teleports the player to where the closest 1.8.9 input ends that tick (in
the air or with a knockback under way, run on to where the client gets the setback, #172), and the motion that input leaves is sent as
`S12` right after the `S08`. Ticks the prediction is unsure of (positions not
sent, knockback that may not have arrived, blocks not settled on the client, pushing, flight) are not judged, so lag and
velocity do not set a player back. See "Setback on wrong movement" below.

The approach is Grim's (predict every input, follow the client); the code is written from the 1.8.9 client, except the
OptiFine Fast Math tables, which follow GrimAC's `LegacyFastMath` and `OptifineFastMath` (GPL-3.0, see CREDITS.md).

| Check | Fails | Targets |
|---|---|---|
| PredictionA | a sent position farther than the tolerance from every position the 1.8.9 movement code reaches from the last one with any input the client could have had | Speed, Bhop, Strafe, Fly/Glide/AirJump, Step/HighJump, Spider, Jesus, FastLadder, NoWeb, NoSlow on soul sand, Velocity (reduced or ignored knockback), SafeWalk (stopping at edges without sneaking), any movement a cheat makes that the client code cannot |

## Engine

`PlayerPhysics.tick` is one client tick, written from `EntityPlayerSP`, `EntityPlayer`, `EntityLivingBase` and `Entity`
of 1.8.9 with the client's float and double arithmetic:

| # | Fact | Source |
|---|------|--------|
| E1 | Order: water test and flow push, `jumpTicks`, motion components under 0.005 zeroed, keys (sneak x0.3, item in use x0.2), jump, keys x0.98, `moveEntityWithHeading` | `onEntityUpdate`, `onLivingUpdate` |
| E2 | Water: `moveFlying` 0.02 (Depth Strider), x0.8 / x0.800000011920929 - 0.02, climb out 0.30000001192092896 against a wall; lava x0.5. A flying player takes neither branch (fly in water or lava moves as in the air; the water push and the 0.04 jump still apply) | `moveEntityWithHeading` |
| E3 | Ground: input = `getAIMoveSpeed` x 0.16277136 / f^3 with f = slipperiness x 0.91 (0.6, ice 0.98, slime 0.8); air: `jumpMovementFactor` 0.02, 0.026 if sprinting **in the previous tick** (`EntityPlayer.onLivingUpdate` sets it after the move); then gravity -0.08, x0.98 | `moveEntityWithHeading`, `EntityPlayer.onLivingUpdate` |
| E4 | Ladder/vine: x/z clamped to 0.15, y at least -0.15, 0 when sneaking; 0.2 up against a wall | `moveEntityWithHeading` |
| E5 | `moveEntity`: cobweb (x0.25 / x0.05), sneaking at an edge (0.05 steps), y-x-z clipping against every collision box, step (two lift variants, 0.6), out of water the water test and flow push again on the moved box before the collided axes stop (`EntityLivingBase.updateFallState`), `onLanded` (slime bounce), slime walk (x(0.4 + abs(y) x 0.2)), `doBlockCollisions` (soul sand x0.4, cobweb) | `Entity.moveEntity` |
| E6 | Collision boxes of every 1.8.9 block, with the neighbour-dependent ones (stairs, fences, panes, walls, gates, doors, chests), cocoa pods by age and piston heads (plate + arm, including 1.8.9's west arm on the wrong axes); cactus, cake and fence gates in the client's float arithmetic on the position; shapes it cannot know (moving pistons, a piston head without a facing) make the tick uncertain. Every 1.8 id 0-197 has a shape but the moving piston (36, followed by the piston cells); ids 198+, invalid metas and y outside 0-255 are air on the client as on the server (`Block.BLOCK_STATE_IDS`, `World.isValid`; `BlockStatesTest`) | `Block.addCollisionBoxesToList` and subclasses |
| E6b | What fences and walls join: `Material.isOpaque() && isFullCube()`, not gourd or barrier (so soul sand, slime, packed ice, spawners and end portal frames, but not glass, ice, glowstone or pistons). Panes join `isFullBlock()` (`isOpaqueCube` when the block was constructed: leaves, glowstone, TNT, pumpkins, soul sand, but not ice, slime, spawners or barriers), glass and panes | `BlockFence/BlockWall.canConnectTo`, `BlockPane.canPaneConnectToBlock` |
| E10 | Pushed out of blocks: at four points 0.21 from the centre, feet + 0.5, a normal cube there or above sets the motion towards the nearest open side to 0.1 (modelled; before 2026-11-19 such ticks were not judged) | `EntityPlayerSP.pushOutOfBlocks` |
| E11 | In a chunk column the client has not loaded at `((int) posX, (int) posZ)` (an `EmptyChunk`: all air) `motionY` is set to -0.1 (0 at or below y 0) instead of the gravity; columns are followed per client (`BlockSync.column`: chunk data, unloads and new worlds by transaction, since 2026-12-20; before, a column the moves read nowhere else that was not known made the tick uncertain) | `moveEntityWithHeading`, `ChunkProviderClient` |
| E7 | Jump 0.42 + 0.1 x (amplifier + 1) of Jump Boost; the `S1D` amplifier is a signed byte, so 128-255 jump lower or not at all (the sprint boost still applies); sprinting adds 0.2 along the yaw | `EntityLivingBase.jump` |
| E8 | Movement speed attribute exactly as the client holds it (`ClientSpeed`): base and every modifier from the last `S20` it processed (Speed and Slowness included: the client never applies potion modifiers itself), its own sprint modifier after it changed sprint (also after a stop that may be the server's echo of its flag byte, `S1C` with the sprint bit off: it clears the flag without `setSprinting`, so the modifier the last tick's sprint left stays, both tried until the next sprint change or `S20`; likewise after a start that may be its echo with the sprint bit on: the `S1C` sets the flag and the `S20` with the modifier can follow a frame later, reported echoes only), the default 0.1 without modifiers after `S07`/`S01` (new entity, sprint flag copied without the modifier); clamped to 0 (Slowness VII+) | `ModifiableAttributeInstance.computeValue`, `onNewPotionEffect`, `handleEntityProperties`, `setDimensionAndSpawnPlayer` |
| E9 | Sine table: vanilla (65536), OptiFine 1.8 Fast Math (4096, half a step in, right angles exact; Badlion, OptiFine) or the newer OptiFine Fast Math (4096, `sin(i * 2pi / 4096)` rounded to 8 decimals, cosine a quarter table on; Lunar). The two likeliest are tried every tick, the third only when they explain nothing and the tick is settled or within 1E-3 | `MathHelper` |

`PlayerPhysicsTest` checks known values: sprint 0.2806 and walk 0.21585 per tick, the jump arc (0.42, 0.3332, ... and
0 in the 6th tick: 1.8 zeroes motion under 0.005), the slab step, sneaking at an edge, the water sink speed and cobweb.

## Failure name in the alert (2026-11-22)

PredictionA's alert and log now start with what the failure looks like (`MovementPredictor.missKind`, only in the
failing tick, so it costs nothing otherwise):

| Name | When |
|---|---|
| NoWeb | the tick started in cobweb |
| ElytraFly | the closest input glided with an elytra (modern servers) |
| Jesus / WaterSpeed / Liquid | in water or lava: higher than possible / faster / other |
| FastLadder | on a ladder, higher than possible |
| Spider | against a wall, in the air, higher than possible |
| Step / HighJump / Fly | higher than possible: on the ground / in the first tick of the jump / otherwise in the air (also Glide) |
| LowHop / FastFall | lower than possible: within 12 ticks after a jump from the ground (LowHop, Y-port) / otherwise |
| Bhop / Speed | further horizontally than possible: in a jump or within 12 ticks after (Bhop, Strafe speed) / otherwise |
| Slow / Velocity | shorter horizontally than possible / shorter after knockback (AntiKB) |
| FlyUp / FlySpeed / FlyMove | allowed flight (from 2026-12-04): higher / faster / other than the fly speed allows |
| Movement | the position was not sent (no exact offset) |

It is only a name for staff. The verdict, buffer and settings are PredictionA's. Simulator
(`missesAreNamed`): Speed cheat mostly "Speed" (3,728 of 4,451), Fly mostly "Fly" (5,110 of 5,516), Step mostly "Step"
(312 of 381). From 2026-11-22 also Bhop (jumps all the time and gains 8 % speed in every air tick): 11,391 failures of
26,704 ticks, mostly "Bhop" (9,515 of 11,391); LowHop (70 % of the jump height): 2,163 failures, mostly "LowHop" (1,430).
Holding space and jumping all the time is vanilla and never fails: only speed or height beyond the 1.8.9 jump does.
Ticks right after a miss can get another name, because the engine keeps following the client.

## Prediction

Per client tick the predictor tries every combination of: keys (9), jump, item in use (when one may be), hit
slowdowns (x0.6, when the tick had attacks: one per attack with a Knockback item, else at most one), a pending velocity (when it may have arrived), the sprint
modifier the server's `S20` or a sprint-off echo left (until the client sets sprint itself), the sine table, the on-ground of the start
(only while not settled), Depth Strider 0-3 (only in water when the boots are unknown). It stops at the first one that
lands on the sent position (1E-9), ordered so that the last keys come first: about 8-15 simulations per tick in
practice, a few microseconds.

**Following the client.** After each tick the chosen input is run again with the difference to the sent position added
to the motion before the move. A free move's post-move motion is the move times the friction, so this reproduces the
client's motion whatever the input was: each tick is judged from where the client really was.

**Uncertainty.** The state is *settled* after three sent positions in a row the prediction landed on (position, then
motion, then the on-ground the motion's friction came from). Settled ticks are judged at 1E-5. Before that a tick is
judged loosely (tolerance 0.01 + the slack) and not at all if its move touched a block, or if it misses at a ceiling's
edge inside the slack (`WallProbe.ceilingEdge`: the head may hit there or not, 0.2 against 0.42; until 2026-12-22 a
legit jump failed there once in 159,377 judged ticks of `OmittedStartTest`, now 0 in 1.48 million). The slack comes from:

| Source | Slack |
|---|---|
| Position not sent (within 0.03 of the last sent one) | none from a settled 1.8 start: every state the tick may have left is a start of the next one ("Round 5", below); otherwise 0.03 + distance of the prediction from the last sent position; motion 0.06 + 0.08 + the move |
| Correction from a start that was not exact | friction gap 0.364 x the move + 0.08; 0.5 (not judged) if a jump may have been hidden |
| Sneaking held at an edge | 0.15 (the motion keeps growing behind a position that does not move) |
| Two inputs that end in the same place but leave different states (keys against a wall in water, a jump onto a step) | none from a settled start (2026-12-20): each state is a start of the next tick, judged at 1E-5 ("Skipped windows", below); otherwise their difference, on-ground differs: not judged |

Of two inputs that end in the same place, the one whose on-ground matches the client's report is followed (1E-8
tie-break, or the slack while not settled). The report is never trusted otherwise.

## Audit against the client source (2026-11-19)

Every rule above was compared line by line with the 1.8.9 client source (MCP 9.19 decompile: `Entity.moveEntity`,
`EntityLivingBase.moveEntityWithHeading`/`onLivingUpdate`, `EntityPlayerSP.onLivingUpdate`, `World`'s collision and
liquid queries, and every block class with a collision box). Differences found and fixed:

| Was | Now | Effect |
|---|---|---|
| Fences/walls joined only blocks with `isOpaqueCube` | `Material.isOpaque() && isFullCube()` | a fence next to soul sand, slime, packed ice, a spawner or an end portal frame reaches out to it (0.375 wider box) |
| Panes joined the same set | `isFullBlock()` | panes reach out to leaves, glowstone, sea lanterns, TNT, pumpkins, melons and soul sand |
| Cactus, cake, gates in double arithmetic | float, as the client | exact beyond 2,097,152 blocks |
| Cocoa, piston head unknown (tick not judged) | modelled | judged |
| Push out of blocks not judged | modelled exactly | judged |
| `floor(minY - 1)` as the lowest collision layer | `floor(minY) - 1` | exact at every height |
| Water/lava test after a climb out of water: `floor(max + 1)` exclusive | `World.isAnyLiquid`'s inclusive `floor(max)` | exact |

## Audit 2 against the client source (2026-11-24)

The whole movement path compared again with the MCP 1.8.9 source, this time including what reaches the client from the
server (attributes, effects, respawn). Every case has a simulated legit client with 0-250 ms ping
(`ClientAttributeLagTest`); the first four failed on the old code.

| Was | Now | Effect |
|---|---|---|
| Speed/Slowness from `S1D`, potion modifiers stripped from `S20` | the `S20` decides (client: `onNewPotionEffect` is server-only) | no flag when `S20` and `S1D` reach the client in different ticks, or after a fake effect packet |
| An `S20` (walk speed, base) counted from the moment the server sent it | from when the client processed it (`acked > seq`; `acked == seq` not judged if the value differs) | no "Slow" flags after `setWalkSpeed` at any ping |
| Attribute and Jump Boost kept over `S07` | new entity: default attribute, no effects, the copied sprint flag without its modifier | no flags after a world change, a BungeeCord switch or death with Speed/Jump Boost |
| Slowness VII+ gave a negative speed | clamped to 0 | freeze plugins (Slowness 7-255) |
| Jump Boost amplifier `max(0, a + 1)` | signed (128-255 negative) | "no jump" plugins (Jump Boost 128/250) with sprint jumps |
| A weaker `S1D` replaced a stronger effect | before 1.16 the stronger stays until `S1E` or a new entity (`PotionEffect.combine`); from 1.16 the new one always replaces it | Jump Boost II followed by I (LowHop); Weakness and Haste follow the same rule |
| At most 16 attribute modifiers of each operation | all of them | 17 or more speed modifiers from plugins |
| At most 8 slowed hits in a tick | the ninth try stands for every hit of the tick | 9+ hits with Knockback after a long frame |
| Haste kept over `S07` | none until a new `S1D` | - (stricter: a dig right after respawn) |
| Depth Strider from the boots, the server's armor at once | the highest on any armor piece; the levels it had in the last 40 ticks tried after a change | enchanted helmets; armor swaps in water |
| At most 2 hit slowdowns per tick | 8 | a Knockback sword clicked 3+ times in one tick |
| 0-8 slowdowns tried for every tick with 8 attacks | 0-1 unless a Knockback item was on the hotbar at an attack in the last 200 ticks (`attackTargetEntityWithCurrentItem`: only knockback `i > 0` slows, the first stops the sprint) | an attack flood multiplying the search by 9 (performance, no detection change) |
| Ladder meta 6-15 read as north | `EnumFacing.getFront(meta % 6)` | invalid metas from world editors |
| SpeedA/SpeedC/VelocityB: Speed from `S1D`, walk speed unknown | the same `ClientSpeed` bound | plugin walk speeds no longer flag |

## Blocks the client changes itself

The client changes blocks before the server answers, and the server may refuse (WorldGuard, spawn protection) and
send the old block back. From 2026-11-19 every such block is unsettled (not judged, see `BlockSync`) from the moment
the packet arrives until the server's answer has been processed, whatever checks are on:

From 2026-12-24 the answer ends that (#557): once the client has handled a block change that was sent after its last click
or dig on the block, it holds what that change carried, whatever it had done before (`BlockRecord.answered`). Before, a
block clicked with an item whose placement is not followed (a ladder, slab or fence), or changed by a command, stayed
unknown for 3 seconds. The block above a placed one is only marked for items two blocks high (doors, tall plants): the
server does not echo it, and other items leave it alone. The answer does not decide for 1.19+ clients (below), and only
while the world still holds that state.

- Digging (`C07` start, cancel, finish): the client sets the block to air at the instant break or at the finish. A
  cobweb broken while standing in it is air on the client at once; if WorldGuard cancels, the server sends the web
  back and the client is caught again when it processes that. **From 2026-11-19 (second PR) these ticks are judged
  with both states** (`BlockSync.clientState`, `DigView`): as long as nothing but the player's own
  digs and the server's answers to them (the same block back, or air) changed the block since it was last settled,
  the client holds
  - before its first dig (by the flying packet's arrival time): the world's state, if nothing was sent since;
  - from the dig on, with the world holding a block and no air sent: that block or air (`OR_AIR`). Every input is
    tried with the block, and if none lands exactly, again with air; the closer one counts and the prediction follows
    it. From 2026-12-20 (#106) only the block before the first FINISH if no restore was sent (the client never digs
    at air, so an earlier START did not break it at once);
  - from the dig on, with the world holding air and no block sent: air. From 2026-12-20 (#106) air only from the
    client's break on (the first FINISH; without one, the first dig: an instant break); before it the block the world
    held as the digs arrived (`DigTargets`, read on the network thread before the main thread handles the dig; two
    reads that differ, or none, make it unknown). Before, a tunnel wall the player walked along while mining it was
    air from the START on once the server had broken the block before the drain (3 ticks behind): a live false
    PredictionA Speed flag (keys 0/0, 0.021 off) and `MinedWallTest` (5 failures before the fix).

  Anything else (a click, a different block sent, air sent while the world holds a block again, another player's
  break, a ghost) leaves the block unknown, as before. Two such blocks in one tick are tried all-block and all-air
  only; a tick neither explains is not judged then. `MovementPredictor`'s `DugBlockTest`: a web broken in the walk and
  restored after 8 ticks, or kept broken, is judged with 0 failures; a NoWeb client walking through a web it never dug
  fails.
- 1.19+: the client keeps its own change until the answer to its action (ViaVersion sends it two ticks later, on a proxy
  at once), and is moved back to where it dug if the block that comes back meets it (`CLIENT-1.9.md`,
  `tracking.PutBacks`). The tick starts from there or from where it was. Measured with the real 1.19.4 and 1.21.11
  clients digging down where the server refuses it: 15 of 15 runs of 600 ticks were flagged before
  (3-4 times a run), nothing flags them now (`VanillaRecordingsTest.refusedDigsFlagNothing`).
- 1.9+ clients send nothing for a tick that stays where it was, which a sneaking one does at the edge of a block it
  dug. Such idle ticks are tried with the block there and gone; if that decides where they end or with what motion, the
  tick after them is tried both ways too (the block came back, or was dug only then). `DugUnderSneakTest`.
- 1.20+: friction, slime and soul sand come from the block that held the client up (`Footing.supportCell`,
  `Entity.checkSupportingBlock`): from what is there now in the column of the block it ended its last move on, also if
  that is gone since (`Footing.hold`; the real 26.4.1 client digging ice away under its feet failed once before,
  2026-12-30), found with a block it dug still there or gone. Ticks over the edge of ice or
  slime were not judged before; in the recordings of the real clients 70-77 % of all ticks are judged now, 62-74 %
  before (`VanillaRecordingsTest`).
- Right click on a block (`C08`): the clicked block, its upper and lower neighbour (doors toggle both halves, also
  trapdoors, fence gates, cake), the block next to the clicked face and the one above it (placing, doors, tall
  plants), and for a bed the four blocks around it.

  From 2026-12-05 a click whose item places nothing, both in the server's inventory and in the packet's item
  (`ClickEffects.inert`: empty hand, swords, tools, food, bow, armour; not blocks, seeds, hoes, buckets, dye, flint
  and steel, spawn eggs and the like), does not make these blocks unknown. The server echoes the clicked block and
  the one next to it on its next tick (`NetHandlerPlayServer`), so the client holds the world's state all along;
  `BlockSync.clientState` returns it as long as every echo carries that state, arrives within 250 ms of the click
  (`ECHO_NANOS`; a later change is something else, such as a plugin setting blocks) and the block is not one a click
  toggles (`ClickEffects.activatable`: doors, trapdoors, fence gates, cake, bed, dragon egg, redstone ore). Before,
  every block hit with a sword at the floor (blockhit, right click at the ground) left the floor and the air above
  it unknown for 3 seconds: the prediction did not judge there, which a cheat could keep up on purpose.
  `PlayerInteractEvent` likewise only marks the block for other players when the click may change it.

  From 2026-12-05 also own placements of one block with a fixed shape (`ClickEffects.simplePlace`: full blocks,
  glass, wool, logs, soul sand, ...; no slabs, stairs, snow, chests, fences, panes, walls or falling blocks), when
  the server's inventory and the packet name the same item (`BlockSync.blockPlaced` on the clicked block and the one
  next to the face). `BlockPlaceEvent` (not cancelled) confirms where the server put it and what it replaced
  (`placeConfirmed`). A block placed over air (or tall grass, dead bush, fire) is air before the click, the block
  `OR_AIR` from the click until the client has answered a transaction after the echo, then the block. The clicked
  block is its world state if it is not replaceable. A refused placement (protection, spawn protection, out of reach,
  cancelled `BlockPlaceEvent`) over air or tall grass is the world's state before the click, the block `OR_AIR` from
  the click until the client has answered a transaction after the echo of its last click there, then the world's state
  again (since 2026-12-19; before, unknown for 3 s, so a cheat in a no-build arena could keep the blocks around it
  unknown by clicking). Unknown as before: placements into water or snow, two different blocks clicked into one block
  before it settled, a placed block with no echo yet, a dig in the same block before it settled. Bridging and towering are judged now; before, every placed block and the block
  clicked were unknown for 3 seconds, so Scaffold/Tower with extra speed was not judged at all. `OwnPlacementTest`:
  legit towering at echo delay 0-12 ticks, 0 failures, over 300 of 400 ticks judged; a tower that jumps again from the
  air at each placement fails.

  From 2026-12-05 also blocks another player placed or broke once in the last 3 seconds (`BlockPlaceEvent` over an
  air-like block, `BlockBreakEvent` to air, neither cancelled): before, every such block was unknown for 3 seconds
  for every player near it, so a BedWars or bridge fight was hardly judged. The event keeps the other state the
  client may still hold (air under the placed block, the block before the break); `BlockSync.otherChange` gives the
  block `OR_AIR` (whichever is not air) until the client has answered a transaction after the block change sent to it,
  then the world's state. From 2026-12-24 the answer also ends it for blocks changed several times (#557). Unknown
  as before, until that answer: a second change in the window, a change between two non-air states
  (ice to water), a different state sent, a ghost, any own click, dig or placement on the block, explosions, pistons
  and other block events.
  From 2026-12-20 also the blocks a click changes on the client itself (`BlockSync` activation, issue #89).
  `PlayerControllerMP.onPlayerRightClick` runs `onBlockActivated` unless the player sneaks with an item; a block that
  takes the click is changed by the client at once and its item is not used. The bridge marks the clicked block
  (`ACTIVATE_HERE`), the block below it (`ACTIVATE_BELOW`: an upper door half toggles the lower one) and the rest
  `ACTIVATE_NONE`; `ClickEffects.activation` says what the 1.8.9 client does with it: a wooden door's lower half,
  trapdoors (96) and fence gates toggle the open bit (`cycleProperty(OPEN)`; a gate opened towards the player may
  turn along its axis, the same shape), cake loses a slice if the client can eat (air after the last), the dragon egg
  is not known, everything else (iron doors, iron trapdoors, stone, beds, ...) keeps its state. The server's
  `PlayerInteractEvent` notes the state it sees before it runs the same code (`activationSeen`), the state the client
  toggled. From 2026-12-25 it is noted before any plugin sees the click, for every clicked block and the one below it: a
  block the click leaves as it is on the client but a plugin changes (an iron door opened by hand) is the noted state
  until the client may have handled the change, then either, then the world's. Before, the ticks from before the click,
  judged 3 ticks later, already had the door open, and a player running at it failed. A block only such clicks changed
  since it settled is the old state before the first click, toggled once per click after the last one until the client may have handled an echo, the world's state once it has handled every
  block change sent after the last click, and either state between (`BlockStates.OR_STATE`: two states of any kind,
  tried all-or-nothing like a dig). A refused door (WorldGuard; CraftBukkit sends both halves back) is open on the
  client until it handles the echo. A 1.7 client (ViaRewind) sees an iron trapdoor as a wooden one and opens it.
  Before, every clicked door, trapdoor, gate, cake, bed and redstone ore was unknown for 3 s, so a client could walk
  through a door it never opened (sneaking with an item, a click sent after the walk, an iron door) unjudged.
  `DoorClickTest`: legit door use (clicked on the way or after pushing against it, refused) at 0-6 ticks downlink
  delay, 0 failures, 70-78 of 80 ticks judged; walking through a door opened with no click, sneaking with an item, an
  iron door or a click sent 5 ticks after opening fails at every delay. Another player's change after such a click
  is only the old state if the click could not change that state (`otherChange` with the prior state).
- A bucket used in the air: every block along the look ray within 5 blocks (both eye heights).
- On the server: a right click on a block (`PlayerInteractEvent`, also cancelled) and bucket events mark the blocks
  for every player near them, because the door or water changes in the world at once while the block change packet
  only goes out at the end of the server tick.

## Flight (2026-12-04)

Before: PredictionA judged nothing while the server allowed flight (`/fly`, creative-like lobbies, double-jump plugins
with `setAllowFlight(true)`) and for 5 s after. On a server with double jump the whole spawn was exempt. Now flight is
predicted and judged like all other movement.

| Part | How (the 1.8.9 client) |
|---|---|
| Is the client flying? (`ClientFlight`) | `isFlying` is changed only by `S39` (once the client has processed it: surely after the transaction after it, maybe at the one before), a new entity (`S01`/`S07`: survival does not fly) and the client's own `C13`, which comes before the tick's flying packet. A `C13` that starts flight: the tick flew (double jump before the move). One that stops it: double jump (walked) or landing (flew and ended on the ground, `EntityPlayerSP.onLivingUpdate` after the move); a flying move in that tick only counts if it landed. A Fly module that sets `isFlying` without `C13` is predicted as walking and fails. |
| Physics (`PlayerPhysics.flying`) | Before `super.onLivingUpdate` (so before the 0.005 cutoff): sneak -flySpeed x 3, jump +flySpeed x 3. `EntityPlayer.moveEntityWithHeading`: `jumpMovementFactor` = flySpeed (x 2 when sprinting this tick), and the vertical motion after the move is the motion before x 0.6, whatever the move, the liquid, the cobweb or gravity did. Fly speed from `S39` (default 0.05). |
| Water and lava | A flying player uses neither the water nor the lava branch in `moveEntityWithHeading` (both are `|| isFlying` in 1.8.9); before 2026-12-06 the model took the water branch and failed when flying over water. |
| Known numbers | Hovering stands still; jump held: 0.15 / 0.24 / ... towards 0.375 blocks per tick (7.5 blocks/s); horizontal 10.9 and with sprint 21.8 blocks/s (`FlightPhysicsTest`). |
| Uncertainty | Flying against a ceiling (at start or end), the position does not show the vertical motion, which continues: motion slack. In cobweb the move is 0.05 of the motion: the correction is aimed through the web, and an omitted position hides up to the whole lift. Both states possible (`S39` maybe processed, or a stop in the air with jump+sneak, where walking and flying end in the same place): the closest of each is tried, and the difference in motion becomes slack. A fly speed the client may not have received yet is not judged. |

Simulator (`FlightPredictionTest`, 1.8.9 client behind 1-5 ticks of lag with jitter, the arena with stairs, slabs, fences,
cobweb, ice, water and low ceilings, two servers: `/fly` and a double-jump plugin that cancels flight with `S39`):

| Scenario | Result |
|---|---|
| Legit, 800 runs x 3000 ticks (stress test) | 0 failures; 2,151,029 judged ticks, of which 453,220 flying |
| Legit, 80 runs (in every build) | 0 failures; 212,679 judged, 45,457 flying, 116,992 walking with flight allowed; no GroundSpoof, SprintA or SprintB flag |
| Fly without `C13` (isFlying set locally) | 17,073 failures of 29,025 flying ticks |
| Flies 40 % faster | 5,760 of 11,056 |
| Ignores the server's `S39` stop (keeps flying after a cancelled double jump) | 13,689 of 23,545 |
| Rises 0.25 faster per tick | 4,506 of 14,589 |
| Sends `C13` to fly where the server never allowed flight | 16,897 of 28,334 |

The stress test also found four old edge cases in the walking engine, which now give slack instead of a false flag: in
cobweb an omitted position can be inside or outside the web (both are tried); in water an input against a wall can
climb up (0.3) within the 0.03 an omitted position may move; from an omitted start at a step a jump can be
followed wrongly (also when the client sneaks at an edge). Corpus and all other tests unchanged, `sims.prediction` 45.50
(baseline 45.85).

### Derived checks while flight is allowed (2026-12-19)

Before: VelocityD, GroundSpoofA/B and the input rules skipped every tick while the server allowed
flight and 5 s after, so a hub with double jump gave free anti-knockback, omni-sprint and NoFall. Now only the client's
own flight decides (`ClientFlight`, from `S39`, `C13` and new entities):

- VelocityD, GroundSpoofA/B and the input rules (`input-rules.md`) judge every tick the prediction followed, also while
  flight is allowed or the client flies (the predictor tries the flying physics with the same input search).
- Fall distance resets while the client may fly (the 1.8.9 server deals no fall damage while `allowFlying`).
  KillAuraH still skips ticks the client may have flown.
- Hunger: `food > 6 || capabilities.allowFlying` uses the client's `allowFlying` from `S39` (processed or
  maybe processed), not the server's.
- A `C13` that starts flight while the client has certainly not been allowed to fly (no `S39` with flag 4 processed or
  pending) is ignored, as the 1.8.9 client could not have sent it: the tick is predicted as walking (BadPacketsO also
  flags the packet).

`MovementSimulationTest.doubleJumpHub` (hub with `S39` allow on landing, double jump cancelled by `S39` + launch `S12`,
half the seeds hungry with food 4): legit seeds 1-8 have no flags (26-37 double jumps, 100-145 flying ticks, 1000-1400
sprint ticks with flight allowed each). NoFall: GroundSpoofA 839/771; anti-knockback: VelocityD 24/27; omni-sprint:
SprintA 464/486; sprint while hungry: SprintA 365/326; Speed: PredictionA 838/1040 (two seeds each).

## Modern servers (1.20+, 2026-12-28)

Registered on servers from 1.20 on for clients from 1.14 on (`Translation.follows`).
The engine is the same one (`docs/ENGINE.md`), told by the server itself what it used to know of a 1.8 server:

| What | From |
|---|---|
| Blocks | what this client sees (`ClientWorld` on `ClientBlocks`), two states where a change is on its way |
| Speed, step height, gravity, jump strength, sneaking and water efficiency, effects, food, flight | `GivenTraits`, `GivenState`: each with the transaction it was written after, so a tick is judged by what the client certainly had, or by either of two |
| Soul Speed, Depth Strider and Swift Sneak of a client before 1.21, and leather boots | the server's armor (`Worn`), which such a client reads its own of; a tick after a change is not judged exactly where it matters until the client surely has it (`WornGear`). Later ones are told attributes |
| Keys | a 1.21.2+ client's own packet; an older one's are searched, as on 1.8 |
| Teleports | by their id. `TeleportMotions` has what each release keeps of the motion: up to 1.21.1 a relative axis keeps it and an absolute one clears it, from 1.21.2 the packet says it per axis and may turn it with the head |
| Ticks without a movement packet | a 1.21.2+ client ends each tick itself; an older one may have left some out, as with ViaVersion. The server may have changed the speed in between: those ticks are tried with the one before too (`ClientState.idleSpeed`), without which a sneaking 1.17.1 client failed by 0.002 (2026-12-31) |
| Who pushes or stops the player | `Bodies`: every living entity and boat that the client may show beside it, by the size the server's own registry gives; `Meetings` asks at each tick, and a move that may have met one it can stand against (a boat on its way, a happy ghast, a shulker) is not judged. A boat at rest is a box in its way like a block, exactly where the server has it: the client only moves one towards the place it was last told (`RestingBoats`, `RestingBoatTest`). A boat that comes to a player can hold it in a pose, so the tick after such a one starts in a pose not known. Players on their own feet and mobs only push, by at most 0.05 a tick each. Each does so in its own tick, from where the client then shows it (`LivingEntity.pushEntities`, whose client only pushes its own player): right after the client's player, or before it once a respawn put the player last. `Pushers` works out how much from both, and the tick is judged with a tolerance of what is left open (about 0.03), up to 64 of them at once, and of the larger size while one crouches, swims or grows. One that only this client is shown (KillAuraP, KillAuraL) pushes like the rest. A mob in a boat or on another vehicle pushes from its seat, which is always within the vehicle's box (`Entity.positionRider`): it is taken to be anywhere in there (`ShownBody.sits`). A move that may have met a player who rides is not judged. The tick after it is exact again: where the client went shows its motion. Not judged: a pushed tick that also has a knockback, a teleport that may not have arrived, or a trident's throw |
| Its own sprint, swim and pose | the server tells the client what its player does a round trip after it did it, and that takes the place of what the client has until its next tick (`SelfWord`): such a tick may start as either (`WordStarts`). Without it a swimmer whose sprint had just ended failed by 0.02 to 0.05. A word may come between two ticks the client left out, and the next one in the tick after it (`IdleWords`, `SelfWord.passed`, `SwimWordLagTest`: a slow swimmer far from the server; five of 200 on 1.17.1 still fail once in 3,000 ticks, with keys pressed and let go within the ticks left out). A boat over a sprinter in the water may keep it low and so begin a swim, which only a jump or a look down shows: it stays open (`Body.SWIM_UNSEEN`, `HeldSwimTest`). So it does where the motion is not known: a position left out is near where a swim ends and near where a walk does, one too far off is near neither, and a tick without the sprint ends the swim but not what the eyes saw (`LeftOutSwimTest`, 2026-12-31) |
| A sprint that stops, or an item that goes up or down, in a tick left out | the server's older sprint speed may come after a stop the client made in a tick it left out, and stands from then on: both speeds stay possible (`ClientSpeed.tick`, by what the client had answered when it said that it stopped: `ActionOrder.sprintAcked`). A walker who turns around with an item in use moves less than 0.03 for some ticks: the first of them may have run with the item or without it (`IdleTicks.firstRuns`). `SwimWordLagTest`: 40 walkers on 1.17.1 failed 47 of 100,000 ticks, now 6 (2026-12-31) |
| Its own hits | a hit on a player slows it only at a charge above 0.9, by the attack speed the server told (`AttackCharge`): 11 ticks with a sword |

A teleport's answer in another order (1.21.2/3) or in one packet (26.x) reaches the checks in the usual one (`EarlyAnswer`).

### Clients of another release (2026-12-29)

A client moves by its own release's rules, as on 1.8.8. ViaVersion (newer clients) and ViaBackwards (older ones) also
change what it is told, and `Translation` does the same to the server's packets:

| Between | What changes |
|---|---|
| 1.21.8 and 1.21.9 | knockback: shorts before, a rounded vector from then on, whichever of the two is less exact |
| 26.3 and 26.4 | an explosion's push reaches a 26.4 client in a rounded vector of its own (also from a 1.8.8 server) |
| 1.20.4 and 1.20.5, older client | it has no attribute for its step, falls, jumps, size, reach and digging speed, nor Weaving: they are its own numbers whatever the server says (`Protocols.hasAttribute`). Before 1.20.3 it is not told the server's tick rate either |
| 1.20.6 and 1.21, newer client | Efficiency, Soul Speed, Swift Sneak and Depth Strider are attributes to it, which the server does not have: ViaVersion makes them of what the player wears and holds, in packets of its own; the one for the boots also takes the other modifiers off the speed. `ViaAttributeTap` reads them behind ViaVersion's encoder, as the client gets them. Soul Speed gives it the speed only: ViaVersion makes no `movement_efficiency`, so soul sand slows it as it does without the boots |
| 1.21.1 and 1.21.2, older client | an explosion's push as floats. A teleport's motion comes in a packet of its own after it: a push if every axis keeps its motion, a knockback if none does, nothing if some do. Told to turn its head by a place to look at, it does not answer; ViaBackwards does, and that is no tick |
| 1.21.1 and 1.21.2, newer client | the server has no packet for the keys and the end of a tick: `ViaInputTap` reads them in front of ViaVersion, as on 1.8.8 |
| 1.21.5 and 1.21.6, client up to 1.21.1 | the server learns of a sneak from the keys, which ViaBackwards makes up on a timer: `ViaInputTap` reads the client's own packet. With ViaVersion on a proxy nothing does: each tick is tried with the key held and not, in it and in the one before (`SelfState.sneakLate`, `StartSearch.turn`), so one that walks at full speed while it says that it sneaks passes |
| 1.19.4 and 1.20, older client | nothing of what moves it: its own rules differ in Jump Boost, Levitation, Slow Falling and the fall a glide counts (`docs/CLIENT-1.9.md`) |
| 26.1 and 26.2 | air drag, friction and bounciness are attributes from 26.2 on; an older client never gets them |
| 26.2 and 26.3, 1.21.2/3 client | it says where a teleport put it before it answers, for which such a server kicks it: it plays there with ViaBackwards 5.13.3+ only. That puts the position into the answer and makes a rotation of the first move with both since the teleport was sent, also of one from before the client heard of it: `ViaInputTap` reads both from the client |

An explosion that breaks no block (a wind charge's, or without `mobGriefing`) still names them up to 1.21.1: they stay.

`LiveModernMoveTest` runs with 1.21.11 clients on Paper 1.20.6, 1.21.1, 1.21.4, 1.21.8, 26.2 and 26.3, with 1.21.1
clients on newer servers, with 1.21.3 clients on 26.3, with 1.20.6 and 1.20.4 clients on Paper 1.20.6 and newer ones,
and with 1.19.4 and 1.19.2 clients on Paper 1.20.4 to 26.4.1, in boots and leggings of all three enchantments.

### Elytra, rockets, Riptide and wind charges (2026-12-29)

A flight is judged like a walk: to the same 1E-5, by the client's own rules (`Gliding`, `SpecialMotion`). Several facts
decide it, and one that is still on its way makes two starts, never a wider limit:

| Fact | From |
|---|---|
| It began to glide | its own packet, which counts only in a tick in which the client could, with something to glide with on (`FlightGear`: now or within the last 40 ticks) |
| It still glides | the server's flags (`SelfWord`): only they end a glide, but on a ladder from 1.21.5 on. What came for certain settles it, what may have come is a start of its own, and so is a glide the client began since that word may have come: the server's answer to a sprint can end it again |
| Rockets that carry it | the server's rockets with this player as their target (`Rockets`): as many as it surely has, up to as many as it may have |
| A Riptide throw | the release of an item used for 10 ticks, with a Riptide trident at hand when it was drawn or now, in water or rain where the throw begins: with the throw and without. The spin ends on somebody in its way (`Pushers.passed`), which the server does not tell: turned around with a fifth of its speed, and of a sprinter with a charged weapon 0.6 of that sideways, since the client hits whom it runs into like with any attack. Each is another start |
| Levitation, slow falling, gravity | they act after the move, so a tick in which one may have come or gone leaves the motion unknown (`OwnTraits.changing`) |
| A wind charge | its push (`serverOwnMotion`) is added to the motion, as any explosion's is |
| A fishing rod | reeled in while its hook holds the player (entity status 31, `RodHooks`), the client adds a tenth of the way to the angler to its own motion (`FishingHook.pullEntity`), and the server sends nothing of it. By how much depends on where the client sees both, so the ticks it may have come in start over (`ModernSelf.pulled`) (2026-12-30). An edge stops who sneaks and takes nothing of the motion, so it stays unknown until a tick shows it, eight ticks at the most (`MoveReach.edgeHidesAll`); before, a pull over an edge failed on the lower ground (2026-12-31, `PulledAtEdgeTest`). To 1.18.1 a corner stops the player and keeps its motion along x the same way (`MoveReach.cornerHides`), and a tick whose position is left out shows neither |

Caught by it: gliding level or a thousandth too fast, a boost without a rocket, a glide without an elytra or after the server
ended it, a throw on dry land, from a trident just drawn or farther than its level gives, and a wind charge's push not taken.
`LiveModernFlightTest` flies all of it on a real server.

A tick after an unknown start (a teleport that turned the motion it kept, or another pose the server may have given it
under water) teaches nothing yet: `WordStarts.learned`. Nor does a sneaking tick that ended within 0.05 of an edge: what
the edge held back goes on behind it (`MoveReach.edgeHides`).

If the client may have swum on in it, its box is not known in the next tick either (`TickStart.eitherSwim`): among
bubble columns a standing box touches three times as many and would be thrown up that much faster.

The rules read three ticks behind the newest, so `ClientBlocks` keeps what the client saw for as long as they need it
(`PredictionChecks.answeredBefore`).

A hit in the water ends the swim in the same tick, since it stops the sprint (`PlayerPhysics.struck`): 1.13+ on a 1.8
server too, where such ticks failed by 0.01 to 0.07 before.

**A fall made up for a mace** (`FakeFallTest`, 1.21 to 1.21.11, standing, strafing and jumping, five minutes a fight). A
smash needs a fall of more than 1.5 blocks:

| Module | Confirmed at |
|---|---|
| 1.6, 9 or 22 blocks up in one tick, back in the next, then the hit | PredictionA, first to third hit |
| In the air by its word in the tick it lands, so the falls of two jumps add up | GroundSpoofB or PredictionA, second or third landing |
| The same fights without them | 0 flags |

A client on a server of another release is caught as soon (2026-12-29, #815): six pairs from 1.21 to 26.3, client older and
newer than the server. A 1.20.5 client, on its own release or on 1.21.11: the hits as soon, the landings by the fourth.

On a real Paper 1.21.11 both are flagged too (`LiveModernMoveTest`). All in the tick of the hit:
[packetorder.md](packetorder.md), "MaceKill".

Measured with Mojang's own clients: "The same clients through PredictionA" in [PHYSICS-ORACLE.md](../PHYSICS-ORACLE.md).
On a real Paper 1.21.11: `LiveModernMoveTest` in [LIVE-TEST.md](../LIVE-TEST.md).

## Not judged (followed, not compared)

Creative, spectator, riding, dead, a 1.9+ client's boat or minecart whose box may be where the move went, and a 1.8 client's boat whose place on the client is not known ("Round 6: boats and minecarts" below; their collision boxes; from 2026-12-04 the box swept from the last sent position to this one, against each entity's box grown by 1 block plus 10 ticks of its speed for the client's interpolation; before, any within 4 blocks; from 2026-12-20 every boat and minecart within 8 blocks is kept exactly up to 1,024, the rest as one union box: before, 17 or more made every tick unjudged; also from 2026-12-20 only where the player's box meets one or is within its 0.2 push, and one at rest for 3 s grown by 5/32 instead of 1 block),
more than 4 distinct velocity prefixes in one tick (before 2026-12-20 any two velocities at once, see "Skipped windows"), several attribute snapshots that may each be the last one handled (an attribute snapshot and a Jump Boost change both maybe handled: the 4 combinations are tried from 2026-12-20; one alone both ways from 2026-12-05, `Tick.effectAlt`), a block that is not loaded or not
settled on the client (`BlockSync`, recent block events), unknown block ids and a piston's moving blocks while
the client may be moving them (3 ticks after it handled the `S24`, see below).

**Blocks changed without an event** (2026-12-23, #517). A command (`/fill` from the console) or another plugin's task
sets blocks without a Bukkit event, and 1.8.8 writes them to the clients only in its next world tick. A drain between the
two read the new block as one the client has: the ticks before it were judged on ground already gone, or under a ceiling
not there yet. The server keeps these blocks in a list until it writes them (`PlayerChunkMap`), so the drains now ask it
(`ServerEngine.unsentBlocks`, `DirtyChunks`): such a block is not known in that one drain, and from the next on
`BlockSync` has its packet. A block the player itself dug, placed or clicked is followed as before. Live
(`LegitFloor`, the ground taken away under a walking 1.8.9 bot): PredictionA failed on 3 of 10 before, on 0 of 15 since.
40 bots that jump for 40 s under stone set and removed by the console (0 to 300 ms ping): 43 failures and 9 flagged
players before, none since, also with 96 blocks a chunk, which the server sends as whole sections. The views of Wall,
Phase, NoSlow and Interact leave these blocks out too.

Written by the server is not yet recorded: the packets wait for the connection's network thread, which tells `BlockSync`
as it writes them. PaperSpigot 1.8.8 runs its ticks in pairs (half of them start less than 20 ms after the one before,
then comes a pause of nearly 100 ms), and after a stall it catches up at 3 to 6 ms a tick, so the next drain can come
first. `SentMarks` queues a mark behind the packets at the end of each tick (`ServerEngine.atTickEnd`), and PredictionA
and the checks that ask what is around the player leave their ticks for the next drain while a mark is out. Phase and
Wall already confirm behind a mark of their own. In ordinary fights about one drain in seven waits, nearly always the
second of a pair, which has few new ticks. Live scenario `arena`: 40 jumping legit bots while the console sets and removes
10,000 blocks over each: 165 failures and 30 flagged players without the marks, none with them.
It also fits two flags of a legit 1.20.1 bot in one drain of a daily run: predicted 4.2000, the height under the platform
the console builds above it in that second, which the bot rose through.

**The world border is a wall** (2026-11-21). `World.getCollidingBoundingBoxes` gives every block outside the border
a stone box for an entity inside it (`isInsideBorder`, one block of hysteresis), so the client walks into the border
as into a wall; the model walked through it and PredictionA failed at the edge of the map.

From 2026-12-20 the client's own border at each tick (`ClientBorder`, issue #89), from the `S44` packets
(`ConnectionEvents.serverWorldBorder`, trace record 70) by transaction: set size, lerp, center and initialize as
`S44PacketWorldBorder.func_179788_a` applies them. A lerp runs on the client's clock from when it handled the packet:
at most the time since the server wrote it, at least 50 ms per client tick after the eleventh after its answer to the
next transaction (a frame runs at most ten ticks, packets are handled at its start), so the diameter is a range (exact
when still, about the ping plus 0.55 s of the lerp's speed while it moves). A packet the client may or may not have
handled gives the hull of both. `World.isInsideBorder` is followed per tick from where the tick starts (the last sent
position, within 0.03): the border grown by a block while counted inside, shrunk by one while outside; a respawn's new
entity counts inside, and its new world may have the default border until the `INITIALIZE` after it. A cell is stone
when the client counts the player inside and the cell is outside every border in the range, the world's block when it
counts the player outside (1.7 clients have no border) or the cell is inside every one, else unknown. Not known
(before the first `INITIALIZE` after a join the session saw, after 16 border packets in one ping, a tick more than 32
ticks behind while the border moves; until 2026-12-30 also while it stood still, so that after a hang of 1.6 s a modern
server, which has no old rule, judged none of the ticks it had missed): the old rule, stone outside the server's border while it has not been resized or moved for 3 s and the
player was not outside it in the last 10 s. `ClientBorderTest`. The open-air tests of Velocity, Fly and Speed
(`BukkitMotionView`) still count cells outside the server's border as not clear. From 2026-12-22 the server's border
(`BorderCells`) is kept per world with its centre: a `setCenter` without a resize left the old walls in place until the
next resize, and a resize went unseen while a drain lane had players in two worlds. `BorderCellsTest`.

**Pistons are followed through their `S24`** (2026-12-05). Before, every cell a piston move touched (base, head,
moved blocks, their neighbours) was unknown for 3 seconds. Now `BlockPistonExtendEvent`/`BlockPistonRetractEvent`
(before `doMove`) keep each changed cell with its state before the move (`PistonCells`: base, head, each moved block's
source and destination; a block the move destroys sits in one of those), and the bridge records the `S24` each
client is sent (`BlockSync.pistonSent`, the sequence before it). Per tick (`BlockSync.pistonPhase`):

- transaction before the `S24` not answered past: the client has not moved anything, the cells are their old states;
- from then until `PISTON_TICKS` (3) client ticks after the first tick that answered past it: unknown (the moving
  block's box is `TileEntityPiston.lastProgress`-dependent and the pushes come after the player's move at progress
  0.5, 1 and the placing, so which tick handled the `S24` decides them);
- after that: the world's state, once the server's own move is done too (no id 36) and no moving block was sent to the
  client that it may have handled after placing the block itself (`BlockSync.pistonSettled`).

A cell two moves changed in the window, any other block event on it, or a client that was not sent the `S24` (out of
range) keeps the old 3-second rule. Since 2026-12-21 a move the `S24` carries is played by PredictionA instead of the
unknown phase (below, "Piston pushes are judged"). The wall checks keep all piston cells unsettled for 3 seconds.

**After an uncertain tick the motion is learned again** (2026-11-21). A piston moves the player between its ticks
(`TileEntityPiston.updatePushedObjects` calls `moveEntity`, the motion stays). The pushed tick touches the piston's
cells (marked unknown for 3 s: the piston, the head, two cells ahead, every moved block, the cells on both sides of
it and the cell beyond, where a player in front of it ends up), so it is not judged; but the correction learned the
push as motion, and the next tick, already outside those cells, failed by up to 0.2 blocks
(`MovementPredictorTest.pistonPushIsNotJudged`, 20 of 16 pushes failed). Now every tick whose prediction was uncertain
leaves the motion unknown (`settle` 0, full motion slack): the next ticks are judged only once three exact positions
have taught it again. Block traces unchanged; on traces without blocks (unknown cells everywhere) PredictionA's
failures fell from 134 to 65.

**Close combat is judged** (from 2026-11-19). The 1.8.9 client never pushes its own player away from other players or
mobs: `EntityLivingBase.onLivingUpdate` runs `collideWithNearbyEntities` only `if (!this.worldObj.isRemote)`, and the
server sends no velocity for its own push (`addVelocity` does not set `velocityChanged`). Players and mobs have no
collision box either (`getCollisionBox` is only overridden by boats and minecarts). Until then every tick with another
player within 1.85 blocks was skipped, which is most of a melee fight. An explosion alone is judged too: the client
adds `S27`'s motion exactly and only removes the blocks (`doExplosionB`), which `BlockSync` marks unsettled.

## Velocity

Several velocities pending (with ping): the client handles them in write order before its move, an `S12` setting the
motion and an `S27` adding to it, so in one tick it applied some first ones of them: a prefix. From 2026-12-20 (#86,
#88) every prefix from the newest it certainly had to the newest it may have had is a candidate (`Tick.vel*` the
longest, `Tick.alt*` the shorter ones, the motion each leaves; prefixes that leave the same motion are one), plus none
while nothing is owed, and the tick is judged against all of them. The chosen prefix is dropped; what only some of the
choices that ended alike applied stays, not owed (`velOptional`), until the client certainly had it and did not take it
again. Before, two velocities at once were followed but not judged, so a client that ignored both was rarely failed
(two hits within a round trip), and a pair split over two client ticks by jitter failed a legit client (the newest was
followed although the client had only the first).
Before 2026-11-23 it tried the newer one or none and followed the wrong motion (found by `VanillaMovementTest` (core), knockback
at 50 ms ping: PredictionA `off 0.73617`).

**More than the queue holds (2026-12-28).** The queue held 16 velocities and forgot the oldest when a 17th was written. The
server writes an `S27` to everyone within 64 blocks of an explosion, also where the blast pushes nobody, so a cannon
firing 17 TNT anywhere near made the queue forget the knockback of a player who was hit in that moment: the honest one
failed, and the one who ignored it passed. Now an explosion that pushes nothing is no velocity at all
(`PlayerContext.serverExplosion`), the queue holds 32, and from the 17th on a salvo written between the same two
transactions is added up into one. A tick that may have got only a part of a salvo, or a velocity there was no room for (a
client seconds behind), is followed and not judged. `VelocityWindowTest`: 8 to 40 explosions a tick for one or four ticks
with a knockback before them, at 0-300 ms with jitter, 0 failures (30 in one run before), and the ignored knockback fails
in every salvo.

`S12` and `S27` carry the transaction written before them. The velocity may have been applied in a tick whose flying
packet came after the client answered that transaction, and certainly was once it answered the next one: the predictor
tries it while it may have arrived and must use it in the first tick it certainly had. A velocity the chosen input used
is dropped with every older one.

**Flat open ground is judged while the start is loose** (from 2026-11-19). A tick that touched a block while the
start was only known to within the slack (positions the client left out, the first ticks after it sends them again)
was skipped, so that a step, a wall or a sneak edge could not turn a small difference into a large one. A player who
stood still and starts walking lost three ticks that way every time, and the floor itself counted: a fall stopped by
the floor sets `bumped`. Now such a tick is judged when only the floor stopped the fall (`PlayerPhysics.floorOnly`: no
wall, no step tried, no edge) and the swept box, grown by the slack on each side, stands on plain full cubes (default
slipperiness: not ice, packed ice or slime) with only air or plants without a box above, up to the head
(`ShiftedStart.openFloor`). Every start within the slack then lands on the same floor, which only clips.
`MovementPredictorTest`: 90,144 → 94,439 judged legit ticks, 0 failed. `autoclicker-held-alfa-01` 129 → 307 judged,
`legit-alfa-after-autoclicker-off` 195 → 244, 0 failed.

From 2026-12-22 every step that was taken sets `bumped`, also one that ended lower than the move asked: a knockback up
from the ground against the edge of a ceiling ducks under it (lift to the ceiling, across, down to the floor). A start
0.03 off ducked where the client rose, and the tick was judged (1 false flag in 100 simulated 1.9-1.12.2 runs).
On 1.14+ the jump key, which climbs a ladder or vine, is also tried where a move of more than a block ends beside one
(before only where it began: a knockback of 1.2 blocks in a tick onto a vine failed as FastLadder).

## Skipped windows judged (2026-12-20, #88)

Four places where PredictionA followed the client without judging it, each now judged against a bounded set of
alternatives:

| Window | Before | Now | Alternatives per tick |
|---|---|---|---|
| Two or more velocities pending (#86) | followed, not judged while more than one was eligible | each prefix in write order (above); once the transaction after the newest is answered only the full prefix | at most 8 velocity candidates + none (`MAX_VELOCITY_ALTS` 7); more: followed, not judged |
| An `S20` and an `S1D` both maybe handled | not judged | the 4 combinations of attribute and Jump Boost (`Tick.effectMix`); combinations that differ only in Jump Boost are run only with the jump key | 4 (2 with one of them unsure) |
| Two inputs ending alike with different states (a jump and a step onto a slab, keys against a wall in water, a knockback a wall took) | 3 ticks of learning: tolerance 0.01 + their difference, not judged when the on-ground differed | from a settled start, every such state is kept (`ClientState.altStarts`) and the next tick searched from each and judged at 1E-5; strict again after it if it landed | at most 3 starts (`MAX_TIE_STARTS` 2 + the followed one); more, or the search stopped early: as before |
| Piston pushes | not judged | judged (#88, below) | every way each move's `S24`, echo and end may have fallen, per kept hypothesis (`PistonHypotheses`: at most 32 variants, 16 kept, 4 moves within 20 blocks); more: followed, not judged until the moves end |

Measured (simulated 1.8.9 client, setbacks off):

- `VelocityWindowTest`: pairs of knockbacks 0-3 server ticks apart (also two identical ones in one tick) and a burst of
  three knockbacks with an explosion in two ticks, downlink delay 0-6 ticks, jitter 0 or 2 ticks (in order), 1,200
  ticks per run. Legit: before 1-13 false failures per run with jitter or the burst (a pair split over two client
  ticks), now 0 on every run, every tick after the start judged (1,195; before 1,148-1,195). A client ignoring every
  `S12`: failures in the window before 3-45 per 20 pairs (7-20 for pairs in one server tick), now at least one per pair
  at every delay and jitter (20-45; bursts 21-43 per 15, before 3-14).
- `ClientAttributeLagTest.speedAndJumpBoostTogether`: Speed and Jump Boost changed in the same server tick five times,
  0-5 ticks of delay, jitter 0 or 2: 0 failures, 595 of 595 ticks judged (before 586-590). `highJumpWhileBothChange
  Fails`: a client that jumps with 5 more levels of Jump Boost exactly in that window, 1-5 ticks of delay: every such
  jump fails (before 0 of 4).
- `MovementPredictorTest.ticksAfterATieAreJudged`: 227 ticks after a tie (keys against a wall at the water's surface),
  all judged at 1E-5; a lift of 0.006 in exactly those ticks fails in every one. Until 2026-12-22 the test's 44 ties
  were a client's sine table not learned yet, not two inputs.
- `CorpusTest`, `SimulatorTest` (baseline unchanged), `PredictionTraceTest`, `MovementSimulationTest`, all core
  prediction and movement tests: no new failure.

**Piston pushes are judged** (2026-12-21, #88). The client moves the blocks itself when it handles the `S24`
(`BlockPistonBase.onBlockEventReceived`): moving blocks (36) with a `TileEntityPiston` each, which update after the
player in every client tick (`World.updateEntities`) and push it with `moveEntity` (0.5625, 0.5625, then 0.25 when
placing the block; a slime block pushed out sets the motion along the facing instead). `PistonMotion` models that: the
move as the client plays it (broken blocks, moved blocks last first, the head, the base; a retract places a head still
moving, a sticky one pulls or leaves its head), each moving block's box at `lastProgress` (pulled back while extending,
the moved block's own box: full cubes, bases, heads; other shapes make the tick uncertain), the pushes in the order the
tile entities were added, and the two block changes the server sends later: its echo (moving blocks without a tile
entity; on a cell the client's tile entity already placed this is a box-less moving block until the end) and its end
(the placed blocks, which remove a tile entity still moving without its last push). The piston oracle holds it to
vanilla 1.8.8 tick for tick (`docs/PHYSICS-ORACLE.md`, "Pistons").

Which tick handled each of those packets is known only to within the transactions around them.
`BlockSync.pistonList` gives, per tick, the moves the client may be inside of (from before the `S24` until the end is
certainly handled, newest `S24` per piston, at most 3 s) with each event as not, maybe or certainly handled.
`MovementPredictor` keeps hypotheses (`PistonHypotheses`): every tick, each hypothesis branches over the events that
may have arrived before the tick, the last tick's tile entity updates push the start, and every variant is searched as a
world of its own (from every kept start). The variants that explain the client's position are kept for the next tick;
with none, the closest, and the tick fails as any other. A variant whose world and pushed start equal an earlier one's
is not searched again. A move more than 8 blocks from the player (`FAR`) is followed one way only. The world gives a
listed move's cells as they were before it (`BukkitPredictionWorld.pistonCell`), so the hypotheses own every change.

Not judged, as before (the tick is followed and the motion learned again): more than 4 moves within 20 blocks (farther ones are not followed), 32 variants or 16 kept
hypotheses at once; a move whose cells another change touched (two moves in the window, a player's block); a moved
block that is not a full cube, base or head near the player; a server whose piston event does not tell moved from
broken blocks (`PistonBlocks`); a tick whose miss depended on the head's shared bounds (`BlockPistonExtension` collides
with the bounds of the last head ray-traced: the full cube is followed, `PistonMotion.headSensitive` reports when one of
the 6 plates would answer otherwise); and, for a 1.7 client, a move it plays differently from the server's list (a
slime block, a 1.8-only block, anything but a straight row or one pulled block: `PistonMove.legacyExact`).

1.7 clients (2026-12-21, #161) follow 1.7.10's piston code in the same model: a sticky retract that pulls nothing
clears the head's cell at once, and the pulled-back box of a moving block is not reordered (`PistonMotion`, proven by
`PistonOracle17Test` against vanilla 1.7.10, `docs/PHYSICS-ORACLE.md`). Simulated 1.7 client (the same test, through
`LegacyBlocks`): 0 failures, 161 of 165 push ticks judged; one that ignores the pushes fails 104 ticks.

Measured (`PistonPredictionTest`, 20 seeds x 1,500 ticks, four pistons around the player: a push along the floor, a
sticky floor lift, a sticky row of two blocks, a push down; each fires 3 % of the ticks once its last move ended; packets
1-3 ticks late, 30 % of the ticks' block events a frame after their transaction): legit 0 failures in 29,233 judged
ticks, 156 of 161 push ticks judged, largest legit offset 1.4E-14 (exact). With 8 % per piston (several moves at once
all the time): 0 failures, 288 of 383 push ticks judged (the rest exceed the hypothesis limits). A client that ignores
the pushes fails 100 ticks (against 161 legit push ticks); one that walks the server's world through the moving blocks
fails 320. Cost: 119 us per tick with a move listed near the player against 39 us without (test world; no change and no
allocation when no move is listed). `BlockSyncTest.pistonMovesAreListedWithTheirEvents`.

## Measured

| Data | Judged ticks | Strict | Failed | Largest legit offset |
|---|---|---|---|---|
| Simulated 1.8.9 client (`MovementPredictorTest`, 40 seeds x 3000 ticks: slabs, stairs, fences, cobweb, ice, soul sand, water, snow, low ceilings, knockback 1-3 ticks late, sprint hits, item use, Fast Math) | 94,439 (90,144 before open floor) | 73,093 | 0 | strict 5.0E-15, loose 0.41 (within its slack) |
| Real legit traces, floor inferred from where the player stood (traces before 2026-11-17 carry no blocks) | 98 | 97 | 0 | 1.4E-14 |
| Real legit traces with recorded blocks (5, incl. `legit-alfa-wall-corner-04`: walking in a corner between clay walls, RTT 15 ms, no jitter or loss) | 620 | 600 | 0 | 7.1E-15 |
| `legit-eat-jump-drop-alfa-01/-02` (2026-11-18, blocks): eating, jumping and dropping the food with Q, ~20 ms ping | 231 | 229 | 0 | 2.3E-13 |
| `legit-water-fall-alfa-01` (2026-11-22, blocks): falling and swimming into a stepped column of water sources over a pool, climbing out onto blocks | 957 | 925 | 0 (5 before the fix) | within loose slack (4.0E-3) |
| Close combat and explosions judged (2026-11-19), all 145 project traces | 8,983 (before 7,663) | 8,667 | legit: no new failure on a trace with blocks (`autoclicker-held-alfa-01` 37 → 129 judged, 0 failed; `blink-eat-alfa-03` 1,524 → 1,803, failures unchanged); KeepSprint cheats now fail often (keepsprint-cheat-09: 6 → 21) | |
| All corpus traces, inferred floor | 3,509 | 3,319 | 56 | (the failures are at walls the inferred world does not have, and cheats) |

Simulated cheats (10 seeds each): Speed x1.15 on the ground 5,629 failed ticks, Fly (no fall) 5,817, Step +1 block 505,
Strafe in the air 8,701.

Real legit traces judged so far are few, because older traces have no blocks and no own entity id. The inferred world
also explained a 1.8.9 detail live data showed at once: the air acceleration uses the previous tick's sprint state.

## Known risks

- Fixed 2026-11-18 (alfa 004, flagged live 14 times in 15 s): the client keeps its bounding box, so against a wall the
  box ends exactly on the block edge, while the box rebuilt from the sent position (+- 0.3F) can end an ulp inside the
  wall (50.69999998807908 + 0.3F = 51.00000000000001). Vanilla's offset code ignores a wall the box already overlaps,
  so the prediction walked through it. Boxes within 1E-9 of a block now count as touching.

- Fixed 2026-11-22 (alfa, "out of water / flowing water"): out of water, `moveEntity` tests the water again on the
  moved box (`EntityLivingBase.updateFallState` calls `handleWaterMovement`), so a fall into flowing water is pushed
  0.014 along the flow after the move, before the air friction, and again at the start of the next tick. Without it
  the tick after the entry missed by 0.014 x 0.91 along the flow (5 failures of 0.0018-0.0086 in
  `legit-water-fall-alfa-01`, now 0; `PlayerPhysicsTest.movingIntoWaterPushesAfterTheMove`).
  The same trace showed FlyA flagging the climb out of water (+0.06 to +0.33 from the ground): the motion came from
  the previous tick's water test, outside the judged box. FlyA's box now also holds where the previous tick started
  (FlyA was removed on 2026-12-23).
- Traces with blocks (recorded from 2026-11-17) have not been replayed yet: the first ones decide the real-world
  numbers. Water, lava, ladders, soul sand and ice are modelled; from 2026-12-20 the physics oracle proves the model
  equal to vanilla's movement code on them (below), real traces with them are still few.
- A plugin that changes the player's movement without a packet the core sees (custom velocity through NMS) would fail
  every tick it acts. Walk speeds and attribute modifiers arrive with `S20` and are modelled (2026-11-24).
- Chunks the client has not received yet (2026-12-20): `BlockSync` follows the client's columns by transaction
  (chunk data, the unload chunk packet, a new world at join and respawn); a column the client has certainly not got
  is air and the player in it sinks at 0.1 (1.16.4+: falls; 1.13-1.16.3 not judged; `MissingChunkTest`), one whose data or unload is in flight is unknown.
  A player who was online before the session (a reload), a chunk sent before it began, a version only the proxy tells
  later, and 2,048 unloads in one ping: missing columns are unknown until the next new world.
  Issue #174 (2026-12-21, LiveLagTest at 300 ms: PredictionA "Fly, off 0.07644" three ticks after a teleport 3,300
  blocks away, the client sinking at 0.098 in a chunk not received yet) came from replay only. Live, a column whose
  data is in flight makes all its cells unknown (`BlockSync.clientState` -1 until the data is answered), so those
  ticks are not judged: 0 such flags in the live `traceFlag` records of 3 lag runs, while every replayed trace flagged
  after the join and the far teleport. Traces had no chunk packets and the replay world took every column as loaded.
  From 2026-12-21 traces carry the columns the platform follows (`traceChunk`: load, section update, unload, new
  world, followed or not), and the replay world answers like `BlockSync.column` (`TraceWorldTest`); a column a trace
  never names was loaded before it started. Older traces keep every column loaded. A trace and each replay keyframe
  start with the columns as `BlockSync` stands (`traceColumns`, marked where the client had answered them), since
  the join's own new world goes out before a trace starts. `MissingChunkTest` pins the live side: a column in flight
  is not judged, sinking or falling. Measured on one `LiveLagTest` run (29 bots, 100-300 ms), the same traces
  replayed without and with the chunk records: legit bots 55 PredictionA flags (16 confirmed) on 21 traces against 2
  (0 confirmed, the #173 sprint echo, fixed separately), every cheat's confirmed flags the same or within the
  teleport window (LagGlide6 73 to 70), and the replay now matches the live counts (LagGlide6 71, LagVeloHitter6 2).
  The join's own `S01` goes out before the session exists. The session therefore follows that world from its own start,
  which is before the server's first chunk (#190, `BlockSync.followJoin`, `JoinWorldTest`). Until 2026-12-23 it did not,
  and a column the server had not sent since the join stayed unknown until the next respawn.
- Fixed 2026-11-18: a `C07` drop ended the item use at once, but the client keeps eating (slowed) until the server's
  `S2F` replaces the stack. The two eat-jump-drop traces failed 5 and 9 ticks (0.0039-0.028 blocks), now 0.
- Fixed 2026-11-24 (live flag while sprinting, eating and dropping the food, off 0.02772, keys 0/0): after a drop the
  server eats its first use on (same stack object) and finishes it while the client already eats again. A `C08` that
  reaches the server after that finish reads `traceItemUse` NONE (20 food there), but the client eats at its old food
  level until it processed the `S19`/`S2F` (and the `S06` sent from the next flying packet). A NONE use now counts as
  possible while a server end or an `S06` is in flight. `EatDropRunTest`: simulated client, 40 seeds x 1500 ticks,
  sprint, jumps, drops, downlink 0-2 ticks with spikes: 0 failures (1 per seed or so before the fix).
- Blocks the client changes itself by clicking. Each 1.8 client's own blocks (`client-blocks`, on by default,
  `docs/design/player-blocks.md`) follow every item: what it sets is worked out exactly, as one of two states until the
  server's answer is handled, and a cell the item cannot change stays known. Until 2027-01-02 shaped blocks (slabs other
  than stone ones, all stairs but oak, gates, anvils, fences) made the clicked block and the one beside it unknown, and
  those ticks were not judged; a slab placed on its own kind was taken for a second slab (#1010). `BuilderTest`: a
  simulated client that builds and digs, 0-450 ms with jitter and loss: 0 failures, 0 wrong blocks.
  1.7 and 1.9+ clients, and `client-blocks: false`, still read `BlockSync`: buckets and shaped placements are unknown
  until settled there, so not judged and not a false flag; clicks with an item that places nothing no longer are, nor
  simple block placements (2026-12-05), nor clicks that open doors, trapdoors and gates (2026-12-20). Accepted: a
  protected door clicked again and again is either state while an echo may be in flight (a legit client really holds
  either); the dragon egg is unknown; a spawn-protected door clicked on its upper half is not sent back by the server
  (pre-existing, rare); a click on the door whose state another plugin changed in the same server tick, before the
  anticheat's task, has the wrong prior.
  Digs no longer hide anything but air, and a `C07` start only counts as a break if the block can break at once
  (`BlockHardness`: hardness from the 1.8.9 client, the best tool there is (golden, Efficiency V, 38) and the
  player's Haste; relative hardness of at least 1, `PlayerControllerMP.clickBlock`). A cobweb never breaks at the
  start in survival, so a NoWeb that keeps starting digs at the web it stands in is judged in the web until a
  finish (from 2026-11-19, third PR). A Haste the server removed or lowered counts until the client has
  processed it (the transaction after `S1E`/`S1D` answered; `PredictionWorld.clientHaste`, from 2026-11-21), so a dig
  in that window may still break at once (`ClientHasteTest`).
- A block the server marks unknown (`BlockSync`: resent after a click on it, a block event) only made the input that
  touched it uncertain; another input that stopped short of it could still be the closest, miss and be judged. Fixed
  2026-11-29: a miss is not judged when any input tried touched an unknown block, and the motion is followed with full
  slack (`MovementPredictorTest.wallNotKnownIsNoProof`; before: 4 of 24 walks into an unknown wall failed, now 0).
  Found in test-mode auto-replay on a test server (alfa sprinting into a birch log while placing dirt against it, ping
  23 ms): the forward input hit the log, the strafe that missed by 0.0207 was judged. Offline the trace passes either
  way (the trace's blocks are never unknown); it is not in the corpus (attacks without entity snapshot).
- Hits on entities only this client has (the bait and guard clone deleted 2026-12-23, still in old traces) were
  cancelled before the checks, but the client slows its sprint for them (x0.6) as for any hit. Before 2026-11-29 the
  prediction never tried that slowdown: test-mode replays (KillAura + AimAssist on the probe, ping
  23 ms) failed PredictionA 10, 6 and 2 times ("Slow", 0.035-0.06) and SpeedB with them. The bridge now records them as
  `clientHiddenAttack` (trace record 61), which PredictionA, SpeedA/B and NoSlow count as hits
  (`Clicks.movementAttacksThisTick`); no other check sees them. `HiddenAttackReplayTest`: replay #12 6 fails
  as recorded, 0 with the hidden attacks (11: 10 to 0, 13: 2 to 0).
- Two setbacks to the same place with a transaction between, the client lagging (join with 3.5 s ping, test-mode
  replay, 2026-11-29): the client answers the first, then sends its next tick at the same place in the
  same rotation (the S08 zeroed the motion, so that tick does not move), which `PlayerContext` took as the second
  answer; the real one came 45 ticks later and was judged as a 2.4-block move (PredictionA 4 fails, with SpeedA/B and
  FlyA). A C06 at the last answered teleport's position and rotation after the client moved away, before the
  transaction written after that teleport, is now that teleport's late answer (`TeleportHandlingTest`); #26: 0 of
  those 4 fails offline.
- Lunar's sine table (2026-11-29, Charli on the owner's server, PredictionA x318 and x432, off 0.00002-0.0001 on flat
  ground, keys 1/0, ping 18 ms): Lunar ships the newer OptiFine Fast Math table, not the 1.8 one. Walking almost
  straight along z, motionX stays under 0.005 and is zeroed every tick, so x is the input's `-sin(yaw)` share alone:
  0.0042986 per tick against 0.0041888 (vanilla) and 0.0042009 (1.8 Fast Math); the newer table gives 0.004298624
  exactly (index 4074 without the half step). Now tried as a third table (`ModernFastMath`), only after the two
  likeliest miss, so the cost is unchanged (corpus 45.5 simulations per tick, baseline 45.85). A tick that misses no
  longer changes the preferred table (a cheat's move fitting one by chance), which also lets VelocityD find more
  anti-knockback in the simulator (KB_IGNORE 167 to 228 of 464). `LunarFastMathReplayTest`: test-mode replay #6, 25
  fails, now 0 after the first 20 ticks (the replay starts mid-air sprinting, which no record says: ticks 5-8 miss by
  0.00588, the sprint's extra air speed, offline only).
- A plugin that changes blocks without a Bukkit event in the same server tick, before the anticheat's task runs, can
  have the world ahead of the client for that tick (WorldEdit; not the block the player clicked, since 2026-12-25).
- World border (2026-12-20): a client whose game timer runs fast (Timer) counts more ticks than wall time, so the
  lower end of a lerp's range is too far along; a shrinking border is then a wall where its client has none yet
  (PredictionA may fail where Timer flags anyway). Water at the border: `isOffsetPositionInLiquid` reads the border
  with the position after the move, which may flip the flag in the middle of a tick; not followed.
- Measured on real block traces only on flat ground, walls, a ceiling and eating (9 traces). Water, lava, ladders,
  vines, cobwebs, slime, soul sand, ice, stairs, slabs, fences, doors and trapdoors are proven equal to vanilla's own
  movement code by the physics oracle (2026-12-20, below), but not yet measured on real traces: what is left between a
  legit client and a failure there is the predictor's part (keys, sprint, attribute timing, the 0.03 omission), not
  the physics.

## Line-by-line audit 3 (2026-12-22, #281)

The oracle's server jar was proven to be the client's own movement bytecode, the client-only classes decompiled and
compared, and every block state checked against vanilla (`docs/PHYSICS-ORACLE.md`). Fixed: a flying player is not
pushed by water nor caught by cobwebs (a toggle this tick uses the flight it began with); flight held by a ladder hides
its motion; pumpkins, melons and barriers push a player out like stone; 1.7.10's powered fence gates facing south or
north; and the world border's wall is stone only to collision (fluids, ladders and joining shapes along it read the real
blocks). And the search: sneaking where an edge is within reach, an exact landing no longer ends it, since a key the edge
holds back ends in the same place with another motion (a sneak hop from rest at an edge failed the next air tick by
0.0014 on 1.8.9 and 1.12.2; `heldBackAtAnEdgeIsATie`).

### Round 2: what the server does to the client's motion (2026-12-22)

The oracle's vanilla client now also gets knockback, explosions, hits, effects, hunger, stalled connections and relative
teleports, alone and together (`VanillaClientTest.serverEventsFlagNothing`, `docs/PHYSICS-ORACLE.md`). What differed
from `NetHandlerPlayClient`, each with a unit test (`TeleportMotionTest`: all five kinds fail without the fixes):

1. **A relative `S08`** (`/tp ~ ~1 ~`, plugin launch pads) was not followed: its `C06` counted as a tick (PredictionA
   22-291 false failures a scenario, TimerA/C, WTapC). `TeleportQueue` now matches it per axis: an absolute axis exactly,
   a relative one at the client's own position plus the offset (within 0.03 only if the client left its position out).
   The motion of a relative axis goes on (`Tick.resetKeeps`), an absolute one is cleared.
2. **A velocity written before a teleport and handled in the same frame** was still owed after it: a hit followed by a
   pearl or a plugin teleport was a false failure. The answer now clears it per axis (`clearVelocities`), as the check's
   own setbacks did already.
3. **A velocity written after an unanswered teleport** could be taken by a tick before the answer. The client handles its
   packets in order, so it cannot (`offerVelocities`).
4. **Two Jump Boost changes within one round trip**: the level between them was forgotten (LowHop, off 0.2; a kit that
   clears the effects and gives its own). `ClientJumpBoost` keeps each by transaction, as `ClientSpeed` does for `S20`.
5. **On-ground and cobweb go on through a teleport** (`setPositionAndRotation` touches neither): the first tick after it
   is slowed by the web the last move ended in, and jumps from the ground it had.
6. **The box a teleport rebuilds** is also compared exactly against floors and ceilings (61.20000004768372 + 1.8F is
   63.00000000000001: the head is an ulp inside the block, which the client then ignores), and for as long as the player
   stands there, not for one tick (`PlayerBox.exactX/Y/Z`). 1.13+ clips within 1E-7 and is left alone.

7. **An answer and a tick that look alike** (the fuzzer's teleport runs, off 0.0784): two `S08`s to one place, a tick
   apart. The tick after the first answer ends there too, with no motion, and in 1.8.9's packet for it nothing says
   which of the two it is; the real second answer then looks like a tick. Both are followed: the state after the answer
   and the state after the tick are starts of the next one, which is judged exactly from each (`Tick.resetDoubt`,
   `Tick.maybeAnswer`; `TeleportDoubtTest`). At most as many ticks as answers were matched may have been one, and none
   once the transaction after the teleport is answered. A teleport with an id (modern servers) leaves no doubt.
8. **1.9+: idle ticks after an answer** were not found: the position "last reported in a tick" was already the judged
   tick's own, so no idle tick lay within 0.03 of it.
9. **1.14+: the first idle tick of a run** took its crouching pose from its own sneak key instead of the tick before
   (off 0.0037 when sneak was released in it; `IdleKeysTest`). **A new player entity** has its own sprint: its first
   air speed was the old one's (off 0.0182 two ticks after a respawn with sprint pressed). A start that came between the
   `S07` and its answer may be the old player's or the new one's, so the ticks until the next start or stop are followed,
   not judged; from 2027-01-02 that stop's own tick too, which still has the air speed of the one before (off 0.0059 in
   2 of 1,800 simulated players, both on 1.8.9; `RespawnKeysTest.theTickOfTheNextActionIsStillUnsure`).

With all of it known, **the tick after any teleport is judged** when the state before it was: strictly after a settled
one, where it was free before (`theFirstTickAfterATeleportIsJudged`). Ticks before the answer are followed, not judged.
After an answer that was not recognised (`lostTeleports`) and for a new player entity the prediction starts over.

### Round 3: blocks changing on the client's time, and rare seeds (2026-12-22)

New in the oracle: the vanilla client digs, places and clicks doors and cobwebs while a server 1-2 ticks away carries
it out, refuses it or changes blocks itself (`BlockChangesTest`), the same server in front of the 1.7.10 client
(`ServerEvents17Test`), and 128 seeds instead of 12. What differed, none of it a wider tolerance:

Physics:

1. **The liquid exit test** (`isOffsetPositionInLiquid`) reads the box the move left. A side held against a wall is
   exactly on its face, and up to 1.8 the row of blocks from there on counts (`floor(max)`, inclusive; 1.9+ stops before
   `ceil(max)`): water behind the wall keeps the client from being lifted. The box rebuilt from the position was an ulp
   short of it (Liquid, 0.25 off).
2. **Feet and head** are compared within 1E-11 instead of 1E-9 (the sent y is the box's bottom itself): a jump key in
   water and its sink leave a player 8.9E-10 below the floor (`0.04F - 0.02`), who then runs into its edge.
3. **Near coordinate 0** the client's clip (`box + (face - box)`) can round an ulp past the face, and the next tick goes
   through that wall (`PlayerBox.slips`). Tried only after such a rounding.
4. **A wall reached with the last ulp of a move** (a ladder's 0.15 there and back): stopped by it or just ending there is
   decided by the client's own box. Both go on (`WallProbe.grazes`).

Blocks not known or with two states:

5. **A block with two possible states where the tick ends** (a cobweb another player placed, ice a dig left): both leave
   the same place with another motion or on-ground, so both go on (`otherBlock`, `webUnsure`).
6. **An input that touched an unknown block** may have been stopped anywhere on its way, not where it ends as if the block
   were air. It says nothing about a miss, but only where a block could have stopped the client at all: a side of its box,
   its feet or its head on the grid of 1/16 every block's faces lie on (`WallProbe.faces`). Anywhere else the tick is
   judged, which it was not before. Stopped on the position itself, it may have lost its motion that way, been lifted by
   the wall, or have the other on-ground (a jump under a ceiling): tried in the next tick.
7. **A wooden door clicked on its upper half and refused** (spawn protection, a teleport not answered yet): the server
   sends only the clicked half back, so the client keeps the lower one flipped until a block change for it
   (`BlockSync.DOOR_HALF`).

Starts and packets:

8. **A start known only to within the slack** (a position left out, learning): a wall within reach may have taken the
   motion, lifted the player out of a liquid or up a ladder, or not. Each is a start of its own (`otherStart`) instead of
   a wider slack, so fast climbs and water speed behind left-out positions are caught (holes
   `ladder-/speed-/water-/web-speed-omit` 5.5/2.1/4.1/31.6 % to 0, `docs/REDTEAM.md`). The same for a fall onto slime and
   a ceiling whose edge lies inside the slack.
9. **A corrected tick** (the difference to the client added to the motion) aims past a block that clipped the prediction
   but not the client, axis by axis; an axis that landed keeps its block.
10. **A knockback that ends where the tick without it does** (into a corner, during a jump) may have been taken in it
    (`knockbackMayTie`, `KnockbackTieTest`), and an explosion after one an earlier tick may have taken adds its push alone.
11. **Sprint and Blindness**: the server's metadata can start a sprint the client's own rules refuse while blind.
12. **Idle ticks** (1.9-1.21.1) are tried with the other sine tables too, one that touched an unknown block leaves the
    motion unknown, and the keys may change between them (`IdleKeysTest`). Both only for a tick that would fail, and
    the runs try the likeliest table first: 151 simulations a packet for the worst client on 1.12.2, 235 before.
13. **The sine table** is learned from ticks that land, not from the closest input of a tick judged within a slack
    (`SineTableTest`, #379).

0 PredictionA failures and 0 flags: `VanillaClientTest` seeds 0-127 (13 scenarios x 11 mixes of events, and every
scenario without), `ServerEvents17Test` seeds 0-127 but one run, `BlockChangesTest` seeds 0-63. The runs that failed
before and lie beyond the 12 seeds CI plays are kept in the tests' `RARE` tables.

### Round 3c: items in use, and setbacks a client ignores (2026-12-22)

The oracle's client now also eats, draws and blocks (`ITEMS` in `VanillaClientTest`, `ClientItems`: vanilla's
`EntityPlayer`/`PlayerControllerMP` item rules), drops with Q, switches slots with the keys and the wheel, and the
server changes its hand behind its back: `S2F` for the held slot, another slot and another window, `S30`, `S09` to
another slot and to the one it has, `S06` around the full food level. Every case below flagged that client (PredictionA,
NoSlowA or the NoSlow rule) and does not any more; none is a wider tolerance, only which hand the client can have had:

| The client | Before |
|---|---|
| Dropped from the stack in use (Q): it uses it until the server's `S2F`, which the next transactions bracket | The use was over at the drop |
| Got an `S09` to the slot it already has: nothing changes | The use was taken as ended |
| Got an `S2F` for a slot it only then switches to: the new stack replaces the one it uses | Only the slot held when the `S2F` was written counted |
| Got an `S2F` for another window, or with its held slot unknown: the stack in hand may be another | Taken as certainly replaced |
| Uses an item while an `S09` or another item for its hand is on the way: it uses the old one | The use had the kind of the new item |
| Switched itself just before an `S09` came: the `S09` hides that switch, no `C09` tells it | The use was still sure |
| Was taken to a slot by an `S09` and went back with a key in the same tick: the use goes on, though it reports both | The use was over at the first `C09` |
| Is still full (`S06` on its way), or already hungry when the server has it full | The food was judged as eaten, or not at all |
| Left out its position in the tick after a teleport's answer: it stands near where it last reported itself | NoSlowA measured from the teleport's target |
| Ended a tick at the place of two teleports, between its answers to them, and then left out the look that tick had reported | That tick was taken for the second answer, so the next ones had the look from before the teleports: PredictionA |

`HeldItem.handMayDiffer/handItemMayDiffer/handChangeSeq/mayBeFull/reportedSlot` hold these rules for both checks
(`HandOnItsWayTest`). 0 failures and 0 flags: 13 scenarios x 15 mixes of events x 30 seeds. The harness can fail: the same
client without the slowdown is flagged by NoSlowA and PredictionA on stone, ice and terrain (`noSlowIsFlagged`).

`ignoredSetbacksFail`: a client that answers a setback and goes on from where it was fails PredictionA within 8 ticks
when it goes on 0.2 blocks or more from the target (over 9 of 10 in every scenario, all but one or two; nearer it may have
walked there; in a cobweb the moves are too short to tell).

Known and left: a plugin that takes a meal back in the tick the client starts it, without an `S06`. The arrows a bow needs
were the server's count until 2026-12-31 ([AutoBlock](autoblock.md#the-clients-inventory-is-ahead-2026-12-31)).

### Round 5: exact through left-out positions (2026-12-26)

From a settled start only a few inputs keep a 1.8 client within 0.03 of the last position it sent with the on-ground it
reports: standing still, a key while sneaking or using an item, a key into a wall. `LeftOutStates` plays all of them and
keeps each end (at most 27, nine before 2026-12-27: at the top of a jump, in liquids and on ladders there are more), and the next tick starts from every one of them, judged at 1E-5. So a player who stops and
walks on is judged exactly the whole way; before, the first positions after a stop had a slack and the state had to
settle again. It falls back to the slack of round 4 after an unknown block, a piston, a knockback, a teleport or a
vehicle in that tick, with more than 27 ends, and for 1.9+ (idle ticks without a packet).

Where no wall is within 0.06 a pressed key cannot stay near, so those inputs end before their move is played
(`MoveLimit.openSides`): a player who walks and stops costs about 3 microseconds a tick.

Measured: ticks with a position judged at 1E-5 on the live server, bots in PvP and walking players, 93 % before and 97 %
now; 0 failures in 1.8 million ticks of the vanilla client (`VanillaClientTest`, seeds 600-639 and 700-744).

### Round 4: the tick after a left-out position (2026-12-23)

1.8.9 leaves out a position that moved 0.03 or less, so after standing still the start of the next move is only known to
within a slack. No margin changed; the state after a left-out tick is now what the client can have:

- **The motion behind a left-out tick is its move.** After any tick on open ground or in the air the motion is the move
  times the friction (0 on an axis a block stopped), and the move is at most from one edge of the 0.03 to the other. So
  the next tick starts at the last sent position with no motion, plus 0.03 of position and 0.033 of motion on plain
  ground (0.059 on ice or in the air). Not in liquids, webs (1.9+), flight or within that 0.03 of a ladder or slime, where the
  position does not show the motion; a tick held at a sneak edge keeps its own motion, 0.15 around it, and in the air
  (1.16.2+) all it had: a knockback is still behind the edge at the top of the arc, where the client moves too little to
  send (`KnockedAtEdgeTest`). 1.9+: at least 0.08 more, because others push the player after its move.
- **What an idle tick hides** (1.9-1.21.1, `whatAnIdleTickHidesFailsNothing`): the client also takes a velocity in a tick
  it does not send, when an explosion stops its fall, a ceiling holds the push or it is under the 0.03, and the next push
  comes with the tick that is sent (`Tick.idleAlts`). It may stand past the edge of ice when the next tick starts, so
  that tick's friction, and what it keeps of its move, is either block's, or past the end of a wall the tick from the sent
  position runs into. The input rules judge the keys only of a tick that started where the
  last one ended: after idle ticks two sets of keys can end within a rounding of each other.
- **An idle tick before a teleport or a landing** (1.9-1.21.1): the teleport takes its move back but not its sprint and
  pose, so the next tick starts with this tick's as well as with the last sent ones; and two ticks may land where one does
  not, so a tick without a position that ends on the ground too early is no failure when one may have run before it.
  On slime or a bed a player at rest bounces a little every tick, so a teleport that keeps its motion starts with up to
  0.08 (`TeleportOnBedTest`).
- **A tick from a loose start that a skipped one may precede** is followed with its motion open: a longer move without idle
  ticks and a shorter one after some end alike. A wall counts also when the box only passed it on the way.
- **A ceiling's edge within the slack**: the head met it, which ends the rise, or passed beside it, and a knockback of
  0.36 ends 0.01 from the ceiling of a 1.65 high client either way. The next tick may go on from both.
- **The height alone** (`OpenHeight`): with no block within 0.1 of the box, the first tick off the ground is the full jump
  or one tick of gravity, and every later one follows from the one before, whatever the keys and wherever in the slack
  the client was, on 1.7.10, 1.8.9 and every 1.9+ release (`StandingStartTest`). Up to 1.13.2 a fall may step onto a carpet and
  end above it; the tick after it sinks to the carpet without a position, and the height is not known until the next one.
- **A teleport on its way changes nothing for the client**: its ticks are judged like any other until it answers.
- **Where the two sides of the slack are not alike** (a wall, a step, a floor edge under a sneak, ice, a ladder, a cobweb,
  a block whose corner pushes the player out) the tick is played from ten starts around the slack, with and without the
  motion the client can have had that way, and a tick one of them explains is followed from that start. Position, motion
  and miss share the one tolerance, so in open space this finds nothing the tolerance does not allow. No start inside a
  block: a move out of one meets nothing. Flat open ground is recognised first (one pass over the cells), and the played
  moves come from a budget of 4,000, refilled by 40 a tick: a client that provokes them in every tick costs 30 % more
  block reads (`FarPositionTest`).
- **What one tick may cost.** Every start, pending knockback, unsure item and unsure speed multiplies the inputs, and all
  of them share one cap: 40,000 block reads (about 2 ms). First come the closest starts with every knockback, then the
  idle ticks, then the starts around the slack. A tick that reaches the cap is possible, never a miss: any of its
  knockbacks may have been taken, and the motion is learned again. An input that cannot end near the client is cut before
  its move, where most of its blocks are read: blocks only shorten a move, so it ends between the start and where its
  motion leads, or a step higher. `WorstTickTest` fails on the worst single tick, and plays predictors with and without
  the cut side by side: the same verdict, state and knockback in every tick.
- A teleport next to the last sent position: 1.8.9 measures its 0.03 from the position it last *sent*, so a tick that
  walks from the teleport back to it is left out however far it went. Its motion stays as unknown as before.
- A step up from a start not exactly known leaves no vertical motion, a jump to the same height does: the client's
  on-ground tells them apart.
- 1.16.2+: a sneak that holds the player at an edge in the air keeps the motion behind it, as one on the ground does.
  From a start not exactly known that motion is not known either, and the client's fall distance, which decides whether
  the edge holds, is only known within what the ticks it left out may have risen and fallen: where that decides, the
  tick is not judged. The client's own on-ground ends its fall (2026-12-31, `FallCount.sent`): before, one that landed on a
  block another player had just dug kept its fall here, and failed when the next edge held it (`FallEndsAtLandingTest`).

Legit knockbacks that still failed, from simulated players (seeds in
`ModernMovementChecksTest.rareLegitKnockbacksFailNothing` and `MovementSimulationTest.rareLegitStatesFailNothing`): a sneak
in the air held back at an edge the closest start had passed (PredictionA, 1.16.2+), a start beside a vine, and
VelocityA/B under a ceiling's edge (`docs/checks/velocity.md`).

### Round 6: boats and minecarts (2026-12-26)

A 1.8 client's player is stopped by one kind of entity, a boat (`Entity.getCollisionBoundingBox`); it walks through a
minecart, which pushes only on the server. So minecarts are not looked at for 1.8 clients, and `core/.../tracking/Boats`
moves each boat as the client does: 8 ticks towards every place it is sent to, then on with the last velocity sent, one
branch per order in which its packets may have met the client's ticks. A boat all branches have in one place is solid
for the tick like a block (`ClientTick.solids`); where that is not certain, a tick that may touch it is followed, not
compared (`BoatTicks`). The 8 boats nearest to the player are kept for each tick (`BoatTicksTest`); a tick that may reach
one more is not compared.

1.7 clients keep the earlier rule for both, 1.9+ clients too (they are pushed by them). Proof: `BoatOracleTest`
(`docs/PHYSICS-ORACLE.md`), `BoatsTest`, `BoatTicksTest`; `LegitBoater` in the live test.

From 2027-01-02 a 1.9+ client's tick is also not compared where a boat may be that only the client still has there
(`VehiclePackets`, `Bodies`, `ShownBoats`): the server's world is read as it is when the tick is judged, so the edge of a
boat it had just removed was a wall nobody knew of (off by 0.007 blocks on 1.21.11, 150 ms of ping). Each boat is
followed by the places the client was sent, as on a modern server, until it has surely read that it is gone. One the
player steered and got off may be anywhere until the client is sent its place ([CLIENT-VEHICLES.md](../CLIENT-VEHICLES.md));
Cryon repeats that place right behind the `S1B` (`OwnPackets.placeVehicle`), so that takes a round trip and eleven
ticks, not three seconds. Proof: `ShownBoatsTest` (fails before), `LeftVehicleWireTest`.

### Round 7: exact again at once (2026-12-26)

What the engine does not know of a 1.8 client for some ticks (blocks not told yet) it learned again over three sent
positions. Four things give it all at once:

- **A teleport** clears the position and the motion. The on-ground is the one last reported; the sprint and the cobweb of
  the tick before are tried both ways where they may be either (`TeleportStart.fewStates`).
- **The position repeated every 20 ticks** while the player stands: on open flat ground, exactly the last one sent means
  that no motion is left (`ClientState.stood`), also beside a block the client dug or placed itself.
- **A tick that came in after the drain took over the client's blocks** waits for the next drain
  (`PredictionWorld.noted`).
- **A knockback** (`S12`) replaces the motion, so what was not known of it is gone. In the open each input that ends as far
  from the sent position as the start may be off leaves one exact state, and the next tick starts from all of them
  (`KnockbackStates`, up to 27). On flat ground the height it started from is known, so the knockback's own tick is judged
  by its height exactly.

Live scenario `pvp`: 96 % of all ticks are compared exactly (85 % before), 98.4 % of those with a position.

Single misses of legit clients found with it, both older: a teleport to a wall leaves the box an ulp inside it, which the
client then walks through, but not once it has moved away and back (`PlayerBox.unsure`); and from a motion not known at
all, every waiting knockback may have been taken or not, however far the closest tick is (`TickJudge`). After a small move
that lifted the player out of lava, the next tick was only tried with that lift, not without it (`LeftOutFollower`).

Proof: `VanillaClientTest` with `blind` (`docs/PHYSICS-ORACLE.md`), `RegainedStateTest`.

### Round 5: rare false flags of the oracle's seeds 142-369 (2026-12-23)

The client handles a prefix of the waiting knockbacks and explosions in a tick, and each prefix is a result to try. With
more different results than one tick tries, the tick was followed but not judged, and the closest wrong one still counted
as taken: the knockback the client took a tick later then failed (physics oracle, `ice` with every server event, seed
142; `VelocityWindowTest.legitPassesACrowd`). Now such a tick settles nothing (none is dropped and none is owed), and 8
results are tried instead of 4, so only 9 or more at once go unjudged. A client that ignores 7 at once fails each time.

More from the oracle seeds 160-369, on main too:

- An item use goes on when the server's `S09` and the player's key back fall in one tick; also when the player's own
  switch was on its way as the server wrote the `S09` (`stone` with every server event, seed 161).
- A wall lifts a player in a liquid (0.3 up after the move). From a start not exactly known, lifted or not are two states;
  the wall can also be met between the two sideways axes, after which the second one leaves it behind (`water`, seed 178).
- Two starts can land on the same position in a liquid, one lifted and one not: both are kept (`mixed`, seed 193).
- A relative teleport (`/tp ~ ~1 ~`) keeps the cobweb of the last move; if that position was left out, the player may have
  been in a cobweb within the 0.03 or not (`web` with teleports and explosions, seed 217).
- A tick that no start explained may have been lifted by a wall or not: both are kept (`shapes-sneak`, seed 244).
- The player's own switch to the slot the server just chose is no echo of the `S09` before the client can have handled it
  (`slime`, seed 275), and two `S09`s in one tick that cancel each other out send no `C09`: the use goes on
  (`speed-jump-boost`, seed 301).
- A reported move of more than 0.03 in all, under 0.03 per axis, is a tick, not the answer to a relative teleport (`web`,
  seed 311).
- A 1.7 client gets a relative teleport as an absolute one from ViaRewind, which counts from the last position the client
  sent, its answers to earlier teleports included (`oracle17Test`, `web` with relative teleports).
- A jump that just clears a block's top in a left-out position lands on it in the next tick: beside a block, the starts
  halfway up and down around the slack are tried too (`shapes-sneak` and `mixed` with effects, seeds 351 and 352).

A proxy that names the version up to 2 s after the join: until then its idle packets count as ticks of a 1.8 client, also
those of a 1.21.4+ one that still loads the world and takes a knockback only with its first tick. The engine forgets what
it learnt before the name (`PacketFuzzTest.proxied`, seeds 7000135 and 7000199).

### Round 6: single misses of legit clients (2026-12-23, #469)

One tick of a legit client in some 300 fuzzed sessions or oracle seeds, never confirmed, most of them since the state
after a left-out position is exact. No margin changed; each is a state the client can have that was not tried:

| What the client did | Now | Test |
|---|---|---|
| 1.9+: an idle tick between two teleport answers began to sprint or sneak. The second answer clears its move, not the sprint the air speed comes from, nor the pose | The tick after an answer with idle ticks before it is also played with this tick's sprint and sneak key as the last one's; a later idle tick has the run's own air speed | `IdleKeysTest.anIdleTickBetweenTwoAnswersKeepsItsSprint` |
| A tick ended at the teleport's place, and its packet was taken for the answer. It reported that place, so the next position was left out within 0.03 of *there* | Both places count for a position left out after such an answer, the last sent one first | `TeleportDoubtTest.aPositionLeftOutAfterThatTickIsNearTheTeleportsPlace` |
| 1.16.2+: a jump held above an edge by sneaking, in a tick too small to be sent. The motion went on when the key was let go | The state follows the closest tick, not a standing start, as in a liquid | `OmittedStartTest.aJumpHeldAtAnEdgeKeepsItsMotion` |
| Walked off a lily pad (0.0156 high), too little to be sent, and jumped | `OpenHeight` takes both heights beside a pad, up to 1.8 the only block that near another's top | `OmittedStartTest.lilyPadEdge` |
| Fell past the edge of a floor from one start and onto it, and up the next step, from another | Of the starts around the slack, those halfway up and down are also tried when they move to a floor or a ceiling | oracle `mixed` with explosions, seed 22051 |
| `/tp ~ ~ ~` right after the join: the first tick there does not move, and was taken for the answer; the real one then looked like a tick that hung in the air | A packet with the place and the rotation of the last one is the answer (no tick sends that), while one is open | `TeleportHandlingTest.theAnswerToATeleportThatMovesNobodyMayComeATickLater` |
| Ate while the server's `S09` and the player's key back fell in one tick, before its first slot report | Any slot may be the one it went back to | `HandOnItsWayTest.theFirstReportMayGoBackToAnySlot` |
| Jumped on the spot through the place of a teleport that leaves the rotation alone, in the tick before the answer | The C06 behind an action of its tick is that tick's: answers go out before a frame's ticks | `TeleportHandlingTest.aJumpThroughThePlaceBehindAnActionIsNotTheAnswerInItsRotation` |
| The same as in the second row, with a teleport that leaves an axis alone | That place counts too | `TeleportDoubtTest.aPositionLeftOutAfterThatTickOfARelativeAnswerToo` |
| A wall lifted the player in water in a position it left out, into a ceiling. The move up to it was followed as its motion | The ceiling took the rest, as a floor does with a fall | oracle `water` with hits and items, seed 23110 |
| 1.9+: fell into a corner as fast as a hit lifted it. The knockback was taken in a tick that moved less than 0.03, which is not sent | With idle ticks before it, a knockback may be one of theirs: they run from its motion, and the tick without it | `IdleKeysTest.anIdleTickMayTakeTheKnockback` |
| 1.21.4+ behind a proxy that names the version a second after the join: the client still loaded its world, and hung where a hit should have moved it | For the 2 s after the join in which a proxy may still name it, a client that has not moved yet may be loading; the ticks before count towards its wait | `RespawnTest.aVersionNamedLateFindsTheClientStillLoading` |
| Flew up in a chunk it had not been sent, while flying or not was open after a world change | A sink there (-0.1) keeps nothing of the followed motion, so the two lie farther apart | `MissingChunkTest.aFlightThatMayBeASinkIsFollowedAsEither` |

The fuzzer has no known PredictionA failures any more (`KNOWN_*` in `PacketFuzzTest`). Two more were its own: a sword
block went on after the server had moved the hand to another slot, and a block dug out and put back in the next tick
counted as air before the dig (the plugin's `BlockSync` does not know it then, and now `TraceWorld` does not either).

### Round 7: what other checks were for (2026-12-23)

- **The client's own input**: a tick some input explains must also be explained by one the client's code allows
  (`input-rules.md`). SprintB, SprintC, NoSlowB and WTapC are gone, JumpA and InventoryWalkC are left with the
  reported keys of 1.21.2+ clients.
- **Height beside blocks** (`OpenHeight.climbed`). A client that climbs a plain wall before its state is known never let it
  become known, so no tick was judged. But in the air only gravity moves a player up or down: with the last three
  positions sent, it rises at most `(last move - 0.08) x 0.98`, whatever its keys do against the wall. More is a miss, unless
  a floor (a jump, a step) or a liquid, ladder, cobweb, slime, piston or unsettled block was near enough. Two vanilla
  habits count as a floor: a tick moves down first and then sideways, so it may end on the ground beside its block; and a
  fall onto a floor while against a wall tries the step, which can end where the fall began, on the ground in mid-air.
  The floor under the last position counts as it was then: it may be dug in the tick the client jumps
  (`BlockChangesTest`, `DugWhileJumpingTest`).
  `ClimbAndVoidTest`: 0 of 40 ticks of Spider failed before, over 30 now; red team `spider-motion` 474 flags to 924.
  From an unknown start (a join, a teleport, unloaded blocks) every tick from the fourth on fails. Both height rules
  hold for 1.7 clients too since 2026-12-23 (1.7.10 has the same gravity, drag and jump, and sends its feet): hops of
  0.031 of a standing 1.7 client failed 0 of 28 times, now all but the first; `VanillaClient17Test` 0 failures.
- **Cut knockbacks have a buffer of their own.** They come once per knockback, and the ticks between two of them took the
  buffer down again: a cheat that cuts every eighth failed 13 to 37 times without a flag. Now only knockbacks taken whole
  take it down, each as much as 5 ticks. PredictionA alone (every Velocity check off) closes `velocity-horizontal`, `-both`,
  `-vertical` (0.4 % cut caught, before 0.8 % by VelocityA, B and F) and `-chance`.
  Every miss in the tick that takes a knockback counts there, not only a share of it
  (`smallMissesInKnockbackTicksAddUp`). The jump reset is no movement a client cannot make: VelocityI judges it.
- **The second cut knockback confirms** (`KnockbackMisses`, `aFewCutKnockbacksAreConfirmed`). A miss that one share of the
  knockback explains to the tolerance weighs half the threshold, and the knockbacks taken whole leave that half for the
  next 1,000 of them. One alone never confirms, nor does a share within 1.0E-4 of all of it (rounding). A simulated
  client that takes 99 % of the knockback, sessions of 6,000 ticks with a confirmed flag of 60:

  | Cut | Before | After |
  |---|---|---|
  | 1 in 10 | 55 | 60 |
  | 1 in 20 | 15 | 59 |
  | 1 in 50 | 0 | 52 |
  | 1 in 100 | 0 | 22 |

  No legit trace has such a share (194 recorded traces, also replayed against a wrong world to force misses: only those
  with a velocity cheat), and none of 229,000 legit simulated knockbacks failed at all.

- **Two sine tables at a wall** (fuzzer `versions` 3064109): an input with an item in use stopped short of the wall by less
  than 1.0E-5 with one table, which keeps its motion (1.18.2+), and was stopped with the other. The best input was then
  followed with the first one's item. Each is now played again as it was (`WallTieTest`).
- **A motion known only within a slack, beside a block's edge** (oracle seeds 20000-20400, `room`): the position before the
  tick was sent, the one before that was not, so only the motion is unsure. An explosion then lifts the player just over a
  wall's top or just not, and the sideways move is free or stopped. `shiftedStart` was only tried with an unsure position;
  now with either.
- **What a tick hides behind its position**, five single misses in seeds 21000-21299 (51 million judged ticks), none a flag:
  - A sneaking player at an edge takes an explosion and is held there in that tick: no move, all of the motion kept
    (`shapes-sneak` 21228, `terrain-sneak` 21078).
  - A jump against a slab's side ends on it, like the jump alone corrected by the slack, with 0.42 less motion
    (`terrain` 21173).
  - The closest tick landed on a block's edge, the client fell past it from beside it: the fall goes on (`room` 21065).
  - A pending knockback pushed the client along a wall that the closest start misses, and the tick passed without it, so it
    was expected again later. Now such a tick is also tried with it from the other starts, and if that fits, it is no
    longer owed (`shapes-sneak` 21098). A client that ignores the knockback in the open still owes it. Such a tick
    is explained either way, so this search has a quarter of a tick's reads (`MAX_READS`): with all of them it ran into
    the cap so often that a cheat in a crowded tick kept 155 of 187 misses, now 178 (`WorstTickTest`).
- **After a stop the motion is known two positions earlier.** The first position after one that was left out hides up to
  0.03 of its move. But from a position that was sent, the next one shows the whole move, and the motion after it is that
  move times the friction, whatever it was before (`movedFreely`). So the third position is judged to 1.0E-5, before the
  fifth, and the second within 0.04, before 0.18. Only with a known on-ground, no wall, liquid, ladder, cobweb, slime or
  sneak edge within the slack and nothing dug. And a tick that ended on the ground was no jump, which left the tick after
  it unjudged (`jumpHidden`). Fuzzer, 1.8.9: positions sent and not judged 4.6 % of all ticks to 3.5 %, judged loosely
  5.9 % to 4.9 %. Red team, 0.005 blocks added to the second or third position after a stop (`burst-second`, `-third`):
  1 and 393 PredictionA flags to 521 and 1,018 (`ShownMotionTest`).
- **What the last move met may be gone.** A cobweb slows and a ladder lifts the move after the one that touched it, and a
  sneak held at an edge keeps the motion behind it, also when the client digs the block in between. The height rules and the
  bound on a left-out move looked only at the blocks of the tick itself. And a lily pad (1/64 high) is a floor off the grid
  of 1/16 that tells where a block not known may have stopped a player. A sneak held beside a block not known is no proof
  either. `GoneBlocksTest`; `BlockChangesTest`, 77 new seeds of every scenario: 0 failures, 6 before, now fixed runs.
- **A miss that proves nothing leaves the motion unknown.** Beside a block not known, or with the server's answer on its
  way, a move that nothing explains is not judged. The motion was then kept from the closest guess as if it were right.
  Now it is unknown until the moves show it again.
- **1.9+ at 18-22 fps** a frame can run two ticks at once, and the first one, an idle one, has no packet, although the
  packets come as evenly as ever. The number of ticks tried now follows the frames (`docs/CLIENT-1.9.md`, "When a span
  is proven one tick"): 0 of 750 simulated legit runs fail, 14 before.
- **1.9+: a key tapped in the first of two idle ticks** (fuzzer, filled 6040152: walked back, tapped forward, let go).
  Two idle ticks were tried with one input for both, or with none or the last keys in the first. A miss near enough now
  tries every key there (`IdleKeysTest.aTapInTheFirstIdleTickIsFollowed`).

## Physics oracle (2026-12-20)

`./gradlew :live-test:oracleTest` (`docs/PHYSICS-ORACLE.md`, CI: live-test job) runs Mojang's vanilla 1.8.8 movement
code (`EntityHuman` in an in-memory client-side `World`, not Paper: Paper's `Entity.move` checks block collisions
before the move) and `PlayerPhysics` side by side with the same keys and blocks, and compares position, motion and
onGround after every tick.

| Surface | Proven (0 mismatches above 1E-9) |
|---|---|
| Stone, step up full blocks, walls, sneak edges, pillars | yes |
| Ice, packed ice, slime (walk, bounce, sneak landing), soul sand | yes |
| Cobwebs | yes |
| Stairs, slabs, snow layers, carpet, farmland, beds, cake, cauldrons, hoppers, brewing stands, end portal frames, daylight sensors, repeaters, comparators, lily pads, cactus, cocoa, flower pots, dragon egg, ender chest, pistons | yes |
| Fences, nether fences, cobblestone walls, panes, iron bars, fence gates, doors, trapdoors | yes |
| Ladders and vines (walls, 1x1 shaft, sneaking) | yes |
| Still and flowing water, lava, Depth Strider 1 and 3 | yes |
| Speed, Slowness, Jump Boost (S20 speed, effect jump) | yes |
| Creative flight over all of the above | yes (one fix: no slime slowdown while flying) |
| Chests, anvils (shared bounds of the last ray-traced one) | every variant tried; `BlockOracleTest` proves the variants are all there are |
| `EntityPlayerSP.pushOutOfBlocks` | yes (ported into `VanillaPlayer`; pumpkins, melons, barriers fixed 2026-12-22) |
| Flight through water, cobwebs, on ladders | yes (`flying-fluids`, fixed 2026-12-22) |
| World border (still), its hysteresis, fluids and shapes along it | yes (`world-border*`, fixed 2026-12-22) |

12 seeds x 600 ticks per scenario in CI (208,800 ticks), 2.32 million ticks locally: 0 mismatches, motion identical in
every tick, position within 5.4E-13 (vanilla takes it from its box). Fix found by it: `Entity.moveEntity` gates the
walking `onEntityCollidedWithBlock` with `canTriggerWalking` (`!capabilities.isFlying` for a player), so a flying player
over slime is not slowed to 0.4x (`FlightPhysicsTest.flyingOverSlimeIsNotSlowedByIt`).

The same vanilla movement as a legit 1.8.9 client end to end (`VanillaClientTest`: sprint/sneak actions, flying packets
with the 0.03 omission, its own `C13` on a double tap or a landing, S20/S1D/abilities answered, default config,
PredictionA and all its relatives plus Timer): 29/29 scenarios, 208,800 ticks, 89% judged (83% strictly), 0 PredictionA
failures, 0 flags. The same client 3% faster fails 56-98% of its judged ticks on stone, ice, water and a ladder. Two fixes found by it, both at a touched wall
(`ClimbAndVoidTest.ladderSentAnUlpIntoTheWallIsExplained`): the followed tick's correction no longer corrects an axis
that landed within 1E-9 (the client's box-derived position is an ulp off ours, and an ulp of motion into the wall made a
ladder climb, FastFall 0.16-0.27 off), and the search ties the inputs when the move ends on a ladder, not only when it
starts on one (the climb tests the ladder after the move; FastLadder 0.24 off at a ladder's top). A live false LowHop
(0.047 off) from a build before that fix was the same bug: a jump into a corner ending in the cell of a ladder that
starts a block above the floor; oracle scenario `ladder-above-floor` and corpus trace
`legit-ladder-jump-corner-echo-01` now cover it.

Behind a server with latency (`serverEchoesFlagNothing`: 1-2 ticks each way, a transaction every tick, the flag byte
echoed and the `S20` sent as `EntityTrackerEntry` does, bow taps with the sprint key back 0-2 ticks after a release) on
stone, ice and terrain: 0 failures, 0 flags, and 108-152 ticks per scenario moved with the sprint modifier and the flag
off. Without the echo stop in `ClientSpeed` the same run fails 54 times on stone (Speed 0.00588 with the bow and the
forward key, the live false flag from a Punch bow fight): the release's
echo (sprint bit off, no `S20` since the server's sprint did not change) reached the client after its next START and a
tap in that tick stopped the sprint with the modifier kept.

Sprint echoes under lag (#173, `SprintEchoLagTest`): the server echoes every sprint change it processes (`C0B`, or a
sprinting hit that stops its sprint) with the flag byte (`S1C`) and then the movement speed (`S20`) in one tracker tick,
and with jitter the client can process the two in different frames. A fighter that stopped its sprint with its hit and
does not hold the sprint key is started by the `S1C` (sprint on) and moves one tick without the modifier; one that
holds the key can be stopped by the `S1C` (sprint off) and move with it. Simulated at 0-7 ticks delay and 0-3 ticks
jitter per packet (96 runs of 800 ticks, a hit every 6-14 ticks, the sprint key back 0-8 ticks after it): before the
fix PredictionA failed `Slow, off 0.02940` (the live false flag, `LiveLagTest` at 300 ms: `Slow, off 0.03000` a few
ticks after a hit, around a `START_SPRINTING`) and SpeedC `x1.27 of walking`; now 0 failures, while a client that moves
with the sprint modifier after its hits fails both. Only reported echoes count (live and traces since 2026-12-19).
`LiveLagTest` (29 bots, 100-300 ms with jitter and 2 % loss): before, 3 runs gave the two 300 ms legit fighters
PredictionA 3 and SpeedC 2 false failures (each PredictionA one a setback); with the fix, 2 runs, none, and no legit
setback.

After a server setback (`serverSetbacksFlagNothing`: the same server refusing a move as Paper's "moved wrongly" does,
back to the last accepted position or halfway there; stone, ice, a 3x3 room, terrain, sneaking on terrain and shapes,
slime): 1,366 setbacks, 0 failures, 0 flags. The answer (`C06`, from `handlePlayerPosLook`) leaves the client's
`lastReportedPos` alone, so a position it leaves out in the next tick is within 0.03 of the one reported before the
teleport. The engine took the target as that reference (from 2026-12-21 the position before it, as `SelfState` already
did). Live false Speed 0.237 (Lunar 1.8.9, Paper's own setbacks at a fence arm beside a crafting table): after each
setback the player sprint-jumped with jump pressed again (0.2 along the yaw plus 0.1274, 0.3274 to five decimals), and
the step over the 0.5-high arm won over the blocked jump (the stepped variant ends at the start height: y unchanged,
not on the ground, motionY 0). That ended within 0.03 of the position before the setback, so the client left it out,
and the next tick was judged from the target. The tick after a teleport also collides with the box `setPosition` rebuilt from the
target, an ulp inside a wall about two times in five, without the 1E-9 touch margin, so the move into that wall is the
client's (`PlayerPhysics.placed`). The tick right after a teleport the check did not send itself (Paper's own setbacks
included) is judged from 2026-12-22 ("Round 2").

## Cost

Network thread: one ring write per tick. Main thread: 8-15 one-tick simulations per tick on clean movement (up to a few
hundred for a cheater or around unknown blocks), a block cache per player and tick (no allocation per lookup), one
entity scan per player per server tick. The skipped windows judged from 2026-12-20 multiply the inputs only in their
ticks: velocity candidates (at most 4 + none), attribute and Jump Boost combinations (at most 4) and starts after a tie
(at most 3); all arrays are preallocated (no allocation per tick).

From 2026-12-22 a tick also reads a limited number of blocks, wherever the client says it is. A move longer than 10
blocks (the server sends a player back for one that far beyond its own motion; in a web flight the motion behind the
move counts) is judged like any other but not followed: the next tick starts from the motion predicted without it, known
well enough to judge that tick too, so moves like that fail every tick. A velocity, fly speed or attribute from the
server that asks for more than 40 blocks on one axis is not modelled: that tick is not judged. The dearest tick found
over five worlds (flat, water, fences, stairs, chests) and moves of up to 10 blocks: 2,597 simulations, 279,371 block
reads and 1.4 ms (in water with Depth Strider not known, a Knockback item and nine attacks); walking takes about 2,000
reads. `PredictionWorkBoundTest`, `PlayerPhysicsTest.aMotionNoPlayerHasIsNotModelledAndReadsNoBlocksOnItsWay`.

## SafeWalk and Eagle

**SafeWalk** (stops at block edges without sneaking) is caught by PredictionA: the server knows the sneak state from `C0B`, and
without sneak 1.8.9's `moveEntity` has no edge stop, so a player who stands still at the edge with motion is not a
position any input reaches. `MovementPredictorTest.safeWalkIsSeen`: 40 walks towards the edge of a 5x5 pillar, SafeWalk fails
1,252 of 3,040 judged ticks (all 32 walks that reached an edge), real sneak (reported) 0 of 1,868. No check of its own.

**Eagle** (presses sneak automatically at the edge) produces movement a hand can also produce (ninja bridge), so it is not a
physics failure. A timing check (sneak starts exactly in the tick where the player would otherwise walk over the edge, and is released
right after the block is placed) needs legit traces with ninja/speed bridging and Eagle traces to set a limit without false
positives. Not built yet.

## Setback on wrong movement (2026-12-04)

Before: only a confirmed failure (buffer 3) set back, to the last position on the ground without failures, with the motion reset
(a teleport resets it), and PredictionA's `mitigate` was off. Now (`SetbackTarget.hold`, `Setbacks.predictionSetback`):

| Part | How |
|---|---|
| When | Every PredictionA failure (`mitigation.setback-first-fail: true`), so cheating never gets one tick more than the wait. Needs `mitigation.setback` and `checks.Movement.rules.PredictionA.mitigate` (now `true`; an old `false` is migrated once, `migrations.prediction-a-setback`). |
| Where to | Where the closest 1.8.9 input ends in the failed tick (the engine's `best`). A legit player with those keys would stand there, so the setback takes exactly what the cheat gained, and nothing more. The position is computed through the collisions, so it is never inside a block. When it ends in the air, or a knockback is under way (#172: a server velocity refused, cut or taken in the last 10 ticks, or one reaching the client before the setback), the target is where a legit client without keys that took it stands when the client gets the setback; see "Setback in the air or along a knockback" below. |
| Motion | The input's motion after the move is sent as `S12` right after `S08` (PacketEvents, not `setVelocity`), components below 0.005 as 0. A fall keeps falling; knockback the client refused must be taken. Velocities the prediction has not seen the client take (pending, or written after the last drained tick) are applied to it in order (`S12` sets, `S27` adds), and void after the answer: the `S08` zeroed them, the `S12` carries them (#78; before, a knockback written while a setback was in flight was lost). A target that was run on (#172) has applied those the client got before the `S08` in their own tick; the `S12` carries only the rest. |
| Hold | The target is held from the first failure until the client answers the teleport (at most 40 ticks): the ticks the client managed to send before `S08` are computed from the cheated state and must not move the target. More failures meanwhile send no new teleport. |
| The answer | The tick after the answer to its own setback is judged (before: never). The position and motion are known; the client's on-ground is its own (a teleport does not touch it): a target on the ground tries both (and a jump), a target in the air never a jump, so a setback never gives an air jump, but a client that last reported the ground may move and slow down as on it for that tick (#370: judged as in the air only, a client that landed before the setback arrived failed again and was set back again, for seconds after the cheat had stopped). Known: a 1.9+ client without keys that a setback puts so low that it lands in the next tick, exactly where it last reported, sends nothing for that landing; its next jump then fails and is set back once more (1 of 120 simulated runs, only after a real setback). From #78 it is judged strictly (tolerance 1E-5) from its first tick: the server set the whole state. Before, the answer started the learning phase (`SETTLED` ticks with 0.01 + slack), so a cheat within that kept its gain every setback, and the next target started from there (low gravity at 1 tick of delay: targets up to 1.40 above the floor, legit 1.25). |
| Other checks | Speed, Fly, NoSlow, TimerA and others use PredictionA's target while it is held; otherwise the last safe position as before. |

Simulator (`PredictionSetbackTest`, a server that sets back and a 1.8.9 client with 0-5 ticks of delay):

| Scenario | Result |
|---|---|
| Legit with sprint, jumps, turns and knockback every 3 s, delay 0-5 | 0 failures, 0 setbacks (over 900 judged ticks each) |
| Speed 1.3x | without setback 12-15 % further than legit; with: 0.5-2.5 % of legit (44-66 % before targets in the air ran on) |
| Fly (glide) and HighJump (+0.3) | no height above a legit jump (HighJump at most the ticks that were under way before the setback) |
| AntiKB (ignores all `S12`, also the setback's) | is set back along the knockback at the client's own time (#172) and cannot walk by itself. Share of the push a client without keys gets, mean over 12 seeds at delay 0-8: 84-85 % with the transaction last, 92-94 % with it first (before #172 one tick per setback, falling with the delay: 48/49/44/38/35/32/43/57/55 %; before #78 at 0-4: 48/48/42/46/38 %); the rest is the legit client walking on while the target has no keys. Never pushed further than the legit client |
| Knockback while a setback is in flight (AntiKB, delay 4-5) | pulled 73-96 % of the legit push, never more (before #172: 35-55 %; before #78: 0.5 % at delay 4, the `S08` wiped it) |
| AntiKB standing still, hit every 10 ticks (the live lag test's dummy), delay 0-8 (#172) | pushed 98.8-99.8 % of the legit client's distance, never above or beyond it (before: 18-47 %, and held 28-71 blocks above it: each hit started from a target still on the way up) |
| Glide, low gravity, speed, high jump, hit every 20 ticks, delay 0-6 (#172) | highest target 0.30 / 0.96 / 0.96 / 1.25 (the knockback's own arc is 0.96, a jump 1.25: the closest input may jump in the knockback's tick); before: 21.1 / 26.2 / 0.99 / 0.42. Never further than the legit client |
| Speed 1.03x, BHop (+0.1 a jump), low gravity (+0.03 a tick), Step (+0.6 without a block), delay 0-4 (#78) | never further than legit; no setback target above a legit jump |

Traces: 0 PredictionA failures on all legit traces (corpus and the 175 in the project folder), so 0 setbacks. Failures only occur on
cheat traces and test server replays from before the hidden hits were recorded. Known: a client that ignores `S12` (AntiKB)
cannot be forced to take the motion, only pulled; VelocityA-D catch it at the same time. Missing a live test with lag and teleports.

## Setback in the air or along a knockback (2026-12-21, #172)

Before, the setback target was always the failed tick's end. A client that refused knockback answered the `S08`,
refused the `S12` after it, failed the next tick and got a target one tick further along the push: one tick of the
knockback per round trip. A knockback taken while that chain was still on the way up started from there, so frequent
hits held the client far above where a legit client stands (the live lag test's anti-knockback bot: pushed 10.5 blocks
against its legit twin's 85.9, and held above it).

Now (`SetbackTarget.hold`, `replayFrom`, `project`; main thread, inside the drain) a held target follows the
knockback as a legit client without keys that took it would move:

| Part | How |
|---|---|
| When | The failed tick ends in the air (from 2026-12-31, see below), a server velocity left the queue in the last 10 ticks (`KNOCKBACK_TICKS`: refused, cut or taken), or one reaches the client before the setback. The setback's own `S12` counts only when it carries a knockback (folded into it, or the motion of a target that was run on); a target's plain motion does not. A target on the ground stays the failed tick's end. |
| Start | Within 3 ticks of the answer to the last setback: that target (the `S08` cleared the motion; the on-ground flag is the target's, not the client's own, which a teleport keeps). Else, when the client most likely had the velocity before the failed tick: the predicted end of the tick before it (the prediction takes a velocity it *may* have had in the last tick it may still have got it). Else the failed tick's end (`MovementPredictor.copyPredicted`). Starting from the client's own state put the target a tick behind a legit client (a knockback after it then lands on one still in the air: targets above the legit arc) or in the air where a legit client stood (more push than legit). |
| Velocities | Each in the first tick a legit client most likely had it: the tick it answered the transaction the velocity came with. Written within half a tick after a transaction, a velocity most likely arrives in the same frame as it (the setback's `S12` right after the tick's transaction, a knockback from the world tick); later, with the next one (an attack's knockback, written while the attack packet is handled, before the scheduler's transaction). Velocities the queue already let go of are kept (last 8) so the run applies them too. `S12` sets, `S27` adds. |
| How far | To the tick before the client gets the `S08`: the ticks it has sent since, plus the round trip in ticks (median transaction ping, rounded; at most 30), at most 40 past the failure. For ticks not yet arrived, a velocity written when `w` ticks had arrived reaches the client by tick `w + round trip`. |
| How | `PlayerPhysics` against the world as the client saw it, without keys, tick by tick. A tick that touches a block the model does not know ends the run there. The ticks the client already sent are its own (cheated) ones: only their count and transaction answers are used. |
| Then | The run's position, motion and on-ground are the target; its `S12` carries the velocities the run did not apply. `/ac info` counts these targets ("along a knockback"). |

Measured (simulator, `PredictionSetbackTest`, delay 0-8 ticks, every test in both packet orders: the tick's
transaction before or after the setback and the knockback):

| Scenario | #172 | Before |
|---|---|---|
| AntiKB walking with jumps, hit every 5 s, share of the legit push (12 seeds) | 84-85 % (transaction last), 92-94 % (first) | 32-57 %, falling with the delay |
| AntiKB standing, hit every 10 ticks (the live lag test's dummy) | 98.8-99.8 %, never above or beyond the legit client | 18-47 %, held 28-71 blocks above it |
| Knockback while a setback is in flight (delay 4-5) | 73-96 % | 35-55 % |
| Glide / low gravity / speed / high jump, hit every 20 ticks, highest target | 0.30 / 0.96 / 0.96 / 1.25 (the knockback's arc is 0.96, a jump 1.25: the closest input may jump in the knockback's tick) | 21.1 / 26.2 / 0.99 / 0.42 |

`refusedKnockbackIsUndoneAtTheClientsTime`, `knockbackDuringOtherCheatsStartsWhereALegitClientTakesIt` and
`antiKnockbackTakesTheKnockbackAnyway` fail before the change. Legit clients are never
set back (0 at 0-5 ticks, `legitIsNeverSetBack`, both orders); corpus (242) and simulator (296 traces, 0 problems)
unchanged: the change is in the target only.

Cost: nothing for a player without a held target (two stores of the predicted end per drained tick into a 4-slot ring;
no allocation: two `PlayerPhysics` and fixed arrays per player). A target along a knockback runs 3-40 ticks at about
0.7 µs each. An anti-knockback client hit every 10 ticks and set back every round trip: 10-13 µs per drain against
5-7 µs on main; a legit client 4-5 µs on both, 0 bytes. `SetbackLoadTest` (100 players, 10 cheating, 2 ticks of delay):
1.6-2.8 ms per tick, main 1.7-2.1 (same machine, noisy); 0 bytes allocated for legit players. `PerfGuardTest`
alloc.prediction 3.90 (limit 20.21).

Limits: the run has no keys, so a client set back every round trip keeps a little less of the push than a legit one
that walks on (0.2-16 % above). Which frame a velocity arrives in is a guess from write times when it lies between two
transactions; a wrong guess moves the target a tick early or late along the push. The round trip is estimated from the
transaction ping, so a jittery one does the same for ticks not yet arrived (from 2026-12-22 only for that target, see
below).

### In the air (2026-12-31)

A target in the air was the failed tick's end, however long the setback took to arrive. The client played on, landed, and
got the `S08` standing on the ground. 1.8.9 keeps `onGround` over a teleport, so it jumped from the target, up to 1.25
above a legit jump's peak. PredictionA refused that jump, a round trip later. Now the target falls on for as long as the
setback takes, as after a knockback, and is mostly on the ground when it arrives.

Simulated over 300 ms with jitter and 2 % loss, a minute per client, 52 s of it cheating (a legit client: 328 blocks,
highest 1.249):

| Cheat | Now: blocks, highest | Before: blocks, highest |
|---|---|---|
| Speed 1.1x, 1.6x, 2.5x with jumps (60 clients each) | 2.3-2.5, 1.249 | 19-22, 2.419 |
| Speed 1.0001x with jumps (60) | 2.6, 1.270 (above a legit jump in 2 of 60) | 23, 2.498 (59 of 60) |
| Glide, the server stopping up to 200 ms at times (300) | 25, 1.249 | 16, 1.252 (1 of 300) |

The glide gets further along the ground than before, still 8 % of a legit client's way: it is set back half as often.

The fall adds up along the way (`Target.fell`), so who is brought down by setbacks takes the damage of all of it.
`PredictionSetbackTest.whoIsSetBackDoesNotJumpInTheAir` fails before the change.

### Chains over a jittery line (2026-12-22, #172)

Each target started over from the answer to the one before: its position, the motion the `S08` zeroed, and the `S12`
after it. So every guess of a target (the round trip for the ticks not yet arrived, the frame a velocity came in) and
how late or early its `S08` really reached the client moved every arc after it. Over a line without jitter the targets
were exact; with uplink jitter the round trip came out a tick long and pushes landed a tick late. An anti-knockback
client pushed on a fixed schedule, turned every 6 pushes (the live lag test's `LagVeloFixed6`), kept 75-86 % of its
legit twin's way per push live and was once held 0.19 above the twin's highest point; offline, on one heading, it got
88-103 % of the push, and hits that landed on a target from a late `S08` held it up to 1.3 blocks above the legit
client.

Now a chain goes on as the legit client hit the same way, which was never set back (`replayFrom`, `project`,
`takeSetbackTarget`; main thread, inside the drain):

| Part | How |
|---|---|
| Start | Within 3 ticks of the answer to a target that followed a knockback: that target's run at the newest tick that had arrived when it was made (every velocity before it in the tick the client got it), now with the ticks it guessed then known. Ends (back to the answer, as before) on another teleport, a target not sent (`setbackNotSent`: the setback loop limit or a failed send), or a velocity no longer kept (last 8). |
| Velocities | The `S12`s sent after our own setbacks (last 4) are skipped: that client never got them. The ones the answered `S08` voided (its `S12` carried them) are kept with their arrival, so the run takes them when the client got them, not with that `S12`. |
| How far | As before, plus two guesses that move only this target (the next chain replays from the exact state): the lower of the states at the client's `S08` tick and the one after (unless that tick takes a velocity), and a push not yet arrived lands a tick later while falling. |

Measured (`PredictionSetbackTest.refusedKnockbackOverAJitteryLineIsPushedAsFarAsLegit`, the live test's schedule:
pushes 10, 10, 8, 8, 12, 10, 9, 14 ticks apart, one heading, 1,200 ticks, delay 4/6/8 ticks, 2 seeds, both packet
orders; per tick up to 1 tick of jitter each way, 2 up, 2 down, 2 % of ticks stalled 4-8 ticks, or all of it):

| Line | Now | Before |
|---|---|---|
| One heading: push, share of the legit client's | 97.4-100.6 % (asserted 97-102 %) | 88.2-102.7 % |
| Turned every 6 pushes: way per push (the live pair's measure) | 82.2-97.0 % (asserted 80 %; 83-95 % at 300 ms; lowest at 400 ms with every kind of lag: a target is placed once a round trip and cuts the corner where a push turns) | 78.2-95.9 % |
| Highest target | below the legit client's highest point in every run | up to 1.32 above it |

Live (CI, 300 ms, `LagVeloFixed6` against its twin): 1.76 against 2.21 per knockback (80 %), highest point 7.08 against
the twin's 8.72; before, 75-86 % and once 0.19 above it. Live setbacks come less often than offline (85-102 for 122
pushes), so the way per knockback is mostly the setback rate's; `LiveLagTest.PUSH_PER_HIT` is 70 %.

Legit clients: 0 failures in every run above; `legitIsNeverSetBack` and every other `PredictionSetbackTest` case
unchanged. The old code fails all four variants of the new test (one heading: pushed 253.2, legit 285.8; turned: a
target at y 2.13, the legit client at most 2.11).
Corpus (242) and simulator (baseline unchanged) pass.

Cost: two more `PlayerPhysics` per player (allocated once) and a copy of one per target. A continued chain replays
about a round trip more of ghost ticks (0.7 µs each; at most 40 ticks back, so at most 80 per target), only for a
client set back along a knockback. The anti-knockback client on the fixed schedule at 300 ms (`PredictionSetbackTest`'s
harness, CPU time of the drains, 3 × 1,200 ticks): 16-17 µs per drain against 11-12 before; a legit client unchanged
(9-16 µs, noise), 0 bytes. `SetbackLoadTest` (100 players, 10 cheating, same machine, before and after in turn): all
legit 1.27-1.37 ms per tick (before 1.39-1.82), with the cheaters 1.27-1.40 (before 1.45-1.83), 395 setbacks (389); 0
bytes allocated by legit players.

## Closet bypass modes (2026-12-11)

`MovementPredictorTest.closetBypassesAreSeen` runs modes made to stay under a prediction anticheat's tolerance through
the simulated client (10 seeds x 3000 ticks each) on every build; each must fail PredictionA:

| Mode | PredictionA failures (judged ticks) |
|---|---|
| Speed 1 % on the ground / in the air | 4,538 (21,512) / 5,820 (20,659) |
| Glide 0.005 per tick, HighJump +0.01, FastFall 0.02 | 2,471 / 1,022 / 2,601 |
| Speed 10 % with the position left out every 2nd / sent every 3rd packet | 3,537 / 2,741 |
| Hover with the position left out | 2,393 |
| Sneak reported, moving at full speed | 2,763 |
| NoWeb | 64 (60 of 141 judged ticks in a web) |
| Knockback 130 % | 253 (249 of 410 judged ticks the knockback arrived in; the rest were loose ticks) |
| Ground strafe, sprint air acceleration without sprint | 3,580 / 6,052 |

## End-to-end simulation (2026-12-11)

`MovementSimulationTest` (replay) runs a simulated 1.8.9 client (`core/src/testFixtures/.../sim/MovementSimulation.java`,
`PlayerPhysics` with random keys, jumps, sprint, sneak, sword blocking, eating (until the server ends it) and the inventory now and then; it walks to a 3-deep pool, a
ladder, a staircase and a patch of ice, packed ice, soul sand and slime with cobwebs, slabs, stairs, fences and
snow on it now and then; the server's knockback every 4-10 s; an absolute teleport every 30-90 s; Speed, Slowness or Jump Boost (I/II)
now and then; the server's `S20` after every sprint change and effect, which replaces the client's modifiers (the 1.8
sprint desync); its packets reach the client, and the client's the server, after half a
round trip of 50-200 ms plus up to 30 ms of jitter each, and now and then a 0.3-1.5 s stall
on the way to the server) through `PlayerContext`, PredictionA's queue and drain and the timer checks, as on a server. Corpus and
simulator traces do not run PredictionChecks; this test does on every build. Odd seeds know the boots (Depth Strider
0, as on a server), even seeds do not (as in a trace).

| Client (6,000 ticks per walk) | Walks | Water / ladder / item-use ticks, teleports | Judged ticks | Knockbacks / item-use ticks judged | Flags |
|---|---|---|---|---|---|
| Legit | 16 | 17,190 / 954 / 9,965, 79 | 68,191 | 306 / 4,226 | 0 |
| Speed 110 % on ground | 3 | 4,808 / 644 / 2,070, 16 | 11,562 | 44 / 550 | PredictionA 2,403, VelocityD 1, NoSlowB 1 |
| Fly (hover) | 3 | 0 / 21 / 1,583, 15 | 8,383 | 6 / 4 | PredictionA 2,461, GroundSpoofB 59 |
| Step 1.0 | 3 | 1,573 / 243 / 1,561, 14 | 12,277 | 47 / 648 | PredictionA 422 |
| NoFall spoof | 3 | 1,539 / 163 / 1,762, 14 | 12,626 | 65 / 846 | GroundSpoofA 2,750, PredictionA 5 |
| InvMove | 3 | 3,032 / 164 / 1,749, 14 | 14,420 | 80 / 737 | InventoryWalkC 2,591 |
| OmniSprint | 3 | 2,115 / 230 / 1,728, 15 | 12,944 | 74 / 1,063 | SprintB 1,022, SprintA 278 |
| HighJump 0.5 | 3 | 4,525 / 103 / 1,901, 15 | 13,261 | 65 / 911 | PredictionA 253 |
| Spider 0.2 | 3 | 2,468 / 127 / 1,989, 14 | 13,930 | 65 / 856 | PredictionA 306 |
| Jesus (water as floor) | 3 | 0 / 231 / 1,828, 14 | 13,464 | 63 / 949 | PredictionA 116 |
| Velocity 0 % | 3 | 1,536 / 173 / 1,810, 15 | 11,869 | 51 / 729 | PredictionA 84, VelocityD 51 |
| Timer 1.1 | 3 | 4,100 / 241 / 1,842, 15 | 12,282 | 71 / 867 | TimerA 1,611 |
| NoSlow (sword block, food) | 3 | 4,707 / 130 / 1,732, 17 | 13,025 | 62 / 1,087 | NoSlowB 1,052 |
| Timer 1.01 | 3 | 4,147 / 95 / 1,859, 15 | 12,610 | 69 / 748 | TimerA 153, TimerC 9 |
| NoWeb | 3 | 1,671 / 204 / 1,591, 12 | 13,567 | 72 / 921 | PredictionA 91 |
| Glide (fall 0.05) | 3 | 3,650 / 153 / 1,810, 13 | 13,572 | 46 / 245 | PredictionA 3,268 |
| AirJump | 3 | 1,706 / 230 / 1,730, 14 | 12,335 | 57 / 609 | PredictionA 301 |
| Phase (walls on the ground) | 3 | 3,784 / 732 / 1,791, 17 | 12,879 | 52 / 778 | PredictionA 212 |
| FastLadder 0.3 | 3 | 2,804 / 81 / 1,961, 15 | 13,358 | 72 / 850 | PredictionA 21 |

Found by it (1): with the boots not known (a trace, or right after a boots change on a server) a Depth Strider level that
landed on the position in water was followed, and its friction (0.546 to 0.8) left another motion than the client's;
after three settled ticks PredictionA failed a legit swimmer against a pool wall (12 ticks, up to 0.005). Now a water
tick with the level not known keeps the motion unsettled (`STRIDER_SLACK` 0.2): judged loosely, never strictly.
Since 2026-12-22 only where the start is not exact: from an exact start every level that lands is a start of the next
tick (`MAX_LEVEL_STARTS`), and after a correction each level's own motion is one (`striderStarts`), so the level is an
input like the keys and the tick is judged strictly.

Found by it (2): walking on slime the client is on the ground every other tick (a landing bounces 0.0784 up, which
gravity eats; the next tick starts with no vertical motion, moves 0 and is in the air). The position never shows which
of the two a tick is. Relearning the motion there (after an uncertain tick) could follow the wrong one, which keeps the
other friction (slime 0.8 on the ground, 0.91 in the air), and fail a legit client by up to 0.003 once settled. Now,
while still learning, a followed tick whose on-ground differs from the client's is run again from the other standing
motion (none, or one tick of gravity) and that one is followed if it lands on the client's position with the client's
on-ground. A client that lies about its on-ground gains nothing: a start that does not land exactly is never taken.

Found by it (3): knockback that reaches a player jumping in a corner leaves no trace: the walls take its push, the jump
replaces its lift. PredictionA followed the tick without it and then, once a later transaction proved the client had
the velocity, owed it in the next tick and VelocityD failed "ignored the knockback". Now a tick that ends alike with the
offered velocity and without it marks that velocity as maybe taken: when it falls due it is tried, not owed, and
dropped if not taken then.

Not a check problem: the simulator once reset the jump cooldown every tick, so under a head-hitter it jumped again 3
ticks after landing, which JumpA rightly failed (1.8.9 holds the key 10 ticks between jumps). Fixed in the simulator;
a sweep of 300 legit walks (1.8 million ticks) raised no movement flag.

## External review of the predictor, 2026-12-20

An external review listed 12 bypasses in `MovementPredictor`, `BlockSync` and `PredictionChecks`. Each was tried
against main in `MovementSimulation` (new knobs: `groundSpeed`, `omitEvery`, `pauseEvery`/`burst`/`burstWall`,
`sneakSpeed`/`sneakShare`, `noFallOmit`) or in a unit test. The red team now runs PredictionA on its movement attacks
(`Attack.prediction`: the replay has no world for it, so the generator runs once more into a `PlayerContext` with the
trace's blocks).

| # | Claim | Verdict | Change |
|---|---|---|---|
| 1 | Left-out positions keep the predictor loose for free | Mostly wrong: a left-out tick that moved more than 0.03 is judged (`speed-omit`: 2 % before VelocityB/F, every omission pattern 300+ PredictionA failures). Right about one thing: a non-strict tick a block clipped was not judged at all, so the first position after a stop against a wall could go through it (`phase-after-stop`: ≥ 1.5 blocks unflagged on main) | Such ticks get a ground ceiling: blocks, steps and edges only shorten a move along the ground (`Entity.moveEntity`), so the client may not end farther from the start than the longest move any input wanted (`PlayerPhysics.freeH`, before cobweb, edge or blocks) plus the start's slack. Hole 0.66 blocks (a corner, caught on 5 new seeds). From 2026-12-22 (round 3) the omission is off in the red team's vanilla setting, so PredictionA's catches are no longer hidden in the floor: the `*-omit` holes are 0 |
| 2 | A boat or minecart near the path skips every tick | Right: boxes grown by 1 block plus 0.5 + half the width around the swept box, so anything within about 1.8 blocks of a boat | The swept box grows only by the push reach (0.25 sideways, 0.05 up and down); a vehicle whose position has not changed for 3 s is grown by 5/32 (tracker step) instead of 1 block (`BukkitPredictionWorld.parked`, per lane, 64 slots) |
| 3 | One `BlockSync` overflow makes every block unknown until a new world | Right | Only the 16-block sections of the events that did not fit (or of the ghost beyond `MAX_GHOSTS`) count as ghosts, until chunk data replaces them; everything only past 4,096 such sections |
| 4 | Own placements under the player stay unknown for a round trip | Wrong: a confirmed placement over air is `OR_AIR` (both tried), not unknown; unknown only where the client could not have placed (replaceable blocks) or before the server's echo | None |
| 5 | A piston or unknown block gives 0.5 slack for 10+ ticks | Partly: the touched tick and the next are unjudged, then one exact position relearns the motion (slack about 0.17), strict after three | None (a short window per piston move) |
| 6 | NoFall through a look-only packet | Partly: the left-out claim is a PredictionA failure (a fall moves more than 0.03), but no fall was owed | A left-out on-ground claim PredictionA failed in a fall books the fall as after GroundSpoofA (`NoFallDebtTest.omittedClaimsAreCaughtAndOwed`) |
| 7 | Depth Strider unknown forever by swapping boots | Right (40 ticks per change) | Unknown only until the client answered the transaction after the change was seen (+1), and at most 40 ticks |
| 8 | Climb-out slack (0.44) beside any water | Right | Only when the start's box (grown by its slack) overlaps a liquid: `moveEntityWithHeading` tests `isInWater` before the move |
| 9 | Spoofed sneak at edges buys 0.15 each tick | Wrong in practice: `sneak-speed` is caught from the first step (1.0001: 13-17 failures per walk) | None |
| 10 | Piston ring eviction false flags | Wrong: `pistonCell` treats `PISTON_NONE` as unknown, not as the old blocks | None |
| 11 | Other teleports are skipped | True but harmless: the answer is the teleport position, the motion is learned again in 1-3 ticks | None |
| 12 | Another account's block spam keeps the path uncertain | As 5, per touched cell only | None |

Legit: corpus, `SimulatorTest`, `PredictionTraceTest`, `MovementSimulationTest` (16 legit seeds, hub) and the core
movement tests unchanged, 0 new failures.

## Grim's 1.8 edge cases as a checklist (2026-12-20)

GrimAC (GPL-3.0) was gone through for every branch where its prediction treats 1.7/1.8 clients differently
(`predictionengine/`, `utils/nmsutil/`, `utils/collisions/CollisionData`, `UncertaintyHandler`). The engine is ours and
stays ours; Grim was only a list of cases to compare against the 1.8.9 client source. No code was copied.

| Case (Grim) | Ours |
|---|---|
| Water: 0.8 / 0.02, Depth Strider, 0.04 jump, climb out 0.3, flow push 0.014 (`PredictionEngineWaterLegacy`, `PlayerBaseTick`) | Same (E1, E2), plus the push after the move out of water |
| Lava: 0.5, 0.04 jump, no flow push for 1.8 | Same |
| Ladders and vines: 0.15 clamp, -0.15, sneak stop, 0.2 against a wall; ladder 2 px thick in 1.8; trapdoors not ladders before 1.9 | Same (E4, `BlockShapes.ladder` 0.125) |
| Slime: bounce unless sneaking, walk slow, the block under a carpet (`floor(posY - 0.2)`) | Same (E5, `LegacyMove.move`), with the fence/wall/gate one below |
| Soul sand 0.875 and x0.4, ice/packed ice 0.98 from `floor(minY) - 1` (ice under soul sand counts) | Same |
| Cobweb (stuck speed) | Same, plus a start that may be in or out of it |
| Sneaking at edges (0.05 steps, 1.8 `-1.0`) | Same |
| Step with the 1.8 second lift variant | Same (E5) |
| Pistons: 1.8 heads always short, south/west arms on the wrong axes | Same shapes; moving blocks followed through the `S24` |
| No entity pushing for 1.8 clients | Same (close combat judged) |
| 0.005 motion cutoff for 1.8 | Same (E1) |
| Boats near a 1.8 client (client-side boats) | Followed as the client moves them, from 2026-12-26 ("Round 6: boats and minecarts") |
| **Chests and anvils: the 1.8 client's bounds are shared ("glitchy" blocks; Grim gives 0.25 slack and no setback near them)** | **Was missing, now modelled exactly (below)** |

**Chests and anvils.** In 1.7 and 1.8 `BlockChest` and `BlockAnvil` set their shape on the shared `Block` object
(`setBlockBoundsBasedOnState`) and do not override `getCollisionBoundingBox`, so `World.getCollidingBoundingBoxes`
gives every chest (and every trapped chest, every anvil) the bounds of the last one the client ray-traced (the
crosshair every frame, arrows, the selection box) or rendered: alone, or joined to the north, south, west or east for
chests; the full cube a fresh client starts with, the x or the z axis for anvils. The model used each block's own
shape, so a player who had looked at a double chest and then walked into a single chest stopped 0.0625 earlier than
predicted ("Slow"). Now (`BlockStates.sharedBounds`, `DigView`) the predictor keeps the bounds the
last exact tick used for each of the three kinds, and when an input touched one and nothing landed exactly it tries
every other variant, one kind at a time (two kinds that both differ: a miss is not judged). A variant applies to all
blocks of the kind at once, as on the client. Cost: only on a miss beside such a block. Strictness: the client can
only be where one of the variants puts it; a single chest's variants only ever stop earlier than its own, an anvil's
other axis lets a player 0.125 closer than its own shape (any legit client may hold it). Grim instead gives 0.25
blocks of slack and no setback within 0.2 blocks of any chest or anvil.

`SharedBoundsTest`: a client with another chest's bounds walking into a single chest, and with each of the three anvil
bounds walking into an anvil: 0 failures, every tick against the block judged (2 failures each before); walking
through either still fails. Corpus, `SimulatorTest` and the movement tests unchanged.

From 2026-12-31 each variant is also tried with a block that is changing there and gone, and all of them for a client that
sneaked and went nowhere: over the edge of one variant it is held and keeps its motion ("Speed" a tick later;
`StuckTest`).

From 2026-12-31 the rules for a position left out allow every variant too (`BlockStates.ANY_BOUNDS`). `OpenWay` knew only
the block's own shape: a client that pressed on into an anvil with the other axis' bounds, and left out a position
there, was a miss at its next one ("Speed", "Slow"). `OpenHang` takes no such block for a certain wall, and
`TickFollower` does not take a move beside one as free. Chests and anvils strewn among steps, keys tapped, 160,000 ticks
per variant: 0 failures (74 to 425 per 120,000 before); a push of 0.1 there still fails.

**Red team on the branches.** `MovementSimulation.branch`/`branchSpeed` scales the move only where one branch applies
(in water, up a ladder, in a cobweb, on soul sand, ice or slime), as `RedTeam` attacks `<branch>-speed` and, with every
other position sent look-only, `<branch>-speed-omit`:

| Attack | Hole | Next step caught by |
|---|---|---|
| water, ladder, web, soul sand, ice, slime | **0 %** (0.12-0.2 % faster already fails) | PredictionA |
| water, ladder, web, soul sand, every other position left out | **0 %** (0.2 % faster already fails) | PredictionA, VelocityA/B/C/F/J |

Until 2026-12-22 the omitted variants were open: 4.1 % in water, 5.5 % on a ladder and 31.6 % in a cobweb (about 0.01
blocks per tick), the slack of a left-out position. What a wall or a liquid may have done to the client behind such a
position is now a start of its own instead of slack (round 3, item 8 above).

## Rare false flags over 3,000 simulated players (2026-12-22, #348)

`MovementSimulation`'s legit client for 5 minutes with seeds 17-1016 in three plays (usual, the double-jump hub, hit
every 14-25 ticks): 78 of 3,000 runs failed PredictionA, 74 of them once. One failure is no confirmed flag, but with
`mitigation.setback-first-fail` it is a setback. Now 0 of 3,000.

| Cause | Now |
|---|---|
| More than 16 `S39` (32 `S20`) on their way, as from a plugin that sends one every tick behind a frozen line: the oldest counted as processed, and a client that still flew (or had no Speed yet) failed every tick | The oldest are folded into one: from the first of them on the client may hold any of them, before it none (`ClientFlight`, `ClientSpeed`; 2026-12-28, #723) |
| An `S39` that starts the flight of a client on the floor: while it may still walk, the vertical motion of the walk (-0.0784) was kept although the client said it was off the ground, and the flight failed 5 ticks later | A flight along a floor the client says it does not touch is retried without vertical motion, as standing is (2026-12-28, #723) |
| A tick after the `S39` that ends a flight fits a flight and a fall. What they leave was compared before the correction that follows the client, of which a flight keeps 0.6 and a fall 0.98, so the slack was up to 0.13 too small | Compared after it; both that land exactly are kept as starts, so the next tick is judged exactly instead of loosely |
| `isInWeb` and `onGround` outlive an `S08` (`setPositionAndRotation` touches neither): the first move after a teleport out of a cobweb is still x0.25 / x0.05, and a player who stood on the floor may jump | The first tick after a teleport tries both when they were not known exactly (round 2, item 5 above), also after a position sent while the teleport was on its way |
| On slime the motion of a stopped fall goes on upwards, behind a position that does not show it: it counted as learned after three ticks | Such a tick does not count towards the three; the ones the floor does not stop do |
| The lift against a ladder's wall (0.2) or out of a liquid (0.3) replaces the vertical motion, and a start not known exactly does not say whether the wall was touched | The lift and no lift are each a start (round 3, item 8 above), instead of a slack that covers both |
| A start known only to within 0.03 (the client left a position out) next to a block's edge: a knockback or a jump meets the block from one side of the edge and passes it from the other | A miss there is tried from the four corners of the slack; if one explains the client's move the tick is not judged |

`MovementSimulationTest.rareLegitStatesFailNothing` keeps 18 of those runs; 17 of them fail without these changes (#342
fixed the other).

**Blocks that change under the client, and two teleports at once (2026-12-29, #469).** From wide seeds of the physics
oracle, one or two failures in a run each; the seeds are in the `RARE` tables of `BlockChangesTest` and `VanillaClientTest`.

| Cause | Now |
|---|---|
| A tick at a block of which the client may have either state is followed with one of them. The other may have left another motion (a step, a stop, a web) | Both motions are starts of the next tick (`EitherBlocks.eitherMotion`) |
| A start known to within 0.03 beside a block that came or went: a corner of the slack may be inside it, where the client cannot be, and the place against its side, on its top or under it was not tried | `StartsAround`: 26 directions; one that a block is in the way of slides along it or is put onto it |
| Water that may have come as the client moved in a cobweb or fell past: the web leaves no motion, but water sinks slower than air, and it slows a fall | A web's motion is only known if neither of the blocks is wet (`WebHold`); the height after a tick that either block slows is not judged alone (`OpenJudge`) |
| Whether a cobweb still holds the client is not known when one came or went since its last move | The starts are tried with and without it |
| The answer to a second teleport looks like the tick after the first one: the tick beside it is not the answer, but it reported its place | A position left out next is within 0.03 of that place (`SelfState.tickedAtAnswer`) |
| A relative teleport keeps the motion. After such a pair it is not known whether the tick before or after it lost some | The first tick after it is not judged exactly (`TeleportStart`) |

1.14+ clients on ladders and vines under a low ceiling with the jump key held: 38 of 680 runs failed. Within 10 ticks of
the last jump the key does not jump (`noJumpDelay`) but still climbs, which no input tried on the ground. It is a third
jump input there now (`InputSearch.HELD`); 1 of 2,040 runs fails since
(`ModernMovementChecksTest.heldJumpKeyOnALadderFailsNothing`).

## Movement audit edge cases (ai:claude-2, 2026-12-20, #41)

Legit (`VanillaMovementTest.edgeCasesNeverFlag`, every movement check, 6 seeds at 0-250 ms, 0 flags):
ice jumps under a 2-high ceiling, knockback on ice, soul sand over ice, slime bounces with knockback, cobwebs at feet
and head height with jumps, fences and walls, knockback at the edges of a raised platform while sneaking, knockback on
stairs and slabs. Cheat side: the branch attacks (`<branch>-speed`) and the motion attacks (`docs/REDTEAM.md`) run in
`MovementSimulation`'s world, which has ice, packed ice, soul sand, slime, cobwebs, slabs, stairs, fences, a ladder,
a pool and head-hitters; all are closed at 0 except the left-out-position slack already listed above. Not covered:
boats and minecarts (neither simulator spawns entities; `BoatOracleTest` does).

### Round 8: blocks that are gone, and ticks nobody saw (2026-12-23)

Single misses of legit clients, found by the oracle on seeds 7000-8013, the packet fuzzer and 5,967 simulated 1.9+ runs:

- **A miss in a tick without a position** gets the same second look as one with a position (`shiftedStart`): from every
  start within the slack, with the 0.03 around the last sent position as its end. A box just off a block's edge steps
  up onto it, one on the edge does not.
- **A block of the client's own dig** near such a start is tried there and gone (a door dug under the feet).
- **A cobweb near a position left out** may be gone before the next tick: in it and out of it are both tried.
- **A ceiling dug right after the bump**: the height rule (`OpenHeight`) computed the next motion from the shortened
  rise, but the ceiling had set it to 0 and was gone. A move that a block may have bent is not the next one's start.
- **1.9+, ticks without a packet**: a sprint or a sneak may begin and end in them with a key of its own (`IdleTapTest`),
  and by a ladder the jump key held climbs without moving yet (1.14+).
- **1.14 to 1.14.4, the tick the shift key goes down** (2026-12-31): their `KeyboardInput.tick` slows by the key it just
  read or the last tick's pose, whichever says so; from 1.15 on only the pose does. The engine knew the pose alone, and the
  1.14.4 recording of `VanillaRecordingsTest` had its keys slowed the same way. It is made again with the client's own
  `KeyboardInput`.
- **A snow layer the server refuses, in water** (`water place+refuse` 7312): `ItemSnow.onItemUse` goes on to the block
  next to the clicked one, and `ItemBlock.onItemUse` once more from there, since a liquid does not take a placement
  itself. The client's layer ends two blocks from the clicked one, and the server sends only the first two back: the
  client keeps it instead of the water. `BlockSync.snowClicked` holds that block as either until the server sends it,
  only where vanilla puts a layer (`BlockSync.snowMayStay`) and it changes the movement: in place of a liquid or a vine
  (`SnowLayerWalkTest`).
- **A landing on the arm of a pane** that is only there while the block next to it is (`fences-panes-walls others` 7503,
  bars another player just took): the height rule (`OpenHeight`) read that block as neither there nor gone. For it a
  block that may be either is now not known, also where only a neighbour's shape asks for it.
- **Two S09s on their way** (`water hits+jitter+items` 11000): the client reports the first one's slot after the server
  wrote the second one. If a key took it back before the tick looked at the stack in use, the use goes on.

### Round 9: against Mojang's own movement on a real server (2026-12-27)

Bots moved by the 1.8.8 server's own player code, honest and with one-tick cheats, on a real 1.8.8 server. Honest: 0
PredictionA flags, also with knockbacks, teleports, explosions, block changes and effects. What it closed:

- **Cobwebs** (`WebHold`). Four positions in five are left out in a web, and each left the next tick up to 0.2 blocks of
  slack. The web clears the motion, so after a tick that certainly started in one it is known again, as is the height
  (the client sinks the same whatever its keys do). Only the place stays open, 0.03 at most. A web the client may not
  have, or may have stood beside, proves nothing, nor does one at the edge of a chunk that may not be loaded: there it
  sinks at 0.1 (`WebHoldTest`, `BlockChangesTest`).
- **The height beside a wall** (`OpenHeight.cut`, 1.8 and older). After standing still nothing beside a wall was judged
  for the next ticks. A jump off a floor is one tick's rise, however many positions were left out before it, and only a
  ceiling ends a rise early: a smaller one is a wall climbed at a speed of its own, a larger one a higher jump. A jump
  that steps up ends on a block's top or a boat's, off the ground (`CutRiseTest`, `FlightPredictionTest`).
  From 2026-12-27 a wall of slime or beds counts as any other: they only throw up what falls onto them (`SlimeWallTest`).
- **The height while positions are left out** (`OpenHang`, every release). A client leaves its position out while it is
  within its threshold of the last one it sent, and in the air gravity ends that within one to three ticks. The highest it
  can be is followed through those ticks, with the most its last move can have risen; one that is above it, or stays
  within the threshold longer, is a miss. A block beside the client only shortens its moves. Not judged with a floor, a
  liquid, a cobweb, a ladder, slime, a boat or an unknown block near its feet, where it can stand. From 1.9 on, when
  ViaVersion does not tell the ticks without a packet, only the position every 20 ticks shows it (`StandingStartTest`).
- **Sneaking up two steps in a row** (`terrain-sneak jitter` 5019, a false flag): the closest input jumped where the
  client stepped, and the next tick started with the jump's motion. It is open there now.
- **The way sideways after a position left out** (`OpenWay`, 1.8 and older). Beside blocks a small step after a left-out
  position was within the slack and not judged. Every place and motion the client may have is kept as at most 12 ranges,
  each moved by every input; blocks stop a move only where that explains it. A tick no range reaches is a miss. Not used
  after a teleport, knockback, piston, liquid, ladder or unknown block until a tick is exact again. 2 to 3 µs per tick in
  the oracle's hardest scenarios, 18 to 36 µs when a client changes everything it can in every tick (`OpenWayTest`).
- **Held at an edge, an ulp away** (`steps` 63, a false flag): a sneak that an edge stopped on one axis ended an ulp from
  where it began, since the position is the middle of the box. `OpenWay` took that for a move and lost the motion the edge
  leaves; the next tick was a miss.
- **A cobweb beside a ladder** (`shapes-sneak setback+blind` 115, a false flag): the engine took the height in a web as known,
  since the client sinks the same whatever its keys do. One that may stand in the ladder's block, within the threshold of
  its last sent position, holds on to it with a sneak and does not sink.
- **A cobweb that may be there, after a search cut short** (`shapes others` 12, a false flag): with up to 27 starts and a block
  that may be one of two, the search can reach its limit. Nothing is judged then, but the next tick took the web as certain.
- **A full tick queue** (the server hung for 13 s). The network thread let go of the oldest tick, also while the main
  thread judged the one before it, whose knockback and setback were then booked on another tick. Now the newest is lost,
  and the prediction starts over at the next with room (`QueueOverflowTest`). `/ac info` counts them.
