# WallA to WallE

A kill aura can attack a player the attacker cannot see, through a wall or from behind cover. A 1.8.9 client cannot:
its mouse-over picks an entity only if the look ray reaches it before any block (T9 in
`docs/reference/client-1.8.9.md`). WallA fails an attack when a wall of full opaque blocks hides the whole target from
every point the attacker's eyes could have been at. **A legitimate failure is a model bug and becomes a regression
test, never a reason to raise a threshold.** Nothing is punished yet (alerts only). 1.9+ clients are judged by the same
proofs with their release's facts ("1.9+ clients" at the end, 2026-12-22); the hit gate is for 1.8.x clients only.

| Check | Fails when | Judged per | Magnitude |
|---|---|---|---|
| WallA | for every box at which the client may have shown the target, every part of it is hidden behind a layer of full blocks the client had, from every possible eye point | attack | 1 |
| WallB | for every box at which the client may have shown the target, every part of it is hidden behind another player's box (that player's position certain enough on the client) | attack | 1 |
| WallC | WallA passed (or is off), and for every look direction the client may have aimed along and every box of the target, every ray from a possible eye point that reaches the box within reach hits full blocks first; at least one such ray reaches it | attack | 1 |
| WallD | WallA and WallC passed (or are off), and WallA's or WallC's proof holds once the blocks that stop the 1.8.9 ray without being full cubes count too: slabs, stairs, fences, panes, walls, gates, doors, trapdoors, signs, plants, cobwebs and more (below) | attack | 1 |
| WallE | WallB passed with another player in between, and for every look direction the client may have aimed along (WallC's) and every box of the target, every ray from a possible eye point that reaches the box within reach enters that player's box first, through its near face; at least one such ray reaches it | attack | 1 |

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
- the client had it at the attack (`BlockSync.held`, fed from outbound chunk, block-change, multi-block-change and
  explosion packets and from the client's digging and clicking): its chunk was written before the client's last answered
  transaction at the attack, and neither the chunk nor the block was re-sent, changed or dug since then or within the
  last 3 s. What the client does to a block without changing it does not count (next section), and
- no server block event touched it in the last 3 s (`WallService`: placing, breaking, pistons, explosions, falling
  blocks, growth, fire, decay; cancelled events too, since the client may have shown the change before the server
  undid it).

When in doubt a block is not solid, and the attack passes.

**Clicks on the wall (2026-12-22).** Until then the client's own clicks and digs counted as changes, so an aura that also
clicked or dug at the wall it hit through made that wall unsure for 3 s again and again, and WallA, WallC and WallD
judged none of its hits (nor did InteractA judge a click through one). They now leave the wall as it is when they cannot
change it on the client:

- a right click with an item that sets no block, on a block that neither opens nor is eaten,
- a dig that has not finished and, with that tool, haste and release, cannot break the block in its first tick
  (`BreakSpeed.mayBreakAtOnce`).

The server answers a click on a block by sending it again. Every state it sent since must be the block it holds, and the
client must have handled the first of them; before that it may still have held something else. `ClickedWallTest`: an aura
through a wall of wool, 5 hits a second for 20 s, a click, a dig or both on the wall every 0.5, 1 or 3 s: at least 95 of
100 hits proven, none before. Live test: `CheatWallAura`.

**A wall that did change settles all the same (2026-12-23).** A block that was built, broken or sent as another one is
unsure for 3 s, and nothing the client does to it meanwhile puts that off. At first every click did, so an aura was never
judged through a wall it had begun to click less than 3 s after it was built: the live test showed it. Now 96 of 100 such
hits are proven, none before (`ClickedWallTest.aWallBuiltJustBeforeIsJudgedOnceItSettled`; what is missing lies in the
first second).

Vanilla 1.8.9 stops the look ray on more than this: on slabs and stairs, and on blocks without collision that the
crosshair can still select, such as tall grass and flowers. WallA and WallC leave those out; WallD counts them (see
"WallD" below).

Performance (2026-10-26): every `solid` answer is cached per attack (`BlockCache`, 512 entries), so target candidates,
planes, parts and the confirming look ask the server once per block. `BukkitBlockView` reads the block id with
`World.getBlockTypeIdAt` into a lookup table instead of creating a `Block` per lookup.

Open line of sight (2026-12-20): before searching, WallA tests the lines from the eye box's centre to the middle and
near the top of each target box, and WallC (and WallD) the look ray from the eye box's centre to where it enters the
target (`WallGeometry.clear`). Every line a proof covers meets a solid block or a shape's box, so a line that meets
none means no proof exists and the search (up to 64 parts) is skipped. Same results (corpus, simulator,
`ShapedGeometryTest` asserts that no proven line is clear). Measured per judged attack (`WallChecks.drain`, JDK 17,
one core): open line of sight 8.9 µs → 0.8 µs for WallA + WallC; with a fence or tall grass in front that the eye
looks over 10.6 µs → 0.7 µs; a solid wall (WallA proven) 0.8 µs → 1.0-1.4 µs (the lines are tested first).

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
the attacks whose look ray missed the target (32 of 117 and 248 of 472). WallA requires more testing.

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

- Attacks whose eye box lies more than 7 blocks (creative's 6.0 entity reach + 1) from any target candidate are not
  judged by WallA, WallC or WallD (2026-12-21, `WallChecks.withinReach`): no hit lands from there (ReachA's attack,
  refused by hit validation), and before that a far position the client claims made the proofs walk every block
  layer up to the target on the main thread (packet fuzzer, `docs/FUZZ.md`).
- Only one layer on a whole-block plane is proven. A target behind a corner, a wall with gaps or a diagonal wall is
  not flagged, nor is a rectangle of more than 64 blocks.
- Only the 17 block layers nearest the eye are tried on each axis (`WallGeometry.MAX_LAYERS` = 16 steps; WallA's
  planes, WallC's beams, WallD's shapes and InteractA through `LineOfSight`, 2026-12-21). Hits and digs land within
  reach, so no proof needs more. Before, an eye far from its target (a position the client claims, or a dig or click
  at block coordinates near the world border) cost one loop pass per block layer in between on the main thread
  (packet fuzzer, #63). #136 also stops WallChecks from judging attacks beyond reach; this bound covers every caller.
- Slabs, stairs, panes, fences and blocks without collision are not counted by WallA and WallC (WallD counts them).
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

# WallD: attack through shaped blocks (2026-12-20)

1.8.9's `getMouseOver` calls `World.rayTraceBlocks(eye, eye + look * 4.5, false, false, true)`, which stops on every
block with `canCollideCheck(state, false)`, in the block's own ray-trace boxes (`Block.collisionRayTrace` with the
bounds `setBlockBoundsBasedOnState` sets; stairs trace six of eight octants). That is far more than the full cubes WallA
and WallC count: a kill aura that hits through a fence, a glass pane, a door, a slab or a cobweb sends attacks the
vanilla client never can. WallD runs WallA's rotation-free proof and WallC's along-the-look proof again with those
shapes counted, only for attacks WallA and WallC passed, so one attack never fails twice.

## Shapes (`RayShapes`)

One table by state (`id << 4 | data`), checked against Mojang's own code (below). The boxes are the part of each
block's ray box that holds in every neighbour state the view cannot read; values vanilla computes in float
(`0.5F - 0.4F`) are moved 1E-6 into the box.

| Blocks | Box |
|---|---|
| cobweb, cactus, soul sand, command block, double plants (sunflower, lilac, tall grass/fern 2-high, rose bush, peony) | full block |
| saplings, tall grass, fern, dead bush, flowers, mushrooms, sugar cane, crops, carrots, potatoes, nether wart, stems | their plant box (stems by growth) |
| slabs (bottom/top), stairs (base half + step quarter by facing and half), farmland, snow layers, cake (by bites), carpet, pressure plates, repeaters, comparators, daylight sensors, lily pad, enchanting table, dragon egg, flower pot, anvil, bed, redstone wire | their 1.8.9 box |
| chests (all three) | 0.0625-0.9375, 0.875 high |
| signs, banners, wall signs, wall banners, ladders, buttons, skulls, vines, nether portal | by facing |
| fences (wood and nether brick), glass panes (plain and stained), iron bars, cobblestone walls | the post, grown towards each neighbour they connect to; an unreadable neighbour: a fence counts it as not connected (its box only grows), a pane or wall falls back to the part every state shares |
| fence gates (closed and open), trapdoors (bottom, top, open by facing), doors (both halves read: facing, open, hinge) | their box |

Left out: torches, levers, cocoa, tripwire, rails (vanilla's trace does not always stop in an ascending rail's box),
pistons and moving blocks, cauldrons, hoppers, brewing stands and end portal frames (they leave their bounds from the
last collision listing behind, so the ray box depends on unrelated code), slime, beacons, barriers, liquids and fire.

A shape counts only under WallA's sync rules (`BlockSync.held`, no server block event within 3 s); a door also
needs its other half settled, and a fence, pane or wall reads its four neighbours under the same rule.

## Geometry

WallA's planes (`WallGeometry.blockingPlane`) and WallC's (`BeamGeometry`) get two additions in shape mode:

- **Entry through the near face.** A cell that is not a full cube covers the lines crossing it only if one box of its
  shape is entered through the box's near face on the plane's axis, within that face (grown by 1E-4): the box's
  rectangle must hold the crossing rectangle grown by `s * slope`, where `s` is how far the near face lies before the
  plane and `slope` the steepest line (`WallGeometry.slope`, or the look direction's own slope for WallC). Vanilla's
  `Vec3.getIntermediateWith*Value` ignores a face when the ray's change along its axis squared is below 1E-7 (3.2E-4
  blocks), so a ray that grazes into a slab or a stair's top may register the block only where it leaves it. Along the
  plane's axis the ray moves at least 1E-3 from the plane to the target, so the near face is never skipped.
- **Planes at the shapes' near faces.** Besides the layer's face and the deep plane, each layer is tried at every near
  face of the shapes in it (`RayShapes.depth`: 0.375 for fence posts, 0.4375 for panes, 0.5 for slabs, 0.8125 for an
  open trapdoor, ...), each at least `DEEP_GAP` (1E-3) before the target. The alert names the plane:
  `x=2 (+) at 0.375`.

## Checked against vanilla (`RayShapeOracleTest`)

`./gradlew :live-test:oracleTest --tests '*RayShapeOracleTest*'` (the physics oracle's setup: Mojang's 1.8.8 server code
in the test JVM, never committed) places every state of ids 1-255 with a shape in 24 random neighbourhoods (air, the
blocks fences, panes and walls connect to, any other block, the same block), disturbs the block's shared bounds as the
client's other code does (collision boxes of this and other states, item bounds), and traces 60 rays per
neighbourhood from 2.7-4.2 blocks away with `World.rayTrace(start, end, false, false, true)`. Every ray that enters a
box of the table through a face vanilla does not skip must be stopped no later than 1E-4 after that entry:
**812 states, 436,960 rays, 0 failures**, latest stop 7.7E-5 after an entry. The comparison can fail: every box grown
by 0.02 is caught for 812 of 812 states.

## Measured (2026-12-20)

- Unit tests (`WallDTest`, `ShapedGeometryTest`, `RayShapesTest`): a fence row, a pane window, a cobweb wall and a
  closed door fail WallD only; tall grass the eye looks over, an open line of sight, a fence row's end the attacker
  aims past, unsynced blocks and a block gone before the confirming drain pass. 1,500 random worlds of shaped rubble:
  every sampled line or ray of a proven attack enters a box through a face vanilla does not skip, at least 1E-4 before
  the target (587 proofs rotation-free, 185 of them on a shape's near face; 1,093 along the look).
- Simulator (`SimScenarios`, world written as trace blocks, target strafing 2.6 blocks away): a 2-high fence wall
  (20 ms) WallD 454, a 2-high glass pane wall (200 ms, jitter 30) 405, a cobweb over upside-down stairs 417; legit
  over a 1-high fence row and tall grass (300 ms, jitter 40) and over slabs and a 1-high pane row (80 ms): 0 flags.
- Traces with blocks: corpus 190 attacks (two traces, 0 WallD failures); all 176 traces in the owner's folders 1,025
  attacks judged, 0 WallD failures. No trace yet has a legit fight across fences, panes, slabs or plants.
- Cheat trace (2026-12-21, corpus `walld-killaura-rose-bush`, 20 ms): KillAura on a player who stands in a rose bush
  (a 2-high double plant, full-block ray box in both halves) in a corner between full blocks, the attacker one block
  lower and about 2 blocks away. The attacker tried by hand first and could not hit (the bush stops the ray). 76
  attacks, 73 fail WallD (confirmed at the second); no other check flags the trace. The 3 that pass are hits vanilla
  can make: the attacker's eye inside the bush (vanilla's trace leaves the bush through its far face, behind the
  target's near face), and twice the target's head above the bush top mid-jump.
- Cost per judged attack (`WallChecks.drain`, JDK 17, one core, with the open-line shortcut above): open line of
  sight 0.9 µs, tall grass and slabs below the eye line 0.8 µs, a 1-high fence the eye looks over 0.7 µs, a proven
  fence wall 4.2 µs (the full search). Block reads: the `BlockCache` answers each cell once per attack; only a door,
  a data-dependent shape (slab, stairs, trapdoor, ...) costs a Bukkit `Block` object, the connecting blocks read four
  neighbour ids.

## Limitations

- One layer per plane, as WallA: a target behind a mix of shaped blocks that only stop every line together (one
  covering the left half of the rectangle, another the right, in different layers) is proven only if the target can
  be split so that each part has one layer.
- A box must hold the whole crossing rectangle of a part on its own; a stair's step and base half, or a fence and the
  block next to it, cover together only through the split.
- Rails, torches, levers, cocoa, tripwire and the blocks with shared bounds are never counted (above).
- The connecting blocks' neighbours, a door's other half and every shape follow WallA's 3 s sync rules.

## Settings

| Setting | WallD |
|---|---|
| threshold | 2.5 |
| decay (per pass) | 0.05 |
| margin | not used |

Flag and log only: in `NO_BAN` and `NO_MITIGATE`; the hit gate does not use WallD.

## Live test

1. Two players in survival, a 2-high fence (or glass pane) wall between them, the target 1-2 blocks behind it.
   KillAura (walls on): every hit fails WallD, the second confirms it. Repeat through a cobweb, a closed door, a closed
   trapdoor wall, slabs stacked as a 2-high wall (bottom and top slabs), and tall grass/sunflowers at eye height.
2. Legit control: fight across a 1-high fence, over slabs and tall grass, through an open fence gate and an open door,
   around a fence row's end, standing on stairs. None of this may fail WallD.
3. `/ac info <player>`: WallD judged and failures.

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

**Lower poses (1.9+, from 2026-12-23).** A client without room to stand crouches or lies by itself, and no packet says
so. If the cover hides the target from the eyes the packets tell and the lowest eye of the release sees past it, the
failure waits (`PoseClicks`, 16 at most) until the main thread has looked at the blocks around the attacker's feet: with
room to stand it counts, on the client's next tick or attack; without, the attack is neither a pass nor a failure.
Players on one level hide each other from every eye, so this matters only when the cover stands higher
(`EntityWallChecksTest.aCoverOnlyALowerPoseSeesUnderIsAProofWithRoomToStand`).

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

# WallE: attack aimed through another player (2026-12-20)

WallB needs the other player to hide the whole target from every eye point. A kill aura in a fight of three or more
often aims at the target's middle while a player stands half in front of it: part of the target shows beside the
cover, so WallB passes, but the look ray itself enters the cover first, and the vanilla mouse-over picks the cover.
WallE judges the look, as WallC does for walls (`PlayerCovers.hiddenAlong`, in `EntityWallChecks` right after WallB):

- Same covers as WallB (the box every candidate position of another player shares, under the same reliability rules)
  and the same skips (the eye possibly inside a player's box, a mob near the eye, spectator, camera elsewhere).
- Looks: WallC's directions (yaw of the previous tick, of the attack's tick and before a teleport answer, each with
  the three pitches, through every trig implementation, Fast Math included). The eye box is WallB's, grown by
  `1e-6 rad × the farthest eye-to-target distance + 1e-3` as WallC's (still inside the 0.005 by which the eye keeps
  clear of every player's box).
- For each direction and target candidate that some ray from the eye box enters within reach, every such ray must cross
  one cover's near face (on an axis the direction moves along) inside that face, grown by 1E-4, at least 0.001 before
  the target, part by part (`WallGeometry.prove`). Only the near face counts: vanilla's
  `AxisAlignedBB.calculateIntercept` skips a face the ray barely moves along (as for WallD's blocks), and along the
  near face's axis the ray moves at least 0.001.
- No direction reaches the target: not judged (HitboxA's attack). WallB failed: not judged (one failure per attack).

| Setting | WallE |
|---|---|
| threshold | 2.5 |
| decay (per pass) | 0.05 |
| margin | not used |

Flag and log only (`NO_BAN`, `NO_MITIGATE`).

## Measured (2026-12-20)

- Unit tests (`EntityWallChecksTest`): the look through the middle of a player half in front of the target fails
  WallE (WallB passes); aiming at the visible part beside it passes; a cover that may have moved is judged by the part
  both positions share; looking away from the target is not judged; WallE and WallB each work with the other off.
- Corpus: `killaura-vape-2targets-angle90-360` (Vape KillAura, two targets) 171 judged, 9 failed (WallE=9 in the
  simulator baseline, nothing else moved); every other trace 0 failures. All 176 traces in the owner's folders: 193
  attacks judged, the same 9 failures, 0 on legit traces. Few legit attacks are judged (a fight with a third player
  close to the line of sight): needs traces of legit fights with 3+ players close together.
- Cost: only for attacks with another player between the eye and the target that WallB did not prove; at most 27
  directions, each a part split as WallB's. WallB and WallE together: 3.3 µs and no allocation per attack past a player
  who stands partly in front of the target (`CoverAllocationTest`; 3.6 µs and 4,160 bytes until 2026-12-22, when the
  splits of each proof got one scratch per check).

## Live test

1. Three players: attacker, a player half in front of the target (one side of the target visible), target 1-2
   blocks behind. KillAura on the far player: the attacks fail WallE (not WallB).
2. Legit control: the same line, hit the target on its visible side while the front player strafes and jumps. No
   WallE.
3. `/ac info <player>`: WallE judged and failures.

# 1.9+ clients (2026-12-22, #261)

WallA to WallE judge every 1.9+ client as version branches of the same proofs, only flags (`CheckService.viaFlagOnly`).
A 1.9+ client picks by the same rule: the block trace first, then the nearest entity before it. What differs, per
release (decompiled clients; `RayShapes.*(..., protocol)`, `AttackResult`, `Protocols`):

| | 1.8 | 1.9-1.12.2 | 1.13-1.13.2 | 1.14+ |
|---|---|---|---|---|
| Border around entity boxes | 0.1 | 0 | 0 | 0 |
| Eye standing / sneaking / swimming | 1.62 / 1.54 | 1.62 / 1.54 | 1.62 / 1.54 / 0.4 | 1.62 / 1.27 / 0.4 |
| Box of a sneaking player | 1.8 | 1.65 | 1.65 | 1.5 |
| Joins of fences, panes, walls | its own | its own | the ones ViaVersion sends | the ones ViaVersion sends |
| Joined outline | one hull | one hull | a cross of its two runs | a cross of its two runs |

- **Joins.** A 1.13+ client keeps the block states it is sent, so its joins are what ViaVersion computed
  (`serverside-blockconnections` with the method `packet`, on by default; `reduce-blockstorage-memory` leaves only
  doors): read at the start (`AntiCheatPlugin.viaLinks`). Without them, and behind a proxy's ViaVersion (settings
  unknown), only what every state has in common counts: the post, a closed door's lower half.
- **Only certain states.** A join counts when the neighbour certainly joins, a corner stair's step when the block
  ahead certainly makes no corner, a gate's upper part when no cobblestone wall is at its ends, a wall's post when
  exactly one side of an axis is joined. A neighbour the client may not have had joins nothing.
- **No shape on 1.9+:** flowers (drawn and traced with an offset per position).
- **Swimming and low ceilings.** A 1.13+ client's eye may be 0.4 high while it sprints in water or lies under a low
  ceiling, and a 1.9-1.12.2 one keeps the sneaking eye there without the shift key. The proofs start from the upright
  eyes; an attack they prove is judged again with the low eye if there is water within a block of the player (only if it
  may sprint), something in the way of a standing one, or a block the client may not have had (`SwimPose`). Asked
  only for attacks that would fail, and again at the confirmation. WallB and WallE run on the network thread without
  the world and keep the low eye for every sprinting 1.13+ client.
- **1.21.11+ with an item in hand.** The look only has to reach the target's box grown by 0.1 (ViaVersion's attack
  range, `docs/CLIENT-1.9.md`, "The 1.21.11+ item pick"), along the yaw of the previous tick too. Another player covers
  with its real box, and only from up to 0.27 before the target's margin on (less along a known look): the nearest hit
  point wins, and the target's lies up to a quarter of the way to its centre before where the look entered the margin.
- **Eye and look.** The exact eye and the tick's own look in a span proven one tick, every eye and look a skipped idle
  tick allows otherwise (`docs/CLIENT-1.9.md`, "Reach, Hitbox, Misplace").

## Checked against vanilla

The outlines were compared with Mojang's own code, never committed: our boxes must lie inside the release's real outline
in every state the client can hold. 1.14.4, 1.16.5 and 1.21.11 (server jars, `VoxelShape` of every state ViaVersion can
send): 49,596 cases each, 0 deviations. 1.9.4, 1.11.2 and 1.12.2 (`getSelectedBoundingBox`/`collisionRayTrace` with
random neighbours): 415,975 cases each, 0 deviations. 1.13.2 is read from the decompiled client only.
`RayShapesVersionTest` keeps the results.

## Measured (`ViaWallFightTest`)

Simulated fights with each release's tick, look and pick code among random blocks of 28 kinds, and beside another
player who sneaks now and then; six network profiles (0-300 ms, jitter to 200 ms), ViaVersion with and without joins.
12 seeds per profile:

| Release | Legit attacks judged | Failures | Through blocks: WallA/C + WallD | Fights caught | Through a player: WallB/E | Fights caught |
|---|---|---|---|---|---|---|
| 1.8.9 | 88,290 | 0 | 456 + 4,326 | 70 of 72 | 3,506 | 71 of 72 |
| 1.9 | 75,103 | 0 | 445 + 2,478 | 66 of 72 | 1,361 | 70 of 72 |
| 1.11.2 | 76,428 | 0 | 593 + 2,787 | 67 of 72 | 1,489 | 71 of 72 |
| 1.12.2 | 77,474 | 0 | 404 + 3,130 | 71 of 72 | 1,631 | 71 of 72 |
| 1.13.2 | 237,317 | 0 | 302 + 1,573 | 65 of 72 | 1,372 | 70 of 72 |
| 1.14.4 | 238,325 | 0 | 566 + 1,334 | 68 of 72 | 1,228 | 70 of 72 |
| 1.16.5 | 240,263 | 0 | 460 + 1,661 | 61 of 72 | 1,279 | 69 of 72 |
| 1.20.1 | 242,782 | 0 | 556 + 2,353 | 69 of 72 | 1,691 | 70 of 72 |
| 1.21.1 | 244,675 | 0 | 422 + 2,005 | 68 of 72 | 1,611 | 72 of 72 |
| 1.21.4 | 264,366 | 0 | 476 + 2,800 | 69 of 72 | 2,488 | 71 of 72 |
| 1.21.11 | 266,409 | 0 | 537 + 2,571 | 71 of 72 | 2,739 | 72 of 72 |

A fight is 75 s with only a few attacks through something. The drain costs the same per attack as for 1.8.9. No real
trace of a 1.9+ client among blocks yet.

## Limitations

- Fewer shapes count than on 1.8.9: joined fences are thinner crosses, and a state that is not certain counts nothing.
- A client of ViaVersion on the proxy gets no joins, no doors that are open or upper halves.
- A 1.14+ player that lies under a low ceiling without sprinting: WallB and WallE judge it with the upright eye.
