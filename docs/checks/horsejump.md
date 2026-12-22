# HorseJumpA (and why there is no BoatFly or vehicle speed check)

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
A modern server (1.20.5+) lets the client move the vehicle: see [vehicle.md](vehicle.md).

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

## 1.9+ clients (from 2026-12-22)

Every release up to 1.21.11 charges the jump by the same counter (`LocalPlayer.aiStep`), and ViaVersion passes the jump
on as the same `C0B`. Up to 1.21.1 the client sends a steer packet each riding tick, as 1.8.9 does. 1.21.2+ send
`PLAYER_INPUT` only when a key changes, before that tick's look packet: the check counts the look packets of the ride and
reads the jump key from the keys `ViaInputTap` reported (`PlayerContext.inputKeys`). Without them (ViaVersion on the
proxy) only a power no key can give and two jumps in one tick fail. Flags only (`CheckService.VIA_FLAG_ONLY`).

## Results

- Unit test (`HorseJumpChecksTest`): a vanilla client model over 20 000 random riding ticks, with dismounts, 0 failures;
  a tap at 100, a power of 55 and a jump without release fail. The same for a 1.21.4 client whose keys come from
  `PLAYER_INPUT`.
- Corpus: traces before 2026-11-22 record neither `C0B` nor `C0C`, so the check judges nothing in them yet. Needs a
  legit trace of riding and jumping a horse (short taps and long holds), and one with a horse-jump cheat.

## Known false positives

None in the model. A client mod that changes how the horse jump bar charges would fail. Not yet confirmed on Forge or
Lunar/Badlion clients: a legit trace from each is wanted.
