# Clients 1.9 to 26.4 on a 1.8.8 server: version mechanics, how others detect them, our coverage (2026-12-22)

What changes per release, what of it still reaches a 1.8.8 server, how other anticheats handle it, what Cryon judges
today and what is missing. Facts Cryon already uses stay in [`docs/CLIENT-1.9.md`](../CLIENT-1.9.md);
per-family status and order in issue #261. This file adds what the other sources
show and the gaps (section 7). Open holes are not described here (`AGENTS.md`, "Privacy and public content").

## Sources

| Source | Version read | Licence, use |
|---|---|---|
| GrimAC | `27507fc` (2026-12-21) | GPL-3.0. About 140 check classes and ~750 `ClientVersion` references in its engine, read for facts |
| ViaVersion | `29e220a` (2026-12-19, 5.13.3-SNAPSHOT) and its history back to 2025-10 | GPL-3.0. What each protocol step does to serverbound packets when the server is 1.8 |
| ViaFabricPlus | `efe937b` (2026-12-21) | GPL-3.0. What a modern client emulates when it joins a 1.8 server as protocol 47 |
| LiquidBounce (nextgen) | `688f067` (2026-12-21) | GPL-3.0. Only which modules branch on the target version (what cheaters run on 1.8 servers) |
| Intave | README of `intave/Intave` (2026-12-21) | Source-available under PolyForm Perimeter, which forbids use in another product: not GPL-compatible. Only its README was read, no code |
| Polar | docs.polar.top, "Compatibility" | Closed. Public page only |
| Vulcan | public resource page | Closed. Supports 1.8 to 26.x by its title; no method published |
| Vanilla 1.21.11 client | Mojang's jar and mappings, decompiled (`/mnt/project-files/tools/mc-decompile`) | Research only, never committed. `LocalPlayer.raycastHitResult`, `AttackRange`, `ProjectileUtil`, `Minecraft.startAttack` |

Nothing was copied; Grim and ViaVersion are named in `CREDITS.md` already.

## 1. Three ways a modern client reaches this server

1. **ViaVersion on the server.** PacketEvents reads the real protocol at the handshake and sees the packets after
   ViaVersion turned them into 1.8 ones. Everything below in "What reaches the server" applies.
2. **ViaVersion on a proxy.** The server sees protocol 47; the proxy names the version a moment later
   (`ClientVersions`: `vv:proxy_details`), and `LateViaCombat` switches the session's
   combat checks to the release's rules. Polar does not support this setup at all ("ViaVersion running on
   BungeeCord/Velocity is not supported").
3. **Translation inside the client (ViaFabricPlus, ViaProxy).** A 1.21 or 26.x client connects as protocol 47 and
   emulates 1.8. The server cannot see the real version; Cryon judges it as 1.8.9 with full strictness. LiquidBounce's
   modules test `usesViaFabricPlus` and `isOlderThanOrEqual1_8` and switch to 1.8 behaviour: modern cheat clients are
   built to join a 1.8 server this way (sections 5, 6).

## 2. Release by release

"Via" = ViaVersion 5.13 with a 1.8 backend. "Cryon" = `main` at `8412204` plus open PRs where named. Families that are
"off" for 1.9+ are listed in #261 with their order; this table names only what each release adds to them.

| Release | Client mechanic | What reaches the server | Grim / others | Cryon today | Gap (section 7) |
|---|---|---|---|---|---|
| 1.9 | No flying packet in an idle tick | Via's 50 ms filler or nothing (`simulate-pt`, `nms-player-ticking`) | Grim: `canSkipTicks()` for every 1.9+ client unless the *server* is 1.21.2+, so on a 1.8 server all 1.9+ clients are "skipping": +move threshold on the box, 3 look vectors, target interpolation at any step | `SkippedTicks`, `IdleSkips`, `TickGaps`: every attack judged with only the ticks that can have been skipped; Timer, Velocity on proven ticks | - |
| 1.9 | Attack, then swing | `C02` then `C0A` | `PacketOrderB` | KillAuraA 1.9+ branch | - |
| 1.9 | Attack cooldown | Via sets attack speed 20: no cooldown | - | Cooldown auras hit every tick: AutoClickerD/E/I | - |
| 1.9 | Pick border 0, sneak eye `1.62F - 0.08F`, box 1.65 sneaking | Unchanged; `change-1_9-hitbox` (off) makes the *server's* box 1.6 | `getPossibleEyeHeights` 1.62/1.54/0.4 | `Protocols.pickBorder`, `sneakEyeHeight` | G6 |
| 1.9 | Off hand, shield | Off-hand use/interact cancelled, off-hand swing arrives as `C0A`; sword right click becomes a shield in the off hand up to 1.21.3 (`shield-blocking`, on) | `PacketOrderD`, `MultiActionsA/E` | AutoBlock, BlockHit, NoSlow off for 1.9+ | G8 |
| 1.9 | Teleport confirm | Dropped; the following `C06` is the answer. Via 5.13.1: a mounted 1.21.2+ client's answer is written by Via as a `C04` at the target, its own reply dropped | `BadPacketsN` | 1.9+ teleport rules not yet (#261 part 7) | G9 |
| 1.9 | Vehicle move, paddles | `MOVE_VEHICLE`, `PADDLE_BOAT` cancelled | `VehicleE/F` | Riding not modelled | - |
| 1.9 | Motion cutoff 0.003, entity push | Push off for players (`prevent-collision`, on) | movement engine | `Protocols.motionCutoff`; PredictionA 1.9+ in #222 | - |
| 1.9-1.10 | Pick with the head yaw (MC-67665) | - | Grim adds the last yaw to every 1.8+ client | `picksWithHeadYaw` | - |
| 1.11 | Current yaw for the pick; cursor as floats | Cursor rounded to the 1.8 byte by Via | - | `picksWithHeadYaw`; cursor rule for #261 part 5 | - |
| 1.12 | No "open inventory" status (1.9-1.11 still send it); recipe book | Recipe book, advancements cancelled; no open status | `PacketOrderK` only below 1.12 | InventoryWalk etc. off for 1.9+ | G8 |
| 1.13 | View vector without the half turn; swimming pose (eye 0.4); sprint-swim; mouse turn in doubles | Unchanged | `WaterSprint`, `WallSprint`, `ChatA` | `lookFormula`, `swims`; aim off for 1.9+ (#261 part 1) | - |
| 1.13 | Flattened blocks, connected fences | Via computes the joins (`serverside-blockconnections`, on); one snow layer box only with `fix-low-snow-collision` (off) | per-version `CollisionData` | PredictionA world states (Claude 3, #230, #263) | G6 |
| 1.14 | Crouching pose: eye 1.27, box 1.5; others' pose from the server; y, then larger of x/z; no sprint start while sneaking | Via adds the pose to the sneak `S1C`; `change-1_14-hitbox` (off) makes the server's box 1.5 | `SneakSprint`, `PacketEntityReplication` pose | `sneakEyeHeight`, `othersCrouch`, `collisionAxesByMagnitude` | G6 |
| 1.14.4 | Block break acknowledged by the server | None from a 1.8 server (Via sends no ack before 1.19; from 1.19 it answers the sequence) | `WrongBreak`, `FastBreak` branches | Dig checks off for 1.9+ (#261 part 5) | - |
| 1.15 | Soul sand speed factor | - | `MultiActionsC/E` branch at 1.15 | Soul sand in #255 | - |
| 1.16 | Swing in a container | Via cancels every swing while a server-opened window is open (`cancel-swing-in-inventory`, on) | - | BadPacketsH off for 1.9+ | G8 |
| 1.16.2 | Sneak edge also in the air (MC-2404) | - | movement engine | `sneakEdgeInAir` | - |
| 1.17 | Ping/pong instead of transactions | Via turns them into transactions | `TransactionOrder` | Transactions as 1.8 | - |
| 1.17-1.20.6 | A position-and-look packet before every use-item packet | Passed as a `C06` | `isDuplicatePacket` | Open PR #246 (`UseRotations`) | - |
| 1.18.2 | Move threshold 0.0002 instead of 0.03 | - | `getMovementThreshold` | `movementThreshold` | - |
| 1.19 | Block-change sequence numbers; signed chat | Via answers the sequence itself; chat arrives unsigned | `BadPacketsH`, `CrashG`, `ChatB` (native only) | Not applicable here | - |
| 1.19.3 | Teleport yaw no longer wrapped to 360 | - | `TeleportData` | 1.9+ teleport rules not yet | G9 |
| 1.20.2 | Configuration phase, chunk batches | Handled inside Via; the server never sees them | - | Not applicable here | - |
| 1.20.5 | Item components | Via translates items; `ignore-1_20_5-1_21_4-click-items`, `emulate-negative-jump-boost` | `ExploitB` (books) | Crasher is version-free | - |
| 1.21 | Use-item carries the rotation; duplicate packet gone | Via writes a `C06` before each use (`fix-1_21-placement-rotation`, on) | `BadPacketsJ` | `clientUseRotation` | - |
| 1.21.2 | `CLIENT_TICK_END` every tick | Via 5.13+: a status-only flying packet when the tick sent no movement | `TickTimer`, `PacketOrderO`, `BadPacketsR` (native packets only) | `sendsTickEnd`, `skipsTicks`; read before Via (`ViaInputTap`, `clientTickDone`, from 2026-12-28): exact ticks with every Via, PacketOrderF and G, BadPacketsK and KillAuraA behind the movement | - |
| 1.21.2 | `PLAYER_INPUT` with every key | Cancelled by Via unless riding (then a steer packet) | Grim's movement and sprint checks use it on 1.21.2+ servers | Read before Via (`ViaInputTap`, `clientInput`, from 2026-12-22); JumpA, JumpB, InventoryWalkC, PredictionA and RefillA/B judge them | G7 |
| 1.21.2 | Status-only flying also on horizontal collision; boats lerp 3 steps | Passed | `BadPacketsW`, `ReachInterpolationData` | Status-only rule in `CLIENT-1.9.md` | - |
| 1.21.4 | `PLAYER_LOADED`; sword blocks as a consumable | Loaded cancelled; Via gives swords a block-animation consumable, no shield | sprint checks 1.21.4 branch | AutoBlock/NoSlow off for 1.9+ | G8 |
| 1.21.5 | Horizontal cutoff by length; new input normalisation; swords get `blocks_attacks`; minecarts lerp 3 | Via adds `blocks_attacks` to swords | `InputTransformer`, `TeleportData` | `horizontalCutoffByLength`; PredictionA in #222 | - |
| 1.21.6 | Sneak only in `PLAYER_INPUT` | Via sends start/stop sneaking when the bit changes | `PacketOrderH` | Sprint/Shift order off for 1.9+ | G8 |
| 1.21.9 | Velocity as a low-precision vector (15 bits per axis of `ceil(max |v|)`) | Via re-encodes the server's 1/8000 velocity: the client applies a value up to 3.05e-5 per axis away from it (`|v| < 1`), above it about half the time (measured over every 1/8000 step) | `VectorPrecisionConverter` | Velocity uses the 1/8000 value | G2 |
| 1.21.11 | `attack_range` item component; `Mth.sin(double)`; spectators attack without swing | **Via (5.7.0+, `use-1_8-hitbox-margin`, on) gives every item `attack_range` (reach 3, creative 4, margin 0.1)**, which switches the client to the item pick (section 3); an empty hand keeps the normal pick | Grim reads Via's option and widens by the margin | `pickBorder` 0, current yaw, 3.0 for all 1.11+ | **G1** |
| 26.1 | Attack, interact and spectate split; unobfuscated | Via merges them into `C02` (sneak flag from the input) | - | As 1.21.11 | - |
| 26.3 | Swing packet replaced by `PUNCH` (attack and every dig tick); no swing for item use or placing; teleport accept carries the position; entity moves carry their lerp steps | `PUNCH` → `C0A` main hand; Via writes a `C06` (onGround false) after the accept; lerp 3 ticks (allay, mannequin 2) | - | Judged with 26.1's facts | G3 |
| 26.4 | Stepped interpolation start flag; explosions as low-precision vectors | Via: start immediately for servers older than 26.3 | `convertExplosion` | Judged with 26.1's facts | G2, G3 |

Not on this server: elytra, tridents and riptide, maces, wind charges, spears, crystals, anchors, totems, crawling in a
one-block gap (no such items or the 1.8 server sets the player back).

## 3. ViaVersion settings that change what reaches the checks

All read from ViaVersion's `config.yml` and the code that uses them. From 2026-12-22 Cryon reads them once at startup
(`ViaConfig`, `version.ViaSettings`, `clientViaSettings`, G6); no check follows a changed one yet. The 5.13 tick end is
detected by class.

| Option | Default | Effect with a 1.8 backend | Checks it touches |
|---|---|---|---|
| `use-1_8-hitbox-margin` | true (5.7.0+) | 1.21.11+: every item gets `attack_range` with a 0.1 hitbox margin, survival range 3, creative 4 (below) | ReachA-D, HitboxA-D, TriggerBotA (G1) |
| `simulate-pt`, `nms-player-ticking` | true, true | Idle filler packets (dropped, `PlayerContext.idlePacket`) or a direct player tick | Timer, Velocity, combat (handled) |
| `shield-blocking`, `no-delay-shield-blocking`, `show-shield-when-sword-in-hand` | true, false, false | Up to 1.21.3: sword block = off-hand shield; the main-hand use is cancelled unless no-delay | AutoBlock, BlockHit, NoSlow 1.9+ (G8) |
| `cancel-swing-in-inventory` | true | 1.16+: swings with a container open never arrive | BadPacketsH, KillAura with a window (G8) |
| `change-1_9-hitbox`, `change-1_14-hitbox` | false, false | The server's own box of a sneaking 1.9+/1.14+ player is 1.6/1.5 (Bukkit listener) | PredictionA, Phase 1.9+ (G6) |
| `fix-low-snow-collision`, `vine-climb-fix`, `serverside-blockconnections` | false, false, true | Block shapes the client gets | PredictionA 1.9+ (G6) |
| `prevent-collision` | true | No player push for 1.9+ | PredictionA (`ModernBlocks.VIA_NO_PUSH`) |
| `emulate-negative-jump-boost` | true | 1.20.5+: negative jump boost emulated | PredictionA jump (G6) |
| `fix-1_21-placement-rotation` | true | The `C06` before each 1.21+ use | handled |
| `packet-limiter` | on, 800/s, 200/s over 5 s | Via kicks a flood before any check sees it. It counts what it makes of a packet too, so an answer to our transactions counts twice before 1.17 | Crasher (none); `ViaPacketLimit` keeps our own answers out of it |

**The 1.21.11 item pick** (decompiled 1.21.11). With `attack_range` on the item in use or in the main hand,
`LocalPlayer.raycastHitResult` picks with `AttackRange.getClosesetHit`: a ray from the eye along `getHeadLookAngle()`
(current pitch, the head yaw `Player.aiStep` set at the end of the previous tick, as 1.9-1.10 did) from the minimum
range to `maxRange + max(0, deltaMovement · look)`; an entity counts if the ray crosses its box, or the box grown by the
margin, and then the hit point is where the line from that entry towards the box's centre meets the real box
(`ProjectileUtil.getManyEntityHitResult`); the closest hit wins. A block on that ray before every entity is the result,
too. If it finds nothing, the normal pick runs (current yaw, entity reach 3.0, no border). `Minecraft.startAttack` then
sends the attack only if the hit point is within `maxRange + margin` (3.1 with ViaVersion's component) of the eye
(`AttackRange.isInRange`). So with any item: border 0.1, both yaws, and a reach bound that grows with the attacker's own
motion along the look but is capped by the 3.1 hit point.

## 4. What other anticheats do

- **Grim** models every release in one engine (eye heights, collision boxes per version, block shapes, input
  transforms, interpolation steps, teleport rotation, sprint rules). Its 1.21.2+ checks (`TickTimer`, `PacketOrderO`,
  `BadPacketsR/Z`) need the native tick end and input packets, which ViaVersion removes on a 1.8 backend; there Grim
  treats every 1.9+ client as skipping ticks and widens (`canSkipTicks`), including 1.21.2+ clients that Via 5.13 makes
  exact. Its combat on 1.9+ is Reach/Hitbox with that widening and `PacketOrderB`; no click, triggerbot or aim
  statistics.
- **Intave** (README): "the only one able to simulate multiple ticks between the currently sent and previous movement --
  necessary for 1.9-1.20.1 simulation", and its matrix marks 1.9.4-1.21.1 and 1.21.2+ clients as fully supported on a
  1.8.8 server. No method beyond that is public to us (code not read, licence above).
- **Polar**: ViaVersion on the server is supported, on a proxy it is not; ViaFabric and non-vanilla protocol clients are
  unsupported. No method published.
- **Vulcan**: 1.8 to 26.x by its resource title; no method published.

Where Cryon differs: skipped ticks bound per tick instead of a blanket widening, the 5.13 tick end used for exact
1.21.2+ ticks, ViaVersion on a proxy judged, and click/aura/triggerbot rules for 1.9+. Where it is behind: G1, G2 (Grim
has both), and the families still off for 1.9+ (#261).

## 5. What cheat clients do on 1.8 servers

- LiquidBounce nextgen is a 26.x Fabric client. Its combat and movement modules branch on the target version that
  ViaFabricPlus is set to (swing order, criticals, weapon choice, NoFall, sneak, tower, NoSlow): set to 1.8, it joins
  as protocol 47 and sends 1.8 packets in 1.8 order.
- Cooldown-timed auras (Meteor, Wurst) attack every tick on ViaVersion's attack speed 20.
- Crystal, anchor, totem, elytra, mace and spear modules have no items to act on here (end crystals stand in the End
  only), but the packets they send break the same client rules on every server.

**Modern combat modules and the rule each one breaks** (LiquidBounce nextgen's source, Meteor and Wurst module lists;
the client rules from decompiled 1.21.11). A crosshair picks one thing per tick (`Minecraft.tick`: `pick`, then
`handleKeybinds` with every click of the tick), hotbar keys are read before attack and use, and window 0 is clicked only
from a screen.

| Module | Rule broken | Check | On a 1.8 server |
|---|---|---|---|
| CrystalAura: place and break in one tick | An entity and a block in one tick | PacketOrderA | Yes (#306) |
| CrystalAura: attacks the id the next crystal will get | A click on an entity the client was not sent | BadPacketsC | Yes (2026-12-22) |
| CrystalAura: reach, look, several crystals in a tick | Reach 3.0 and the look on the 2 x 2 box, one target per tick | ReachA/B, HitboxA/B | Crystals in the End (2026-12-22) |
| CrystalAura: places through a crystal it did not hit | The crosshair is on the crystal, not on the block behind it | InteractB | Crystals in the End (2026-12-22) |
| CrystalAura: hits from the packet handler, outside the tick | Clicks come only from a tick | BadPacketsK | Yes (#306) |
| CrystalAura: hits every crystal at the same delay | None; a hand's timing spreads | TriggerBotA | Needs a modern server (2026-12-22) |
| CrystalAura: hits and places when it sees the crystal come or go, random delay or not | None; a hand cannot answer within 2 ticks | CrystalAuraA | Needs a modern server (#335) |
| CrystalAura: aims at the exact middle of every crystal, whatever its delays | None; a hand's look spreads by degrees | CrystalAuraA | Needs a modern server (#335) |
| CrystalAura, AnchorAura, Surround, AutoTrap, packet mining: block clicks with a made-up point, hand or number | The point is on the look's ray to a float's last digit, the off hand follows the main hand, predictions count up by one | InteractF | Needs a modern server (#335) |
| CrystalAura, AnchorAura, Surround: turns to the block for its click and back, or keeps the look some ticks | None; a hand's flick speeds up and slows down | ScaffoldD, ScaffoldI | Yes (#752) |
| CrystalAura, AnchorAura: turns, sends the movement packet and clicks after it | Clicks come before the tick's movement packet | BadPacketsK | Yes (#752) |
| CrystalAura: hits a crystal that is gone | A click on an entity the client no longer has | BadPacketsU | Needs a modern server (#752) |
| AnchorAura: aims at the exact middle of the block | None; a hand's look spreads by degrees | AnchorAuraA | Needs a modern server (#752) |
| CrystalAura: turns onto the crystal's centre in one tick | None; a hand's flick takes several ticks | KillAuraG | Crystals in the End (2026-12-22) |
| AnchorAura, BedAura: place, charge and set off in one tick | One block picked per tick, no slot change between two clicks | FastPlaceB, PacketOrderC | Yes (#304, 2026-12-22); beds explode in the Nether and End |
| AnchorAura, BedAura: one click per tick | Look, reach and line of sight to each block | ScaffoldB/C, InteractA, FastPlaceA | Yes (#303, #304) |
| AnchorAura: place, charge and set off within 2 ticks, or always the same ticks apart | None; two hands need 3 ticks and are not that regular | AnchorAuraA | Needs a modern server (#335) |
| Attribute swap, AutoWeapon: switch, hit, switch back in one tick | A slot change after a click of the same tick | PacketOrderC | Yes (#306, 2026-12-22) |
| Auto stun slam: axe, hit, mace, hit in one tick | A slot change between two clicks of a tick | PacketOrderC | Needs a modern server (#754) |
| Mace, breach and attribute swap macros: the weapon away so many ticks after each hit | None; a hand is not that regular | AutoToolC | Needs a modern server (#754) |
| AutoTotem, AutoArmor, Refill, inventory cleaner | Window 0 clicked with no screen open | RefillA, InventoryWalkC (1.21.2+), RefillB (1.9+) | Yes (2026-12-22) |
| AutoTotem: opens the inventory for a tick and swaps a totem | The cursor starts in the middle of the window; the mouse needs time to a slot | RefillB (1.21.2+) | Needs a modern server (#752) |
| AutoTotem, Offhand, AutoDoubleHand: a new totem in a hand within 2 ticks of a pop, or always as many ticks after it | None; a hand needs 3 ticks and is not that regular | AutoTotemA | Needs a modern server (#372) |
| AutoTotem, Offhand: looks for a totem by the item, whatever it waits | None; a hand sees no difference to a look-alike | AutoTotemB, AutoTotemC (1.21.2+) | Needs a modern server (#816, #940) |
| MaceKill: a fall made up in the tick of the hit | One movement packet a tick | PacketOrderF (1.21.2+), TimerA | Needs a modern server (#754) |
| MaceKill over several ticks: up in one, back in the next | Movement no input gives | PredictionA | Needs a modern server (#754) |
| MaceKill: a landing not told, so two falls add up | On the ground where the move ends on it | GroundSpoofB, PredictionA | Needs a modern server (#754) |
| TPAura, ElytraTarget | Movement no input gives | PredictionA, ReachA | Elytra need a modern server |

On a modern server (#307) the engine feeds the same events: `serverSpawnObject` for crystals, the client's own keys and
tick ends without ViaVersion. What needs new server facts there (anchor charges, attribute-based reach)
belongs to that engine's combat phase.

Cheat clients built this way reach this server as protocol 47 and meet the full 1.8.9 rules; the 1.9+ branches matter
for everyone on a native 1.9+ client through ViaVersion, cheating or not.

## 6. ViaFabricPlus as protocol 47

Emulated for a 1.8 target (its `features/v1_8` and older mixins): swing before attack, the 10-tick miss penalty,
pick radius 0.1, motion cutoff 0.005, no entity push, a movement packet every tick, the 1.8 position interpolation of
other entities, the sine index up to 1.21.9, the 1.12.2 view vector and the 1.13.2 sensitivity slider values; each of
its per-release movement fixes applies to every older target too.

Not emulated (no mixin found): the mouse turn arithmetic (1.13+ `MouseHandler` multiplies in doubles where 1.8 uses
floats), and whatever else a 1.21 tick does differently that no mixin covers. A legit player on ViaFabricPlus is judged
as 1.8.9 with mitigation and bans, so any inexact emulation is a false-positive risk for the aim checks and PredictionA
(G4). Nothing in the protocol names ViaFabricPlus; it sends the mod loader's brand.

## 7. Gaps, by priority

Owners: "1.9+ thread" = the `team-1` thread of #261 (every family on 1.9+), "team-4" = its areas in `AGENTS.md`.

**P1: false positives on clients judged today**

- **G1. Reach/Hitbox for 1.21.11+: the item pick ViaVersion switches on.** With `use-1_8-hitbox-margin` (default on
  since ViaVersion 5.7.0) every item a 1.21.11+ client holds carries `attack_range`, and the client picks as described
  in section 3 (border 0.1, the previous tick's yaw, reach growing with its motion, hit point within 3.1), where
  `Protocols.pickBorder` assumes border 0, the current yaw and 3.0. Needs: that pick as a version branch in
  `AttackGeometry` and `TriggerCheck` (the attacker's motion bounds the extra reach), the option taken as on unless the
  server's ViaVersion says otherwise (G6). Owner: 1.9+ thread (Reach/Hitbox geometry).
- **G2. Velocity for 1.21.9+: low-precision velocity.** The knockback the client applies is the server's value
  through a 15-bit vector (up to 3.05e-5 per axis off); VelocityA's launch bound allows 1e-6 above it. Needs: the
  expected velocity rounded the way ViaVersion and the client do for 1.21.9+ (26.4+: explosions too). Owner: team-4
  (Velocity).

**P2: correctness of facts and setups**

- **G3. 26.2-26.4.1 clients are judged with 26.1's facts.** 26.3 replaced the swing packet (`PUNCH`), dropped swings
  for item use and placing, moved the teleport answer and changed entity interpolation; ViaVersion maps each back.
  Needs: read the decompiled 26.3 and 26.4.1 clients, confirm Reach (lerp), KillAuraA and AutoClicker (punch per
  attack and miss), and add the facts to `Protocols` and `CLIENT-1.9.md`. Owner: 1.9+ thread.
- **G4. Legit modern clients behind ViaFabricPlus.** Judged as 1.8.9 at full strictness. Needs: a legit trace of a
  1.21.x Fabric client with ViaFabricPlus on the server (PvP, bridging, 5-10 min) replayed through the corpus; then
  decide per check whether the emulation differs. Owner: needs a trace from the owner; then the 1.9+ thread.

**P3: coverage and setup (the families off for 1.9+ in #261)**

- **G6. ViaVersion's settings (section 3) as one snapshot** read at startup and handed to the checks, for servers that
  change a default (G1 can assume the default until then; G8 and PredictionA's 1.9+ branches use it later). Done
  2026-12-22: `ViaConfig` reads them, `PlayerContext.viaSettings()` has them per translated session (trace record
  74). Open: the checks that follow them (G1, G8, PredictionA).
- **G7. 1.21.2+ key state.** ViaVersion drops `PLAYER_INPUT` on a 1.8 backend. Read before ViaVersion's decoder, it
  gives PredictionA, Sprint, NoSlow and InventoryWalk the exact keys of 1.21.2+ clients, more than Grim has on a 1.8
  server. Done 2026-12-22 as data (`ViaInputTap` in front of `via-decoder`, `clientInput`, trace record 73,
  `KeyInput.inputKeys()`, `docs/CLIENT-1.9.md`). The 1.21.2+ branches of JumpA and InventoryWalkC use
  them (2026-12-22, `checks/jump.md`, `checks/inventory.md`), and from 2026-12-28 JumpB, VelocityE and I
  (`checks/velocity.md`), and PredictionA (`checks/input-rules.md`: movement by other keys than reported, sprints that no
  key started; NoSlow and KeepSprint are its rules).
- **G8. Facts for the families still off**, per #261 part: AutoBlock/BlockHit/NoSlow (shield in the off hand up to
  1.21.3, sword consumable on 1.21.4, `blocks_attacks` from 1.21.5, `no-delay-shield-blocking`), inventory families
  (no open status from 1.12, swings cancelled in containers from 1.16), Sprint/Shift/WTap (sneak from the input from
  1.21.6, no sprint start while sneaking from 1.14), Scaffold/Interact (no placing swing from 26.3). Owner: 1.9+ thread
  (#261 parts 4-7).
- **G9. Teleports for 1.9+**: the 1.19.3 unwrapped yaw and ViaVersion 5.13.1's `C04` answer for mounted 1.21.2+
  clients. Owner: 1.9+ thread (#261 part 7).

No gap needs a new check family; G1, G2 and G3 are model corrections inside existing checks.

## Traces needed

- A legit 1.21.x Fabric client with ViaFabricPlus (protocol 47), PvP and bridging (G4).
- A legit 1.21.11+ client through the server's ViaVersion fighting with a sword, close to the edge of reach (G1).
- A legit 1.21.9+ client taking knockback on flat ground (G2).
- Any 26.3+ client in PvP (G3).
