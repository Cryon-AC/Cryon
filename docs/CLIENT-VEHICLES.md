# Vehicles a player rides, by server and client version

Read in Mojang's own code: server 1.8.8, client 1.16.5, 1.20.1, 1.21.1, 1.21.4, 1.21.5, 1.21.6, 1.21.8-1.21.11,
26.1, 26.2, 26.3, 26.4 and 26.4.1, and ViaVersion 5.13.1.

## Who moves the vehicle

| Server | Client | Boat | Horse, donkey, mule, pig, strider, camel, happy ghast, nautilus | Minecart |
|---|---|---|---|---|
| 1.8.8 | 1.7, 1.8 | server | server | server |
| 1.8.8 | 1.9+ through ViaVersion | server; the client shows its own | server; the client shows its own | server |
| 1.20.5+ | any | the client that steers it | the client that steers it | server |

On a 1.8.8 server a riding client sends its look and its keys (`C05`, `C0C`), and the server moves the vehicle. A 1.9+
client also sends `MOVE_VEHICLE` and `PADDLE_BOAT`, which ViaVersion drops. So no client can fly a boat or speed a horse
there; what a rider does decide is judged by HorseJumpA, BadPacketsP and BadPacketsR ([horsejump.md](checks/horsejump.md)).

A 1.9+ client does move the boat or mount it steers by itself (`Entity.isLocalInstanceAuthoritative`), and takes the
server's moves of it only as the place later ones start from. So it shows it elsewhere than the server has it. When it
gets off, the vehicle stays where the client had it until the server's next packet with a place for it, and is then on
its way for 3 ticks (1.21.5+) or 10. The 1.8.8 tracker repeats the place of one that stands still every 60 ticks.

On a modern server the client that steers a vehicle runs its physics and sends where it ended. The server checks only the
length of the move and whether it ended in a block. VehicleA-C judge it ([vehicle.md](checks/vehicle.md)).

## One tick of a riding client (`LocalPlayer.tick`, 1.21.1)

1. The vehicle ticks: keys, physics, move. A boat sends `PADDLE_BOAT`.
2. The rider ticks: one flying packet with the look, the keys (1.21.2+: only when they change), then one `MOVE_VEHICLE`
   with the vehicle's place if this client steers it.

So a tick has exactly one flying packet and at most one `MOVE_VEHICLE` after it, and a faster game also sends more
flying packets, which Timer counts.

`ClientboundMoveVehicle` puts the vehicle back: the client moves it there, keeps its motion, and answers at once with
`MOVE_VEHICLE`, before the next flying packet. A client that does not steer at that moment drops it.
`ClientboundSetEntityMotion` replaces the vehicle's motion.

## Boat (`Boat.floatBoat`, `controlBoat`; equal in every release read)

Per tick, before the move: `motion = (x * f, y - 0.04, z * f)`, then a push along the new yaw.

- `f`: 0.9 in air and on water, 0.45 under water, on land the mean slipperiness of the blocks below (0.6 for most,
  0.98 ice, 0.989 blue ice). No drag in the tick it comes from air into water, where its height snaps to the surface.
- Push: 0.04 forward, -0.005 back, 0.035 for both, 0.005 turning on the spot, 0 without a key.
- In water it is lifted; on land nothing lifts it, and it takes no step (step height 0).

## Horse, donkey, mule, pig, strider (`LivingEntity.aiStep`, `travelRidden`, `travel`)

- Start of the tick: up to 1.21.4 the motion times 0.98 (a client did that to every mob; from 1.21.5 on not to one it
  steers), and an axis below 0.003 stops.
- In air: a push of at most a tenth of its speed, the move, then drag 0.91 sideways and `(y - 0.08) * 0.98` down.
- On the ground: a push of at most `speed * 0.216 / slip³`, drag `slip * 0.91`. "On the ground" is what the move before
  found, so the drag of a tick belongs to the ground of the move before it.
- In water drag 0.8 to 0.96 and a push of 0.02; a strider stands on lava as on a block.
- Currents push boats and mounts 0.014 a tick (lava less). Step height 1.
- A ridden horse jump: up by the jump strength, and up to 0.4 forward, on the ground only.
- Speed: the `movement_speed` attribute; a pig times 0.225, a strider times 0.55, each up to 2.15 times that boosted.
  Up to 1.19.3 a strider's push in the air is a tenth of the whole attribute.
- 1.14 to 1.18.1: a corner that stops it on both axes takes its z motion only (`Entity.move`), a boat's too.

## Camel (`Camel`, `CamelHusk`)

A horse with a step height of 1.5 and these differences:

- Speed: the `movement_speed` attribute (0.09), and 0.1 more while its rider sprints and it does not rest from a dash.
- Dash, where a horse jumps: `22.2222 * amount * movement_speed` along its look and `1.4285 * amount * jump_strength` up,
  on top of the motion it has, from the ground only, and 55 ticks from the next.
- While it sits, sits down or stands up it does not move.

## Happy ghast (`HappyGhast`, 1.21.6+)

It flies while it wears a harness and does not stay still for somebody above it (metadata): no gravity, drag 0.91 on every
axis, less in a fluid. Its look is half as steep as its rider's, but the push follows the rider's: forward or half of it
back, sideways, and the jump key 0.5 up, all times `3.9 * flying_speed`, at `flying_speed * 5 / 3`.

## Nautilus (`AbstractNautilus`, 1.21.11+)

- In water: no gravity, drag 0.9, and a push of `0.0325 * movement_speed` along its rider's look, up and down too.
- Out of it: a land mount with 0.02 instead of 0.0325, whose push also goes up and down.
- Dash: `1.2 * amount * movement_speed` along the look in water, 0.5 out of it, 40 ticks from the next, from anywhere.

The keys that move a vehicle are those its rider held at the end of the tick before.

## From 1.21.2 on

- **Teleport** (`ClientboundTeleportEntity`; older clients drop it for a vehicle they steer): it sets place and motion.
  Up to 64 blocks away the vehicle glides there over three ticks while the client steers on; farther it is there at once
  and the client answers with `MOVE_VEHICLE`, as it does to `ClientboundMoveVehicle`.
- **A new ride** no longer ends such a glide: for its first three ticks a boat or mount may still move to where the server
  last had it.
- From 26.3 on `MOVE_VEHICLE` carries where the vehicle glides to, not where it is (`movingTo`).
- Motions arrive in lower precision from 1.21.9 on (`LpVec3`); the decoded value is the client's.

## From 26.2 on

- Attributes `bounciness`, `air_drag_modifier` and `friction_modifier`: they change how a mount falls and
  slides. Beds and shelf mushrooms (26.3) bounce what lands on them, as slime does.
