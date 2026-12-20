# Physics oracle

`PlayerPhysics` (the 1.8.9 movement code PredictionA and its relatives run) is checked tick by tick against Mojang's
own 1.8.8 movement code. Before, every test of it was circular: the simulator's and the live test's clients move with
`PlayerPhysics` too, so a wrong friction or block shape was wrong on both sides and passed.

```
./gradlew :live-test:oracleTest [-Dlive.cache=<dir>] [-Doracle.only=water] [-Doracle.seeds=12] [-Doracle.ticks=600]
```

Report: `live-test/build/oracle/physics-oracle-report.md` (also in the CI summary and the `live-test-build<run>`
artifact). CI runs it in the live-test job (`Fysik-orakel`).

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
and stair tops (normal and sneaking), pillars to sneak along, Speed + Jump Boost, Slowness, Speed on packed ice, and
creative flight over blocks. Keys change every 1-10 ticks (forward/back, strafe, jump, sneak, sprint as the client
allows it, item use, yaw drift); outside a radius the player walks back to the middle.

The report counts, per scenario, the ticks that exercised water, lava, a ladder, a web, a wall, a step up, a sneak
edge, a slime bounce, a slippery floor, soul sand and the air, so a scenario that stops reaching its surface shows.

## Results (2026-12-20)

29 scenarios, 12 seeds x 600 ticks in CI (208,800 ticks). Locally 80 seeds x 1,000 ticks (2.32 million ticks):
0 mismatches, 0 uncertain ticks, largest position difference 5.4E-13 (vanilla derives the position from its box,
the model adds the move to the position; never above 1E-12), motion identical in every tick.

One difference found and fixed: `Entity.moveEntity` calls the walking `onEntityCollidedWithBlock` only when
`canTriggerWalking`, which `EntityPlayer` answers with `!capabilities.isFlying`. A flying player that touched slime
was slowed to 0.4x by the model (`FlightPhysicsTest.flyingOverSlimeIsNotSlowedByIt`).

## Not covered

- `EntityPlayerSP.pushOutOfBlocks` (client-only code; the model marks those ticks uncertain, PredictionA does not
  judge them). The scenarios never start inside a full cube.
- Chests and anvils: they collide with the shared bounds of the last one the client ray-traced
  (`BlockStates.sharedBounds`), which depends on rendering; the model tries every variant.
- What the predictor adds around the physics: which keys, sprint and item states it tries, attribute and effect
  timing (S20, S1D), knockback, teleports, the 0.03 position omission. The simulator and the replay tests cover those;
  with the oracle, the simulator's legit client (`MovementSimulation`, also `PlayerPhysics`) is now vanilla's movement
  on these surfaces.
- 1.7.10 clients (`legacy`): a 1.7.10 server jar would need its own mappings.
- Riding, boats and minecarts (not judged by PredictionA).
