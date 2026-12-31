# HorseJumpA (and why a 1.8.8 server needs no BoatFly check)

Code: `core/.../check/horsejump/HorseJumpChecks` (`PlayerContext.VehicleListener`, `TickListener`). New check: alerts
and `violations.log` only, nothing is punished (ban-vl 0).

| Check | Fails | Targets |
|---|---|---|
| HorseJumpA | a horse jump (`C0B RIDING_JUMP`) whose power is not the one the jump key charged, a power no held key can give, or a jump sent in a tick where the key was not released | HorseJump / "max horse jump" modules that always send full power, and packet-made riding jumps |

## Why not BoatFly, BoatSpeed or HorseSpeed

In 1.8.9 a riding client never sends a position. Each riding tick it sends `C05` (look) and `C0C` (strafe, forward,
jump, sneak) and the server moves the boat, horse, pig or minecart itself (`NetHandlerPlayServer.processInput` only
stores the input; `EntityBoat`/`EntityHorse.moveEntityWithHeading` run on the server). A 1.8.9 BoatFly or vehicle speed
cheat therefore cannot move the vehicle on a 1.8.8 server; it only moves the client's own copy, which the server's
`S18`/`S15` packets correct. The input values themselves are clamped by the client
(`MovementInput`: -1..1, times 0.98) and the server multiplies them into its own vehicle physics, so an over-large value
only matters for a horse, and the horse's speed comes from its attribute, not the input. There is nothing to judge.
A modern server (1.20.5+) lets the client move the vehicle: VehicleA-C, [vehicle.md](vehicle.md).

The one thing the riding client decides itself is the horse jump power.

## Model

The 1.8.9 client (`EntityPlayerSP.onLivingUpdate`, on a saddled horse), once per tick, with `flag` the jump key of the
previous tick:

```
if (counter < 0) { counter++; if (counter == 0) power = 0; }
if (flag && !jump) { counter = -10; send C0B RIDING_JUMP (int) (power * 100); }
else if (!flag && jump) { counter = 0; power = 0; }
else if (flag) { counter++; power = counter < 10 ? counter * 0.1F : 0.8F + 2.0F / (counter - 9) * 0.1F; }
```

The packet order in a riding tick is `C0B` (from `onLivingUpdate`), then `C05` and `C0C` (from `onUpdate` after it),
and `C0C` carries this tick's jump key. So the server replays the counter exactly from the `C0C` stream:

- The only powers a counter gives are 0, 10, 20 ... 100 (1-10 ticks held) and 90, 86, 85, 84 ... 80 (power falls back
  toward 0.8 when held longer). Anything else fails at once.
- A jump in a tick where the previous `C0C` did not hold the key, or where the key is still held, fails.
- Once a press was seen in the same ride, the expected power is exact; a one-tick tap that jumps at 100 fails.

A ride is a run of ticks with `C0C`; a tick-ending flying packet without one makes the key history unknown again, so a
mount while holding the key is only judged on the release itself. TCP keeps the order, so lag, jitter and loss change
nothing. Each failure adds 2 to a buffer with threshold 2.5 (decay 0.25 per legit jump): the second failure is
confirmed. O(1) per packet, no allocation unless it reports.

A key held from before the mount can give a negative power (a jump, a dismount and a new mount within ten ticks); the
server takes it as 0, so it is not a failure by itself.

## 1.9+ clients (from 2026-12-22)

The counter, the power and the packet order are the same in every release up to 1.21.11 (1.9+ clients also move the
horse themselves, but ViaVersion does not pass that on to a 1.8 server). Every riding tick sends a rotation, so none is
skipped; the translator's idle filler between them is not taken for a tick.

- Up to 1.21.1 the `C0C` comes every riding tick with that tick's keys, as in 1.8.9: judged the same way.
- From 1.21.2 the client sends its keys only when one changes. ViaVersion keeps the last ones and writes a `C0C` after
  each rotation, starting from "no key" when the player mounts or the passengers are sent again. So the keys count
  from the first `C0C` of the ride with one down, and are forgotten when the jump key goes up without a jump packet.

## On a modern server

There the client moves its mount itself, so the power it sends is how high the mount jumps: VehicleA lets a jump go as
high as its power says, and HorseJumpA judges the power.

- A 1.21.2+ client tells its keys when they change (`PLAYER_INPUT`) and the end of every tick, so each tick is known with
  its keys (`HorseJumpChecks.modernTick`). ViaVersion's `C0C` for a server before 1.21.2 is not read then.
- An older client on a server before 1.21.2 sends its keys in every tick of a ride, as in 1.8.9. On a newer server they come
  through ViaBackwards at no known tick: not judged (`ModernGates`).
- What it rides comes with `serverVehicle`. A camel and a nautilus rest after a dash, and the client does not count the key
  meanwhile: only that the key was held before the jump and let go with it, not how long.
- A new mount, a teleport or a respawn makes the count unknown until the next press.

## Results

- Unit test (`HorseJumpChecksTest`): a vanilla client model over 20 000 random riding ticks, with dismounts, 0 failures;
  a tap at 100, a power of 55 and a jump without release fail.
- 1.9+ (`ViaHorseJumpTest`): ten releases, ViaVersion's key copy, passengers sent again, mounts with the key held: 0
  failures in 40 000 riding and walking ticks per run; full power from any press is confirmed on each.
- **Mojang's own clients** (`clientOracleTest`, `RideRun`): real key presses on horses, camels and nautiluses from 1.20.6 to
  26.4.1, 0 failures; `RideCheats.FULL_JUMP`, a full jump at a tap, is caught.
- `ModernHorseJumpTest`: 36 riders with 40,000 ticks each on three releases, up to nine ticks away, from one mount to another: 0
  failures.
- Corpus: traces before 2026-11-22 record neither `C0B` nor `C0C`, so the check judges nothing in them yet. Needs a
  legit trace of riding and jumping a horse (short taps and long holds), and one with a horse-jump cheat.

## Known false positives

None in the model. A client mod that changes how the horse jump bar charges would fail. Not yet confirmed on Forge or
Lunar/Badlion clients: a legit trace from each is wanted.
