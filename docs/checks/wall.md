# WallA

A kill aura can attack a player the attacker cannot see, through a wall or from behind cover. A 1.8.9 client cannot:
its mouse-over picks an entity only if the look ray reaches it before any block (T9 in
`docs/reference/client-1.8.9.md`). WallA fails an attack when a wall of full opaque blocks hides the whole target from
every point the attacker's eyes could have been at. **A legitimate failure is a model bug and becomes a regression
test, never a reason to raise a threshold.** Only native 1.8.x clients are checked, and nothing is punished yet (alerts
only).

| Check | Fails when | Judged per | Magnitude |
|---|---|---|---|
| WallA | one layer of full opaque blocks the client had lies across every line of sight from every possible eye point to every box at which the client may have shown the target | attack | 1 |

Every failed attack is reported. The buffer works as for the KillAura checks: a failure adds 2, a judged attack that
passes removes 0.05, and 2.5 is confirmed, so the second failure within 30 judged attacks confirms.

Code: `core/.../check/wall/` (`WallChecks`, `WallGeometry`, `BlockSync`, `BlockView`) and, on the server,
`platform-spigot18/.../WallService` and `BukkitBlockView`.

## Geometry

`WallGeometry`. `getMouseOver` traces blocks first and picks an entity only if the look ray enters its box (grown by
the 0.1 collision border, T2) strictly closer than the first block the ray hits (T9). Take an axis-aligned plane at a
whole block coordinate with every possible eye point on one side and the whole target box on the other. Every straight
line from an eye point to the box crosses the plane inside a rectangle that follows from the two boxes. If every block
of the layer just beyond the plane is solid across that rectangle, every ray that could reach the box enters a solid
block first: no rotation hits the target. One layer is enough. Walls with gaps, corners or diagonal shapes are not
proven (no flag), nor are rectangles of more than 64 blocks. An attack fails when this holds for every box at which the
client may have shown the target.

Eye points: the last reported position (plus 0.03 if the flying packet omitted it, M2), at both eye heights while
sneaking may have changed (T8). In survival the block trace reaches 4.5, beyond the 3.0 entity reach, so every wall in
front of a reachable target counts. In creative blocks are traced only 5.0 far (T9), so an attack is judged only if the
whole target box lies within 5.0 of the eye.

## Which blocks count

`BukkitBlockView`. A block is a wall only if

- its type is an opaque full cube for the 1.8.9 ray trace in every state: stone, grass, dirt, planks, logs, wool, ores,
  bricks, sandstone, clay, netherrack, ... Not counted: blocks a player can see through (glass, stained glass, leaves,
  ice, mob spawners, panes, fences, doors, trapdoors, ladders), blocks with a smaller or state-dependent box (slabs,
  stairs, soil, soul sand, chests, pistons, snow layers, cactus), liquids, slime, beacons and barriers,
- its chunk is loaded on the server (the check never loads chunks),
- the client had it at the attack (`BlockSync`, fed from outbound chunk, block-change, multi-block-change and explosion
  packets and from the client's digging): its chunk was written before the client's last answered transaction at the
  attack, and neither the chunk nor the block was re-sent, changed or dug since then or within the last 3 s, and
- no server block event touched it in the last 3 s (`WallService`: placing, breaking, pistons, explosions, falling
  blocks, growth, fire, decay; cancelled events too, since the client may have shown the change before the server
  undid it).

When in doubt a block is not solid, and the attack passes.

Vanilla 1.8.9 stops the look ray on more than this: on the see-through full cubes above, on slabs and stairs, and on
blocks without collision that the crosshair can still select, such as tall grass and flowers. A stricter check could
count those later. WallA keeps to walls nobody can see through, so hitting through glass or tall grass is not flagged.

## When an attack is judged

Blocks may only be read on the server's main thread. Attacks are captured on the network thread and judged on the main
thread once they are 100 ms old, so block packets of the attack's own tick are known. A wall found then is failed only
on a later server tick, once a mark queued on the network thread behind every packet written so far has run, and only
if the same wall still stands: a plugin can set blocks without an event (minigame walls, arena resets), and their
packets are written at the end of the tick, after the main thread already saw the new blocks.

Not judged:

- attacks while the client may be in spectator mode, now or at its previous flying packet,
- attacks since the previous flying packet while the client's camera may have been on another entity (spectating, or
  an `S43` from a plugin; `CameraWatch`, see the KillAuraA section of `killaura.md`): the client then aims from that
  entity's eyes and sends no flying packets (M1),
- attacks within 3 s of a server teleport, respawn, join or world change (chunks around the new position may still be on
  their way),
- attacks the shared attack geometry could not evaluate: a target that is not a player the client knows, an attacker
  whose position is not known yet, a client far behind, or riding,
- in creative, a target box that is not wholly within 5.0 of the eye,
- attacks beyond 64 waiting for the main thread (a stalled server).

## Settings

| Setting | WallA |
|---|---|
| threshold | 2.5 |
| decay (per pass) | 0.05 |
| margin | not used |

## Measured (2026-10-20)

Traces carry no blocks, so WallA cannot be replayed on them (`TraceReport` leaves it out). It is covered by unit tests
only (`WallGeometryTest`, `WallChecksTest`, `BlockSyncTest`): walls, gaps, corners, sneaking, creative distance, a block
the client may not have had yet, a wall a plugin set just before the check looked, chunk unloads, overflow, a camera on
another entity, and leaving spectator mode. In the Vape v4 wall tests (tests 1 and 2 in `killaura.md`) HitboxA caught
the attacks whose look ray missed the target (32 of 117 and 248 of 472). WallA still needs a live test on the server.

## Live test

1. Build a wall of stone, dirt, planks or wool, at least 2 blocks high and wide enough to cover the other player. Wait
   3 s after building it and after joining, teleporting or respawning.
2. Both players in survival, 2-3 blocks apart on each side of the wall. Vape KillAura through the wall: every attack
   should fail WallA, and the second confirms it.
3. Legit control on the same spot: fight around the wall's edges and over its top, peek and strafe around a corner,
   sneak, place and break blocks of the wall during the fight. None of this may give a WallA failure.
4. Through glass, leaves, slabs, a fence or tall grass, Vape gives no WallA (by design).
5. Send the alert lines and `/ac info <player>` (WallA judged and failed). For a failure in step 3 or 4, also record
   `/ac trace <player>` and note the wall's coordinates.

## Limitations

- Only one layer on a whole-block plane is proven. A target behind a corner, a wall with gaps or a diagonal wall is
  not flagged, nor is a rectangle of more than 64 blocks.
- See-through blocks, slabs, stairs and blocks without collision are not counted (see above).
- Blocks changed within the last 3 s, and attacks within 3 s of a teleport, are not judged.
- Non-player targets (mobs, NPCs) are not judged.
