# VehicleA-C (BoatFly, vehicle speed, vehicle packets)

Code: `core/.../check/vehicle/VehicleChecks` (packets), `VehicleJudge` (main thread), `FreeJudge` (happy ghasts, and
nautiluses in water), physics in `core/.../movement/vehicle/VehiclePhysics` and `FreePhysics`; the plugin's `Vehicles`
tells what is ridden. New checks: alerts and `violations.log` only.

Modern servers only (Paper 1.20.5+): there the client that steers a boat, horse, donkey, mule, pig, strider, camel,
happy ghast or nautilus moves it itself. A 1.8.8 server moves every vehicle, and there is nothing to judge ([CLIENT-VEHICLES.md](../CLIENT-VEHICLES.md)).

| Check | Fails | Targets |
|---|---|---|
| VehicleA | a boat or mount in free air or beside a wall that does not fall as its last move says; a boat that rises over land or faster than water lifts it; a mount that goes up without a block to step onto, or more than its jump | BoatFly, EntityFly, hover, glide, spider, high jump |
| VehicleB | a move longer than the last one, the ground and the keys allow; in free air a boat's push must also point along its look; a happy ghast, or a nautilus in water, that is not where its keys and its rider's look take it | BoatSpeed, EntitySpeed, HorseSpeed |
| VehicleC | two vehicle moves in one tick, a move while the client certainly steers nothing (on foot, in a minecart), or ignoring the server putting the vehicle back | split teleports, packet vehicle fly, NoSetback, mount and dismount abuse |

A vehicle timer runs the whole game faster, so it sends more flying packets, and TimerA reports it
(`VehicleChecksTest.fasterTicksAreTimerA`).

## Model

A move's displacement is the motion it started with, unless a block stopped it, and then the motion on that axis is
gone. So the next move follows from the last one with the formulas in [CLIENT-VEHICLES.md](../CLIENT-VEHICLES.md):

- **Free air** (nothing but air around for two moves, three for a mount): exact in every axis for a boat. A mount's push
  may point anywhere, so it is a circle of a tenth of its speed.
- **Beside a wall, with nothing under or above it**: the fall is exact there too.
- **Elsewhere**: the longest move the drag and push of the blocks around allow. When the vehicle certainly stood on a
  block (something stopped its fall), the drag is that block's (up to 1.14.4 that of the block a whole one below a mount's feet). A lily pad is no ground to a
  boat.
- **Up**: a boat goes up in water only, once to the surface when it comes from the air, then a little a tick. A mount goes
  up a step (its `step_height`), if there is a block for it (since 1.21 also to the height of a block's underside beside its way,
  with nothing under it, once until it stands: `Entity.collectCandidateStepUpHeights`), or a jump: `START_RIDING_JUMP` before the move gives its power,
  so its height is known (`jump_strength`, Jump Boost), and it counts once. A camel's and a nautilus' dash do the same,
  and the next one only counts when they have rested.
- **Over a geyser** (26.2+): what the last move left it, and 0.2 more while it was slower than the geyser pushes. With two
  geysers at once, or one that may just have begun, the move after is not judged.
- **A happy ghast, and a nautilus in water**: the keys (`PLAYER_INPUT`) and the look give the whole move, exact on every
  axis. Blocks are only read when it is somewhere else: they may have stopped it, or a current or another drag moved it.

Motions the server sends count next to the vehicle's own until a transaction proves the client has them. Corrections are
matched with their answers, which may still come after the server took the player off. The first four moves of a ride and after a teleport are not judged: the client may still glide.

What is ridden comes from the server's packets, each with the transaction before and after it: who sits first, the saddle
(up to 1.21.4 metadata, from 1.21.5 on equipment), the size, the attributes and the effects of the mount, and for how
many of the client's ticks its rider's stick makes a pig or strider faster. A strider is slow outside lava (`Strider.tick`).

A move the model does not describe is not judged: near blocks that `BlockSpace` calls odd, or another entity that may push it.

The network thread copies each move into a ring made at the first ride; the client's blocks are read in `drain` on the
main thread. No allocation per move. Each failure adds 2 (VehicleA and B threshold 5, VehicleC 2.5).

## Results

- **Mojang's own clients** (`./gradlew :live-test:clientOracleTest`, every day): a boat, a horse, a strider, a camel, a happy
  ghast, a nautilus and up to 1.21.4 a pig under the real `LocalPlayer` of every release from 1.14.4 to 26.4.1, steered over the scenes of
  [PHYSICS-ORACLE.md](../PHYSICS-ORACLE.md), thrown, put back and teleported by a server up to two ticks away.
  On 2026-12-31 no rule failed once in the 1,484,620 moves judged on 1.21.11 and 26.4.1, nor in short rides on the other
  releases.
- The same with a cheat (`RideCheats`): hover, sink slowly, fly up, climb walls, a boat 2 % faster, a mount 5 % faster, a jump
  5 % higher, a full jump at a tap (HorseJumpA, [horsejump.md](horsejump.md)), dashes without a rest, ignored corrections. Each has to be caught on every release.
- `VehicleChecksTest`, `MountsTest`, `ModernVehicleTest` (the bridge's packets).
