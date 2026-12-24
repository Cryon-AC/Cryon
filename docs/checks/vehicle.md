# VehicleA-C (BoatFly, vehicle speed, vehicle packets)

Code: `core/.../check/vehicle/VehicleChecks` (`PlayerContext.VehicleListener`, `TickListener`), physics in
`core/.../movement/vehicle/VehiclePhysics`. New checks: alerts and `violations.log` only.

**Not attached yet.** The checks judge a client that moves its own vehicle, which only happens on a modern server
(Paper 1.20.5+, #358). The modern engine will feed them; on a 1.8.8 server the server moves every vehicle and there is
nothing to judge ([CLIENT-VEHICLES.md](../CLIENT-VEHICLES.md)).

| Check | Fails | Targets |
|---|---|---|
| VehicleA | a boat or mount in free air that does not fall as its last move says, or a boat over land that rises | BoatFly, EntityFly, hover, glide |
| VehicleB | a move longer than the last one, the ground and the keys allow; in free air a boat's push must also point along its look | BoatSpeed, EntitySpeed, HorseSpeed |
| VehicleC | two vehicle moves in one tick, a move while the client certainly steers nothing (on foot, in a minecart), or ignoring the server putting the vehicle back | split teleports, packet vehicle fly, NoSetback, mount and dismount abuse |

A vehicle timer runs the whole game faster, so it sends more flying packets, and TimerA reports it
(`VehicleChecksTest.fasterTicksAreTimerA`).

## Model

A move's displacement is the motion it started with, unless a block stopped it, and then the motion on that axis is
gone. So the next move follows from the last one with the formulas in [CLIENT-VEHICLES.md](../CLIENT-VEHICLES.md):

- **Free air** (nothing but air around for two moves, three for a mount): exact in every axis for a boat. A mount's push
  may point anywhere, so it is a circle of a tenth of its speed.
- **Elsewhere**: the longest move the drag and push of the blocks around allow. When the vehicle certainly stood on a
  block (something stopped its fall), the drag is that block's.

Motions the server sends count next to the vehicle's own until a transaction proves the client has them. Corrections are
matched with their answers. The first four moves of a ride and after a teleport are not judged: the client may still glide.

A move the model does not describe exactly is not judged, so it can never be a false flag.

The network thread copies each move into a ring made at the first ride; blocks are read in `drain` on the main thread. No
allocation per move. Each failure adds 2 (VehicleA and B threshold 5, VehicleC 2.5).

## Results

- **Mojang's own vehicles** (`./gradlew :live-test:oracle20Test`, CI's live-test job): the 1.20.1 client's boat, horse,
  pig and strider with a player steering, over stone, grass, ice, blue ice, soul sand, slabs, fences, slime, honey, pools,
  streams, lava, steps and cliffs, with random keys, jumps and boosts, server knockback and corrections, 0-600 ms ping.
  3,715,748 moves judged (76,305 in free air), 0 failures.
- The same with **26.4.1** (`./gradlew :live-test:oracle26Test`, needs a Java 25 toolchain, not in CI), with teleports and
  a glide into each ride: 413,585 moves judged (27,828 in free air), 0 failures; the same 14 cheats reported in 20 worlds.
- The same vehicles with a cheat: hover, glide and climb (boat, horse, pig), speed set to a value or multiplied (boat,
  horse, pig, strider), split moves and ignored corrections: 14 of 14 reported in each of 20 worlds.
- `VehicleChecksTest`: a boat by the client's formulas, and one test for each bypass above.

## Known false positives

None in the model. No trace from a real modern server yet: that comes with the modern engine.
