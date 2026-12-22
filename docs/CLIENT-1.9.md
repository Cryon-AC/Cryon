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
| Item pick | 1.21.11+ holding an item | head yaw, box + 0.1F, hit point within 3.1F | ViaVersion 5.7.0+ `use-1_8-hitbox-margin` (default on) gives every item on a 1.8 server `attack_range` (reach 3, creative 4, margin 0.1F); `LocalPlayer.raycastHitResult` picks with it first ("The 1.21.11+ item pick") |
| Motion cutoff | ≤1.8 / 1.9+ | 0.005 / 0.003 per axis | `LivingEntity.aiStep`: `Math.abs(x) < 0.003` (Grim `getMovementThreshold`) |
| Horizontal cutoff | 1.21.5+ | by length: x and z zeroed together when `x² + z² < 9.0E-6` | 1.21.5 `aiStep` `horizontalDistanceSqr` (Grim) |
| Collision axis order | ≤1.13.2 / 1.14+ | y, x, z / y, then the larger of x and z first | 1.14 `Entity.collideBoundingBox` (Grim) |
| Sneak edge rule | ≤1.16.1 / 1.16.2+ | on the ground / also in the air above ground (`isAboveGround`, MC-2404) | 1.16.2 `maybeBackOffFromEdge` (Grim) |
| Status-only flying | 1.9-1.21.1 | only when onGround changes (1.21.2+: also horizontal collision) | `sendPosition` |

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
- Attack speed is set to 20 for the own player, with the tool modifiers zeroed, in each attribute packet the server
  sends for that player (`EntityPacketRewriter1_9`, `UPDATE_ATTRIBUTES`); before the first one the client's default
  of 4 holds (a 5-tick charge). The charge scales no damage on a 1.8 server; on the client it still decides whether
  a sprint hit slows the attacker (see "Combat mechanics" below). Swing packets lose their hand and a 1.9+ client swings
  after the attack, `ACCEPT_TELEPORTATION` is dropped (the C06 answer passes), 1.17+ ping/pong become transactions.
  The clicks and the attack order are used by KillAura and AutoClicker (below); teleports follow in a later phase.
- Other players' sneaking: a 1.14+ client takes another player's pose from the server (`RemotePlayer` does not compute
  it), and ViaVersion adds the crouching pose to the `S1C` that sets the sneak flag (`recalculatePlayerPose`), so the
  box is 0.6 by 1.5 (`Player.POSES`) from the moment that packet is processed (`refreshDimensions`). Modelled from
  2026-12-20: the flag byte of every tracked player is recorded (`serverEntityFlags`, trace record 67) and a 1.14+
  viewer's target is 1.5 high once a later transaction is answered; while a change waits for it, 1.8 (the larger box).

## Combat mechanics of 1.9+ on a 1.8 server (from 2026-12-22)

Read in ViaVersion `29e220a` (5.13.x) and the decompiled 1.9.4, 1.12.2, 1.16.5, 1.21.3, 1.21.4 and 26.1 clients.

| Mechanic | What reaches this server | Judged by |
|---|---|---|
| Sword blocking (shields) | A 1.8 sword block (`C08` face 255, `C07` release). What blocks on the client is ViaVersion's doing: 1.9-1.21.3 a shield it puts in the off hand (`shield-blocking`, default on; `no-delay-shield-blocking` forwards the main hand's `USE_ITEM`, else the off hand's; `show-shield-when-sword-in-hand` keeps the shield while a sword is held), taken away at every release, drop and other use and given back with the next block through its own packets; 1.21.4 (ViaVersion 5.2.1+) the sword as a consumable with the block animation; 1.21.5+ (5.3.0+) the sword with `blocks_attacks`. With `shield-blocking` off a 1.9-1.21.3 sword blocks nothing on the client and sends a `C08` every 4 ticks while the key is held. | AutoBlockA/B (`SwordBlocking`, `docs/checks/autoblock.md`) |
| Attack cooldown | No damage effect (1.8 server). ViaVersion's attack speed 20 (above) makes the charge full a tick after each attack. On the client the charge (above 0.9) decides whether a sprint hit slows the attacker to 0.6 and stops its sprint. | KeepSprintA/B (`AttackCharge`, below) |
| Crits | Decided by the 1.8 server from the client's own movement packets (falling, not on the ground); the 1.9+ client's own crit rule (charge, not sprinting) only draws particles. | Criticals (to be agreed in #82) |
| Shield warm-up, axe disables a shield, sweep attacks, mace smash | Server-side 1.9+ rules: never run here. | - |
| Offhand swap (`F`), totems | `PLAYER_ACTION` status 6 is cancelled by ViaVersion, and the client swaps only when the server says so (`handleKeybinds` sends the packet, nothing else). A click on the off-hand slot is sent as a throw (`-999`) and the slot wiped. No totem exists. | - |
| Use from the off hand | Off-hand `USE_ITEM_ON` and entity interactions are cancelled; an off-hand `USE_ITEM` only passes as the shield patch's block. | - |

A 1.9+ client moves window stacks and drops its stack in hand itself (1.8.9 waits for the server), so a window click or
a drop may end its item use without a release.

### The attack charge (`AttackCharge`, from 2026-12-22)

Decompiled 1.21.11 and 26.1 (1.9.4, 1.12.2 and 1.16.5 by the same rules), ViaVersion `EntityPacketRewriter1_9`:

| Fact | Value | Where |
|---|---|---|
| Charge | `clamp((ticker + 0.5) / delay, 0, 1)`, delay `(float)(1 / attackSpeed * 20)` | `Player.getAttackStrengthScale(0.5F)`, `getCurrentItemAttackStrengthDelay` |
| Sprint knockback | only when the charge is above 0.9; only it (with a Knockback enchantment up to 1.20.6) slows the attacker x0.6 and ends its sprint, and only on a player (`RemotePlayer.hurtClient` returns true, other entities false) | `Player.attack`, `causeExtraKnockback` |
| Ticker | +1 in `Player.tick` after the move; 0 when the main-hand stack is another item than the tick before (`ItemStack.isSameItem`: count and durability do not count) | `Player.tick` |
| Resets | every attack (`MultiPlayerGameMode.attack`), a click on nothing (`startAttack` MISS, then 10 ticks without clicks until the button is released), an aborted dig (`stopDestroyBlock`, sends `ABORT`: after the tick's clicks when released, from 26.3 also from a teleport while digging, in the packet handler before them, and when the game pauses) | the only callers of `resetAttackStrengthTicker` besides the server |
| Order in a tick | `gameMode.tick` (a slot chosen in the previous tick's keys is sent), keys (hotbar, drop), attack clicks (all buffered clicks), use, `continueAttack` (abort), then the player tick | `Minecraft.tick`, `handleKeybinds` |
| Attack speed | 4 (delay 5: ticker 5 is the first above 0.9) unless the server sends one; equipment modifiers are applied by the server only (`detectEquipmentUpdates` under `!isClientSide`), and a 1.8 server sends none | `LivingEntity.tick`, `Attributes.ATTACK_SPEED` |
| ViaVersion | 5.1+: `generic.attack_speed` 20 in every own `UPDATE_ATTRIBUTES`, unconditionally (`minimize-cooldown` removed); 5.0.x: 15.9 when `minimize-cooldown: true` (default). Both are full one tick after a reset. | `EntityPacketRewriter1_9` |
| Item use completion | from the server's entity event 9 (`S19` status 9), not on the client's own count | `LivingEntity.updateUsingItem` (`!isClientSide`), `Player.handleEntityEvent` |

The plugin reads ViaVersion's setting at startup (log line `Client versions: this server's ViaVersion gives 1.9+
clients attack speed ...`, `ConnectionEvents.serverViaAttackSpeed`, trace record 73) and the item in each hotbar slot from
every `S2F`/`S30` of window 0 (`serverSlotItem`, record 74: `id << 16 | data`, data 0 for items with durability), so
the durability update after each sword hit is not a new item. An attack is `FULL` when the packets prove the charge was
above 0.9: with ViaVersion's speed processed (an own `S20` the client has answered past since its player entity was
made), no reset earlier in the same tick (another attack, a miss's swing, an abort) and no possible new item at the end of the previous tick (a slot switch, drop,
placed or thrown item, a use that may have consumed it, or a server slot change processed between the last two flying
packets); otherwise 5 ticks after the last reset and new item. `LOW` for a later attack of the same tick, `UNKNOWN` for
the rest. A proxy's ViaVersion is never assumed: those sessions get no KeepSprint.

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
  sneaking and swimming eyes, the eye grown by the move threshold), judged only on proven one-tick spans; for 1.21.11+
  also the item pick (from 2026-12-22, "The 1.21.11+ item pick").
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

## The 1.21.11+ item pick (from 2026-12-22)

ViaVersion 5.7.0+ adds `attack_range(0, 3, 0, 4, 0.1F, 1)` to every item it sends a 1.21.11+ client when the server is
1.8 or older (`BlockItemPacketRewriter1_21_11.appendItemDataFixComponents`, option `use-1_8-hitbox-margin`, default
true), so that items reach like 1.8's 0.1 border. An empty hand has no item and no component. Decompiled 1.21.11
(Mojang names) and 26.1, identical:

- `LocalPlayer.raycastHitResult` takes the component of `getActiveItem()` (the main hand while not using an item,
  and an attack is only possible then) and picks with `AttackRange.getClosesetHit` first. Only if that finds nothing
  (a miss) does the normal pick run (current rotation, 3.0, no border). A block it finds (within 4.5) is the result
  and no entity pick follows.
- `ProjectileUtil.getHitEntitiesAlong`: the ray starts at `getEyePosition()` along `getHeadLookAngle()` (the current
  pitch and `yHeadRot`, which `Player.aiStep` sets to the yaw of the previous tick: the head yaw of 1.9-1.10) and is
  `3 + max(0, getKnownMovement() . look)` long (`deltaMovement`: the client's motion after its last tick, knockback
  and pushes included). `getManyEntityHitResult`: the eye inside a box is a hit at the eye; else the ray's entry into
  the real box; else, if it enters the box grown by 0.1F, the hit point is where the line from that entry to the box's
  centre enters the real box (`clip`; a block between drops it). The nearest hit point of all entities wins.
- `Minecraft.startAttack` sends the attack only if that hit point is within `maxReach + hitboxMargin` (3.0F + 0.1F,
  summed as floats: 3.1F; creative 4.1F) of the eye (`AttackRange.isInRange`); farther, it only swings (no miss, no
  cooldown reset). A right click on the same result is sent while the real box is within the entity reach
  (`isWithinEntityInteractionRange`, 3.0), whatever the hit point.

Modelled in `AttackGeometry` as item looks next to the normal ones: the head-yaw candidates of 1.8 (previous yaw,
the previous tick-ending one after a teleport answer, and the previous rotation whole for a client that skips idle
ticks) with the client's own hit point (`itemHitDistance`) less 0.1F against the reach, every ray length from 3 up
(the motion is not known well enough to bound it, and the 3.1F limit on the hit point binds anyway). The hand is not
known, so both picks are always allowed. The nearest point of an attack may be 0.1F farther (ReachB, the
impossible-hit gate), a right click's not. KillAuraI's crosshair counts the item pick as on. A server that turns the
option off gets the lenient side of this.

## 26.2 to 26.4.1 (from 2026-12-22, #270 G3)

Decompiled 26.2, 26.3 and 26.4.1 against 26.1, with ViaVersion `29e220a` (`Protocol26_2To26_3`, `26_3To26_4`):

| Fact | Releases | What reaches a 1.8 server | Where |
|---|---|---|---|
| Swing packet | 26.3+ | `PUNCH` replaces `SWING`, sent explicitly after an attack, a miss and each dig tick (`LocalPlayer` no longer sends one in `swing`); ViaVersion maps it to a main-hand swing, so `C02` then `C0A` as before. Spectators still attack without one. | `Minecraft.startAttack`, `continueAttack`; `EntityPacketRewriter26_3` |
| Swing after use, place or interact | 26.3+ | none: `swing(hand, animation, false)` animates locally only, ViaVersion adds no packet. A `C08` comes without its `C0A` (26.2 and older: one right after a successful use). | `Minecraft.startUseItem` |
| Teleport answer | 26.3+ | `ACCEPT_TELEPORTATION` carries the position and rotation; ViaVersion writes them as the position-and-look packet older clients send right after it (not on the ground): the same `C06` answer. | `ClientPacketListener.handleMovePlayer`; `EntityPacketRewriter26_3` |
| Entity interpolation | 26.2 | as 26.1: 3 linear steps from the current position (`InterpolationHandler`) | `LivingEntity` |
| Entity interpolation | 26.3 | `SteppedInterpolationHandler`: every move is queued as a step (ViaVersion: 3 ticks each), the entity walks the whole path of queued positions and only speeds up when it falls behind (`max(remaining / 2, 1)`, eased by half each tick; a player's update interval is 2). With a move every tick it trails about 2 moves, after a burst of moves several more. | `SteppedInterpolationHandler`, `LivingEntity.createInterpolationHandler`; `EntityPacketRewriter26_3` |
| Entity interpolation | 26.4+ | stepped, but ViaVersion sets `startImmediately` for servers older than 26.3: each move cancels the queue and lerps from the current position over 3 ticks (`Player`: `create(this, 3)`), the same positions as 26.1. | `SteppedInterpolationHandler.startInterpolating`; `EntityPacketRewriter26_4.handleVecDelta` |
| Attack charge, sprint knockback | 26.2-26.4.1 | unchanged (`Player.attack`, `causeExtraKnockback`, the same reset callers) | `Player`, `MultiPlayerGameMode`, `Minecraft` |
| Move threshold, idle ticks, tick end | 26.2-26.4.1 | unchanged (`Mth.square(2.0E-4)`, 20-tick reminder, `CLIENT_TICK_END` every tick) | `LocalPlayer.sendPosition`, `Minecraft.tick` |
| Tick order | 26.3+ | `gameMode.tick` (the slot packet) before the pick, not after; keys and attacks still follow both | `Minecraft.tick` |

So 26.3 is the one release whose view of other players differs from the model (`TrackedPlayer` lerps 3 linear steps
for every release): measured in a stand-alone model of both handlers with a target sprinting at 0.28 blocks a tick,
the 26.3 position lies up to 0.15 blocks behind and 0.09 ahead of the linear one with a move every tick, 0.41/0.23
with 3 ticks of jitter, and up to about 1.1 blocks behind when 5 % of the moves arrive 2-6 ticks late. Reach, Hitbox
and Misplace can fail a legit 26.3 client on a target that runs towards it after a lag burst (known gap below).

## Known gaps

- 26.3 clients (protocol 777) see other players through the stepped interpolation above, which the entity model does
  not follow: Reach/Hitbox/Misplace may fail them after bursts. Needs a 26.3 branch in `TrackedPlayer` (the queued
  path and its catch-up speed) or a wider view for that release; 26.2 and 26.4+ are unaffected.

- Timer for 1.9-1.21.1 has fewer judgeable ticks than for 1.8.9, since an idle tick sends nothing.
- KillAuraB/I and AutoClickerB, E, H, I and J need proven ticks. With heavy jitter (80 ms) most spans of a
  1.9-1.21.1 client may hold a skipped tick, and they judge little (no false flags, few detections); D and G judge
  with the window's tick budget, A/C and KillAuraA judge everything. E could take the budget too (an interval at
  `low + 1` that may be longer is a possible outlier); not built.
- KeepSprint for 1.9+ judges only charged hits: with ViaVersion's speed nearly all; without it (or before the own
  `S20` is answered) only hits 5 ticks after the last one, so a fast clicker on such a server is hardly judged.
  Sessions with ViaVersion on the proxy get no KeepSprint (the speed there is not known).
- Entity pushing: ViaVersion's `prevent-collision` (default on) turns the 1.9+ collision rule off for players; with
  it off, the 1.9+ push rules are not modelled separately from 1.8's.

- A 1.14+ player under a ceiling 1.74 to 1.8 above its feet stays crouched (eye 1.27) without the shift key; the server
  does not know the world here, so such a hit is judged with the standing eye. Rare; it can only fail a hit on a
  target lower than the eye.
- The swimming eye is allowed whenever a 1.13+ client may sprint (sprinting, sprint just stopped, or not yet known):
  the server does not know if it is in water. It only shortens distances to targets below the eye.
