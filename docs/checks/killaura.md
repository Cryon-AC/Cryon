# KillAuraA, KillAuraB, KillAuraD, KillAuraH

Kill aura picks targets and attacks them for the player: any player in range or chosen ones, several at once, through
walls, without looking at them. Each check below judges one thing a 1.8.9 client cannot do, from facts in
`docs/reference/client-1.8.9.md` (cited as T1, M3, ...). **A legitimate failure is a model bug and becomes a
regression trace, never a reason to raise a threshold.** Only native 1.8.x clients are checked, attacks while the
client may be in spectator mode are not judged, and nothing is punished yet (alerts only).

| Check | Fails when | Judged per | Magnitude |
|---|---|---|---|
| KillAuraA | an attack sits where a 1.8.9 client never puts one: no arm swing directly before it, after a sprint/sneak change of its own tick, or after its tick's flying packet ("post") | attack | 1 |
| KillAuraB | two different players are attacked in one client tick, and no single legitimate look ray hits both | client tick with attacks | 1 |
| KillAuraD | a stretch of a fight holds rotations that are not whole mouse steps of the player's own sensitivity, while the movement around it is | combat rotation (a failed stretch counts once) | mean offset, in steps |
| KillAuraH | every line of sight from every possible eye point to the target crosses one layer of solid full blocks | attack | 1 |

KillAuraC (aim geometry) is not built: it overlaps HitboxA and does not separate the KillAura traces from the Hitboxes
2x trace. Aim that misses the hitbox is HitboxA's job (`docs/checks/reach-hitbox.md`); on the Vape traces below it is
what catches an aura that does not rotate.

Code: `core/.../check/killaura/` (`KillAuraChecks` for A and B, `RotationCheck` and `MouseStep` for D, `WallChecks`,
`WallGeometry` and `BlockSync` for H) and, for H's main-thread half, `platform-spigot18/.../WallService` and
`BukkitBlockView`.

## KillAuraA: packet order

A 1.8.9 client attacks only from `clickMouse`, which sends the arm swing (`C0A`) and then the attack (`C02`) (T4).
Clicks are handled at the start of a tick (T3); sprint/sneak changes (`C0B`) follow later in the same tick, just before
its flying packet (M3), and every tick ends with exactly one flying packet (M1). Transaction and teleport answers are
sent only from the packet handlers at the start of a frame, before its ticks (P1, P2, M4), so they never fall inside a
tick. `PlayerContext` records for each attack whether a swing came directly before it (no flying packet, `C0B` or other
attack in between), whether a `C0B` came earlier in its tick, and the acknowledged transaction and teleport-answer
counts when it arrived (`PacketOrderFactsTest`). An attack fails if

- no swing came directly before it (no-swing aura, attacks sent from another thread),
- a sprint/sneak change of the same tick came before it (attacks sent from the movement update, sprint resets for
  extra knockback), or
- a transaction or teleport answer arrived between it and the flying packet that ends its tick: it was sent after the
  previous tick's flying packet ("post" aura, attacking in the post-motion event).

The last is not judged in a tick in which the client may have applied a server teleport or respawn
(`PlayerContext.rotationForcedThisTick`), since a freshly spawned player can skip one flying packet. A post attack is
only visible when an answer lands between it and the next flying packet; the plugin sends a transaction at the start
of every server tick and after bursts, so in the simulation 99% are caught.

## KillAuraB: several targets in one tick

`getMouseOver` runs once at the start of every tick and every click of that tick uses its one result (T3), so a vanilla
client attacks at most one entity per tick, however fast it clicks and however low its frame rate. Two different
players attacked between the same two flying packets fail if

- both attacks could be evaluated (target known, attacker state known),
- they arrived in the same frame (same acknowledged transaction and teleport-answer counts), and
- no single legitimate look ray hits both: `AttackResult.rayHitMask` marks which of the 8 rays (2 eye heights, previous
  or current yaw, current or previous pitch) hit each target, and the masks must not intersect.

A tick in which the client may have applied a server teleport or respawn is not judged (it may hold two ticks'
attacks). The ray condition comes from the design (§5.C, "only if both targets cannot be on one ray"), as a margin
while T3 was unverified. A ray that hits both still selects only the nearer one, so it only costs detections: in test
2 below, 82 of 230 two-target ticks passed through it. Its removal is proposed to the lead thread.

## KillAuraD: rotations a mouse cannot make

**Mouse step.** Every frame turns the camera by whole multiples of `0.15 * f1` degrees, with
`f = sensitivity * 0.6 + 0.2` and `f1 = f * f * f * 8` (M5). The rotation between two flying packets is therefore a
whole number of steps (0.0096 degrees at 0% sensitivity, 1.2 at 200%), up to the float rounding of each frame. An aura
that aims by computing the angle to its target sends arbitrary floats. `MouseStep` learns the player's step from pitch
changes outside combat (pitch is clamped to +-90 degrees, so its rounding stays tiny): the largest step that nearly
every one of the last 32 samples is a whole multiple of, refined by least squares, from 24 samples on.

**Calm and combat.** Each tick's rotation is classified once the attacks of the following 20 ticks are known: combat if
an attack lies within 2 ticks, calm if none lies within 20. A rotation is on (whole steps on every usable axis), off,
or ambiguous (a whole number of half or third steps, which a wrong estimate would also produce; never off). An off calm
rotation means the camera is not driven by the mouse alone right now (cinematic camera, OptiFine zoom, a sensitivity
change, or an aura aiming before it attacks): the check disarms until 10 on-rotations were seen again.

**Runs.** Off combat rotations of at least one step are collected into a run; rotations in between (pauses in a fight)
neither join nor end it. A run is judged only after 4 on-rotations in a row followed it, so it is bounded on both sides
by plain mouse movement. It is dropped, not failed, if it has fewer than 6 usable angle changes, glides like a smoothed
camera (consecutive changes keep their direction), or is made of whole steps of another sensitivity (a zoom that
scales the mouse). A run that crosses a server-set rotation (any `S08`, respawn), spectator mode or a change of the
learned step is dropped too. A fight that goes on for 200 ticks (10 s) without plain mouse movement is judged at that
point and a new run starts. A failed run is one failure, however many rotations it holds; passes are the on-rotations
in combat while armed.

Pitch is the main axis. Yaw is used only while its magnitude keeps float rounding below an eighth of a step (yaw is
unbounded; at 3,000,000 degrees one float ulp is 0.25 degrees). Pitch within 15 degrees of +-90 is not used, since a
frame inside the tick may have been clamped.

## KillAuraH: hits through walls

**Geometry** (`WallGeometry`). `getMouseOver` traces blocks first and picks an entity only if the look ray enters its
box (grown by the 0.1 collision border, T2) strictly closer than the first block the ray hits (T9). Take an
axis-aligned plane at a whole block coordinate with every possible eye point on one side and the whole target box on
the other. Every straight line from an eye point to the box crosses the plane inside a rectangle that follows from the
two boxes. If every block of the layer just beyond the plane is solid across that rectangle, every ray that could
reach the box enters a solid block first: no rotation hits the target. One layer is enough. Walls with gaps, corners or
diagonal shapes are not proven (no flag), nor are rectangles of more than 64 blocks. An attack fails when this holds
for every box at which the client may have shown the target.

Eye points: the last reported position (plus 0.03 if the flying packet omitted it, M2), at both eye heights while
sneaking may have changed (T8). In survival the block trace reaches 4.5, beyond the 3.0 entity reach, so every wall in
front of a reachable target counts. In creative blocks are traced only 5.0 far (T9), so an attack is judged only if
the whole target box lies within 5.0 of the eye.

**Which blocks count** (`BukkitBlockView`). A block is a wall only if

- its type is a full cube for the 1.8.9 ray trace in every state (stone, dirt, planks, logs, leaves, wool, glass, ores,
  ...; not slabs, stairs, fences, panes, soul sand, chests, pistons, snow layers, slime, beacons or barriers),
- its chunk is loaded on the server (the check never loads chunks),
- the client had it at the attack (`BlockSync`, fed from outbound chunk, block-change, multi-block-change and explosion
  packets and from the client's digging): its chunk was written before the client's last answered transaction at the
  attack, and neither the chunk nor the block was re-sent, changed or dug since then or within the last 3 s, and
- no server block event touched it in the last 3 s (`WallService`: placing, breaking, pistons, explosions, falling
  blocks, growth, fire, decay; cancelled events too, since the client may have shown the change before the server
  undid it).

When in doubt a block is not solid, and the attack passes. Attacks are captured on the network thread and judged on the
main thread once they are 100 ms old, so block packets of the attack's own tick are known. A wall found then is failed
only on a later server tick, once a mark queued on the network thread behind every packet written so far has run, and
only if the same wall still stands: a plugin can set blocks without an event (minigame walls, arena resets), and their
packets are written at the end of the tick, after the main thread already saw the new blocks. Attacks within 3 s of a
server teleport, respawn, join or world change are not judged (chunks around the new position may still be on their
way).

## Alerts, buffer and confirmation

As for the other checks: every failed event is reported (staff alert with `anticheat.alerts`, a line in
`violations.log`), and a per-player buffer decides whether it is **confirmed**. A failure adds
`1 + min(1, magnitude / 0.25)`, a pass removes `decay`, and a failure that leaves the buffer at or above `threshold` is
confirmed. A, B and H fail with magnitude 1 (weight 2), so a second failure within 30 passes of the first is
confirmed. D's weight grows with how far off the run's rotations were. `/ac info <player>` shows judged events,
failures, confirmed violations, buffers and the learned mouse step.

| Setting | KillAuraA | KillAuraB | KillAuraD | KillAuraH |
|---|---|---|---|---|
| threshold | 2.5 | 2.5 | 2.5 | 2.5 |
| decay (per pass) | 0.05 | 0.05 | 0.05 | 0.05 |
| margin | not used | not used | 0.0 (fraction of a step a rotation may be off) | not used |

## Measured (2026-10-20)

**Real traces** (PaperSpigot 1.8.8 test server, Vape v4, default settings). `failed / confirmed`; in brackets the
events judged (attacks, ticks with attacks, combat rotations). KillAuraH needs the world's blocks, which traces do not
carry, so it is not measured on real traces. HitboxA (geometry) is listed because it is what catches these Vape
settings. "Step not learned": too little calm mouse movement in the trace for KillAuraD to learn the mouse step
(fewer than 24 calm pitch changes; these recordings start in the fight).

| Trace | Attacks | KillAuraA | KillAuraB | KillAuraD | HitboxA | First confirmed attack |
|---|---|---|---|---|---|---|
| legit PvP, player A | 393 | 0 / 0 (393) | 0 / 0 (393) | 0 / 0 (745) | 0 / 0 | none |
| legit PvP, player B | 192 | 0 / 0 (192) | 0 / 0 (190) | 0 / 0 (489) | 0 / 0 | none |
| legit ~200 ms (Clumsy), 25 min | 447 | 0 / 0 (447) | 0 / 0 (443) | 0 / 0 (11) | 0 / 0 | none |
| legit 341 ms (lag test, not in the corpus yet) | 230 | 0 / 0 (230) | 0 / 0 (229) | 0 / 0 (128) | 0 / 0 | none |
| legit 18 ms (not in the corpus yet) | 256 | 0 / 0 (256) | 0 / 0 (256) | step not learned | 0 / 0 | none |
| 4 reach traces (Vape, Drip) | 682 | 0 / 0 | 0 / 0 | 0 / 0 (666) | see reach-hitbox.md | |
| KillAura 360 degrees, range 4.2 | 708 | 0 / 0 (708) | 0 / 0 (708) | step not learned | 513 / 512 | 2 |
| Hitboxes 2x | 335 | 0 / 0 (335) | 0 / 0 (335) | step not learned | 247 / 246 | 2 |
| test 1: KillAura through a wall | 117 | 0 / 0 (117) | 0 / 0 (117) | step not learned | 32 / 31 | 33 |
| test 2: 2 targets behind a wall, angle 90 then 360 | 472 | 0 / 0 (476) | 148 / 147 (246) | step not learned | 248 / 246 | 2 |
| test 3: 2 targets | 144 | 0 / 0 (144) | 24 / 23 (120) | step not learned | 94 / 93 | 2 |
| test 4: low angle (90 down to ~20 degrees), ~180 ms | 425 | 0 / 0 (425) | 0 / 0 (425) | 0 / 0 (472) | 245 / 244 | 10 |
| test 5: as test 4, 16 ms | 227 | 0 / 0 (227) | 0 / 0 (226) | 0 / 0 (129) | 118 / 116 | 3 |

Vape v4 as configured here sends attacks in vanilla order (swing first, inside the tick) and sends no aim rotation of
its own: the rotations judged in tests 4 and 5 are the player's mouse (all whole steps). So A and D see nothing in
these traces; B catches the two-target ticks, and HitboxA the attacks whose look ray misses the target.

**How small an aura angle is caught** (tests 4 and 5, 652 attacks, by the horizontal angle between the sent look and
the target's centre). The hitbox is 0.8 wide with the collision border, so the look ray misses it horizontally beyond
about 7.6 degrees at 3 blocks and 11 degrees at 2 blocks (median distance 2.89). Vape does not correct the pitch
either, so some attacks inside that width still miss above or below the box.

| Horizontal angle off | Attacks | Caught by HitboxA | Of those, missed only in height |
|---|---|---|---|
| 15 degrees or more | 18 | 18 (100%) | 0 |
| 12-15 degrees | 126 | 100 (79%) | 0 |
| 9-12 degrees | 175 | 66 (38%) | 31 |
| under 9 degrees | 333 | 179 (54%) | 179 |

In the last part of both traces (the owner at his lowest setting, 20-25 degrees) the attacks were at most 5.6-11 degrees
off and 31-72% were still caught. An aura that only attacks targets whose hitbox is under the crosshair is
geometrically a legit hit; it can only be caught by its rotations (D, if it rotates) or by its clicking (not built).

**Simulation** (`KillAuraChecksTest`, a 1.8.9 client written from the reference: frames, ticks, mouse counts, smoothed
camera, packet handling at frame start; server-side wire log only). Legit: 21 profiles, 10 seeds each, 8 simulated
hours with 250 ms ping and 80 ms jitter, 20-400 fps with stutters, 16 cps at 20 fps, cinematic camera all the time or
during fights, OptiFine zoom (smoothing and mouse-scaling), sensitivity changes, sensitivity 0% and 200%, server
teleports, respawn, yaw near 3,000,000, no sprint, fights of 30-60 s. **0 failures** in 144,350 judged attacks
(KillAuraA), 132,567 ticks with attacks (KillAuraB) and 271,571 combat rotations (KillAuraD). A 20-seed run of the same
profiles gave 0 too.

Auras, 10 seeds x 2 min each; seconds from the start of the first fight, worst seed:

| Aura | Check | Failed / judged | First alert | First confirmed |
|---|---|---|---|---|
| no swing | KillAuraA | 5,560 / 5,560 attacks | 0.6 s | 0.8 s |
| post (attacks after the flying packet) | KillAuraA | 5,731 / 5,780 attacks | 0.2 s | 0.7 s |
| sprint reset before every attack | KillAuraA | 5,780 / 5,780 attacks | 0.2 s | 0.6 s |
| two targets per tick (front and back) | KillAuraB | 5,374 / 5,374 ticks | 0.2 s | 0.6 s |
| two targets in one line in front | KillAuraB | 0 (one ray hits both, see above) | | |
| visible rotations onto the target | KillAuraD | 168 runs, holding 11,898 of 12,250 combat rotations | 6.9 s | 14.6 s |
| silent rotations (flying packet only) | KillAuraD | 168 runs, holding 12,018 of 12,251 | 6.9 s | 14.6 s |
| rotations rounded to the mouse step ("GCD fix") | KillAuraD | 0 (by construction) | | |

In fights of 30-60 s (10 seeds x 5 min) the rotating auras fail KillAuraD 298 times each, about once per 200 ticks of
fighting.

**KillAuraH** is covered by unit tests only (`WallGeometryTest`, `WallChecksTest`, `BlockSyncTest`): walls, gaps,
corners, sneaking, creative distance, a block the client may not have had yet, a wall a plugin set just before the
check looked, chunk unloads, overflow. It still needs a live test on the server.

## Limitations

- An aura that turns smoothly towards its target looks like a smoothed camera and is dropped by KillAuraD; one that
  rounds its turns to the player's mouse step passes it by construction. Neither is caught by any check here unless it
  also misses the hitbox, reaches too far or hits several targets per tick.
- An aura that does not rotate and only attacks targets under the crosshair is a legit hit geometrically. A click
  pattern check would be needed.
- KillAuraD needs about 24 calm pitch changes (a few seconds of looking around outside fights) before it judges
  anything, and re-learns after a sensitivity change. It judges a fight when plain mouse movement follows it, so its
  first alert comes at the end of a fight (up to 15 s to confirmed in the simulation).
- KillAuraA catches a post aura only when a transaction answer lands between the attack and the next flying packet.
  Auras that keep vanilla packet order (swing, attack, inside the tick) pass A by design.
- KillAuraB needs both attacks in one tick; a switch aura that alternates targets between ticks passes it. The ray
  condition lets a two-target tick pass when one ray could hit both (see above).
- KillAuraH is conservative: only full cubes, only one-layer walls on a block plane, nothing within 3 s of a block
  change or teleport, creative only within 5.0. It has not been run on the live server yet, and real traces cannot
  test it offline.
- KillAuraB and KillAuraH skip attacks while the attacker or the target may be riding, like the reach checks;
  KillAuraA and KillAuraD still judge riding players, and no riding trace exists yet. Clients joining through
  ViaVersion (not protocol 47) are not checked.

## Ideas from other anticheats

Studied for ideas only, no code copied. NoCheatPlus (GPLv3): `NoSwing`, the multi-target `Angle` heuristic, `Visible`
(hits through blocks by ray tracing the server's world; we prove a wall instead and track what the client had). Hawk
(GPLv3): `FightMulti` (several entities in one tick), `FightSynchronized` (attacks timed with movement packets) and
occlusion checks. GrimAC (GPLv3): packet-order checks
(`PacketOrder`, `Post`), `MultiInteract` (several entities in one tick) and the aim processor's sensitivity estimate
from the greatest common divisor of rotation changes, which KillAuraD replaces with a fit of the vanilla step formula
over calm pitch changes only.
