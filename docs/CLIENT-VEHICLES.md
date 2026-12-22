# Vehicles a player rides, by server and client version

Read in Mojang's own code: server 1.8.8, client 1.16.5, 1.20.1, 1.21.1 and 1.21.4, and ViaVersion 5.13.1. Releases from
1.21.5 on are not read yet.

## Who moves the vehicle

| Server | Client | Boat | Horse, donkey, mule, pig, strider | Minecart |
|---|---|---|---|---|
| 1.8.8 | any (1.9+ through ViaVersion) | server | server | server |
| 1.20.5+ | any | the client that steers it | the client that steers it | server |

On a 1.8.8 server a riding client sends its look and its keys (`C05`, `C0C`), and the server moves the vehicle. A 1.9+
client also sends `MOVE_VEHICLE` and `PADDLE_BOAT`, which ViaVersion drops. So no client can fly a boat or speed a horse
there; what a rider does decide is judged by HorseJumpA, BadPacketsP and BadPacketsR ([horsejump.md](checks/horsejump.md)).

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

## Boat (`Boat.floatBoat`, `controlBoat`; equal in all four releases)

Per tick, before the move: `motion = (x * f, y - 0.04, z * f)`, then a push along the new yaw.

- `f`: 0.9 in air and on water, 0.45 under water, on land the mean slipperiness of the blocks below (0.6 for most,
  0.98 ice, 0.989 blue ice). No drag in the tick it comes from air into water, where its height snaps to the surface.
- Push: 0.04 forward, -0.005 back, 0.035 for both, 0.005 turning on the spot, 0 without a key.
- In water it is lifted; on land nothing lifts it, and it takes no step (step height 0).

## Horse, donkey, mule, pig, strider (`LivingEntity.aiStep`, `travelRidden`, `travel`)

- Start of the tick: the motion times 0.98 (a client does that to every mob), and an axis below 0.003 stops.
- In air: a push of at most a tenth of its speed, the move, then drag 0.91 sideways and `(y - 0.08) * 0.98` down.
- On the ground: a push of at most `speed * 0.216 / slip³`, drag `slip * 0.91`. "On the ground" is what the move before
  found, so the drag of a tick belongs to the ground of the move before it.
- In water drag 0.8 to 0.96 and a push of 0.02; a strider stands on lava as on a block.
- Currents push boats and mounts 0.014 a tick (lava less). Step height 1.
- A ridden horse jump: up by the jump strength, and up to 0.4 forward, on the ground only.
- Speed: the `movement_speed` attribute; a pig times 0.225, a strider times 0.55, each up to 2.15 times that boosted.

## Not modelled

Camel (its dash), happy ghast, nautilus, and vehicles with slow falling or levitation.
