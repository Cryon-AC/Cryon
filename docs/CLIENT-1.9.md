# Clients 1.9 and newer (ViaVersion)

The server is 1.8.8. Newer clients join through ViaVersion, which translates their packets to 1.8 ones. Their own
behaviour (hitbox, eye, aim, ticks) is still that of their release, so every check that judges them models that
release. This file lists the facts per release that the checks use, where each one was read, and what ViaVersion
changes on the way. Code: `core/.../version/Protocols.java` (one method per fact), `AttackGeometry.setVersion`.

## Sources

- **Vanilla clients, decompiled** (Mojang's own jars, `piston-data.mojang.com`, Vineflower): 1.9.4, 1.10.2, 1.11,
  1.11.2, 1.12, 1.12.1, 1.12.2, 1.13.2, 1.14.4, 1.15.2, 1.16.5, 1.17.1, 1.18.2, 1.19.4, 1.20.4, 1.21.1, 1.21.4, 1.21.8,
  1.21.9, 1.21.10, 1.21.11, 26.1. Classes were found by their constants (the move threshold in `LocalPlayer`, the
  sine scale in `Mth`, NBT keys in `Entity`), so obfuscated names did not matter. 26.1 ships unobfuscated.
- **Paper 1.21.4** (`fill.papermc.io`, Mojang names): `Player`, `Entity`, `LivingEntity`, `ProjectileUtil`, `Mth`.
- **ViaVersion** source (GPL-3.0): what reaches a 1.8 server (below).
- **GrimAC** (GPL-3.0): its list of per-version eye heights and the 0.03/0.0002 movement threshold, checked against
  the clients above; for Velocity/Timer its version branches in the movement engine (motion cutoff, axis order, sneak
  edges, NegativeTimer resetting on skipped ticks). Facts only, no code copied (`CREDITS.md`).

## Facts per release

| Fact | Releases | Value | Where |
|---|---|---|---|
| Pick border | ≤1.8 / 1.9+ | 0.1 / 0 | 1.8 `getCollisionBorderSize`; 1.9+ `Entity.getPickRadius()` returns 0, `ProjectileUtil.getEntityHitResult` inflates by it |
| Standing eye | all | `(double) 1.62F` | `Player.STANDING_DIMENSIONS.withEyeHeight(1.62F)` |
| Sneaking eye | ≤1.13.2 / 1.14+ | `1.62F - 0.08F` / `1.27F` | 1.14+ crouching pose, `withEyeHeight(1.27F)` |
| Crouching while flying | 1.14+ | standing pose | `updatePlayerPose`: `isShiftKeyDown() && !abilities.flying` |
| Swimming eye | 1.13+ | `0.4F` | swimming pose; swimming needs sprinting in water |
| Pick yaw | ≤1.10 / 1.11+ | head yaw (previous tick) / current | 1.9-1.10 `EntityLivingBase.getLook(1.0F)` uses `rotationYawHead` (MC-67665); 1.11+ `LocalPlayer` overrides it (`getViewYRot`: current yaw unless riding) |
| Look formula | ≤1.12.2 / 1.13+ | `getVectorForRotation` / `calculateViewVector` | 1.13+: `(sin(-yaw) cos(pitch), -sin(pitch), cos(-yaw) cos(pitch))`, no half turn |
| Sine table index | ≤1.21.10 / 1.21.11+ | `(int)(a * 10430.378F)` / `(long)(a * 10430.378350470453)` | `Mth.sin(float)` became `Mth.sin(double)` in 1.21.11 |
| Move threshold | ≤1.18.1 / 1.18.2+ | 0.03 / 0.0002 | `sendPosition`: `> 9.0E-4` (squared) became `> Mth.square(2.0E-4)` |
| Pick timing | all checked | start of the tick, partial tick 1.0 | `Minecraft.tick`: `gameRenderer.pick(1.0F)`, then keybinds (attacks), then the level tick (movement packet) |
| Entity reach | all | 3.0 survival | 1.21.4 `GameRenderer.pick`: hit closer than `entityInteractionRange()` (3.0) |
| Motion cutoff | ≤1.8 / 1.9+ | 0.005 / 0.003 per axis | `LivingEntity.aiStep`: `Math.abs(x) < 0.003` (Grim `getMovementThreshold`) |
| Horizontal cutoff | 1.21.5+ | by length: x and z zeroed together when `x² + z² < 9.0E-6` | 1.21.5 `aiStep` `horizontalDistanceSqr` (Grim) |
| Collision axis order | ≤1.13.2 / 1.14+ | y, x, z / y, then the larger of x and z first | 1.14 `Entity.collideBoundingBox` (Grim) |
| Sneak edge rule | ≤1.16.1 / 1.16.2+ | on the ground / also in the air above ground (`isAboveGround`, MC-2404) | 1.16.2 `maybeBackOffFromEdge` (Grim) |
| Status-only flying | 1.9-1.21.1 | only when onGround changes (1.21.2+: also horizontal collision) | `sendPosition` |
| Block reach | all | 4.5 survival, 5.0 creative, to the hit point | ≤1.20.4 the pick ray's length; 1.20.5+ `blockInteractionRange()`, a hit farther than it is a miss |
| Eye inside the clicked block | ≤1.12.2 / 1.13.2 / 1.14+ | exit face / no hit / hit at the eye, opposite face | 1.14 `VoxelShape.clip`: `start + 0.001 · ray`, `Direction.getNearest(-ray)`, `inside` set |
| Fire under the crosshair | ≤1.15.2 / 1.16+ | not picked / picked (1/16 high floor) | 1.16 `BaseFireBlock` shape `box(0, 0, 0, 16, 1, 16)` |

Facts that cannot happen on a 1.8.8 server and are not modelled: elytra (no item), riptide (no trident), crawling in
a one-block gap (the 1.8 server sets a 1.8-high player back out of blocks).

## What ViaVersion does on a 1.8 server

- **1.9-1.21.1 skip idle ticks**: a tick without movement or rotation sends nothing. ViaVersion fills it with a
  status-only flying packet from a 50 ms task when it runs on a proxy (or with `nms-player-ticking: false`); on a
  Bukkit server with the default it ticks the player directly, which no packet shows. So for these releases the eye is
  never taken as exact (always within the move threshold), an attack may have been aimed with the previous tick's
  whole rotation (a tick with no flying packet after it), and the entity model follows the ticks they may have run
  without a packet (`SkippedTicks`, `IdleSkips`, `docs/checks/reach-hitbox.md`), so every attack is judged. A vanilla
  client skips a tick only while it moves less than the threshold, and sends a position at least every 20 ticks.
- **1.21.2+ end every tick** with `CLIENT_TICK_END` (`Minecraft.tick`, after the level tick). ViaVersion 5.13.0
  (2026-12-11, #5108, `MovementTracker.endClientTick`) turns it into a status-only flying packet when the tick sent no
  movement (`Protocol1_21To1_21_2`, servers ≤1.8; its idle task skips 1.21.2+ from then on). One flying packet per
  tick, as 1.8: no gate, exact eye, Timer. Before 5.13 these clients skip idle ticks like 1.9-1.21.1. The plugin
  detects the method at startup (log line `Client versions: this server's ViaVersion ...`) and reports it per session
  (`ConnectionEvents.clientTickEnd`, trace record 68); a proxy's ViaVersion is never assumed to do it. A teleport
  answer counts as the movement of its tick (`markMovementReceived`): after a teleport to the last sent position the
  tick has no flying packet of its own. From 5.13.1 (#5178) a dead player's flying packets stop after 20 ticks.
- **1.21+ use-item rotation**: 1.21's `USE_ITEM` carries the rotation and 1.20.5 has none, so with
  `fix-1_21-placement-rotation` (default on, `BlockItemPacketRewriter1_21`) ViaVersion writes a position-and-look packet
  before every one: its stored last position and onGround, the use's rotation. It marks the tick's movement, so it is
  one flying packet more in a tick that moves, and the only one in a tick that does not. The bridge holds a 1.21+ C06
  at the last position until the next packet; followed by a C08 with face 255 it is reported as
  `clientUseRotation` (trace record 69), not as a tick. The use comes from the tick's key handling, after its attacks
  and before its own movement packet, with the tick's rotation: pending attacks are judged with it there. Equal to the
  rotation last sent, the tick may have moved nothing (a turn sends a packet of its own): the entities may then have
  taken a tick there, and both are kept (`EntityTracker.optionalTick`), and TimerB gets a tick back. After a respawn
  ViaVersion's stored position is 0, 0, 0 until the client's next position; a use in that window passes as a normal
  flying packet; a respawn opens the loading screen (`startWaitingForNewLevel`), which blocks item use until then.
- **1.17-1.20.6 use-item position**: `MultiPlayerGameMode.useItem` sends a position-and-look packet (current position,
  rotation, onGround) before every `USE_ITEM`, for each hand it tries (decompiled 1.17.1 and 1.20.4; 1.16.5 sends
  none). It does not update `LocalPlayer`'s last sent position or rotation, so it is never the tick's movement, and it
  lies within the move threshold of the last sent position with the last sent onGround. ViaVersion passes it as a
  `C06` and turns the use into a `C08` with face 255, but cancels the main hand's use while it fakes sword blocking
  with a shield (`shield-blocking`): a sword click then sends `C06`, `C06`, `C08` (off hand), or a lone `C06` while the
  client has no shield in its off hand yet. Before 2026-12-22 these were flying packets, an extra tick each (TimerA/C,
  Velocity's knockback tick, the entity model, AutoClicker's spans). `version.UseRotations` holds such a `C06` (up to
  two, for ViaVersion's 1.21+ ones too) until the next packet: a `C08` with face 255 makes them use rotations
  (`clientUseRotation`), anything else passes them on, as use rotations if they repeat the rotation last sent (a tick's
  own position-and-look packet has turned), otherwise as flying packets (it may be the 20-tick position refresh with a
  turn). A 1.17-1.20.6 use rotation never gives a tick back (`useTicks`, entity optional tick: 1.21+ only).
- Attack speed is set to 20 for the own player (no cooldown), swing packets lose their hand and a 1.9+ client swings
  after the attack, `ACCEPT_TELEPORTATION` is dropped (the C06 answer passes), 1.17+ ping/pong become transactions.
  The clicks and the attack order are used by KillAura and AutoClicker (below); teleports follow in a later phase.
- Other players' sneaking: a 1.14+ client takes another player's pose from the server (`RemotePlayer` does not compute
  it), and ViaVersion adds the crouching pose to the `S1C` that sets the sneak flag (`recalculatePlayerPose`), so the
  box is 0.6 by 1.5 (`Player.POSES`) from the moment that packet is processed (`refreshDimensions`). Modelled from
  2026-12-20: the flag byte of every tracked player is recorded (`serverEntityFlags`, trace record 67) and a 1.14+
  viewer's target is 1.5 high once a later transaction is answered; while a change waits for it, 1.8 (the larger box).

## Timer and Velocity (from 2026-12-21)

TimerA/B/C and VelocityA-C, E-J judge 1.9+ clients in the same engine as 1.8.9, with the release's facts above
(`Protocols.motionCutoff`, `horizontalCutoffByLength`, `collisionAxesByMagnitude`, `sneakEdgeInAir`). Clients that skip
idle ticks (1.9-1.21.1, 1.21.2+ before ViaVersion 5.13) are judged on what a skipped tick can and cannot hide
(`core/.../version/TickGaps.java`, per check):

- A status-only flying packet with unchanged onGround is the translator's idle filler (or the 20-tick refresh with no
  move); it is not a tick for TimerA/C or Velocity (`PlayerContext.tickStatusOnly`).
- Two packets are proven adjacent ticks when the fall between them is too large to hide a skipped tick: in the air
  gravity alone adds 0.08 x 0.98 per tick, so after the first air tick a skipped tick would have moved more than the
  move threshold. `adjacent()` needs nothing but the fall (world-free); `adjacentInOpenAir()` also uses the rise and
  the horizontal speed where the open-air test has cleared the walls.
- TimerB judges a skipping client only over proven-adjacent ticks and resets its balance otherwise (Grim's
  NegativeTimer resets on point-three ticks).
- Velocity: the knockback tick allows one move threshold more per axis when the tick before is not proven adjacent;
  an axis whose knockback can be fully explained by idle drift (below two thresholds after drag) is not judged. The
  ticks after (C, H, J) are judged only over proven-adjacent ticks. VelocityG ignores hits merged with an unproven
  gap. VelocityD runs inside PredictionA for 1.9+ too (from #212, below).
- Only flags: `punish()` skips Timer and Velocity for 1.9+ (no setback, no tick dropping, no ban) until a live test.

Measured: `ViaTraceTest` replays the only real 1.9+ trace (Foxtrotplayer, 1.12.2, 2,821 ticks, all of them skipping)
with 0 Timer and 0 Velocity failures (1,438 Velocity judgements); as a 1.8 client it gave TimerB 139, VelocityH 2,
VelocityJ 1, which is why the branch is needed. Synthetic: `TimerSkippedTicksTest` (1.12.2 at 60 fps, 20-300 ms ping,
with and without ViaVersion's filler, 3 seeds x 300 s: 0 failures; timer 1.05 caught by A/C; 0.6 while falling by B)
and `VelocityChecksTest.modernClientsAreJudgedOnTheirOwnRules` (1.12.2, 1.18.2, 1.21.5, 4 networks, 10 seeds: 0 legit
failures; anti-knockback 0/0 confirmed by A and B, 50 % and 80 % by B, vertical 50 % by A). Without the version branch
a legit 1.12.2 client failed VelocityB/C/J 10 times in one seed.

ViaVersion on the proxy: the server sees protocol 47 and learns the version from the proxy (`docs/checks/client.md`).
From then on the same Reach/Hitbox rules apply (`LateViaCombat`); the proxy's idle task fills skipped ticks less
evenly than the server's tick, so 1.9-1.21.1 stay behind the gate there too.

## PredictionA and VelocityD (from 2026-12-21, #212)

PredictionA (and VelocityD, which runs inside it) predicts 1.9+ clients with their release's movement code: version
branches in `PlayerPhysics` (the release from `BlockStates.protocol()`, set by the `ModernBlocks` view), the same
search and follow in `MovementPredictor`. The facts, per release (`Protocols`; from Grim's version branches, GPL-3.0,
see CREDITS.md, checked against the decompiled clients where they were at hand):

| Fact | Up to 1.8.9 | 1.9+ |
|---|---|---|
| Motion cutoff | 0.005 per axis | 0.003 per axis; 1.21.5+ x and z together when `x^2 + z^2 < 9.0E-6` |
| Input rotation | `yaw * (float) PI / 180` | `yaw * 0.017453292F` (`Mth.DEG_TO_RAD`) |
| Input vector | floats (`moveFlying`) | 1.9-1.13.2 the same floats; 1.14+ doubles (`getInputVector`: normalised past length 1, by a float length before 1.17); 1.21.5+ keys normalised first, x0.98, item x0.2, sneak x0.3, then scaled for square movement |
| Sneak slowdown | the shift key this tick | 1.14+: the crouching pose of the end of the last tick |
| Ground acceleration | `0.16277136F / (f * 0.91F)^3` | 1.13 `0.16277137F`; 1.14+ `0.21600002F / f^3` |
| Air speed | 0.02, +0.006 after a sprinting tick | the same up to 1.18.1; 1.18.2 `0.02F + 0.006F`; 1.19.4+ `0.025999999F` while sprinting now |
| Jump | `0.42F` (+ `0.1F` per Jump Boost level, in double) | 1.14+ in float; 1.20.5+ none below `1.0E-5F`; 1.21.2+ `max(power, motionY)`; sprint push `x0.2F`, 1.20.5+ `x0.2` (double) |
| Sneak edge | box 1.0 down, on the ground | 1.11+ 0.6 down; 1.16.2+ also in the air within 0.6 minus the fall distance of ground; 1.20.5+ only the space under the feet |
| Collision | y, x, z | 1.14+ y first, then z before x if `abs(x) < abs(z)`; `abs(d) < 1.0E-7` is 0 once a box is in the list; a move of `lengthSqr <= 1.0E-7` is not applied (1.21.2+ unless it lost less than that) |
| Step | lift, across, down by the lift | 1.14-1.20.6: three tries (up and across, up from the box grown along the move then across), down by the requested y; 1.21+: each height of the boxes met (`collectCandidateStepUpHeights`), lowest first |
| Clip | exact compare | 1.18.2+ an axis is clipped only if it lost `1.0E-5F` (`Mth.equal`) |
| Friction block | `floor(y) - 1` | 1.15+ `floor(y - 0.5000001)`; 1.20+ the supporting block (a box over cells of different friction is not judged) |
| Sine table | vanilla, OptiFine | the same; 1.21.11+ vanilla is `Mth.sin(double)` (`DoubleIndexMath`) |

World states the branches do not model (`ModernBlocks` maps their blocks to unknown, `PlayerPhysics` marks the move
uncertain, `PredictionWorld.pushFree` covers entity pushing) make the tick uncertain: it is not judged and the
prediction follows the client. An item may be in use the server does not see (the off hand, the shield ViaVersion
shows for a sword): both are tried.

Skipped idle ticks (1.9-1.21.1, and 1.21.2+ before ViaVersion 5.13): a tick without a packet moved less than the move
threshold from the last sent position, kept the rotation and the on-ground. The translator's idle fillers are dropped
as ticks (`tickStatusOnly`); the most ticks that can have run before a packet (`Tick.ghosts`) are the fillers since the
last tick plus `PlayerContext.skippedBeforeTick()` (at most 20, the position refresh). A tick no input explains from
the last state is tried again from the end of every idle run (one input held for 1 to `ghosts` ticks, the last tick's
or this tick's sneak, sprint and item, no jump), each tick within the threshold with the last sent on-ground; a run
stops at a fixed point. A tick the search explained directly is followed loosely when one idle tick could have run
before it (held at an edge, or at rest), since its motion may be another. A velocity is never put into an idle run: a
knockback moves the client past the threshold in the tick it takes it, so a refused knockback after an idle span is
still a miss.

Only PredictionA and VelocityD judge 1.9+: the rest of `PredictionChecks` (JumpA, SprintA/B/C, NoSlowB, InventoryWalkC,
KillAuraH, GroundSpoofA/B with the NoFall debt, CriticalsE, FastLadderA, WTapC) reads 1.8.9 rules the branches do not
have. Only flags: `punish()` skips the Prediction family for 1.9+ (no setback target is held, no ban).

Measured: `ModernMovementTest` moves a client of 13 releases (1.9 to 1.21.11; 1.21.2+ with and without the tick end)
by its own release's code over blocks the branches model, sending packets as 1.9+ does
(idle ticks send nothing; the timing bound one higher now and then), 8 seeds x 2,500 ticks each: 0 PredictionA and 0
VelocityD failures, 43-66 % of the ticks strict. Refused knockback (all, or 40 % of it horizontally), 1 % ground speed
and sprint air acceleration without sprinting are each caught on 1.12.2, 1.14, 1.18.2, 1.21 and 1.21.5 (100+ failures
per 4 seeds). `ViaTraceTest.viaTraceMovesAsItsRelease` replays the real 1.12.2 trace; it has no blocks recorded (the
floor is inferred) and is a cheat that sends its own sprint packets around hits, so its failures are no legit
measure. No legit 1.9+ trace with blocks exists yet: until one has been replayed with 0 failures, PredictionA and
VelocityD only flag 1.9+.

## KillAura and AutoClicker (from 2026-12-21)

Facts (decompiled clients, ViaVersion source, cheat sources):

- A 1.9+ click on an entity sends the attack, then the swing (`Minecraft.startAttack`: `gameMode.attack`, then
  `player.swing`); 1.8.9's `clickMouse` sends the swing first. A miss sends the swing alone. ViaVersion passes the swing
  without its hand (an off-hand swing arrives as a `C0A` too) and cancels off-hand interacts.
- 1.21.11+ spectators attack (spectate) without a swing (Grim `PacketOrderB`).
- A successful item use (snowball, egg, pearl, rod) swings right after its `C08` with face 255: not a click.
- With attack speed 20 a module timed by the cooldown attacks every tick (20/s): Wurst TriggerBot's speed "auto",
  Meteor KillAura's default delay. Wurst's `AttackSwing` default sends no swing packet; Argon's TriggerBot clicks a
  sword every 540-550 ms.
- The real 1.12.2 trace (a reach cheat) sends attack, swing, swing for every attack (0 attacks without one); 2,532 of
  its 2,821 spans and 515 of 527 attack ticks are proven one tick.

Checks (version branches in `KillAuraChecks.modernTick`, `TriggerCheck.version`, `AutoClickerChecks`; only flags, also
with ViaVersion on the proxy through `LateViaCombat`):

- **KillAuraA**: the swing must come directly after the attack; a transaction answer or ViaVersion's idle packet may
  come between, any other packet breaks the pair (`PlayerContext.swingFollows`). 1.21.11+ spectators are exempt.
- **KillAuraB**: two players in one tick, judged only where the span is proven one tick (`skippedBeforeTick() == 0`)
  and no idle packet of the translator lies in or right before it (it comes on its own 50 ms clock, so the attacks on
  either side of it may lie in several ticks).
- **KillAuraI** (triggerbot): the mouse-over with the release's pick (no border, its look formula and pick yaw, standing,
  sneaking and swimming eyes, the eye grown by the move threshold), judged only on proven one-tick spans.
- **AutoClicker**: the clicks of a span that may hold skipped ticks are spread over them for the rates (A, C). An
  interval is known when as many flying packets lie between the two clicks as the most ticks they may span (the
  spans' own bounds, capped for all of them together by the time since the anchors before the first click's span:
  one skipped tick shadows the next second of spans, but they hold it once). Otherwise it lies between the two.
  Such an interval breaks B's pairs and I's run, and leaves an H block unjudged unless both its bounds take it in.
  D and G take it at its shortest, with the window's budget: the time since the anchors before the window's first
  click bounds the ticks all its intervals together may lack, since the intervals between two clicks add up to the
  ticks between the first and the last. D counts that many of its 1-tick intervals as longer; G takes the largest
  variance the budget allows (all of it on the longest, at none or all of it, the variance being convex in it) and the
  least whole-tick minimum; a window that is neither steady nor unsteady whatever they were leaves G's run as it is.
  E (no outlier allowed) and J are not judged while their window holds one. Leaving such intervals out instead biased
  H: dropped intervals are the long ones, and a 1.12.2 hand reached the same longest gap three blocks in a row. An idle
  packet is no tick: its clicks go with the next flying packet's span, which may then hold a skipped tick.
- The aim sub-checks of KillAuraChecks (D, F, G, H, M, N), E, J, K and L wait for the 1.9+ aim (next phase).

KillAuraA is Grim's `PacketOrderB` rule for 1.9+ (an attack whose next packet, answers aside, is not its swing), here
behind ViaVersion on a 1.8 server. Grim has no autoclicker or triggerbot check to compare with.

Measured:

- Real 1.12.2 trace (`ViaTraceTest`): 0 attacks without a swing, KillAuraA/B/I 0 failures. Its two swings per attack
  double its click rate: AutoClickerA 18 failures (a cheat trace; no vanilla client swings twice).
- `ModernAuraTest` (18 cases: order, idle packets, spectators, item-use swings, one-tick proof, skipped spans,
  a bounded clicker on a 1.12.2 client standing still a tick every 10 s fails AutoClickerH, a clicker in every tick
  over 0-80 ms of jitter fails AutoClickerD).
- `ViaTriggerTest`: every `TriggerTest` case (legit hands pass, triggerbots fail) as a 1.12.2 and a 1.21.1 client.
- `ViaKillAuraSimulationTest`, legit: the 23 `KillAuraChecksTest` profiles (ping, jitter, fps, stutters, cinematic,
  zoom, sensitivity, teleports, respawn, long fights) as 1.12.2 and 1.21.1, 3 seeds each: 0 failures of KillAuraA/B and
  AutoClickerA-J; over 20 seeds 0 failures of KillAuraA/B and AutoClickerA-H, J (920 runs). The simulated hand
  (random click times) fails KillAuraI and AutoClickerI about as often as it does as a 1.8.9 client (3 of 460 runs
  each).
- Clickers (same simulation, 40 ms ping, 3 seeds; confirmed checks):

  | Clicker | 1.8.9 | 1.12.2 | 1.21.1 | 80 ms jitter: 1.8.9 | 1.12.2 | 1.21.1 |
  |---|---|---|---|---|---|---|
  | every tick (cooldown aura on ViaVersion) | 3/3 (D, E, I) | 3/3 (D, E, I) | 3/3 (D, E, I) | 3/3 | 3/3 (D) | 3/3 (D) |
  | bounded 70-130 ms (Vape style) | 3/3 (H) | 3/3 (H) | 3/3 (H) | 1/3 | 0/3 | 0/3 |
  | 63-70 ms (tight 15 CPS) | 3/3 (B, E) | 3/3 (B, E) | 3/3 (B, E) | 3/3 | 0/3 | 0/3 |
  | fixed 100 ms ± 2 | 3/3 (G) | 1/3 (G) | 2/3 (G) | 3/3 | 1/3 (G) | 3/3 (G) |

  With 250 ms and 80 ms of jitter 70-80 % of a 1.9+ client's intervals have no known length; D and G still judge
  with the window's budget, B, E, H and J hardly. No false flags at either. Before the budget (windows with such an
  interval not judged) the every-tick clicker under jitter was caught once in 6 runs.
- Without the version branches (1.9+ judged as 1.8.9) nearly every 1.9+ attack fails KillAuraA (its swing comes after
  it).

## Scaffold, Tower and FastPlace (from 2026-12-22, #303)

Facts (decompiled 1.14.4, 1.15.2, 1.16.1, 1.21.4; ViaVersion source):

- One block pick per tick, at its start (`gameRenderer.pick(1.0F)` before the key handling), from the eye at the
  position the last tick ended with, along the release's look (formula and pick yaw above): the same instant as
  1.8.9's `getMouseOver`. Every press calls `startUseItem` once, a held button again when `rightClickDelay` (4) ran
  out, and all of it comes before the tick's movement packet.
- `startUseItem` tries the main hand, then the off hand: a `USE_ITEM_ON` on the picked block, then a `USE_ITEM` if it
  did not succeed. ViaVersion makes the main hand's `USE_ITEM_ON` a `C08` with face and cursor, cancels the off hand's
  (an off-hand block is a ghost on the client until the server corrects it), and makes every `USE_ITEM` a `C08` with
  face 255 and the main-hand item (`shield-blocking` drops the main hand's while it fakes sword blocking).
- Cursor: 1.9-1.10 send 1.8's bytes, `(int) (f * 16)`; 1.11+ send floats, which ViaVersion turns back into
  `(short) (f * 16)`: the same 1/16 cells as a 1.8.9 click (FastPlaceB, ScaffoldA/B/E/H).
- ViaVersion drops 1.14's `inside` flag (no check reads it). 1.19+ number their block actions, which
  ViaVersion acknowledges itself (on a Bukkit server two ticks later): the client holds the server's block updates for
  the blocks it predicted until then, within `BlockSync`'s 3 s window for its own placements.
- A 1.9+ jump rises 0.42, 0.7532, 1.0013, 1.1661, 1.2492, 1.2522 (the 0.003 cutoff keeps the apex tick's 0.003 rise
  that 1.8.9 zeroes), then falls 1.1767, 1.0247 and lands: the arc TowerA already counts. Jump Boost adds 0.1 a level
  in every release (1.20.5+ as the `JUMP_STRENGTH` attribute).

Checks (version branches; only flags, also with ViaVersion on the proxy, where the instances attached as 1.8 follow
the release by themselves, `VersionHold.versionFree`):

- **ScaffoldA-I**: `version.BlockPick` holds the release's pick: eye heights (sneaking 1.27 from 1.14, swimming 0.4 from
  1.13 while sprint is possible, a flying 1.14+ player with shift standing), look formula and pick yaw (≤1.10 the head
  yaw: 1.8.9's combinations of previous, current and tick-end rotation; 1.11+ the current rotation, and the previous one
  as well when the tick may have been skipped), and the eye grown by the move threshold whenever the position may lie
  behind (a skipping client never has an exact eye). A, B and C take every eye and rotation; E only clicks with one
  certain eye; D and G do not compare turns across a span that may hold skipped ticks; chains count every tick a span
  may hold. H accepts the 1.14+ hit at the eye inside the block; F accepts fire from 1.16.
- **FastPlaceA-C**: B judges only spans that are certainly one tick (the clicks of a skipped tick arrive with the next
  tick's); A and C measure an interval only between clicks whose ticks are certain, a span that may hold more ends the
  run (a held button standing still sends no flying packet between its clicks).
- **TowerA**: every tick a span may hold is counted, and a placement is judged when its span ends with the most ticks
  it may have taken.

Measured:

- `ViaBridgeSimulationTest`: the bridging simulator as a vanilla client of 13 releases (1.9, 1.10, 1.11, 1.12.2,
  1.13.2, 1.14.4, 1.16.5, 1.17.1, 1.18.2, 1.20.1, 1.21.1, 1.21.4, 1.21.11; 1.21.2+ with and without tick end; the
  releases that skip idle ticks do so, 27,784 ticks without a flying packet): ninja, speed, telly and tower bridging,
  3 seeds each, 0 failures of Scaffold, Tower and FastPlace. A scaffold module (silent rotations) is confirmed on every
  release (ScaffoldD and I). A 1.14.4 ninja bridge judged as a 1.8.9 client fails ScaffoldB about 130 times a run
  (the 1.27 crouching eye): the version branch is needed.
- Packet fuzzer (#298), 140 vanilla seeds over 13 version configurations with Scaffold, Tower and FastPlace counted:
  0 flags of the three (before the branches: ScaffoldB on 1.14+ and ScaffoldC flagged vanilla seeds).
- Unit tests: a 1.9 client's held button standing still (no flying packet between two clicks) and two targets in a
  span that may hold three ticks pass FastPlace (both failed FastPlaceB/C before); two targets in a proven tick and a
  click every tick still fail; a skipping vanilla tower passes TowerA, a fast one fails.

## Interact, FastBreak, AutoTool and Nuker (from 2026-12-22, #303)

Facts (decompiled 1.14.4, 1.15.2, 1.16.1, 1.21.4 `MultiPlayerGameMode`, `Minecraft.startAttack/continueAttack`, the tool
items and block properties; ViaVersion source):

- Digging uses the same pick as a block click (above): one per tick, before the movement packet. `startAttack` sends
  START, then swings; `continueAttack` damages the block and swings again in the same tick (1.8.9: swing, START,
  damage, swing). A held button moving to another block sends ABORT for the old one and START (one swing, no damage in
  that tick). Every tick spent digging swings once, the 5-tick `destroyDelay` after a break included, after the tick's
  FINISH. From 1.14 `destroyBlockPos` keeps its y after a break (1.8-1.13 set it to -1).
- The slot: from 1.14 `startDestroyBlock` does not sync it; a number key in the click's tick sends its `C09` after
  START. A switch while the button holds sends `C09`, ABORT, START (1.8.9: ABORT, `C09`, START).
- Damage per tick is 1.8.9's (`speed / hardness / 30`, 100 without the right tool, Efficiency, Haste, Mining Fatigue,
  a fifth off the ground; water is not known to the server). The 1.8 blocks keep their hardness except pistons (0.5 up
  to 1.15, 1.5 from 1.16) and infested blocks (0.75 in 1.8, 0 in 1.13-1.16, broken at START without FINISH; half the
  host's from 1.17: 0.75 stone, 1.0 cobblestone). Tools that break faster than in 1.8:

  | Tool | Blocks | From |
  |---|---|---|
  | pickaxe | stone button, infested blocks | 1.9 (in 1.14.4's `DIGGABLES`, 1.21.4's `mineable/pickaxe`) |
  | pickaxe | pistons | 1.16 (1.16.1 `DIGGABLES`, not 1.15.2) |
  | axe | wooden button | 1.9 (1.14.4 `DIGGABLES`) |
  | hoe | leaves, sponge, hay bale | 1.16 (1.16.1 `HoeItem.DIGGABLES`, not 1.15.2) |
  | shears | vines (2.0) | 1.16.2 (1.21.4 `ShearsItem`, not 1.16.1) |

  Swords keep 1.8's rules (cobweb 15, plants, leaves, gourds 1.5). A rule seen only in a later decompiled release is
  taken from the release after the earlier one that lacks it (lenient for the releases in between).
- Entities take a block click or dig only when the pick ray enters their box first, with the release's border (0 from
  1.9); a 1.14+ viewer gives a sneaking player the 1.5-high crouching box.

Checks (version branches; only flags, also with ViaVersion on the proxy, `VersionHold.versionFree`):

- **InteractA-D**: `version.BlockPick` as Scaffold (eye heights, look formula, pick rotation, move threshold, every eye
  and rotation tried). InteractB with the release's pick border and, for a 1.14+ viewer, a cover only where the
  crouching box holds too (`TrackedPlayer.minHeight`), only where the span up to the interaction is certainly one tick
  (the others' interpolation may have run on through skipped ticks before it). InteractD's exact-return rule is
  unchanged: a tick without a flying packet holds the look.
- **FastBreakA**: the faster of 1.8's and the release's tool and hardness (`BreakSpeed.modernStrength/modernHardness`).
  A span between flying packets counts as many ticks as it may hold (`PlayerContext.tickGapAt` at FINISH, the break
  delay first), and no more damage ticks plus delay ticks than swings since START (the START's tick counts two in
  either order).
- **AutoToolA**: the 1.14+ `C09` after START counts as the start's switch; a switch is taken as a START's own only
  where the span is certainly one tick.
- **NukerA** judges only spans that are certainly one tick; **NukerB** takes fire as pickable from 1.16; **NukerC**
  is unchanged (every release sends ABORT and FINISH only for its `destroyBlockPos`).

Measured:

- Unit tests (`ModernFastBreakTest`, `ModernInteractTest`): a skipping 1.9+ client digging at vanilla speed passes
  FastBreakA, one a tick early fails, a fast break across skipped ticks fails, swing spam with a flying packet every
  tick fails; hoe on hay passes from 1.16 and fails before, pickaxe on a piston passes on 1.16 and fails on 1.15. The
  1.14+ crouching eye passes InteractD where 1.8's and 1.13's sneaking eye fail; a dig aimed with the previous tick's
  rotation passes up to 1.10 and fails from 1.11; a line through another player's 0.1 border fails InteractB on 1.8
  and passes from 1.9; random vanilla digs on 8 releases pass.
- Packet fuzzer (#298), 140 vanilla seeds over 13 version configurations with Interact, FastBreak, AutoTool and Nuker
  counted (and Scaffold, Tower, FastPlace): 0 flags. Before the branches the same seeds flagged FastBreakA on 75,
  InteractD on 70, InteractC on 38 and InteractB on 16; on the way, a held button's START tick (no damage) counted
  against the swing budget (FastBreakA at 93-99 % of the damage) and InteractB judged a dig after skipped ticks against
  the others' positions of the last flying packet (1 seed).

## Known gaps

- Timer for 1.9-1.21.1 has fewer judgeable ticks than for 1.8.9, since an idle tick sends nothing.
- KillAuraB/I and AutoClickerB, E, H, I and J need proven ticks. With heavy jitter (80 ms) most spans of a
  1.9-1.21.1 client may hold a skipped tick, and they judge little (no false flags, few detections); D and G judge
  with the window's tick budget, A/C and KillAuraA judge everything. E could take the budget too (an interval at
  `low + 1` that may be longer is a possible outlier); not built.
- Entity pushing: ViaVersion's `prevent-collision` (default on) turns the 1.9+ collision rule off for players; with
  it off, the 1.9+ push rules are not modelled separately from 1.8's.

- A 1.14+ player under a ceiling 1.74 to 1.8 above its feet stays crouched (eye 1.27) without the shift key; the server
  does not know the world here, so such a hit is judged with the standing eye. Rare; it can only fail a hit on a
  target lower than the eye.
- The swimming eye is allowed whenever a 1.13+ client may sprint (sprinting, sprint just stopped, or not yet known):
  the server does not know if it is in water. It only shortens distances to targets below the eye.
- A 1.9-1.21.1 client standing still and spamming swings while it digs has its FastBreakA ticks bounded only by the
  clock since its last flying packet (each span counts the ticks it may hold), not by its swings.
- Infested blocks on 1.13-1.16 break at START without FINISH: FastBreakA sees no break to judge.
