# WallA, WallB and WallC

A kill aura can attack a player the attacker cannot see, through a wall or from behind cover. A 1.8.9 client cannot:
its mouse-over picks an entity only if the look ray reaches it before any block (T9 in
`docs/reference/client-1.8.9.md`). WallA fails an attack when a wall of full opaque blocks hides the whole target from
every point the attacker's eyes could have been at. **A legitimate failure is a model bug and becomes a regression
test, never a reason to raise a threshold.** Only native 1.8.x clients are checked, and nothing is punished yet (alerts
only).

| Check | Fails when | Judged per | Magnitude |
|---|---|---|---|
| WallA | for every box at which the client may have shown the target, every part of it is hidden behind a layer of full blocks the client had, from every possible eye point | attack | 1 |
| WallB | for every box at which the client may have shown the target, every part of it is hidden behind another player's box (that player's position certain enough on the client) | attack | 1 |
| WallC | WallA passed (or is off), and for every look direction the client may have aimed along and every box of the target, every ray from a possible eye point that reaches the box within reach hits full blocks first; at least one such ray reaches it | attack | 1 |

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
proven by that one plane, nor are rectangles of more than 64 blocks.

Since 2026-10-26 the target box is split into parts (`WallGeometry.prove`): when no single plane covers the whole box,
it is halved along its longest side (at a whole block coordinate where possible) and each half needs a plane of its
own, down to parts of 0.1 and at most 64 tries per box. A ray that reaches the target enters it through some part, and
the line to that point is stopped first, so rubble, staggered walls and corners that a single layer misses are proven.
Real gaps, and single-block diagonal staircases whose corners touch (a ray can pass exactly through the shared edge),
stay unproven. A randomized test (`WallGeometryTest.randomRubbleProofsHoldForSampledLines`, 1,500 rubble layouts,
400 sampled lines each) checks every proof against an exact ray-box test. An attack fails when this holds for every
box at which the client may have shown the target.

Deep planes (2026-10-26): each layer is also tried with the plane inside it, as far in as the target allows (0.001
before the target, 0.001 short of the far face). A line that is inside a solid block at that plane has entered a solid
block before it. This proves the lines that pass a wall's outer corner just outside its near face and enter through the
side, and targets whose grown box reaches into the wall's layer (a player standing against the wall). The owner's test
(Slinky KillAura past the west corner of a 3x3 stone wall, `004_Bravo1-20261026-192805`, wall rebuilt in
`WallGeometryTest.lineOfSightPastAWallCornerIsProvenWithADeepPlane`): 0 of 53 attacks proven before, 53 of 53 after.

Eye points: the last reported position (plus 0.03 if the flying packet omitted it, M2), at both eye heights while
sneaking may have changed (T8). In survival the block trace reaches 4.5, beyond the 3.0 entity reach, so every wall in
front of a reachable target counts. In creative blocks are traced only 5.0 far (T9), so an attack is judged only if the
whole target box lies within 5.0 of the eye.

## Which blocks count

`BukkitBlockView`. A block is a wall only if

- its type is a full cube for the 1.8.9 ray trace in every state: stone, grass, dirt, planks, logs, wool, ores,
  bricks, sandstone, clay, netherrack, ..., and since 2026-10-26 also glass, stained glass, leaves, ice and mob
  spawners (see-through, but their full box stops the vanilla ray like stone). Not counted: panes, fences, doors,
  trapdoors, ladders, blocks with a smaller or state-dependent box (slabs, stairs, soil, soul sand, chests, pistons,
  snow layers, cactus), liquids, slime, beacons and barriers,
- its chunk is loaded on the server (the check never loads chunks),
- the client had it at the attack (`BlockSync`, fed from outbound chunk, block-change, multi-block-change and explosion
  packets and from the client's digging): its chunk was written before the client's last answered transaction at the
  attack, and neither the chunk nor the block was re-sent, changed or dug since then or within the last 3 s, and
- no server block event touched it in the last 3 s (`WallService`: placing, breaking, pistons, explosions, falling
  blocks, growth, fire, decay; cancelled events too, since the client may have shown the change before the server
  undid it).

When in doubt a block is not solid, and the attack passes.

Vanilla 1.8.9 stops the look ray on more than this: on slabs and stairs, and on blocks without collision that the
crosshair can still select, such as tall grass and flowers. A stricter check could count those later; hitting through
a fence, a pane or tall grass is not flagged.

Performance (2026-10-26): every `solid` answer is cached per attack (`BlockCache`, 512 entries), so target candidates,
planes, parts and the confirming look ask the server once per block. `BukkitBlockView` reads the block id with
`World.getBlockTypeIdAt` into a lookup table instead of creating a `Block` per lookup. An open line of sight costs a
handful of tries (the first unprovable part ends the search).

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
- attacks within 3 s of a respawn, join or world change (the client builds a new world; the server's view reads the
  world the player is in now). Since 2026-12-20 a teleport within the world (ender pearl, plugin teleport, setback) and
  a server-set rotation get no grace: before, each gave 3 s without WallA, WallC and the hit gate, which a cheat could
  renew with pearls or provoked setbacks. `BlockSync` already counts every chunk the client has not processed, or got
  less than 3 s ago, as no wall; an attack while a teleport is unanswered was aimed from where the client reported
  itself (it answers the teleport before any later attack; judged from there since the same day), or is left to
  BacktrackE when the answer is held back beyond its window; WallA holds for every
  rotation, and WallC tries the rotation before a teleport answer as HitboxA does,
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
   3 s after building it and after joining, respawning or changing world (and 3 s after a teleport into chunks the
   client did not have).
2. Both players in survival, 2-3 blocks apart on each side of the wall. Vape KillAura through the wall: every attack
   should fail WallA, and the second confirms it.
3. Legit control on the same spot: fight around the wall's edges and over its top, peek and strafe around a corner,
   sneak, place and break blocks of the wall during the fight. None of this may give a WallA failure.
4. Through glass or leaves Vape now fails WallA; through slabs, a fence or tall grass it gives no WallA (by design).
5. Send the alert lines and `/ac info <player>` (WallA judged and failed). For a failure in step 3 or 4, also record
   `/ac trace <player>` and note the wall's coordinates.

## Limitations

- Only one layer on a whole-block plane is proven. A target behind a corner, a wall with gaps or a diagonal wall is
  not flagged, nor is a rectangle of more than 64 blocks.
- Only the 16 block layers nearest the eye on each axis are tried (`WallGeometry.MAX_LAYERS`, WallA and WallC's beam,
  2026-12-20): attacks reach 6 blocks at most, and before that a far position the client claims (up to the world
  border) cost one loop pass per block on the main thread (packet fuzzer, `docs/FUZZ.md`).
- Slabs, stairs, panes, fences and blocks without collision are not counted (see above).
- Known false-positive risks: a block the client never had although the server and every packet say it did (a client
  mod that hides blocks, X-ray resource packs do not change the ray); a plugin that changes blocks without an event and
  without packets the confirm drain can see. None seen yet.
- Blocks changed within the last 3 s, chunks sent within the last 3 s, and attacks within 3 s of a respawn, join or
  world change, are not judged.
- Non-player targets (mobs, NPCs) are not judged.

## Hit gate: hits through walls are refused (2026-12-04)

With `mitigation.validate-hits` on, a hit through a wall never lands. WallA and WallC only alert, a tick or more after
the hit; the gate decides as the server applies the hit.

- On the network thread, `WallChecks.onAttack` remembers every attack of the tick (target, arrival time and WallA's
  query, or "not judgeable") before the hit hold (`HitHoldBridge`) releases it to the server, so the query always
  exists before the server sees the attack.
- On the main thread, `WallService.onHit` (`EntityDamageByEntityEvent`, `LOWEST`, cause `ENTITY_ATTACK`, player on
  player, native 1.8.9 client) asks `WallChecks.refuseHit`. The event carries no attack number, so every attack on
  that target in the last 500 ms is judged with the same `BukkitBlockView`. The hit is cancelled (no damage, no
  knockback, no sprint reset) only if each of them is proven: WallA's walls hide the whole target from every eye point,
  or (WallA passed) every ray along every look the client may have aimed with that reaches the target hits full blocks
  first (WallC). One attack that is open, not judgeable, near a respawn, join or world change (3 s), or no attack at
  all, lets the hit land. The ring holds the last 64 attacks (32 before 2026-12-20); if it overwrote one that arrived
  within the 500 ms, the hit lands too (the server may be applying that one; before, the attacks left could refuse it).
- Unlike WallA/WallC's alerts there is no confirming drain a tick later. What that drain guards against: a plugin that
  sets a block without an event while the block packet is not yet recorded on the network thread. Blocks the server
  sent the client after its last answered transaction never count, nor blocks changed in the last 3 s by an event,
  so the remaining risk is a block a plugin placed without an event in the same server tick as the hit.
- Cost: one WallA proof (and WallC's if WallA does not hold) per attack in the window, only for damaging hits, with
  the per-attack block cache. `/ac info` shows `wall` and `aimed through a wall` next to the reach and hitbox refusals.

Measured: corpus replay with recorded blocks (`TraceBlockView`, cells count as walls 3 s after the trace wrote them):
196 player hits in 3 traces with blocks (`killaura-snap-alfa-01`, `blink-eat-alfa-03`, `blink-slinky-in-alfa-20261118`),
0 refused, 0 WallA/WallC failures; `CorpusTest` asserts 0 for every legit trace with blocks. No trace with blocks has
a fight at a wall yet (needed: legit PvP around walls, corners, slabs and stairs, with `/ac trace`).

# WallC: attack aimed through a solid wall

WallA ignores where the attacker looked: one visible sliver of the target is enough to pass, since some rotation could
have hit it. The owner's trace `004_Bravo1-20261026-194557` (2026-10-26, Slinky KillAura, standing on top of a 3-high stone
wall and hitting a player at its foot on the other side) shows the gap: about 5% of the target's box shows past the
wall's top edge, so WallA proved only 69 of 341 attacks. The aura aims at the body, through the stone.

WallC (`BeamGeometry`, judged in `WallChecks` with WallA's blocks, confirm drain and grace rules) uses the rotations
`AttackGeometry` accepts for reach: yaw of the previous tick, of the attack's tick and of the last tick before a
teleport answer, each with the same three pitches, each through every trig implementation a client may use: the
vanilla table, OptiFine Fast Math (Lunar, Badlion; up to 3.2e-3 rad off the vanilla table) and accurate sine (at most
27 directions). Since 2026-11-19; before, only the vanilla table with a 1e-3 rad tolerance, which Fast Math exceeds
(possible false WallC flags for Fast Math players). For each direction `d` and each target box:

- The eye box is WallA's (omitted-position slack, both eye heights while sneaking may have changed), grown by
  `1e-6 rad × the farthest eye-to-target distance + 1e-3` (float rounding between accurate sine implementations; an
  angle moves a point on the ray by at most the angle times its distance).
- If no ray along `d` from that box enters the target within reach (3, or 6 in creative, + 0.005), the direction is
  not a hit and is skipped. If no direction is a hit, the attack is not judged (ReachA/HitboxA judge it).
- Otherwise every ray that reaches the target must hit full blocks first. On an axis plane between the eye box and a
  part of the target, a ray that reaches the part crosses the plane inside both the eye box moved along `d` and the
  part moved back along `d`; the bounding rectangle of their intersection must lie in solid blocks of the layer, at its
  near face or deep inside it (as in WallA). The target is split into parts the same way.

An attack fails WallC only if WallA did not fail it, so one attack never counts twice. Aiming past the edge of a wall,
over its top or around a corner at a visible part passes: those rays reach the target through air.

Known false-positive risks (none seen): the same as WallA's, plus a client that aims along a rotation it never sends
(a client that sends a fake rotation for every flying packet is a cheat by itself). Rotation changes within one tick are
covered: the client picks its target with the rotation of the tick's start (`getMouseOver(1.0F)`), which is one of the
candidates.

## Settings

| Setting | WallC |
|---|---|
| threshold | 2.5 |
| decay (per pass) | 0.05 |
| margin | not used |

## Measured (2026-10-26)

Traces carry no blocks; corpus replay skips WallC as it does WallA. The owner's trace above, replayed with the wall and
floor he described (stone x -26..-24 at z = -1 and x = -25 at z 0, y 60..62; floor y 55..59): 341 attacks, WallA 69
failed, WallC 272 judged / 272 failed, so every attack is caught by one of them. Unit tests (`BeamGeometryTest`,
`WallChecksTest`): aiming down through the wall's top and up through a ceiling fails, aiming past the edge passes, a
removed block opens the proof, and a soundness test on 3000 random rubble walls checks every proof against about a
million sampled rays.

## Live test

1. Stand on top of a 3-high stone wall with a player at its foot on the other side; KillAura. Then the other way: the
   attacker at the foot, the target on top. Every attack should fail WallA or WallC.
2. Legit control: hit the same player over the wall's top edge and around its corner where you can see them. No WallC.
3. Send the alert lines and `/ac info <player>` (WallC judged and failed); for a legit failure also `/ac trace` and the
   wall's coordinates.

# WallB: attack through another player

`core/.../check/wall/EntityWallChecks`. 1.8.9's `getMouseOver` collects every entity near the look ray and picks the
one whose box (grown by the 0.1 border) the ray enters first (`d3 < d2`). A player standing in front of the target
takes every ray that would reach it, so a vanilla client hits the one in front. A kill aura sends the attack for the
target it chose. WallB uses the same part-by-part proof as WallA, with another player's box as the cover:

- Cover: for every other player the client certainly has, the box all its candidate positions share
  (`TrackedPlayer` branches grown by the border, shrunk by each branch's radius and 0.005).
- A part counts as hidden if, on some axis, a plane inside the cover lies between all eye points and the part, at least
  0.001 before the part, and every line from the eye box to the part crosses that plane inside the cover. The ray then
  enters the cover strictly before the target (on equal distances the client's list order decides, so ties never fail).
- Judged on the network thread at the attack, from packets only: traces replay it (`CorpusTest`, `TraceReport`).
- Standing still (2026-10-26): a 1.8.9 client leaves its position out while it moved less than 0.03, so the eye gets
  0.03 of slack, and an attacker pressed against the player in front then "may be inside" it and is skipped. If the
  attack fails with the exact last position, it is held until the client sends a position again (at least every 20
  ticks); when that position is bit-identical to the last one, the player stood still and the attack is judged with
  the exact eye (`stillHeld` counter). Any other position: judged with the slack as before. Risk: a player who moved
  away and back to exactly the same coordinates (only possible pinned in a corner by both walls) and whose client lists
  the target before the player it stands in.

Not judged / not counted (each one a false-positive risk that is ruled out instead):

| Case | Why | How |
|---|---|---|
| Attacker's eye inside any player's possible box | vanilla sets `d2 = 0` for a box around the eye; the next box the ray meets can win, order-dependent | attack skipped (`eyeInside` counter) |
| Non-player entity near the eye (mob, armor stand, boat, minecart, item frame, falling block) | same `d2 = 0` rule; packets carry no such boxes | server scans 3x4x3 around each player who attacked in the last 5 s every tick; attack skipped unless a clear scan is under 150 ms old |
| Cover dead or dying | the client shrinks a dying player to 0.2 and removes it after 20 ticks; the server keeps it until respawn | `PlayerDeathEvent` (LOWEST, before the client hears of it), scan of `isDead`/health, 3 s after |
| Cover in spectator mode | the client does not ray-trace spectators | `PlayerGameModeChangeEvent` (LOWEST) and scan, 3 s after |
| Cover sleeping | 0.2 box | bed events and scan, 3 s after |
| Cover spawn not certainly processed, destroy written, tracking degraded, possibly riding | the client may not have it, or shows it elsewhere | from the packet model |
| Cover moving | interpolation, packets the client may or may not have applied | only the box shared by every candidate counts |
| Attacker in spectator mode, camera on another entity, attack the geometry could not evaluate | as WallA | skipped |

Other known risks: an invisible player still blocks in vanilla, so hitting through an invisible player is a correct
WallB failure, but a player who cannot see the cover may feel it is unfair (it is not a false positive: the vanilla
client cannot send that attack). Hitboxes cheats on the cover do not matter (the cover only gets bigger). Replays count
every player as cover, since traces carry no deaths, game modes or mobs.

## Settings

| Setting | WallB |
|---|---|
| threshold | 2.5 |
| decay (per pass) | 0.05 |
| margin | not used |

## Measured (2026-10-26)

Corpus replay: 0 WallB failures in every trace. Judged: 247 attacks in `killaura-vape-2targets-angle90-360` (two
targets, never one behind the other), 10 in `fakelag-drip-static200`, 1 in `legit-player-lag-340ms`; 12 attacks were
skipped with the eye inside a player box. No trace yet has a cheat attacking through a player, and no legit trace has
3+ players fighting close together. Needed: see the trace checklist in the PR.

`wallb-killaura-through-player` (the owner, 2026-10-26, KillAura through a player in front, attacker standing still
against it): before the standing-still rule 7 judged / 7 failed (169 skipped with the eye "inside" the player in
front); after it 166 judged / 166 failed, 165 violations. Live: a dead player and a spectator in front gave no WallB.

## Live test

1. Three players in survival, in a line: attacker, cover 1-2 blocks in front, target 1-2 blocks behind the cover.
   Vape KillAura (single target, priority on the far player): attacks on the far player should fail WallB, the second
   confirms it.
2. Legit control: the same line, the attacker tries to hit the far player around the cover's sides, over its head,
   while the cover strafes and jumps; also kill the cover and hit the target while the cover's body falls. None of this
   may fail WallB.
3. `/ac info <player>`: WallB judged, eye-in-player count and failures.
