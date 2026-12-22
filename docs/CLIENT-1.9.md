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
| Mouse turn | ≤1.12.2 / 1.13-1.16.5 / 1.17-1.20.4 / 1.20.5+ | once per frame, `(float) counts * f1` then `* 0.15` in double / on every cursor event, `counts * d1 * 0.15` in double / every event, `(float) (counts * d1) * 0.15F` in float / once per frame, the same float | `EntityRenderer.updateCameraAndRender`; `MouseHandler.onMove` calls `turnPlayer` (plus once per frame in `runTick`); `Entity.turn(double, double)`; 1.20.5 `handleAccumulatedMovement` (after the ticks, before rendering) |
| Sensitivity | ≤1.12.2 / 1.13+ | float `(float) k / 142.0F` (slider pixels), `f = s * 0.6F + 0.2F` in float / double from the double cursor position, `d = s * 0.6F + 0.2F` in double | `GuiOptionSlider`; 1.13 `OptionSlider` |
| Cursor deltas | 1.13+ | GLFW doubles: whole counts on Windows and X11 (raw input from 1.14, one event per report), fractions on macOS and Wayland | `glfwSetCursorPosCallback` |
| Cinematic camera | ≤1.12.2 / 1.13+ | `MouseFilter` once per tick / `SmoothDouble` on every `turnPlayer` (lerp 0.5, time since the last call × `d1`) | 1.14.4-1.21.11 `SmoothDouble` unchanged |
| Spyglass | 1.17+ | turns with `d³`, without the factor 8 | `turnPlayer`: `isScoping()` |
| Clicks | all | every click of a frame is handled in its first tick | 1.8.9 `runTick` drains `Mouse.next()`; 1.9+ `handleKeybinds`: `keyAttack.consumeClick()` |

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
- The aim checks of KillAuraChecks (KillAuraD, F, G, M, N, AimA-O): "Aim" below. KillAuraE and J (blocking and use)
  follow with the 1.9+ shield and off hand.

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

## Aim (from 2026-12-22)

Facts (decompiled clients, the "Mouse turn" to "Clicks" rows above):

- A tick without a flying packet did not turn (no rotation change, no move of the threshold), so each packet's rotation
  change is one tick's turn; only the number of ticks between two packets is uncertain. `PlayerContext.tickGap`: the
  most ticks beyond one before the packet (0 when every tick ends with a flying packet, 1.8.9 and 1.21.2+ with the tick
  end; the `SkippedTicks` bound for 1.9-1.21.1; unbounded for 20 packets after the translator's idle filler).
- 1.13-1.20.4 turn on every cursor event: with a mouse that reports one count at a time, every count of a tick adds the
  same float increment (within a binade of the angle), so turns of the same count total are the same float whatever
  the frames; 1.8.9's float also depends on how the frames split the counts.
- 1.11+ pick with the yaw of the tick itself, and all clicks of a frame are handled in its first tick: at a frame rate
  under 20 a one-frame flick is attacked in the first tick after it, and the frame's other ticks do not turn. 1.8.9
  picks with the yaw of the tick before, so its click in that tick still aims where the camera was.
- No pick border: the crosshair hits a player within its own half width `(double) 0.3F` (1.8.9: 0.4 with the border).

Checks (`KillAuraChecks.aimTick` with the tick gap, version branches, only flags; the Aim family is in
`CheckService.viaFlagOnly`):

- Windows "within N ticks" (combat, fight and attack windows of KillAuraD/F/G/M/N, AimF, H, J, M, O) count the most
  ticks a span may hold, windows "more than N ticks" (AimN's calm) one tick per packet. Runs of consecutive ticks
  (AimA-C, H, J, M, N's pairs, KillAuraN's share runs, AimO's tracking) start again after a span that may hold skipped
  ticks; KillAuraF and G judge an attack after the snap or jump only where it surely came within their window. The
  translator's idle filler is no tick: the aim checks skip it and its attacks go to the next tick.
- AimF, KillAuraG and AimO: the crosshair half width 0.3. AimE: the sneaking eye of the release.
- KillAuraF and G for 1.11+: a snap (or jump) attacked in its own tick whose next tick did not turn, or held exactly
  before the return, is one frame of a low frame rate and not judged. An aura that re-aims in the next tick is.
- AimD for 1.13-1.20.4: 7 equal turns in 20 instead of 6 (`AimHeuristics.REPEAT_LIMIT_EVENTS`).
- AimK and AimL (the exact float of 1.8.9's frames) judge up to 1.12.2; 1.13+ turn in doubles or per event and need a
  model of their own (next phase).

Measured:

- `ViaAimSimulationTest`: `KillAuraSimulation` turns as each release's code does (`Protocols.mouseTurn`: cursor events
  at 125-8000 Hz or one per frame, double sensitivity, `SmoothDouble`, the spyglass, fractional deltas, 1.21.2+ tick
  end). The legit hand (40 profiles: the `KillAuraChecksTest` ones, 8-25 FPS, the 1.13+ mice) x 5 seeds, runs with a
  failure:

  | Check | 1.8.9 | 1.12.2 | 1.16.5 | 1.20.1 | 1.21.1 | 1.21.4 (tick end) |
  |---|---|---|---|---|---|---|
  | KillAuraD, M, N, AimJ, K, L, M, N, O | 0 | 0 | 0 | 0 | 0 | 0 |
  | KillAuraF / G | 0 / 0 | 0 / 0 | 0 / 0 | 0 / 0 | 0 / 0 | 1 / 0 |
  | AimA / B / C | 1 / 0 / 3 | 1 / 0 / 1 | 5 / 1 / 1 | 1 / 0 / 4 | 2 / 0 / 4 | 2 / 0 / 4 |
  | AimD / E / F / G | 24 / 8 / 7 / 9 | 25 / 2 / 4 / 6 | 12 / 2 / 5 / 6 | 11 / 0 / 5 / 6 | 16 / 0 / 5 / 5 | 17 / 0 / 4 / 5 |
  | AimH / I | 72 / 50 | 56 / 55 | 47 / 47 | 51 / 59 | 56 / 57 | 58 / 57 |

  The simulated hand fails AimA-I on 1.8.9 too (its aim noise and steady speed are no real hand's; those checks are
  tuned on real traces), so the test holds every release to 1.8.9's count on the same profiles and seeds (within 4 runs
  or a third). Before the 1.11+ frame rule KillAuraF failed 20-24 times at 8-21 FPS on 1.20.1-1.21.4 (1.8.9: 1 in 10
  seeds), before the cursor-event limit AimD failed 174-182 times on 1.16.5 and 1.20.1 against 74-89 per frame (10
  seeds, failures).
- Auras on every release (2 seeds each): rotating visibly or silently confirmed by KillAuraD, a switch aura by
  KillAuraF/G, a smoothing assist over the frames by AimM, a yaw-only assist by AimO.
- `ViaAimRulesTest`: the one-frame rules (1.11 and 1.21.1 not judged, 1.8.9 and 1.9 judged, a re-aiming tick judged),
  AimD's limit per release.
- Real 1.12.2 trace (`ViaTraceTest`): AimD 3, AimM 1 failures, as 1.8.9 AimD 3, AimM 2 (the gap rule drops one
  window); a reach cheat whose aim was measured before as AimM 0.30 (`docs/checks/aim.md`).
- Seen on the way, 1.8.9 too: the simulated hand at 15 FPS fails AimM once in 30 seeds on 1.8.9 and 1.21.4 alike
  (scores 0.16 and 0.19). Not changed here.

## Lag families (from 2026-12-22)

Backtrack (but E, which Reach/Hitbox judge with the hits), FakeLag, Blink, TickBase, PingSpoof, KnockbackDelay and
LagScore judge 1.9+ clients as version branches, only flags (`CheckService.viaFlagOnly`). ViaVersion on this server:
`CheckService.attach` registers them as for 1.8; on the proxy: the set attached as for 1.8 follows the release by
itself and its reports count once the version is named (`VersionHold.versionFree`).

Facts (decompiled clients 1.12.2, 1.16.5, 1.17.1, 1.19, 1.19.2, 1.19.3, 1.19.4, 1.20.4, 1.21.4):

- Transactions (1.9-1.16 `handleConfirmTransaction`) and 1.17+ pings (`handlePing`; ViaVersion turns our `S32` into a
  ping and the pong into a `C0F`) are answered on the main thread at the start of a frame, before its ticks
  (`runTick`: `runAllTasks`, then up to 10 ticks, then the mouse): as 1.8.9 does, so the answers' timing means the same.
- Keep-alives are answered at once on the network thread up to 1.19.3. 1.19.4+ (`handleKeepAlive`: `sendWhen(...,
  () -> !RenderSystem.isFrozenAtPollEvents(), 1 min)`) hold the answer while the game has been inside `glfwPollEvents`
  for over 200 ms (a window dragged or resized) and send it in the first tick after (`ClientPacketListener.tick` from
  `MultiPlayerGameMode.tick`): after that frame's transaction answers and before the tick's flying packet
  (`Protocols.defersKeepAliveWhileFrozen`).
- Idle ticks send nothing (above); ViaVersion's idle packet (proxy, or `nms-player-ticking: false`) is a status-only
  `C03` on its own 50 ms clock.

Rules:

- ViaVersion's idle packet is no tick: every lag check skips it, and the silence probes (BlinkB) keep running through it
  (`InboundBridge`: `Session.markFlying` only for the client's own packets).
- FakeLagA: a stall of a client that skips idle ticks counts only when its burst holds at least two ticks (an idle span
  ends with one packet). BacktrackA counts fight and calm time only over spans without a gap above 110 ms.
- BacktrackG keeps the calm answers that came in a tick gap of a client that skips idle ticks: a stall there can only
  lift the calm level, which hides a step and never makes one.
- PingSpoofA for 1.19.4+: a keep-alive answered after a later transaction counts only when a flying packet came between
  the first transaction answer that overtook it and its own answer; without one it may be a frozen window's deferral.
- PingSpoofG: an overtake that closed without the skipped-frame proof counts for a client that skips idle ticks only
  when a tick came within 100 ms of it (the client was ticking, not standing still).
- KnockbackDelay A-C and E judge as for 1.8.9; a hold while the client stands still has no smooth ticks and counts for E
  on its knockbacks and its other answer pairs alike. D: a window counts (reference or knockback) only when each tick
  after the first one after the answer came one tick after the previous by its move alone (`TickGaps.exactFall`: the
  next motion y of free flight to 1E-9, which a skipped tick or anything but free flight breaks; `TickGaps.adjacent`),
  and its lateness is measured from that first tick. A late arrival cannot prove the tick count, and a proof from it
  would keep late reference windows out but not late knockbacks.

Measured:

- `ViaLagSimulationTest`: `NetworkSimulation` as each release (idle spans skipped, ViaVersion's idle packet,
  1.21.2+'s tick end, attack-then-swing, 1.19.4+'s keep-alive deferral in freezes) for 1.12.2, 1.16.5, 1.20.1 and
  1.21.1 with and without the idle packet, 1.21.4 with the tick end and with the idle packet; every client walks, the
  1.8.9 reference too. Legit (the 1.8.9 matrix's connections, plus aimed fights at 80-300 ms with jitter and loss):
  0 confirmations outside the scenarios the 1.8.9 matrix calls indistinguishable. Cheats (the 1.8.9 matrix's plus
  smart Backtrack, random FakeLag, PingSpoof, Timer Pulse, TickBase charge/past/future and selective Backtrack in aimed
  fights): every one the 1.8.9 matrix catches is confirmed on every release in as many of 4 seeds, within one; smart
  Backtrack on an 80 ms line, the only one a seed behind, is 51/60 against 1.8.9's 49/60 over 60 seeds.
- `KnockbackDelayChecksTest`: 1.12.2 and 1.20.1 with and without the idle packet: idle spans, a bad connection and
  frame hitches 0 failures in 10 x 5 minutes; holds of 100-600 ms confirmed by A while walking and by E while standing
  still; D 0 failures in 10 x 20 minutes of duels (lowest chance 10^-3.8), a timer slowed after the knockback
  (0.73x for 5 ticks, 0.8x and 0.9x for 2) confirmed in at least 2 of 3 seeds.

## KnockbackDisplace (from 2026-12-22)

The server knocks back with the yaw of the last flying packet before the attack. 1.9-1.10 aim with it too (the head
yaw): A-C as for 1.8.9. 1.11+ aim with the yaw sent after the attack, so a hand's look-away-and-back hit sends a
displacing client's yaws: A and B do not judge 1.11+, C judges the added angle (turns that are no whole mouse steps)
where the attack's tick is proven one tick. C up to 1.12.2 (1.8.9's mouse); holds counted in ticks; only flags
(`docs/checks/knockback-displace.md`).

## Reach, Hitbox, Misplace (from 2026-12-22)

ReachC/D, HitboxC/D and MisplaceA/B join ReachA/B and HitboxA/B for every 1.9+ client (`CombatChecks`; with
ViaVersion on the proxy through `LateViaCombat`). Facts from the decompiled clients:

- The hit point of `INTERACT_AT` is the pick's hit vector minus the target's position, as on 1.8.9
  (`interactWithEntity` 1.9-1.12.2, `MultiPlayerGameMode.interactAt` 1.14+: `getLocation().subtract(entity.x, ...)`),
  on the box grown by the pick border (0 from 1.9). ViaVersion drops the off hand's and passes the floats unchanged.
- From an eye inside the box: up to 1.12.2 `AxisAlignedBB.calculateIntercept` tries all six faces and returns the exit
  face; from 1.13 the box's clip tries only the faces the ray enters through (1.13.2 already, before the 1.14
  `AABB.clip`), finds nothing, and the pick keeps the eye (`raytraceresult == null ? eye : hitVec`; 1.14+
  `ProjectileUtil.getEntityHitResult`: `clip(...).orElse(from)`): `Protocols.hitPointAtEyeInside`.
- HitboxC's fixed interpretation: up to 1.10 the yaw source (head yaw or current) and the trig implementation, from
  1.11 the trig implementation alone.

Rules: a client that skips idle ticks has the exact eye and look of 1.8 in a span proven one tick
(`AttackGeometry.setTickProven`, `tickGap() == 0`, the bound the entity model already follows), and every eye and look
a skipped tick allows otherwise; a right click is judged at arrival after the entities took the ticks it may have
skipped. Measured in `docs/checks/reach-hitbox.md` ("1.9+ hit points and edges").

## Known gaps

- Timer for 1.9-1.21.1 has fewer judgeable ticks than for 1.8.9, since an idle tick sends nothing. TimerRange (0.45x
  for 3 ticks, then 1.5x) is caught on 1.8.9 and 1.21.2+ with the tick end, not on 1.9-1.21.1: its slow ticks look like
  skipped ones, and TimerB judges such a client only over ticks proven adjacent.
- KnockbackDelayD for 1.9-1.21.1 judges only windows in free flight (knockbacks, jumps) and only after about 100
  reference windows from the fight's jumps; the first tick after the answer is not judged.
- PingSpoofA for 1.19.4+: a keep-alive that overtook without a flying packet between is not judged (a frozen window's
  deferral looks the same).
- KnockbackDisplaceC on 1.13+: no model of the per-event mouse yet (with AimK/AimL); A and B cannot judge 1.11+.
- Reach, Hitbox and Misplace on 1.9-1.21.1 in spans that may hold a skipped tick (idle, or heavy jitter without the
  move proof): judged on every view such a tick allows, so a few hundredths of growth or misplace are caught less
  there than in proven spans. A 1.13+ hit point from an eye inside the target's box is the eye: not judged.
- Aim on 1.13+: no real trace yet; the numbers come from the simulation with each release's decompiled mouse code.
  AimK and AimL judge only up to 1.12.2. With fractional cursor deltas (macOS, Wayland) the mouse step is not learnt,
  and the checks that need it (KillAuraD, N, AimG, AimN, AimO's limit) judge less.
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
