# Modern servers: one engine per server version

Status: **design, accepted by the owner (2026-12-22)**, built in the phases of §5. Claim and progress: #307.

Cryon runs on PaperSpigot 1.8.8 today, with 1.8.9 clients (and 1.7 and 1.9+ clients through ViaRewind/ViaVersion).
This document is the plan for running the same anticheat on modern servers (Paper 1.20-1.21.x and 26.x first,
then older modern servers), the way Grim runs on 1.8-26.x, without giving up anything on 1.8.8.

## 1. Rules

1. **1.8.8 stays the primary and strictest target.** Its behaviour stays bit-identical (corpus, simulator, red team,
   Grim benchmark and live test unchanged) and its hot paths get no extra work.
2. **One engine per server, chosen once at startup.** The plugin reads the server version in `onEnable` and builds
   one `ServerEngine`. Nothing branches on the server version per packet or per tick. Classes of the engine that was
   not chosen are never loaded, so every call through the engine interface has a single implementation in the JVM and
   HotSpot inlines it (class hierarchy analysis): the abstraction costs nothing at run time.
3. **One core, one contract.** `ConnectionEvents` stays the only way the server's and the client's packets reach the
   checks, and traces keep recording exactly that. A modern engine translates the modern wire into it. What the core
   must know about the server arrives as a contract fact, recorded in traces like `clientVersion`.
4. **Unknown is never judged.** A block, item, entity or mechanic the engine does not model yet makes the tick
   uncertain (`BlockStates.UNKNOWN`, as `ModernBlocks` does for 1.9+ clients today), never a flag.
5. **Exact before broad.** Each modelled modern fact is proven against the vanilla code of that release (the physics
   oracle, `docs/PHYSICS-ORACLE.md`; from 26.1 Mojang ships unobfuscated jars), not copied on trust.
6. **Grim (GPL-3.0) is a reference for server-side data**: block shapes, entity sizes, what ViaVersion does to old
   clients. Copied code follows the usual rule (original copyright line, `CREDITS.md`). The checks stay Cryon's own
   and stricter.
7. **Performance is designed in, not added later**: no per-packet allocation, array lookups instead of maps in hot
   paths, tables built once at startup, the world read on the main thread without allocating.

### Where it is in the code

- One `ServerEngine` per server, chosen once at startup (`engine/ServerEngines`): `LegacyEngine` for 1.8.8, `ModernEngine`
  (source set `modern`, Java 17, its own `ModernIn/OutboundBridge`) with `-Dcryon.modernServer=true`. Checks:
  `ModernCheckSet`; what a flag stops is the same as on 1.8.8 (`docs/CLIENT-1.9.md`). Staff's side is the same class on both, `StaffTools`; the menu's items are named
  per release in `menu/Icon`.
- `/tick rate`: `TickRate`. Own reach, size and pose: `ModernSelf`; others': `serverEntityPose/Attribute` →
  `TrackedPlayer`, positions in 1/4096 and doubles. Server rotations without a teleport: `ServerTurns`.
- Blocks: `BlockTable` (the server's own shapes, ids from 4096). What the client sees: `BlockFeed` → `ClientBlocks`, read
  in `BlockService.drain` through `ClientWorld` (= `BlockView` + `PredictionWorld`).
- The server's protocol reaches the core as `serverVersion` (trace record, absent = 1.8.8;
  `PlayerContext.serverProtocol()`, read when checks are attached, never per packet).
- Fuzzers: `PacketFuzzTest.modernServer`, `ModernBridgeFuzzTest`.

## 2. What assumes a 1.8 server today

The Bukkit API is the small part. The wire protocol, the block and entity data model and the server's own rules are
the large parts.

### 2.1 Bukkit API (executable inventory)

`ServerApiGuardTest` reads every class file of `platform-spigot18` and checks each Bukkit type and member it uses
against the Spigot API of 1.17.1 (the oldest modern server planned) and 26.4.1 (the newest): missing there, only
working for pre-1.13 ids and data there (`Material.getId`, `Block.getData`, `org.bukkit.material`), or a class that
became an interface (`InventoryView`) or the other way round. `platform-spigot18/src/test/resources/server-api/legacy-only.tsv`
lists every such use; it may shrink, never grow. Classes in `com.rajozost.anticheat.spigot.engine.legacy` are exempt,
because only a 1.8.8 server loads them. On 2026-12-22, 110 uses in 13 classes:

| Class | What it uses | Replaced by |
|---|---|---|
| `BukkitBlockView`, `BukkitMotionView`, `BukkitPredictionWorld`, `WallService`, `TraceBlocks`, `DigTargets` | `World.getBlockTypeIdAt`, `Block.getTypeId`/`getData`, 1.8 `Material` names, y in 0..255 | The engine's world reader (§3.5) |
| `ItemUseKinds`, `ClientBlockChanges`, `DigTargets` | `ItemStack.getTypeId`, 1.8 item names, `Enchantment.DIG_SPEED` | Canonical item ids (§3.7) |
| `BukkitPredictionWorld` | `PotionEffectType.FAST_DIGGING` | Canonical effects (§3.7) |
| `VelocityProbe` | `STATIONARY_WATER`, `WEB` | Engine method |

Reflection into the server, which the test cannot see: `PistonBlocks` reads CraftBukkit 1.8's anonymous `val$moved` list, `EspShield` reflects the tab name's Adventure type,
`AntiCheatPlugin.viaTickEnd` probes a ViaVersion class. All have fallbacks; the modern engine gets its own.

`plugin.yml` has no `api-version`, so a 1.13+ server would load Cryon as a legacy plugin (Bukkit's
`Commodore` rewrite of every `Material`). The modern engine needs `api-version` set, which 1.8.8 ignores; that is
also why the 1.8 names must live only in classes a modern server never loads.

### 2.2 Wire protocol

`InboundBridge`, `OutboundBridge`, `EspShield`, `Pinger`, `Session` and `HitHold` decode the 1.8 wire through
PacketEvents and write `ConnectionEvents`. PacketEvents gives one wrapper per packet for every server version, but
the packets themselves change. With ViaVersion on the server, PacketEvents sees the server's format, whatever the
client speaks. Differences that reach Cryon's code (marked **[verify]** where not yet read in the vanilla code):

| Release | Change | Where Cryon depends on the 1.8 form |
|---|---|---|
| 1.9 | Entity moves are 1/4096 deltas, spawns and teleports absolute doubles | Contract positions are 1/32 fixed point (`serverEntityRelativeMove`, `serverEntityTeleport`, `serverSpawnPlayer`); `TrackedPlayer`, `EntityTracker`, `GuardCloneChecks`, `WTapChecks` |
| 1.9 | Teleports carry an id, the client answers `TELEPORT_CONFIRM` | `TeleportQueue` matches answers by position; `SetbackGovernor` assumes 1.8's "moves ignored until one matches" |
| 1.9 | Use item (`USE_ITEM`) split from block placement, hands, off hand | `PLACE_FACE_USE_ITEM` (255) in `InboundBridge`, `ItemUseKinds`, NoSlow, AutoBlock |
| 1.9 | `MAP_CHUNK_BULK` gone; riding through `SET_PASSENGERS`; `VEHICLE_MOVE` | `BlockSync` chunk following, `RidingTracker` |
| 1.12.2 | Keep-alive ids are longs | Already long in the contract |
| 1.13 | Block states flattened into one global id per state | Every block id in the contract (`traceBlock`, block changes) is `id << 4 \| data` |
| 1.14 | Poses (swimming, crawling) change boxes and eye heights | Target boxes, `AttackGeometry` |
| 1.15 | Spawn packets no longer carry metadata | `spawnFlags` in `OutboundBridge`, `EspShield` |
| 1.17 | `WINDOW_CONFIRMATION` gone: `PING`/`PONG` | `Pinger`, `Session.nextTransaction`, `LatencyTracker` (ids, windows) |
| 1.17/1.18 | World height per dimension (overworld −64..319) | y in 0..255 in the platform readers (the core's block keys already hold y in −2048..2047) |
| 1.19 | Dig and use packets carry a sequence; `BLOCK_CHANGED_ACK` | `BlockSync`, `ClientBlockChanges` (the ack makes the client's predicted blocks exact) |
| 1.19.3 | `PLAYER_INFO` split into update and remove | `EspShield`, tab-list pseudonyms |
| 1.19.4 | `BUNDLE` delimiters around spawn groups | `Pinger` must not write a ping inside a bundle |
| 1.20.2 | Configuration phase (also re-entered later); `SPAWN_PLAYER` gone; chunk batches | Session start, latency (no pongs while configuring), `OutboundBridge` |
| 1.20.3 | `TICKING_STATE`/`TICKING_STEP` (`/tick rate`, freeze) | Timer, Blink, FakeLag and every check that counts 50 ms ticks |
| 1.20.5 | Item components; attributes `entity_interaction_range`, `block_interaction_range`, `scale`, `step_height`, `gravity`, `jump_strength` | Reach uses 3.0 and the 1.8 box; PredictionA's constants |
| 1.21.2 | `CLIENT_TICK_END` every tick; `PLAYER_INPUT` keys; flying flags byte; `ENTITY_POSITION_SYNC`; teleports with relative velocity | Already read for 1.21.2+ clients before ViaVersion (`clientTickEnd`, keys, #271); arrive natively on a modern server |
| 1.21.4 | `PLAYER_LOADED` after join and respawn | Join grace periods |
| 1.21.5 | Hashed item stacks in window clicks | `clientClickedItem` |
| 1.21.6 | Sneak only through `PLAYER_INPUT` **[verify]** | `ACTION_START_SNEAKING` in the contract |
| 1.21.9 | Velocity packed (`LpVec3`) in velocity and spawn packets **[verify]** | `serverEntityVelocity` takes the 1.8 short/8000 form |
| 26.1 | Unobfuscated server jar, Java 25 | Reflection names (§3.5) |

Entity metadata indices move between releases (health, flags, pose); PacketEvents does not abstract them, so the
engine owns an index table per release.

### 2.3 Blocks, items, entities in the core

- **Blocks.** Every block in the core is the 1.8 state `id << 4 | data` (`BlockStates`, `BlockShapes`, `RayShapes`,
  `BlockHardness`, `LegacyBlocks`, `ModernBlocks`, `ClickedBlocks.unpickable`, `ClickEffects`, the trace records).
  `BlockStates.either` packs a second state in bits 16-27, so states are 12 bits.
- **Items.** Item ids are 1.8 ids (`clientClickedItem`, `traceUsedItem`, `DigTargets`, `ItemUseKinds`;
  `getId(ClientVersion.V_1_8)` in the bridges).
- **Entities.** Mob types are 1.8 legacy type ids (`serverSpawnMob`, `MobSizes`, `MobHulls`); object entities
  (boats, minecarts, crystals) are not tracked.
- **Effects, enchantments, attributes.** 1.8 potion ids in `serverEntityEffect`; Depth Strider, Knockback,
  Efficiency read through 1.8 Bukkit names; movement speed through `serverMovementSpeed`.

### 2.4 The server's own rules the checks rely on

These are server behaviour, not client behaviour, so a modern server changes them even for the same client:

| Rule on 1.8.8 | Checks | Modern server |
|---|---|---|
| The player ticks once per flying packet (`PlayerConnection` runs `EntityPlayer` per packet) | `TimerA` drop of excess ticks | Ticks per server tick: timer gives no extra eating, drawing or regeneration; the drop is not needed |
| Moves are ignored until one matches the teleport | `SetbackGovernor`, BadPacketsM | Moves ignored until the teleport id is confirmed |
| Sprint knockback once per sprint start | WTap, KeepSprint | Also needs an attack charge above 0.9 |
| Hurt resistance halves damage, 10 ticks | HitSelect | Same timer, plus attack charge and sweep |
| No attack cooldown, sword blocking | KillAura, AutoBlock, BlockHit, AutoClicker | Cooldown, shields, sweep, crits rules |
| Spigot 1.8.8's own limits (chat, window clicks) | Crasher | Other limits and other crash bugs |

### 2.5 Already version-aware (reused unchanged)

The client side is already modelled per release (`C/version/Protocols`, `docs/CLIENT-1.9.md`): 1.9+ movement as
version branches in `PlayerPhysics` (#222), exact entity interpolation per client release (#280, #297), 1.9+ aim,
click and combat branches (#197, #265, #294), 1.21.2+ keys and tick ends (#271). On a modern server these branches
serve the native clients; the modern engine only has to feed them the modern server's data.

### 2.6 Tests and tooling

`TestServer` (live test) and the physics oracle run Paper/Spigot 1.8.8 only; the live bots speak protocol 47;
`PacketFuzzTest`, the simulator and the red team generate 1.8 server traffic. Each needs a modern counterpart before
a modern server is called supported.

## 3. Design

### 3.1 Engine selection

```
AntiCheatPlugin.onEnable
  ServerEngines.select(PacketEvents server version)   // once
    1.8.8           -> LegacyEngine     (today's code, unchanged)
    1.20 .. 26.x    -> ModernEngine     (loaded by name: Class.forName, never linked from common code)
    anything else   -> refused with a clear message (as today for non-1.8 servers)
```

`ServerEngine` hands out everything that depends on the server: the packet bridges, the ping packet factory, the
world readers (`BlockView`, `PredictionWorld`, `MotionView`), block, item, entity and effect mapping, and the server's
rules (§3.4). Common code (`CheckService`, `Session`, `MainTick`, commands, services) only talks to the interface. Hot paths call the engine through `final` fields; with one implementation loaded the JIT
inlines the calls.

### 3.2 Modules and Java versions

- `platform-spigot18` keeps the common plugin code and the 1.8.8 engine, compiled to Java 8 against spigot-api 1.8.8.
  1.8-only classes move into `spigot.engine.legacy` as they are touched; until then the guard's list names them.
- The source set `modern` in the same module holds the modern engine (`spigot.engine.modern`), compiled with
  `--release 17` against spigot-api 1.17.1 (the oldest planned API; the guard also checks the newest, and allows it no
  1.8-only use at all). It goes into the same jar and is loaded by name (`ServerEngines`), only on a modern server,
  which runs Java 21 or 25, so Java 8 servers never see Java 17 bytecode. One jar for every server.
- Packet bridges are separate classes (`ModernInboundBridge`, `ModernOutboundBridge`), not branches in the 1.8.8
  ones, which read several packets straight from their 1.8 bytes.
- Until it runs the whole plugin, the modern engine starts only with `-Dcryon.modernServer=true`, with the checks of
  `ModernCheckSet` (`CheckRegistry.MODERN_CHECKS`), the setbacks and refused hits of their flags, and what staff use (`StaffTools`: `/cryon`, the
  menu, replays, telemetry; not `/cryon play` and `lasthit`); without
  the flag the plugin refuses a modern server, as before, and never loads PacketEvents there (its handler on the
  server's channel would outlive the disabled plugin, and nobody could join).
- `plugin.yml` has `api-version: '1.13'` (§2.1); 1.8.8 ignores it.

### 3.3 The contract

What maps onto existing events: pings and pongs onto `serverTransaction`/`clientTransaction` (window 0, the same
negative id range); 1.21.2+ tick ends (`CLIENT_TICK_END`: a tick without movement becomes a status-only flying packet, as from ViaVersion
5.13+), keys and use rotations onto the events that already carry them for 1.21.2+ clients on 1.8.8.

New facts and records, each with a trace record, viewer entry and replay support, added in the PR that first needs
it (signatures are decided there):

| Event | Why |
|---|---|
| `serverVersion(protocol)` | Before every other record, like `clientVersion`; absent means 1.8.8, so every existing trace replays as before |
| Exact entity positions (`serverEntitySpawn`, `serverEntityDelta` in 1/4096, `serverEntityPosition` in doubles; done for players) | 1/32 loses the precision modern clients see; the tracker keeps blocks in doubles (1/32 is exact in them, so 1.8.8 is unchanged) |
| The steps of a move (`serverEntityStep`, before the move or position it belongs to, and `serverEntityStartsAtOnce` before the first of them; done for players) | A 26.3+ server says how the entity got there and in how many ticks, and 26.3+ clients walk that queue; other clients go to the last step |
| Pose and attributes (`serverEntityPose`, `serverEntityAttribute`: reach and scale; done for players) | They decide the box, the eye and the reach of a hit; the server states them, the client applies them at known points |
| The player's own state (done): six more attributes for the own player (sneaking speed, water and movement efficiency, gravity, jump strength), its speed by modifier id, effects from id 1, abilities both ways, `serverOwnMotion` (a velocity or a push as doubles), `serverSelfUse` (the use byte: item in use, off hand, spin), `serverRocket` (a rocket that carries the player's glide), the shared flags' swim and glide bits | What the movement engine starts from. A 1.21.9+ server rounds a motion before it is sent, so it is taken as it came; from an older one it is rounded as ViaVersion rounds it. KillAuraE knows from the use byte when the server ends or starts a use |
| Teleport id and confirm (`serverTeleport`, `clientTeleportConfirm`; done) | `TeleportQueue` matches by id, exact. 1.21.11's `handleMovePlayer` sends `ACCEPT_TELEPORTATION` and its position (on ground false) right after it, wherever it stands; the server numbers each join's teleports from 1. From 26.3 both are one packet, handed on as the two |
| Configuration start/end (done, no event) | The server takes the player out of the world and joins it again (new entity id, teleports numbered from 1), so the session ends at `CONFIGURATION_ACKNOWLEDGED` and the join starts a new one; no ping is sent in between |
| Tick rate and steps (`serverTickRate`, `serverTickSteps`; done for Timer) | The client ticks every `max(50 ms, 1 s / rate)`, 50 ms while frozen (1.21.11's `getTickTargetMillis`); `latency/TickRate` keeps both lengths until the change is proven applied |
| Clicks, digs, item uses, windows (done, on the 1.8 events) | `USE_ITEM_ON` with the main hand is a 1.8 block click (`clientBlockPlace` with the face, then `placeTarget`; `traceUsedItem` now before both), `USE_ITEM` a 1.8 item use. Items keep their numeric ids (`NumericItemIds`; `ITEM_MODERN` for those without one) |
| The off hand (`clientOffhand`; done) | One right click tries the main hand, then the off hand. Its packets are events of their own, never clicks: uses, uses on a block or entity, its swing, the key that swaps the hands |
| Block sequence ack | The client's own predicted block changes end exactly at the ack |
| Object entities (crystals: `serverEntitySpawn` with `SPAWN_END_CRYSTAL`, done; boats at rest: `RestingBoats`, done; minecarts) | Collision and crystal hits |

### 3.4 The server version in the core

`serverVersion` sets `PlayerContext.serverProtocol()` once per session. Checks read it when they are attached
(`CheckRegistry.attach`), not per event: a check whose rule does not exist on that server is not registered, and a
check whose rule differs gets its variant chosen in its constructor. The 1.8.8 path stays exactly what runs today.

### 3.5 Blocks and the world

**Canonical states.** The core keeps one `int` per block. On 1.8.8 it is `id << 4 | data`, as now. A modern engine
maps each server state (its global id) to the state the client in question collides with:

- **Clients of the server's own release or newer** (built, phase 3): the server itself knows its blocks. `ServerBlocks` asks
  each of its some 30,000 block states once at startup for everything the checks read (collision boxes, outline,
  friction, speed and jump factors, fluid, climbing, stuck-in-block, ...) and gives equal ones the same state of a
  `BlockTable`: some 1,500, numbered from 4096 up, above the 1.8 states, whose path does not change. No table to write by
  hand or to keep up to date: a new release's blocks are right the day it comes out, also those that a datapack or a fork
  adds. A shape that depends on more than the state (a moving piston, a shulker box, bamboo's offset) is `UNSURE`: never
  judged.
- **Clients of another release** (built, phase 6): the same table. A newer client has every block of the server, and an
  older one is shown one of its own for each: ViaBackwards' mapping data says which, ViaVersion's which of the server's
  blocks that one is (`ShownByVia` asks both, once per release at startup). A block is to every release what it is to the
  server, but for some that a release changed (`ReleaseChanges`: soul sand and farmland, which push nobody out up to 1.16.1, the sides of leaves
  and soul sand, the outline of fire and redstone wire in 1.16, the end portal's outline in 1.17, pink petals' outline and the chorus flower's
  sides in 1.20.2, the dragon head's outline in 26.3; honey's sides and the water in copper grates in 26.4), for which the table has both. `ClientView` puts the two together, and
  all that reads the server's packets or its world for a client goes through its view (`PacketBlocks.seenBy`). Checked
  with ViaVersion's own data in all 156 pairs of the releases from 1.20.6 to 26.4.1; `clientOracleTest` compares the
  blocks of every release's client with the next one's, so a new release that changes one is found. With ViaVersion on a
  proxy nothing here says what an older client is shown for a block it has not: those (`blocks-since.txt`, which the same
  test holds to each client's own list) are not known to `ClientView` (`NewerBlocks`), all others are themselves.

**ViaVersion on a proxy** (Velocity). The server sees every client as one of its own release until the proxy names
the client's own a moment after the join (`ClientVersions`, `docs/checks/client.md`). The checks run from the join, since
much of what they know the server says only once; their violations are held. When another release is named, the session
takes its rules and its view of the blocks, the checks that do not judge that release are taken out (`ModernGates`),
every buffer is emptied, and violations count again once the client has answered something sent after the naming, a
second later at the earliest. ViaBackwards on the proxy tells a 1.21.6+ server by a timer of its own when a client before
1.21.2 sneaks: late, and nothing of a short tap (`SelfState.sneakLate`). Clicks are then tried from both eye heights, and
PredictionA tries a tick with the key held and not, in it and in the one before (`StartSearch.turn`).

**Clients before 1.17** know no ping. ViaBackwards on the server answers ours in their place, at once, unless it is told to
pass them on as the window transactions these clients answer (`handle-pings-as-inv-acknowledgements`, or the system
property that `ModernEngine` sets before the first player joins, as Grim does): it then takes ids that fit into a short, which ours
do. ViaBackwards on a proxy cannot be told from here, so nobody knows what such a client has: only the checks that need no
answer judge it (`ModernGates.answers`). Their world has 256 blocks: what the server has below y 1 and from 256 on is
unknown to them (`Protocols.seesHeight`).

**Reading the world.** Bukkit's `getBlockData` allocates a wrapper per call. The modern reader binds
`MethodHandle`s once at startup to the vanilla level (`ServerLevel.getChunkSource().getChunkNow`, the chunk sections,
`Block.BLOCK_STATE_REGISTRY.getId`): a loaded check, two array reads and an identity-map lookup, no allocation, main
thread only (inside `ParallelDrain` as today). Paper runs Mojang's names from 1.20.5 and every server is unobfuscated
from 26.1. Paper before that runs on Spigot's names, but carries the table from the one to the other in its own jar
(`META-INF/mappings/reobf.tiny`): `ServerNames` finds every class, method and field by Mojang's name on both, once at
startup, so one reader covers Paper 1.20+ and all 26.x servers. Spigot before 26.1 has no such table. Where no reader
binds, the world checks are not judged; the rest still runs.

**Servers before 1.20.5** have no attributes for reach, size, steps, falls, jumps and digging speed: they are the
client's own numbers. To a 1.20.5+ client ViaVersion tells some of them itself (its reach in creative, no jump for a
negative Jump Boost), which `ViaAttributeTap` reads as it does those of 1.21. Enchantments are a list in an item's tag,
which the server also changes in place, so `Armor` compares its contents too. `/tick` came with 1.20.3, the
configuration phase with 1.20.2. A server can send a player back to that phase, whose client has none of the game's packets
and loses its connection to one: whatever Cryon writes itself asks `ServerEngine.plays` first.

**What the client sees.** The differences are followed instead of a copy of every chunk per player, which is where Grim
spends its memory. On 1.8.8 that is `BlockSync`; on a modern server `ClientBlocks` (core), one per connection, fed by the
network thread:

- what the server sent (`sent`, `chunk`, `unload`), each with the transaction before it: once the client has answered a
  later one it has it for certain, and between the two it has the old or the new state (`BlockStates.either`);
- what the client did itself (`BlockFeed` resolves its digs and clicks as the client does, `act`): from 1.19 a client keeps
  its own prediction until the server's answer (`ClientboundBlockChangedAckPacket`), then shows what the server had sent
  meanwhile (`BlockStatePredictionHandler`). A click is about the block the client saw: the world may already hold one
  that is sent a moment later, so what a check last read in the cell comes before it, and where nobody had read it the
  drain settles it once all is told (`LATE`);
- a client before 1.19 keeps nothing to itself (`ClientBlocks.keeps`): it shows what it did or was told last. What the
  server refuses without a word, or never told of, it goes on showing, so that is unknown and sent again (`takeAgain`).
  Its digs and clicks have no numbers, and ViaVersion gives all of them 0: `ModernInboundBridge` writes ours into the
  packet before the server reads it, and ViaBackwards keeps the server's answer from the client;
- when the server has handled such a click is its own word, the number it is about to answer with
  (`World.handled`), and only then is its world the outcome. Where somebody else changed a block beside it in that same
  tick (`apart`), or another block than the client's stands there, a fence need not have joined the same on both sides:
  not known until the answer;
- what the server shows to one player alone, and blocks its own packets are late for.

The world is read once per tick, before the server changes any block, by `BlockService` in the drain lanes: a cell without
a pending change is the server's own. The network threads write what the main thread sent a moment later, so at the end of
each tick a line is drawn on every event loop, and a session is judged only if its loop has crossed it; otherwise its ticks
wait for the next drain. `ClientBlocks` may say that it does not know a cell; it may never rule out what the client saw.
That is what its tests hold it to, tick by tick and cell by cell: a simulation of both sides, and two clients on a real
Paper 1.21.11, 1.21.1 and 26.3, the last two through ViaVersion (`LiveModernBlocksTest`).

### 3.6 Entities

Players keep their tracking (#280), in 1/4096 units. Mobs, boats and what others ride have one box each around every place
the client may show them at (`Bodies`), with the server's own size for the type, including `scale` (1.20.5+): enough for
their pushes and for hits on them, at one look-up an update. A boat that rests is also a box the player cannot walk
through and can stand on (`serverEntityBoat`); one on its way leaves the ticks it may touch unjudged. End crystals are tracked as mobs.
What a client sits on and steers it moves itself: the plugin's `Vehicles` tells the core what it is (`serverVehicle`), and
VehicleA-C judge its moves ([vehicle.md](../checks/vehicle.md)).

### 3.7 Items, effects, enchantments, attributes

Canonical ids: the 1.8 id where one exists (`ClientVersion.V_1_8` in PacketEvents), new ids above for modern items.
The modern engine reads effects, enchantments and attributes through registry keys once per change, never by
name per tick. Reach takes the client's interaction range from the attribute the server sent (1.20.5+), so a server
that changes it does not cause false flags or a hole.

### 3.8 Traces, replay, simulator

Modern traces carry `serverVersion`. `traceBlock` records the server's raw state on a modern server; replay maps it
with the same tables, which live in a module without Bukkit or PacketEvents runtime dependencies (generated at build
time from PacketEvents' data), so a mapping fixed later also fixes old traces. The simulator, red team and fuzzer
get a modern-server mode in phase 2.

### 3.9 Performance: what is measured

- 1.8.8: JMH budget per check family unchanged (`jmh-budget.properties`), `PerfGuardTest`, `ServerLoadTest`, and
  `LivePerfTest` on Paper 1.8.8 before and after each phase.
- Modern: the same suites on the modern engine: JMH for the bridges and the table lookups, `LivePerfTest` on modern
  Paper, `ServerLoadTest` with modern traffic.
- Rules enforced in review: no `ServerVersion` comparisons outside engine selection and check attachment; no
  allocation in the readers and bridges beyond what 1.8.8 does today.

### 3.10 Where Cryon goes beyond Grim

- One engine chosen at startup instead of server-version comparisons spread through the code.
- The server's world plus tracked differences instead of a chunk copy per player.
- Old clients on modern servers judged against the blocks ViaVersion actually sent them.
- Movement proven tick for tick against Mojang's own code per release (physics oracle).
- Combat checks that are already deeper than Grim's (`docs/research/other-anticheats.md`, `GrimBenchmarkTest`).

### 3.11 Hot swap (CultAC): not now

CultAC (GPL-3.0, a Grim fork for Paper 1.21.2+) has a loader plugin that runs the anticheat as a separate runtime
and swaps it for a new build while the server runs (`/cult update`, checked by sha256; the old runtime drains).
Not built here, by the owner's decision (2026-12-22): selecting an engine per server needs no class loader, a swap
drops every session's state (latency history, buffers) for a blind moment, class-loader leaks through netty handlers
and threads are hard to rule out, every swap warms the JIT up again, and loading code at run time is a supply-chain
risk. The design keeps it possible: the engine is chosen in one place, all state lives in objects owned by the
plugin instance, `onDisable` already leaves no threads or handlers behind (3× `/reload` in the live test), and
`ConnectionEvents` is the seam a loader could keep while swapping what is behind it.

### 3.12 1.8 clients

A 1.8 client on a modern server still runs 1.8's own code, on what ViaVersion, ViaBackwards and ViaRewind make of the
server's packets. So it is not judged by the modern engine, but as on a 1.8.8 server, by what is on its own side of them:

- `ClientWire`: two handlers around Via's own, where each buffer is one packet of protocol 47. The bridges of a 1.8.8
  server (`InboundBridge`, `OutboundBridge`) read them unchanged, and what Cryon writes to such a client goes out there
  too, in its own words (`WireUser`). `OldClients` holds these bridges and the drains behind them. A 26.4 server turns
  the compression on after the login: Via then moves its handlers, and `ClientWire` goes with them.
- `ServerEngine.forClient` gives such a session its own engine, `OldClientEngine`: this server with its blocks and items
  in 1.8's numbers. Bukkit's side of the checks asks it as it asks `LegacyEngine` (`NumericBlocks`).
- What a block or an item looks like to a 1.8 client is not written down here but asked of the Via plugins that run
  (`ViaClient`, a client who is not there): each block state and item goes through them once at startup (`OldBlocks`,
  `OldItems`), so it is right for every release of theirs.
- Only with the three plugins on the server itself. Behind a proxy that translates, such a client is one that nobody
  knows the answers of (3.5, "Clients before 1.17").
- They read from the moment the server has logged the client in, as on a 1.8.8 server. Via configures it alone, and in
  that time `JoinPings` measures its ping: behind `JoinGame` the event loop translates everything of the join first.

Not there yet: playback and `PacketGuard`.

### 3.13 Not in scope now

Folia (regionized threads, no single main thread for `MainTick`), rules for Bedrock players (they are left out:
[NETWORK.md](../NETWORK.md#bedrock-players-geyser)), servers older than 1.17 other than 1.8.8 (1.9-1.12.2 keep 1.8's
numeric block ids and most of its Bukkit API, so they may come cheaply later).

## 4. Risks

- **Via on modern servers.** Old clients through ViaBackwards and ViaRewind send translated packets with their own
  quirks (Grim has many of these). Phase 6 is about them; until then those clients get the reduced set
  `Session.fullChecks()` already defines for Via clients.
- **Two engines drifting.** Every check must behave the same on both for the same client; the simulator and the
  fuzzer run each pattern on both engines once phase 2 exists.
- **Server forks.** Paper is the target; Purpur and others are tested in the live test as they come up.
- **PacketEvents' range.** The shaded PacketEvents 2.15.1 knows servers up to 26.4. Each upgrade
  is its own PR, proven on 1.8.8 by the live test before the modern engine relies on it. `ServerEngines` refuses a
  server PacketEvents cannot name, also a newer one, which it takes for 1.8.8.

## 5. Phases

Each phase is one or more PRs, merged when CI is green, 1.8.8 bit-identical throughout.

| Phase | Content | Done when |
|---|---|---|
| 0 | This document; `ServerApiGuardTest` and the inventory | Merged |
| 1 | `serverVersion` in the contract and traces; `ServerEngine` with `LegacyEngine`; startup selection | Corpus, simulator, JMH unchanged |
| 2 | 2a: engine seam, `modern` source set, sessions and pings behind the flag, live test on Paper 1.21.11. 2b: contract additions (§3.3), entity tracking; combat checks, Timer and the packet checks on native 1.20.5-26.x clients; world checks not judged; live test on modern Paper with modern-protocol bots | A legit bot gives 0 flags and every cheat bot is caught on Paper 1.21.x |
| | Built (2026-12-22, #309, #358): sessions, pings, `/tick`, teleports, rotations, entities with poses and attributes, clicks with both hands, windows, crystals. Judged on 1.20.5+ clients: ReachA/B, HitboxA/B, BacktrackE, KillAuraA, B, D, F, G, I, M, N, AimA-O, AutoClicker, PacketOrderA-C, TimerA-C, BadPacketsA-C, K, M, U, ScaffoldD, I, InteractF (from 1.11), CrystalAuraA, AnchorAuraA, AutoTotemA, RefillA/B, InventoryWalkC | Live test on Paper 1.21.11: 0 flags on legit clients, 11 of 11 cheats caught; 2,000 fuzzed connections |
| 3 | Modern world: allocation-free reader, block table; PredictionA, Wall, Phase, Interact, Scaffold on the server's blocks | The oracle passes on a modern server's blocks |
| | Built (2026-12-22): the block table, the reader, `ClientBlocks`, PhaseA-D on them | 72,000 simulated games without a wrong block; live test on Paper 1.21.11: no wrong block, PhaseA-D 0 flags on legit walkers, both phasers caught |
| | Built (2026-12-28): WallA, C and D on them; Reach and Hitbox ask them for the player's pose, water and place | 733,000 simulated hits among changing blocks without a failure; live test on Paper 1.21.11: 0 Wall flags on legit fighters, hits through blocks caught |
| | Built (2026-12-28): what the server tells the player about itself (§3.3), read by one class (`P/ModernOwnPlayer`); PredictionA comes on top of it | Every packet of 2,000 fuzzed connections per release range reaches the core as it was sent |
| 4 | Modern movement and blocks: every collision shape (Grim's `CollisionData` as the base, proven by the oracle), water/lava flow, swimming, crawling, elytra, riptide, powder snow, honey, bubble columns, scaffolding | PredictionA judges every block of 26.x |
| | Built (2026-12-28): the engine plays every one of these on the table's blocks, with the player's attributes, effects, boots and leggings; elytra, rockets and riptide from 2026-12-29 | Mojang's own clients of 16 releases, 1.20.1 to 26.4.1, tick for tick: 0 differences (`clientOracleTest`) |
| | Built (2026-12-28): PredictionA and the rules that share its engine judge a modern client's ticks (`docs/checks/prediction.md`, "Modern servers"); registered on servers from 1.21 on, from 2026-12-29 also from 1.20.5 on | The same 13 clients thrown, teleported and in a fight: 0 failures, and 17 kinds of cheats caught on each (16 before 1.21.2). Four runners on a real Paper 1.21.11, 0 flags; five cheats caught (`LiveModernMoveTest`) |
| | Built (2026-12-28): InteractA, D and E, ScaffoldF and H and NukerB pick every click and dig again on the table's outlines (`docs/checks/interact.md`, "Modern servers") | The same 13 clients clicking what their own pick finds: 0 failures; Paper 1.21.11: 0 flags on legit runners, digging through a block and building in the air caught |
| | Built (2026-12-29): FastBreakA and AutoToolA with the server's own hardness, tools and attributes, FastPlaceA-C (`docs/checks/fastbreak.md`, "Modern servers") | The same 13 clients digging with the button held: 0 failures, a break at 70 % of its damage caught on each |
| 5 | Modern combat: attack cooldown, sweep, crits, shields, crystals, totems, mace, spears; interaction-range attributes | Red team holes for each mechanic tracked |
| | Built (2026-12-29): what a client holds back: Backtrack, FakeLag, Blink, PingSpoof and TickBase by the version branches of 1.9+ clients (`docs/checks/backtrack-fakelag.md`, "Modern servers") | Simulated 1.20.6 to 26.4 clients on every line and with every module of the 1.8.9 matrix: as on 1.8.9, legit ones and modules; Paper 1.21.11: five players on bad lines 0 flags, five modules caught (`LiveModernLineTest`) |
| | Built (2026-12-30): the timing of a fight: Criticals, WTap, HitSelect and KnockbackDisplaceC, by the server's own attack charge and tick rate (`docs/checks/hitselect.md` and the others, "Modern servers") | Simulated 1.20.6 to 26.4 clients: hands 0 failures, modules caught; Paper 1.20.6, 1.21.11 and 26.4.1: five duelists 0 flags, three modules caught (`LiveModernDuelTest`) |
| | Built (2026-12-31): the timing of the own knockback: KnockbackDelayB-E and VelocityE, G and I (`docs/checks/knockback-delay.md` and `velocity.md`, "Modern servers") | Simulated 1.20.6 to 26.4 servers with 1.18.2 to 26.4 clients: honest fights 0 flags, held knockbacks and jump resets caught (`ModernServerKnockbackTest`); Paper: seven duelists 0 flags, both modules caught (`LiveModernDuelTest`) |
| | Built (2026-12-30): hits through another player: WallB and WallE, on the poses and scales the server tells (`docs/checks/wall.md`, "On a modern server") | Simulated clients: 0 failures of 24,000 judged hits; Paper: five players in a crowd 0 flags, one that hits through the others caught (`LiveModernCrowdTest`) |
| | Built (2026-12-30): windows: what a shift-click moved and how large a chest is, read from the packets (`ModernWindows`). ChestStealerA-D, RefillC and InventoryWalkB on them | `ModernWindowsTest` for five releases; Paper: a hand and a shift double-click 0 flags, an instant and a slow stealer and a turning head caught (`LiveModernChestTest`) |
| | Built (2026-12-30): item uses: the rotation in the use itself, healing potions and heads (`ServerEngine.heldItem`). FastBowB and AutoPotB-D on them | `AutoPotVersionTest`, `ThrowLookTest`; Paper: three hands 0 flags, four modules caught (`LiveModernThrowTest`) |
| | Built (2026-12-30): the packets themselves: BadPackets with every letter that has its packets, NukerA and C, JumpA and B for 1.20+ clients (`docs/checks/badpackets.md`, "Modern servers") | Packet fuzzer 0 flags; Paper: a hand 0 flags, four made up packets caught (`LiveModernPacketsTest`) |
| | Built (2026-12-30): digging by software: AutoMineA-C, with the bait in the server's own blocks (`docs/checks/automine.md`, "On a modern server") | Packet fuzzer 0 flags; Paper: a hand 0 flags, a mining bot takes the baits (`LiveModernMiningTest`) |
| | Built (2026-12-31): hidden ores: XRayA (`docs/checks/xray.md`), also under Paper's own anti-xray | Paper: a player who digs at random 0 flags, an X-ray module confirmed (`LiveModernXrayTest`) |
| | Built (2026-12-30): fishing: AutoFishA by the splash at the own hook, AutoFishB with a second bait, the hook's own bite flag (`docs/checks/autofish.md`, "On a modern server") | Paper: a hand 0 flags, three kinds of AutoFish caught (`LiveModernFishTest`) |
| | Built (2026-12-30): Reach, Hitbox and hit validation on mobs, on the box around every place the client may show them at (`Bodies.mob`; `docs/checks/reach-hitbox.md`, "Modern servers") | Paper: honest hunters 0 flags on good and bad lines, two cheats caught (`LiveModernHuntTest`) |
| | Built (2026-12-30): fireballs: AntiFireballA and B, with the motion and the power the server sends (`serverSpawnFireball`, `serverFireballMotion`; `docs/checks/antifireball.md`, "On a modern server") | Paper: a hand 0 flags, two modules caught (`LiveModernFireballTest`) |
| | Built (2026-12-30): what the client says of itself, most of it in the configuration phase: ClientA, C, D, G and I (`ClientMessages`; `docs/checks/client.md`, "On a modern server") | Paper: two honest clients 0 flags, four others reported (`LiveModernClientTest`) |
| | Built (2026-12-30): `/cryon` and the menu, replays, recordings, margins, telemetry and reports (`StaffTools`) | Paper 1.20.6, 1.21.11 and 26.4.1: an operator opens all 22 checks in the menu and switches one, and every console command answers (`LiveModernStaffTest`) |
| | Built (2026-12-30): what a flag does on 1.8.8 (`Setbacks`, `HitMitigation`, the fall a NoFall owes; `docs/CLIENT-1.9.md`, "What a flag does") | The bots that move as no client does are set back and those that move as one never are; hits from too far away do not reach the server, and every hit of the others does; a denied fall hurts (`LiveModernMoveTest`, `LiveModernServerTest`) |
| | Built (2026-12-30): a hit held until its tick is over, as a 1.8.9 client's is (`HitHoldBridge`; `docs/checks/reach-hitbox.md`, "Modern servers") | Paper 1.20.6 and 1.21.11: 1,690 honest hits all reach the server, a reach and a multi-target bot's do not (`HeldHits`) |
| | Built (2026-12-30): the ticks a 1.20-1.21.1 client does not tell of: a move that proves that there was none (`ModernMoveProof`; `docs/CLIENT-1.9.md`, "When a span is proven one tick") | Client oracle: no false proof with Mojang's 1.20.6 and 1.21.1, and both are caught when a hit does not slow them |
| 6 | Older and newer clients on modern servers (ViaBackwards, ViaRewind, 1.8.9 included), with Via's mapping chain | 1.8.9 bots through ViaRewind: 0 flags legit |
| | Built (2026-12-29): the blocks a 1.20+ client of another release is shown (§3.5), and PhaseA-D and Wall on them | 1.21.11 bots on Paper 1.21.1 and 26.3 with ViaVersion: no wrong block, 0 flags on legit ones, both phasers and hits through blocks caught |
| | Built (2026-12-29): PredictionA and the rules that share its engine for a 1.20+ client of another release, by what ViaVersion and ViaBackwards make of the packets that move a player (`Translation`; `docs/checks/prediction.md`, "Clients of another release") | 1.21.11 bots on Paper 1.20.6, 1.21.1, 1.21.4, 1.21.8, 26.2 and 26.3, and 1.20.4, 1.20.6, 1.21.1 and 1.21.3 bots on newer ones: 0 flags on legit ones, every movement cheat caught (`LiveModernMoveTest`) |
| | Built (2026-12-29): InteractA, D and E, ScaffoldF and H, NukerB and FastBreakA for clients of another release, by the blocks and the tools they are shown (`docs/checks/fastbreak.md`, "Modern servers") | 1.21.11 and 1.21.1 bots on Paper 1.21.1, 1.21.11 and 26.3, with copper pickaxes from 1.21.9 on: 0 flags on legit ones, digging through a block, clicking air and breaking early caught |
| | Built (2026-12-30): ScaffoldE for 1.11+ clients, by the exact point of every click (`docs/checks/scaffold.md`) | Paper 1.20.6, 1.21.11 and 26.4.1: 0 flags on legit runners, a builder that looks at the middle of every side is caught |
| | Built (2026-12-31): 1.8 clients, with every check of a 1.8.8 server, the traps, the anti-ESP and the recordings (§3.12) | The live test of 1.8.8 on Paper 1.20.4, 1.21.11 and 26.4.1 through the three Via plugins (`-Dlive.modern=true`): no confirmed flag on a legit bot, every cheat caught |
| 7 | Paper 1.17-1.19.4, Spigot, 1.9-1.12.2 servers | Live test per version |
| | Built (2026-12-30): Paper 1.20-1.20.4, with every check that runs on 1.20.5 (`ServerNames`) | Every modern live test on Paper 1.20.4 with 1.21.11 bots, movement also with native 1.20.4 ones, movement and PvP on 1.20.1: 0 flags on legit ones, the cheats caught as on 1.20.6 |
| | Built (2026-12-30): the blocks around a player in its trace and replay, below 0 and above 255 too, with the shape and the traits of each state (`TraceCells`, `traceBlockState`) | `TraceStatesTest`; Paper: the honest players of `LiveModernMoveTest` stand on a block of their trace in 96 to 99 % of the positions they say so of |
| | Built (2026-12-30): one list of the checks (`ModernCheckSet`, `ModernGates`), which the plugin, the fuzzer and the recording report share (`docs/RECORDING.md`) | `RecordingReportTest`, `PacketFuzzTest.modernServer*`; the traces of the live tests: no confirmed flag for honest players |
| | Built (2026-12-30): InteractB, on the client's network thread (`ClickCoverChecks`, `docs/checks/interact.md`) | `ClickCoverChecksTest`: 0 failures on legit fights of six client and server releases, a bot that clicks blocks through its opponent is caught in every fight; live on Paper 1.20.6, 1.21.11 and 26.4.1 a player who clicks and digs through others is caught, and nobody else flags |
| | Built (2026-12-30): a fishing rod that pulls the player it hooked (`RodHooks`, `serverRodPull`): the client moves by it alone, the server sends no velocity | `RodPullTest`: 0 flags for seven client releases pulled every 1-3 s, where Speed, Spider and Bhop flagged hundreds of times before; live, the honest runners of `LiveModernMoveTest` are fished all the way: 0 flags |
| | Built (2026-12-30): the anti-ESP without its names (`ModernShield`, `docs/checks/anti-esp.md`) | `ModernShieldTest`: the bytes of six server releases; `LiveModernShieldTest`: a second client learns nothing of a player who is hurt, healed and under effects |
| | Built (2027-01-01): players behind walls are not sent (`ServerTracker`, `SightService`, `docs/checks/anti-esp.md`) | `LiveModernBehindWallsTest` on Paper 1.20.1, 1.21.11 and 26.4.1, `LiveBehindWallsTest` with 1.8 clients on 1.21.11; 40 bots: 0.3-0.4 ms of main thread per tick |
| | Built (2026-12-30): NoSlow and KillAuraE for shields, crossbows, tridents and a plugin's own items, by the server's flag byte (`USE_HELD`), and no use is sure while an item is on cooldown (`docs/CLIENT-1.9.md`, "On a modern server") | `ModernItemUseTest`: 0 failures behind a shield for six client and server pairs, NoSlow in 26 to 60 % of its ticks; `ItemCooldownsTest`; live, the runner who does not slow behind its shield is set back |
| | Built (2026-12-30): clients from 1.17 on, by the same translation (`Protocols.followedOnModern`), those before 1.19 with blocks of their own (`ClientBlocks.keeps`) | Mojang's own 1.17.1 to 1.19.4, tick for tick: 0 differences (`docs/PHYSICS-ORACLE.md`); `ClientBlocksTest`: 300 seeds without a wrong block; 1.19.4, 1.19.2, 1.18.2 and 1.17.1 bots on Paper 1.20.4 to 26.4.1 (`LiveModernMoveTest` and the other modern live tests) |
| | Built (2026-12-31): clients from 1.16.2 on, whose answers ViaBackwards is told to pass on (3.5, "Clients before 1.17") | Mojang's own 1.16.5, tick for tick: 0 differences; 18 bots on Paper 1.21.11 and 26.4.1 (`-Dlive.client=1.16.5`): 0 flags for the honest ones, every cheat of `LiveModernMoveTest` caught |
| | Built (2027-01-01): clients from 1.14 on | Mojang's own 1.14.4, 1.15.2 and 1.16.1, tick for tick in 55 and 56 scenes: 0 differences, nothing flagged, every cheat caught; 18 bots each on Paper 1.21.11: 0 flags for the honest ones, every cheat of `LiveModernMoveTest` caught |
| | Built (2026-12-31): HorseJumpA for the clients whose keys are known in every tick (`docs/checks/horsejump.md`) | Mojang's own 1.20.6 to 26.4.1 on horses, camels and nautiluses: 0 failures, a full jump at a tap caught |
