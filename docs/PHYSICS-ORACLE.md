# Physics oracle

`PlayerPhysics` (the 1.8.9 movement code PredictionA (with its input rules) and its relatives run) is checked tick by tick against Mojang's
own 1.8.8 movement code. Before, every test of it was circular: the simulator's and the live test's clients move with
`PlayerPhysics` too, so a wrong friction or block shape was wrong on both sides and passed.

```
./gradlew :live-test:oracleTest [-Dlive.cache=<dir>] [-Doracle.only=water] [-Doracle.seeds=12] [-Doracle.ticks=600]
```

Reports: `live-test/build/oracle/physics-oracle-report.md` and `vanilla-client-report.md` (also in the CI summary and
the `live-test-build<run>-orakler` artifact). CI runs both in the job `Live-test (orakler)`. `-Doracle.debug=true` adds
the last ticks before each flag of the vanilla client (keys, vanilla's state, what was sent).

## How

- `PrepareVanilla` (task `prepareVanilla`, once per cache) downloads Mojang's vanilla 1.8.8 server jar (SHA-256
  checked) and renames it with Spigot's mappings from BuildData (the commit Spigot 1.8.8 was built from, cloned from
  hub.spigotmc.org) with SpecialSource. The names are Paper's `net.minecraft.server.v1_8_R3` ones, in
  `net.minecraft.server`. Nothing of Mojang's code is committed or shipped; it only runs in the test JVM.
- Not Paper's jar: Paper 1.8.8's `Entity.move` checks block collisions before the move and returns early on a zero
  move; vanilla (and the client) checks them after. Webs and soul sand would act a tick early.
- `VanillaWorld` is a `World` in memory with `isClientSide` set, as the client's world is: no block updates, no damage,
  none of the server-only entity logic. Blocks are written straight into the chunk sections.
- `VanillaPlayer` is vanilla's `EntityHuman` (the client's `EntityPlayer`) with the few lines of `EntityPlayerSP` that
  touch movement and are not in the server jar: keys to move inputs (sneak x0.3, item in use x0.2), flying up/down by
  the keys, and `isServerWorld` true so the player runs its own movement.
- `PhysicsOracleTest` runs every `Scenario` (a block layout, a start, effects, keys drawn from a seed) through both
  and compares position, motion and onGround after every tick. A difference above 1E-9 on a tick the model did not mark
  uncertain fails the scenario; the model is then put back on vanilla's state, so one mistake counts once.
- `wrongModelsAreCaught`: a model 1E-6 too fast, a fly speed one float step off, a wrong Jump Boost or a wrong sneak
  state must fail, so a broken comparison cannot pass quietly.

## Scenarios

Stone, ice, packed ice, slime (bounces, walking, sneak landings from height), soul sand, cobwebs, full blocks to step
on, every shaped block the 1.8 client collides with (stairs, slabs, snow layers, carpet, farmland, enchanting table, end
portal frames, cauldrons, hoppers, daylight sensors, beds, cake, repeaters, comparators, lily pads, brewing stands,
cactus, fences, nether fences, walls, panes, iron bars, stained panes, gates, trapdoors, iron trapdoors, ender chests,
dragon egg, flower pots, cocoa, pistons), doors (oak and iron, all states), ladders and vines on walls and in a 1x1
shaft, still and flowing water, lava, Depth Strider 1 and 3, a mixed terrain of all of them, hills of stone with slab
and stair tops (normal and sneaking), pillars to sneak along, a 3x3 room (against a wall most of the time), Speed +
Jump Boost, Slowness, Speed on packed ice, and creative flight over blocks. Keys change every 1-10 ticks
(forward/back, strafe, jump, sneak, sprint as the client allows it, item use, yaw drift); outside a radius the player
walks back to the middle.

The report counts, per scenario, the ticks that exercised water, lava, a ladder, a web, a wall, a step up, a sneak
edge, a slime bounce (falling before, rising after, on slime, without the jump key), a slippery floor, soul sand and the
air, so a scenario that stops reaching its surface shows.

## Results (2026-12-20)

30 scenarios, 12 seeds x 600 ticks in CI (216,000 ticks). Locally (the 29 before the room) 80 seeds x 1,000 ticks
(2.32 million ticks):
0 mismatches, 0 uncertain ticks, largest position difference 5.4E-13 (vanilla derives the position from its box,
the model adds the move to the position; never above 1E-12), motion identical in every tick.

One difference found and fixed: `Entity.moveEntity` calls the walking `onEntityCollidedWithBlock` only when
`canTriggerWalking`, which `EntityPlayer` answers with `!capabilities.isFlying`. A flying player that touched slime
was slowed to 0.4x by the model (`FlightPhysicsTest.flyingOverSlimeIsNotSlowedByIt`).

## A vanilla client through PredictionA

`VanillaClientTest` plays the same scenarios with vanilla's movement as a legit 1.8.9 client end to end: each tick it
sends what `EntityPlayerSP.onUpdateWalkingPlayer` sends (sprint and sneak actions on a change, then the flying packet:
the position only after a move over 0.03 or every 20 ticks, the look on a change) into a `PlayerContext` with
PredictionA (with its input rules) and its relatives (GroundSpoof,
KillAuraH) and the Timer checks, judged against the same blocks. The server side is answered before the
first tick (join, game mode, health, abilities, the S20 attribute with Speed/Slowness, the S1D Jump Boost, the join
teleport). `VanillaPlayer` keeps the client's sprint rules (the sprint key, stop below 0.8 forward, on a wall hit, after
600 ticks of a sprint the server started), so the sprint checks see a real client's sprint. It also changes its flight
itself as the client does: a double tap of the jump key within 7 ticks toggles it, a landing ends it, each with a
`C13` before the tick's flying packet (the physics oracle holds the flight by force instead). In the flying scenario a
player who landed takes off again with a double tap (38 double taps and 32 landings over the 12 seeds).

Any PredictionA failure (below the buffer too) or flag of any check fails the scenario, and so does a scenario that
judges fewer than half its ticks (cobwebs judge the fewest, 59 %). Three more ticks follow each seed's 600, so that
PredictionA (which judges a tick once three later ones are queued) judges the last ones too. `boostedClientIsFlagged`:
the same client with its horizontal motion x 1.03 before each tick must be flagged on stone, ice, in water and on a
ladder.

`serverEchoesFlagNothing` puts the client behind a server 1-2 ticks away each way (stone, ice, terrain): a transaction
every tick, the own flag byte (`S1C`) whenever it changed and the movement speed (`S20`, with the sprint modifier while
the server's player sprints) whenever the server's sprint changed, as `EntityTrackerEntry` sends them, each processed by
`VanillaPlayer` before its next tick as `NetHandlerPlayClient` does (the flag byte sets the sprint flag without
`setSprinting`; the `S20` replaces every modifier). The client taps a bow (`C08`, `C07` on release) and holds the sprint
key, back 0-2 ticks after a release, so a release's echo can clear its sprint flag after its next START and leave the
sprint modifier on while it reports a stop. Nothing may flag, and the client must have moved that way at least once.

`serverSetbacksFlagNothing` is the same server refusing a move now and then as 1.8.8's "moved wrongly" does (stone,
ice, room, terrain, terrain-sneak, shapes-sneak, slime): every 10-50 sent positions an absolute `S08` back to the last
position it accepted, or on a level move halfway there (as a setback to a predicted position lands), moves ignored until
the answer. `VanillaPlayer` handles it as `handlePlayerPosLook` does: `setPositionAndRotation` (the box rebuilt from the
position, +- 0.3F), the motion cleared, a `C06` at once that leaves `lastReportedPos` alone, so its next tick leaves out
a position within 0.03 of the one it reported before the setback. It also pushes itself out of blocks
(`pushOutOfBlocks`), since against a wall the rebuilt box is an ulp inside it about two times in five and the next move
ignores that wall. 2026-12-21, 12 seeds: 1,366 setbacks answered, 5 moves into a wall after one, 73% of the ticks judged
(62% strictly), 0 PredictionA failures, 0 flags. Two predictor fixes came out of it, both vanilla's: a position left out
right after a teleport answer is within 0.03 of the one reported before the teleport, not of the target
(`MovementPredictorTest.positionLeftOutAfterASetbackIsNearTheOneBeforeIt`: 915 such ticks, 0 followed more than 0.06
from the client; from the target 914), and the tick after a teleport collides with the box rebuilt from the target
without the 1E-9 touch margin (`PlayerPhysicsTest.wallIsIgnoredByBoxATeleportRebuiltAnUlpInsideIt`).

Results (2026-12-20, 12 seeds x 600 ticks; the room from 2026-12-21): 30/30 scenarios with 0 PredictionA failures and
0 flags; 89% of the ticks judged, 83% strictly (1E-5). The 3% faster client fails on 56-98% of its judged ticks. Two predictor bugs
found and fixed, both at a wall the player touches (`ClimbAndVoidTest.ladderSentAnUlpIntoTheWallIsExplained`):

- The client derives its position from its bounding box, which is an ulp off the box rebuilt from the sent position.
  The followed tick's correction (the difference added to the motion) then pushed an ulp into the wall, a collision
  that made a ladder climb (motion 0.2) the client never made: the next ticks predicted a climb while the client slid
  down (FastFall, 0.16-0.27 off). An axis that landed to within 1E-9 is no longer corrected.
- `MovementPredictor.search` stopped at the first input that landed exactly unless the tick started on a ladder. The
  lift (`isCollidedHorizontally && isOnLadder`) tests the ladder after the move: a tick that falls back onto the top
  of a ladder climbs only with the keys against the wall, so it must tie the inputs too (FastLadder, 0.24 off).
  The same bug flagged a legit player live (LowHop, 0.047 off: a jump that ends in a ladder's cell beside a wall, the
  ladder starting a block above the floor, climbs from the next tick only with keys into the wall). Scenario
  `ladder-above-floor` (added 2026-12-20) reproduces that flag exactly without the fix (16 failures in 7,200 ticks) and
  has 0 with it; corpus trace `legit-ladder-jump-corner-echo-01`.

## Ray shapes (WallD)

`RayShapeOracleTest` (same task and setup) checks `RayShapes`, the boxes WallD counts, against vanilla's
`World.rayTrace(start, end, false, false, true)` (what `getMouseOver` calls): every state of ids 1-255 with a shape, in
24 random neighbourhoods (`-Doracle.rayConfigs`), 60 rays each (`-Doracle.rays`), the block's shared bounds disturbed
before each ray. A ray that enters a box through a face vanilla does not skip must be stopped no later than 1E-4 after
it. 2026-12-20: 812 states, 436,960 rays, 0 failures; boxes grown by 0.02 are caught for every state. Details:
`docs/checks/wall.md` (WallD).

## Fireballs (AntiFireballA)

`FireballOracleTest` (same task and setup) flies Mojang's `EntityFireball` next to `core/.../tracking/Fireballs`: random
spawns with the speed shorts `S0E` carries, then `S12`, `S15`, `S17` and `S18` at random ticks, as
`NetHandlerPlayClient` applies them. 2026-12-22: 200 flights x 80 ticks, largest box difference 0.0. Flights are in air:
water and the lift out of blocks are left out (`docs/checks/antifireball.md`).

## Boats (PredictionA)

`BoatOracleTest` (same task and setup): the vanilla client among three of Mojang's own `EntityBoat` and a minecart, found
by vanilla's own `World.getCubes`, while a server up to 3 ticks away moves, teleports, throws and removes the boats. Each
tick `core/.../tracking/Boats` is compared with the client's boats: one it knows is where the client has it (within 1E-6,
the rest is rounding), one it does not know is inside the box it gives. PredictionA judges the walk and may not fail.
What only the client's packet handlers do to a boat is not in the server jar and written out in `ClientVehicle`.
2026-12-26, seeds 12-99, nine layouts, boats moving all the time and mostly at rest: 950,000 ticks, 0 failures.

## Mob boxes (Reach, Hitbox)

`MobSizeOracleTest` and `MobSizeOracle17Test` (same tasks and setup) make every living type of 1.8.8 and 1.7.10 as a
server does: grown, young, wither skeleton, zombie villager, horse, cat and rabbit kinds, slimes of five sizes. Each is
then spawned in a client's world as `handleSpawnMob` does (type, position, metadata) and ticked. No box may be larger
than `MobSizes` says, and the largest kind of every type must be exactly as large. A type without a size must be one of
those left out on purpose. 2026-12-28: every size was right; the wither skeleton's box before its first update was not
(`docs/checks/reach-hitbox.md`, "Mobs"). Slimes and magma cubes: every pair of sizes 1-10, moved
or not in between, against the tracked box. The 1.9+ sizes are not covered: they have no oracle.

`MobSizeModernOracleTest` (in `oracleTest`): the 1.9+ sizes against the numbers in Mojang's own server jars, read from
the classes without running them (`MojangMobs`), for 1.10.2, 1.13.2, 1.16.5, 1.20.4, 1.21.11, 26.1 and 26.4.1: every type,
slimes of size 1-127 and every baby (not foals). Also run once on 20 more releases from 1.9 to 26.3 (2026-12-28): all passed, and only the rabbit
differs between them (larger from 26.1). ViaVersion's own changes are not in it: a type's size is its largest variant's.

`MobMotionOracle17Test` (1.7.10): a zombie that walks, hops, is knocked back and falls off blocks on a server, its
tracker's packets 0-6 ticks late, and Mojang's own zombie on the client. The client also moves it by its own motion, up
to 2.47 blocks outside the server's path (1 tick in 10 more than 0.18). `OwnMotion` holds all but 32 of 476,000 ticks.
Those are mobs within a rounding of an edge, which fall off it or step up it on the client only. The radius it gives is
0.05 (median), 0.68 (90%), 1.36 (99%).
The same for slimes of size 1-8 with the server's smaller box, some given another size on the way: all but 11 of 476,000
ticks, radius 0.45 (median), 1.00 (90%), 1.85 (99%).
And for a cow that grows up and is made young again on the way.

`MobGrowthOracleTest` (1.8.8): Mojang's own animals and villagers on a client, made babies, grown and babies again while
they move or stand, packets 0-4 ticks late, 540 runs of 400 ticks. The client's box is always inside the core's, and
exactly it once an update has followed the last change.

## Elytra, rockets and riptide (`SpecialMotionOracleTest`)

In `oracleTest`: `SpecialMotion` against Mojang's own methods of 1.20.6, 1.21.1, 1.21.4, 1.21.11 and 26.4.1, bit by bit, on
20,000 random motions and looks each for a glide (`travel`, with the gravity attribute and Slow Falling), a rocket's boost
(`FireworkRocketEntity.tick`) and a riptide throw (`TridentItem.releaseUsing`; from 1.21 its strength is read from the
enchantment's data by hand). `RehostedCode` runs those methods alone: their instructions with Mojang's real `Vec3` and
`Mth`, everything else answered by the test, so no server starts. Blocks are not part of it. `ModernJars` fetches the
jars; those before 26.1 need `-Doracle.modernJava=<a Java 21>` and are skipped without it.

Found by it (2026-12-28): from 26.4 `Mth.sin` takes the nearest table entry instead of the one below, mirrors negative
angles, and the sine of a half turn is 0. Every look of a 26.4+ client was up to 1e-4 off
(`LookVector.FORMULA_NEAREST_INDEX`).

## Pistons

`PistonOracleTest` (same task, report `build/oracle/piston-oracle-report.md`): pistons fire at random next to a walking
player in vanilla's world (`BlockPiston` block events with the client's `isClientSide`, so no power test and no
neighbour updates; `World.tickEntities` runs every `TileEntityPiston`, which pushes the player through
`VanillaWorld.getEntities`), and the same moves are played on `PistonMotion` around `PlayerPhysics`. Compared after the
player's move and after the tile entities' pushes, tick for tick at 1E-9. Ten layouts: a push from each horizontal side,
up and down, a sticky row of two blocks, a sticky floor lift, a slime block launched from the floor, two pistons facing
each other; each with the head's shared bounds as the full cube, the up plate and the east plate (forced on vanilla's
`BlockPistonExtension`). The server's block change for a head a sticky retract left (vanilla's client keeps it) is
played on both sides. The oracle's vanilla player has `EntityPlayerSP.pushOutOfBlocks`, which pistons need (a moved
block ends inside the player). A model without the pushes must fail (`modelWithoutPushesIsCaught`).

Results (2026-12-21): 12 seeds x 600 ticks per layout and head variant (30 runs, 216,000 ticks, about 12,700 moves,
2,600 pushes and slime launches): 0 mismatches, 0 uncertain ticks, largest position difference 3.6E-15. Found and
fixed on the way: a plate pulled back past its other side (a head plate of the piston's own facing at the first update)
is the ordered box `new AxisAlignedBB` makes, not empty.

## 1.7.10 (ViaRewind clients)

`./gradlew :live-test:oracle17Test` (CI: the live-test job). `PrepareVanilla17` downloads Mojang's 1.7.10 server
(SHA-256 checked) and FML's 1.7.10 `joined.srg`, `methods.csv` and `fields.csv` (SHA-256 checked), writes the MCP names
into the SRG and renames the jar with SpecialSource; nothing of it is committed. The `oracle17` source set shares
`Scenario.java` with the 1.8.8 oracle; every 1.8 block is placed as ViaRewind sends it (`LegacyBlocks.map`), and the
model runs `PlayerPhysics` with `legacy` on. `VanillaPlayer17` ports the 1.7.10 `EntityPlayerSP` movement lines
(`MovementInputFromOptions`, the sneak `ySize`, `func_145771_j`, the double-tap sprint and the sprint key, flight up and
down, its own double tap and landing); 1.7's `posY` is the eye, so the feet (`boundingBox.minY`) are compared.

- `PhysicsOracle17Test`: the 28 scenarios without Depth Strider (1.7 has none), 12 seeds x 600 ticks: 0 mismatches,
  largest position difference 3E-13. The 1.8 model (no `legacy`) and a walk speed 1E-6 off must fail.
- `PistonOracle17Test`: the ten piston layouts x 3 head bounds in 1.7.10's client world (`onBlockEventReceived` with
  `isRemote`, `World.updateEntities`), 216,000 ticks, about 13,800 moves, 2,200 pushes: 0 mismatches, 0 uncertain.
  The slime layout is stained glass on 1.7 (no launch).
- `VanillaClient17Test`: the same vanilla 1.7.10 movement sent as a 1.7.10 client (protocol 5, the join teleport at
  the eye ViaRewind sends) through PredictionA, its relatives and Timer: 0 flags at 12 seeds on every scenario; a 3 %
  faster 1.7 client is flagged on stone, ice, water and a ladder.

Found and fixed (2026-12-21), all as 1.7 branches unless noted: a flying 1.7 client is not sped up by its sprint and
moves up and down by a fixed 0.15; the liquid exit test measures from the eye (`ySize`); `World.isAnyLiquid` starts a
block lower on a negative axis; a sticky retract that pulls nothing clears the head itself; a moving block's
pulled-back box is not reordered (an inverted plate); and for both versions the sneak edge and liquid exit tests now
ignore boxes the rebuilt player box reaches by no more than `TOUCH` (a client held against a wall over a block edge).

## Line-by-line audit against the 1.8.9 client (2026-12-22, #281)

- **The server jar is the client's movement code.** Mojang's 1.8.9 client jar (`3870888a…`) and the 1.8.8 server jar
  share their obfuscated names; every one of the 18,133 methods both have is the same bytecode once constant-pool
  indices and branch offsets are normalised (the only differences: the version strings `1.8.8`/`1.8.9` and the
  exception-table offsets of five classes). What the oracle runs is therefore what a 1.8.9 client runs. The client-only
  classes (`EntityPlayerSP`, `MovementInputFromOptions`, `AbstractClientPlayer`, `ChunkProviderClient`, `WorldClient`)
  were decompiled and compared with `VanillaPlayer` line by line: input scaling, sneak, `pushOutOfBlocks` with
  `isOpenBlockSpace` (`Block.isNormalCube`), the sprint rules and timer, flight keys, the client's always-loaded chunks.
- **Checked and equal:** attribute modifier order (Speed/Slowness/sprint in `HashSet` bucket order, all amplifiers
  -128..255 with and without sprint give the same float), Depth Strider as the highest level over the armour,
  `getAIMoveSpeed` as the attribute's float, the one-tick lag of `jumpMovementFactor`, `World.getCubes`' border logic.
- **Deviations found and fixed** (each proven by a failing oracle run and a unit test):
  1. A flying player is not pushed by water (`EntityHuman.isPushedByWater` is `!abilities.isFlying`) and not caught
     by cobwebs (`setInWeb` does nothing while flying); a flight toggled this tick is tested with the flight the tick
     began with (`ClientFlight.toggle`). New scenario `flying-fluids`: 1,421 of 7,200 ticks differed, now 0.
  2. A flyer on a ladder has its fall clamped (-0.15, sneak 0) like a held ceiling: its motion is hidden
     (`ladderHeld`, settle 0).
  3. Pumpkins, jack o'lanterns, melons and barriers are normal cubes (`isOpenBlockSpace` pushes the player out of
     them as out of stone); only fences and walls leave them out.
  4. 1.7.10: a powered closed fence gate (data 8, which 1.8 sends) facing south or north collides across x
     (`getCollisionBoundingBoxFromPool` tests `l != 2 && l != 0` on the whole metadata).
  5. The world border's wall is stone to `World.getCubes` only; every other read (liquid flow, ladders, the
     neighbours a fence or pane joins, `isOpenBlockSpace`) sees the real block. `BlockStates.borderWall` carries it;
     `BukkitPredictionWorld` no longer returns stone from `state`. The old model fails `world-border-fluids` 363 times.
  6. Not physics but the search: it stopped at the first input that landed exactly where nothing held it back, but
     sneaking at an edge, a key the edge holds back lands in the same place with another motion (no keys and a key
     off the edge both stop dead). After a sneak hop from rest at an edge the legit air tick failed by 0.0014
     (`MovementPredictorTest.heldBackAtAnEdgeIsATie`: 67 failures, now 0; found by the 1.9+ harness of #308 on
     1.12.2). Now, where sneaking may hold a move back and an edge is within reach, the other inputs are tried for a
     tie (`MoveReach.edgeMayHold`; a floor of full cubes as far as any input reaches stops early as before).
     New scenario `holes-sneak-flicker` (new keys every tick by holes a block deep).
- `PhysicsOracleTest` and the 1.7 oracle now also compare `inWeb` and `inWater` (the flags the next tick starts from).

### What the server does to the client (`serverEventsFlagNothing`)

`VanillaClientTest` runs the client behind the same server, 1-2 ticks away each way, which now also: refuses moves
(absolute `S08`), knocks it back (`S12`, now and then twice in a row), blows it up (`S27`), lets it hit a player (motion
x 0.6, the sprint stopped, and the server's echo of it), gives and takes Speed, Slowness, Jump Boost and Blindness
(`S20` with the modifiers, `S1D`, `S1E`), starves it to 6 food (`S06`), stalls the connection for 1-3 ticks so that
packets arrive together, and teleports it with relative axes (`S08` with the X, Y, Z flags). `VanillaPlayer` handles each
packet as the decompiled `NetHandlerPlayClient` does, in order, before its next tick. 13 scenarios x 11 sets of events
(each alone, and mixed): 0 PredictionA failures and 0 flags. KillAuraH is left out: the scenarios draw a new camera
direction and new keys on the same tick at random, which by chance looks like a movement fix.

`ITEMS` adds what the client does with its hand and what the server does to it (use, drop, switch, `S2F`, `S30`, `S09`,
`S06`; 17 sets of events in all). Every shot wears the bow, so its `S2F` ends draws that go on under a held key, and
AutoBlockA/B, KillAuraE and BadPacketsG judge these runs too (`docs/checks/autoblock.md`, 2026-12-31).
`noSlowIsFlagged` plays the same client without the slowdown, `clicksDuringAUseAreFlagged` one that clicks on while it
uses an item, and
`ignoredSetbacksFail` one that answers a setback and goes on from its old place ("Round 3c").

`BLIND` takes every block away from the engine for 1-8 ticks now and then, half the times with a setback meanwhile, so that
it has to find the client's state again (2026-12-26, seeds 0-599, 13 scenarios, two sets of events: 9.4 million ticks, 0
failures).

The six deviations found and fixed (a relative `S08`, velocities around a teleport, two Jump Boosts in one round trip,
on-ground and cobweb through a teleport, the box it rebuilds) are in `docs/checks/prediction.md`, "Round 2".

`rareSeedsFlagNothing` keeps every seed of 12-127 that ever failed (`-Doracle.only=rare`), since CI runs the first 12.
`BlockChangesTest` and `ServerEvents17Test` play theirs (`RARE`) after the first 12.
A longer search: `-Doracle.seed=<first> -Doracle.seeds=<last + 1>`, also on `oracle17Test`.

### Blocks changing on the client's time (`BlockChangesTest`)

The vanilla client digs, places (18 blocks: stone, ice, slime, cobweb, slabs, ladders, panes, snow ...) and clicks
doors, gates and trapdoors around itself with vanilla's own `ItemBlock` and `onBlockActivated`, its world changing at once, before the move of the same tick.
The server carries it out, refuses it, breaks a block a few ticks late, or lets another player change blocks nearby; its
`S23`s arrive in order with a transaction each tick. PredictionA reads the server's world through `BlockSync`, marked as
`InboundBridge`, `OutboundBridge` and `WallService` mark it. 0 failures and 0 flags.

`ownBlocksAreTheClients` plays the same runs, and three more with up to a hundred blocks set at once (`mass`: one `S22`,
or whole sections as `S21`) or whole columns lost and sent again around it (`columns`), with PredictionA on
`PlayerBlocks` (`docs/design/player-blocks.md`). Before each of its ticks the client's blocks around it (5 x 6 x 5) are
noted; what the server makes of that tick has to be the same, or have it as one of two states. `shaped` places 74 other
items: every stair, slab, gate, fence and wall, anvils, chests, pistons, redstone, seeds, flint and steel. Seeds
41000-41029: 806 million blocks, 0 wrong; 3.9 million ticks judged, 0 failures.

### Players stuck in blocks (`StuckTest`)

The vanilla client among anvils, chests, snow, slabs, stairs, fences, walls, panes, gates, trapdoors, cauldrons,
hoppers, brewing stands, beds, soul sand, cobwebs and ladders: thrown into them by its own ender pearl or a setback, or
with a block set where it stands, also with jitter, hits, and digs and places the server refuses. PredictionA, Timer and
(in the runs with pearls) PhaseA-PhaseD flag nothing. On other seeds (200-234) 2 of 2,415 runs flag, both PredictionA
with several blocks changing on the player in the same tick.

### The 1.7.10 client behind a server (`ServerEvents17Test`)

The same events for `VanillaPlayer17`: 1.7.10 handles its packets at the start of a tick, and ViaRewind makes the `S08`
absolute and measured from the eye. 0 PredictionA failures and 0 flags on seeds 0-127 but one run (`docs/checks/prediction.md`,
"Round 3").

### Blocks (`BlockOracleTest`, `BlockOracle17Test`)

Every block state a 1.8 server sends (`States18`, 1,363 with a shape or not, checked against the 1.8.8 registry) is
placed in Mojang's world and compared with `BlockShapes.collect`, exactly (no tolerance):

- In 24 random neighbourhoods each, 12 query boxes (the whole neighbourhood, bounds on the 1/16 grid where touching is
  not intersecting, random ones), half with the block's own bounds and half after other code set the shared bounds
  (item bounds, another state elsewhere, its collision): 392,544 queries, 0 differences. Chests and anvils match one
  of their variants every time; no other block collides with shared bounds. Boxes grown by 1E-9 are caught for all
  895 states with a box.
- Every joining block (fences, panes, bars, walls, stairs, chests) next to every state of every block on each side:
  99,072 neighbourhoods; every stair next to stairs and air on all four sides: 668,168. 0 differences.
- Per id: `known`, `isNormalCube`, `Material.blocksMovement`/`isSolid`/water/lava/air, slipperiness, ladders, the
  landing block below air (`BlockFence`, `BlockWall`, `BlockFenceGate`). And every block class that overrides an entity
  hook `moveEntity` calls for a player is listed and explained (only soul sand, cobweb, slime and the liquids move a
  player; the rest are server-only, damage the client's player ignores, or the stairs' model block).
- The same for 1.7.10 over the 1,154 states ViaRewind can send (`LegacyBlocks.map` of every 1.8 state): 332,352
  queries, 60,060 joins, 668,168 stair neighbourhoods, 0 differences after fix 4.

### World border

`world-border` (walls on four sides, shapes along them), `world-border-outside` (starting outside: no wall until the
player is inside the border shrunk by one, `isOutsideBorder` hysteresis) and `world-border-fluids` (water, flowing
water, fences and ladders along the wall): vanilla's `WorldBorder` against `ClientBorder` (fed the `S44` and the
positions, as the connection does) and `PlayerPhysics`, and end to end through PredictionA. 0 mismatches, 0 uncertain;
a model without the wall and one with the wall's stone to every query are caught (`wrongBordersAreCaught`).

## Not covered

- Which chest or anvil the client looked at last (they collide with its bounds, `BlockStates.sharedBounds`): that depends
  on rendering, so the physics alone is not compared there. The block oracle proves the variants are all there are, and
  `StuckTest` has the client look at one of those near it now and then.
- A moving world border (its size lerps on the client's clock): `ClientBorder` keeps it as a range, uncertain cells
  are not judged; the oracle only has still borders.
- Riding (not judged by PredictionA), and boats of 1.7 and 1.9+ clients.

## Real 1.14.4 to 26.4 clients

`ClientOracleTest` holds the engine to the clients themselves on the blocks of a modern server: Mojang's own client jar of
25 releases (every one that changed how a player moves), its `LocalPlayer` ticking without a window.

```
./gradlew :live-test:clientOracleTest -Doracle.java21=<java 21> -Doracle.java25=<java 25> [-Doracle.releases='1\.21\..*']
    [-Doracle.only='pool|lava'] [-Doracle.seeds=6] [-Doracle.first=40] [-Doracle.seed=3] [-Doracle.ticks=600]
    [-Doracle.lateSneaks=true]
```

- `ClientRelease` downloads the jar, the server's libraries and Mojang's names for the release (SHA-256 checked). One JVM
  per release (its registries fill once), Java 21, or 25 from 26.1 on. Nothing of it is committed or shipped.
- `ClientLoader` loads the classes under Mojang's names. The game, its level, its connection and its screen lose their code
  (each method asks `Answers`); the player, the blocks and their shapes are what Mojang shipped.
- `SharedBlocks` holds one world for both: the client's own block states, and the same states as the plugin's block table
  reads them (`ServerBlockReader`), so the table is tested as well.
- `PhysicsRun` compares position, motion, on-ground, pose, eyes in water, the block that holds the player and the fall
  distance after every tick (1E-9). The client's own state is given back to the engine after a difference.
- `Scenes`: every kind of block a player collides with, walks on, sinks into or climbs; pools, flows, bubble columns, lava,
  crawling, pistons, attributes, effects, leather and enchanted boots and leggings, and a server that throws the player or puts blocks into it. An elytra
  with rockets among blocks, water, climbables, lava and under low roofs, a Riptide trident in water and rain, and bursts that add
  to the motion (`Gear`: what the client flies with). Geysers that start and stop, beside each other and under lids, on foot,
  gliding and on every mount (`Geysers` runs Mojang's own ticker for them).
- `ClientOracle.wrongModels`: a model a millionth too fast, with another gravity, a lower step or another sprint
  has to be caught.

- `ReleaseBlocks`: every block state of each release as the plugin's table has it and how it breaks, and what every tool
  digs, against the same of the next release, both ways round. They may differ only where `ReleaseChanges` and
  `ToolBlocks` say so: the plugin judges a player of another release on the server's blocks and tools (`docs/design/multi-server-version.md`, 3.5).
- `Lookalikes` (`-Doracle.only=lookalikes`, two minutes for all releases): the client reads AutoTotemB's and C's look-alike totem,
  CrystalAuraB's crystals and AnchorAuraB's glowstone out of the plugin's packets (`lookalike-items.txt`, which
  `LookalikesTest` holds the plugin to) and has to find nothing a player could tell them from the real ones by, plain or with a kit's name, lore and data.
  `CrystalClicks` uses both kinds of crystals, from either hand, on obsidian and bedrock, `GlowstoneClicks` both kinds of glowstone on every
  side of an anchor and other blocks: the same result and the same count. `Unseen` (the same part): TriggerBotC's invisible player
  is under the crosshair and can be hit as any other, and nothing of it is drawn for the player.

- `ArenaClient`: the recordings of `VanillaRecordingsTest` (`docs/CLIENT-1.9.md`, "Checked against the real clients") made again by
  the release's own client: `ClientOracle` with `-Doracle.only=recordings -Doracle.recording=<the old file>
  -Doracle.made=<the new one>`. Those of 1.16.5 come out byte for byte the same. `-Doracle.only=arenas` plays the same arenas
  with seeds of its own (`-Doracle.first`, `-Doracle.seeds`): a 1.9+ client on a 1.8 server.

It runs once a day (`daily.yml`), every night on four seeds it has not played before; the report is `live-test/build/oracle/client-oracle-report.md`. A tick the engine does not
vouch for (inside a block made of parts, a motion of 1E-7 in a liquid) counts as not judged, at most 5 % of a scene (25 % up to 1.17.1, whose
player keeps a motion in a corner that shows nowhere: `Protocols.cornerKeepsX`).

### The same clients through PredictionA (`JudgeRun`)

The scenes once more, end to end: every packet the client writes goes through `Wire` into a `PlayerContext` with PredictionA
and its relatives, and `JudgedWorld` gives them the client's blocks. The server is up to two ticks away each way. It throws
the player, and on every second seed teleports it and turns its head: absolute and relative, with and without the motion,
handled by the client's own `handleMovePlayer`. As a real one does, it tells the client its own sprint, swim, pose and
sprinting speed back a round trip later (`Echoes`). No rule may fail once, and 75 % of a scene's ticks have to be judged
(40 % before 1.21.2, whose clients do not say when a tick ends; up to 1.17.1, whose corners keep a motion that shows
nowhere, 10 %, and 5 % in a shaft, where the height of the other ticks is judged all the same).
`Flights` lights the rockets of a glide, takes them away and draws and throws the trident; the server refuses one glide in six.
Blocks the server changes are left out (they arrive in the middle of a tick, which the live test plays).
Every third seed of a client before 1.21.2 (all with `-Doracle.lateSneaks=true`) is one whose sneaks the server hears late, as with
ViaVersion on a proxy (`Wire.late`).

On half of the seeds others walk after the player (`Company`): on two thirds of these one or two players, as in a fight,
else two of a player, a mob, a boat and a happy ghast. They push it or stand in its way, and it hits the players with
weapons of four attack speeds. A tick that a boat on its way or a ghast may have touched is not judged; one in which
players or mobs push it, or in which it walks against a boat at rest or on it, is. About 70 % of these ticks are judged, and the share above leaves them out.

2026-12-28, 13 releases, 6 seeds of 600 ticks for each of 40 scenes (1.9 million ticks): 0 failures. Judged: 90 % on 1.20.6 and
1.21.1, 94 % from 1.21.2 on, whose clients say when a tick ends.

The attack button is held now and then (`Digs`): the client digs what it looks at with the damage its own
`BlockState.getDestroyProgress` gives, and FastBreakA hears it. The block is there again at once.

`Cheats`: the same client moved from behind its back has to fail on every release: 2 % faster, up a ladder too, 2 % less gravity, 5 % higher
jumps, a step of a block, shift or a drawn bow without the slowdown, no cobwebs, hovering, jumping in the air, climbing walls,
no knockback, always on the ground, no push of a wind charge; gliding level, 1 % faster, with a rocket it did not light,
without an elytra or after the server ended it; throwing itself on dry land, with a trident just drawn or 10 % too far; a
block broken at 70 % of its damage, or in water as fast as on land; a tenth of a block too far in ticks in which another
player pushes it.

2026-12-29, the 11 scenes of flight (50 seeds) and three with wind charges (14) on 1.21.1, 1.21.4, 1.21.11 and 26.4.1: 0 failures, every cheat
caught.

`RideRun` puts the same client on a boat, a horse, a strider and up to 1.21.4 a pig of the game's own (`Ride`) in every scene
of blocks and water, and VehicleA-C hear what it sends. The server throws the vehicle, puts it back, teleports it (1.21.2+)
and lets the rider's stick make it faster. No rule may fail once, and 70 % of the moves have to be judged. `RideCheats` have to
be caught on every release. `-Doracle.ridesOnly=true` plays only these ([vehicle.md](checks/vehicle.md)).

What differs between the releases is in [CLIENT-1.9.md](CLIENT-1.9.md).
