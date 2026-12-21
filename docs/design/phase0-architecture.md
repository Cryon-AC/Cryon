# Phase 0 — Requirements, Threat Model and Architecture

Project: Elite Minecraft 1.8.9 AntiCheat
Status: **Draft for review.** No implementation code. Nothing here is "done" until the questions in §9 are answered and the Phase 1 verification list (§2.5) is closed.

Priority set by the project owner: **Reach, Hitbox and KillAura get the most effort**, then Backtrack, then Timer.

---

## 0. Environment inspection (what actually exists)

| Item | Finding |
|---|---|
| Repository | **None.** No repository is attached to the project and the shared folder was empty. Greenfield is assumed until told otherwise. |
| Build system | None yet. Proposal: Gradle (Kotlin DSL), multi-module. |
| Server platform | **PaperSpigot 1.8.8, build `git-PaperSpigot-445`** (API `1.8.8-R0.1-SNAPSHOT`, NMS `v1_8_R3`). Confirmed by the owner. This is the only supported target for v1. |
| Installed plugins (owner's `/plugins` screenshot, 53) | Relevant to us: **ProtocolLib, ViaVersion, Citizens, SuperVanish, LightAntiCheat**, AntiWDL, FastAsyncWorldEdit, WorldGuard, Essentials, HCFKits, Teams, Skript + many Skript addons (skript-npc, skRayFall, SkBee, Skellett, …), spark. See §2.6. |
| Combat customisation | Custom damage (no custom knockback). Vanilla 1.8 knockback is assumed. |
| Test resources | Private test server and cheat clients are available. |
| JDK available in the build container | OpenJDK 21. Target bytecode level depends on the server JVM (§2.3). |

Everything below that depends on the platform is written as "if X, then Y". Every 1.8.9 behaviour stated as fact is marked **[verify]** if it has to be confirmed against decompiled 1.8.9 client/server sources (MCP 9.18 / `stable_22` mappings) before code relies on it. Phase 1 starts by producing that reference.

---

## 1. Assumptions challenged up front

1. **"Shared movement simulation" does not mean a full physics prediction engine.** A Grim-style 1.8 movement predictor (collisions, friction, water, ladders, knockback, potion effects) is a multi-month project and is needed for *movement* cheats (fly, speed, velocity). None of the five target cheats needs it. Reach, Hitbox, KillAura and Backtrack need (a) the attacker's eye position with uncertainty, (b) what the *client* believed the target's position was, and (c) precise timing. Timer needs packet cadence and a clock model. **Recommendation:** Phase 1 builds packet-driven state and client-side entity-interpolation replay, not a physics engine. **Update:** the owner wants Fly, Speed and other movement checks plus fake-lag detection later, at low priority. These need a real 1.8 movement-prediction engine with a per-player block cache. It is added as Phases 9–10 (§8), behind the `SelfState` interfaces defined in Phase 1, so combat work is not delayed by it.
2. **"Reach > 3.0" is not a check.** The client's mouse-over is a ray from an interpolated eye position, along an interpolated look vector, against a box expanded by the collision border, positioned where the *client's* interpolated copy of the target was. The server's view of the target is a different object. A correct check reconstructs the client's view and asks "is there any legitimate interpretation under which this hit was ≤ 3.0?". If yes, no flag.
3. **Backtrack that delays *all* traffic is indistinguishable from real latency.** What is detectable is *selective* delay (entity updates held while other packets pass) and latency that changes in a way correlated with combat. The design must state this limit openly instead of claiming full coverage.
4. **Asynchronous ≠ faster.** Per-player state lives on the player's Netty event loop (one thread per channel, already serialised). Moving it to a thread pool adds hand-off cost and ordering bugs. Only expensive, latency-tolerant analysis (statistical KillAura models, trace recording I/O) goes off-thread.
5. **Many agents in parallel only pays off after the contracts exist.** Before the shared state, the event contracts and the replay harness exist, parallel module work produces five incompatible worlds. See §8 for where parallelism starts.
6. **"Compete with premium anti-cheats" can only be claimed with measurements.** Without labelled traces from real players and controlled cheat clients, any accuracy number is provisional and will be reported as such.

---

## 2. Dependency and compatibility assessment

### 2.1 Client facts that shape the design (1.8.x = protocol 47)

| Fact | Consequence | |
|---|---|---|
| Client sends a movement packet (`C03`/`C04`/`C05`/`C06`, "flying") **every tick**, even when idle; position is only included if moved more than ~0.03 blocks (squared 9.0E-4) or every 20 ticks. | Timer detection is much easier than on 1.9+. Attacker position has up to ~0.03 uncertainty when position is omitted. | [verify] |
| On a click the client sends `C0A Animation` (swing) **before** `C02 UseEntity(ATTACK)`, and both arrive **before** the flying packet of the same tick. | Packet order is a usable signal; the rotation used for an attack is the one carried in the *next* flying packet. | [verify] |
| Survival entity reach in `getMouseOver` is 3.0 (block reach 4.5); creative is larger. Eye height 1.62, sneaking 1.54. | Reach limit depends on game mode and sneak state at that tick. | [verify] |
| Hit-box used by mouse-over = entity AABB (0.6 × 1.8 for players) expanded by `getCollisionBorderSize()` = 0.1. | Effective target box 0.8 × 2.0 × 0.8. | [verify] |
| Other players are interpolated client-side: each position update sets a target and the client moves 1/3 of the remaining distance per tick over 3 ticks (`otherPlayerMPPosRotationIncrements = 3`). | The target's client position is a deterministic function of which updates arrived on which client tick → reconstructable. | [verify] |
| Entity positions are sent as fixed point (1/32 block); relative moves are bytes (max ±4 blocks), otherwise teleport (`S18`). | Use the values *sent to that viewer*, not the server's double position. | [verify] |
| Server tracker updates players every 2 ticks (`trackEntity(player, 512, 2)`), Spigot caps tracking range by config. | Target position updates are coarser than ticks; affects candidate sets. | [verify] |
| `S32 ConfirmTransaction` with window 0, negative action id, `accepted=false` makes the client reply with `C0F`. Ordered on the same TCP stream as everything else. | This is the timing backbone: "transaction sandwiching" tells us when the client processed a given server packet. | [verify] |
| Look vector uses `MathHelper.sin/cos` lookup tables; **OptiFine "Fast Math"** swaps them for a coarser table. | Ray tests need a trig-precision tolerance; GCD/rotation checks must not assume exact vanilla trig. | [verify] |
| `S08 PlayerPosLook` (teleport) makes the client answer with `C06` outside normal tick cadence. | Timer and movement state must handle teleport confirmation as a special event. | [verify] |
| No attack cooldown; sword blocking (`C08` use item / `C07` release) and block-hitting are legal. | KillAura heuristics must accept block-hit patterns as normal PvP. | |

### 2.2 Server platform options

| Option | Pros | Cons | Verdict |
|---|---|---|---|
| **Native 1.8.8 fork** (Spigot 1.8.8 / PaperSpigot 1.8.8 / maintained forks such as PandaSpigot) | Server physics and combat match the 1.8.9 client exactly. NMS `v1_8_R3`. Dominant platform for 1.8 PvP networks. | Upstream Spigot/Paper 1.8 is unmaintained; forks differ in tick loop, knockback and packet handling. | **Recommended**, with one named fork as the supported target. |
| Modern server (1.20/1.21 Paper) + ViaVersion/ViaRewind for 1.8 clients | Maintained server, modern Java. | Server combat and hit-boxes are modern; Via translates packets (timing, transactions → pings on 1.17+), so "client view" reconstruction gets a translation layer. Higher FP risk. | Only if the network already runs this. Would be a separate adapter with its own validation. |
| Proxy (BungeeCord/Velocity) in front | Normal. | Adds one hop of latency; does not change the design if checks run on the backend. | Supported; checks run on backend servers. |

**Decision:** native fork, PaperSpigot 1.8.8 build 445 (owner confirmed). PaperSpigot 1.8.8 has its own changes on top of Spigot (tick loop, async chunk handling, entity tracker tweaks) **[verify against the build-445 sources/jar]**.

### 2.3 Java

- Spigot 1.8.8 was built for Java 8. Many forks run on Java 11–17 or newer. **[verify against the chosen fork]**
- **Confirmed from the owner's `latest.log`: production runs Java 8 (`1.8.0_412`).** Decision: all modules compile to Java 8 bytecode (`--release 8`), no records/sealed types/`var`; tests and JMH may run on newer JDKs, but CI also runs the plugin on a Java 8 server. PacketEvents release must support Java 8 **[verify]**. Same log: ViaVersion 5.7.1, ProtocolLib 5.0.0, LightAntiCheat 1.2.6, server in offline mode (consistent with a proxy in front; open question).
- Original plan: compile `core` to the lowest JVM the production servers run (likely 8 or 17). If production is ≥17 we use records/sealed types; if 8, plain final classes. This is decided by §9 Q2, not by preference.

### 2.4 Packet interception

| Library | Assessment |
|---|---|
| **PacketEvents 2.x** (retrooper) | Supports 1.8 through current versions with a typed wrapper per packet; used by Grim. Netty-level, sees both directions on the player's event loop. **Preferred.** Exact version, Java requirement and 1.8.8 behaviour **[verify]**. |
| ProtocolLib | Widely installed; 1.8 support depends on the release line (older 4.x lines). Reflection-heavy wrappers. Acceptable fallback **[verify which release supports 1.8.8 on the chosen JVM]**. |
| Own Netty handler via NMS | No dependency, full control, but we own every version detail and injection-order conflict with other plugins. Only if dependencies are forbidden. |

Rule: all of these sit behind a `platform` adapter. Detection code never imports Bukkit, NMS or library types.

**Decision (2026-12-21: shaded and relocated into the plugin jar, as Grim does; see docs/LIVE-TEST.md, "Shaded PacketEvents"; originally:)** PacketEvents 2.x as a separate plugin dependency (the owner delegated technical choices). ProtocolLib stays installed for the other plugins; both coexist on the same Netty pipeline (Grim runs this way) **[verify handler order on build 445]**. Reason: typed per-version wrappers, lower overhead than ProtocolLib's reflection wrappers, and it is the library whose 1.8 transaction handling is battle-tested.

### 2.6 Installed-plugin compatibility

| Plugin | Impact | Handling |
|---|---|---|
| **ViaVersion** | Lets 1.9+ clients join the 1.8.8 server. Their packets are translated: no per-tick flying packet on 1.9+, different attack/swing order, 1.17+ transactions become ping/pong. Every check in this document is modelled on the 1.8.9 client. | v1: detect client protocol version per player; full check set for protocol 47 only; other versions get only checks proven version-independent (others exempt and listed in `/ac info`). Version-specific models later if newer clients matter. |
| **LightAntiCheat** | Overlapping checks, double punishments, possibly its own Netty handlers and setbacks that confuse our state. | Run both in parallel on the test server during Phases 2–5 for comparison, then disable overlapping LightAntiCheat checks before production. |
| **Citizens** (+ skript-npc) | NPCs are fake players: they appear as `S0C SpawnPlayer` but have no connection. | Hits on NPCs are excluded from all checks by default (configurable). Citizens NPCs are also useful as scripted targets on the test server. |
| **SuperVanish** | Vanished staff are hidden via destroy/spawn packets. | Handled naturally by the per-viewer tracker (`S13`/`S0C`); vanished staff exempt by permission. |
| **Custom damage (Skript)** | Changes damage, not hit validation or knockback. | No effect on Reach/Hitbox/KillAura. If damage scripts cancel `EntityDamageByEntityEvent`, our hit cancellation must run earlier (packet level), which it does. |
| **Skript / skRayFall / SkBee etc.** | May teleport, set velocity, open GUIs. | Seen as `S08`/`S12`/window packets on the wire → handled by the design in §3.2. |
| **HCFKits, Teams** | Kits may apply potion effects (speed, jump boost) → relevant to the later movement checks. | Potion state read from `S1D/S1E` entity effect packets. |
| **FastAsyncWorldEdit, WorldGuard, AntiWDL** | FAWE sends block changes from async threads; AntiWDL may alter chunk packets. | Irrelevant to combat checks. Relevant to the later movement engine's block cache. |
| **spark** | Profiler. | Useful for production profiling of our plugin. |

### 2.5 Phase 1 verification list (must be closed before detection code)

1. Decompile 1.8.9 client; write `docs/reference/client-1.8.9.md` with exact source excerpts (by method name) for: `getMouseOver`, `clickMouse` order, `onUpdateWalkingPlayer` send rules, `EntityOtherPlayerMP` interpolation, entity packet handlers (`S14/S15/S17/S18/S12/S19`), `handleConfirmTransaction`, `handlePlayerPosLook`, sneaking eye height, `MathHelper` tables.
2. Same for the chosen server fork: tracker interval/range, attack validation in `NetHandlerPlayServer`, packet flush timing per tick.
3. Confirm PacketEvents version + injection order on the fork, and that our outbound hook sees the *final* bytes (after other plugins modify them).

---

## 3. Production architecture

### 3.1 Module layout (Gradle)

```
anticheat/
  core/            pure Java, no Bukkit/NMS. State, models, checks, scoring. 100% unit-testable.
  geometry/        AABB, ray, interval math, trig tables (vanilla + OptiFine fast-math). Allocation-free.
  platform-api/    interfaces the core needs from a server (scheduler, world facts, punishment sink).
  platform-spigot18/  adapter: PacketEvents → core events, Bukkit lifecycle, commands, config loading.
  replay/          trace format, recorder, offline replayer, labelled-trace runner, metrics.
  bench/           JMH microbenchmarks + load-test driver.
  testkit/         synthetic trace generators (legit, high-ping, lag, adversarial).
```

Dependency direction: `platform-* → core → geometry`. `replay` depends on `core` only. This is what makes every check runnable offline on recorded traces, which is the foundation of the whole quality story.

### 3.2 Event flow

```
Netty event loop (per player, serial)
  inbound  C0F / C00 / C03-06 / C02 / C0A / C0B / C07 / C08 ─┐
  outbound S32 / S00 / S08 / S12 / S14-18 / S0C / S13 / S07 ─┤
                                                             ▼
                        PacketNormalizer (platform adapter)
                        → immutable-by-contract core events (pooled, see 3.4)
                                                             ▼
                        PlayerContext.dispatch(event)  ── same thread
                          1. LatencyTracker / ClientClock   (transaction bracket)
                          2. SelfState                      (attacker pose history)
                          3. ViewerEntityTracker            (client view of others)
                          4. CombatLog                      (attack/swing/block)
                          5. Checks (subscribed per event type, deterministic)
                                 │ Evidence
                                 ▼
                        ViolationEngine (per player, same thread)
                                 │ MitigationDecision
                                 ▼
          Mitigation executor ── cancel-hit can happen inline on Netty;
                                  kick/alert/ban hop to main thread via platform scheduler
  Off-thread (bounded, per-player ordered):
          statistical KillAura models, trace writer, metrics export
```

Key design decisions:

- **Single-writer per player.** All mutable state of a `PlayerContext` is written only on that player's Netty event loop. No locks on the hot path. Other threads read published snapshots (immutable copies) or post messages.
- **Learn server facts from outbound packets, not Bukkit events.** A plugin calling `setVelocity` or `teleport` ends up as `S12`/`S08` on the wire; seeing the packet on the same thread as inbound packets gives correct ordering for free and survives other plugins. Bukkit events are used only for lifecycle (join/quit/world change) and game-mode/potion facts that are not on the wire.
- **Transaction sandwich at tick boundaries.** The adapter sends `S32(pre)` before and `S32(post)` after each server tick's outbound batch to each player. When `C0F(post)` returns, the client has processed everything in that tick. This gives per-tick "client has / might have / has not seen X" knowledge. Cost: ~40 extra tiny packets per player per second; configurable to every tick or every tracker tick. Interaction with other plugins that use transactions **[verify]**; we use a reserved negative id range.
- **Cross-player reads.** Reach needs the target's state *as this viewer saw it*. That comes from the viewer's own outbound stream (`ViewerEntityTracker`), so no cross-thread read of the target's context is needed. This removes a whole class of race conditions.

### 3.3 Lifecycle

- `PlayerContext` is created on login-success (channel injection), destroyed on channel close. Registry is a `ConcurrentHashMap<UUID, PlayerContext>`; removal clears all ring buffers and cancels pending off-thread tasks.
- World change / respawn / teleport → `SelfState` and `ViewerEntityTracker` reset entries for affected entities (driven by `S07 Respawn`, `S13 DestroyEntities`, `S0C SpawnPlayer`).
- Plugin reload is unsupported (documented); hot config reload is supported via atomic swap of an immutable `Config` object.

### 3.4 Performance budget (targets to be measured, not promises)

- Hot path: zero allocation per movement packet in steady state (primitive ring buffers, pooled event objects, no boxing, no streams/lambdas capturing state).
- Per player memory target: < 64 KB of state (history windows sized in ticks, configurable).
- CPU target: total anti-cheat < 2% of one core per 100 players at 20 TPS on the reference machine. Measured with JFR + load driver (§6.6), reported with hardware spec.
- Never touch the main thread from checks. Never read the world from Netty threads (the five target checks do not need block data; if ray-vs-block occlusion is added later it uses a per-player block cache built from outbound chunk packets).

---

## 4. Shared player-state and combat simulation layer

### 4.1 Core data model

All positions are doubles in world coordinates. All times are `long` nanos from `System.nanoTime()` at the Netty read/write, plus a *client tick index* we assign.

```
PlayerContext
 ├─ ConnectionInfo        protocol version, brand, Via present, Geyser/Bedrock flag
 ├─ LatencyTracker        transaction queue, keepalive, RTT stats, jitter, spike detector
 ├─ ClientClock           client tick counter, mapping server tick ↔ client tick interval
 ├─ SelfState             ring buffer of ClientTick entries (attacker pose)
 ├─ ViewerEntityTracker   map entityId → TrackedEntity (what THIS client sees)
 ├─ CombatLog             ring buffer of AttackEvent / Swing / Block state
 ├─ Exemptions            gamemode, vehicle, teleport-pending, join grace, server-lag window
 └─ ViolationState        per-check buffers + aggregate risk
```

**ClientTick (one per flying packet)**

| Field | Meaning |
|---|---|
| `tick` | our client tick index (incremented per flying packet) |
| `x,y,z` + `hasPos` | reported position; if `!hasPos`, previous position with uncertainty radius 0.03 (accumulated, reset on next position) |
| `yaw,pitch` + `hasRot` | reported rotation |
| `onGround`, `sneaking`, `sprinting` (from `C0B`) | pose facts |
| `arrivalNanos` | Netty read time |
| `lastAckedTransaction` | latest `C0F` id received before this packet |
| `flags` | teleport-confirm, post-attack, exempt reasons |

**TrackedEntity (per viewer, per visible player)**

- Ring buffer of `ServerUpdate {serverTick, fixedX, fixedY, fixedZ (1/32), yaw, pitch, kind (rel/look/relLook/teleport), preTxId, postTxId}` captured from the viewer's outbound stream.
- A **client-interpolation replayer**: given the ordered list of updates and the client ticks at which each *may* have been applied (bounded by transaction acks), it produces the set of possible client-side positions per client tick.

### 4.2 Uncertainty model

Each quantity used by a check is an interval or a small set of candidates, never a single value:

| Source | Representation |
|---|---|
| Update application time | Update with `postTxId` acked before client tick *t* → definitely applied. Update with `preTxId` not yet acked → definitely not applied. Otherwise → both branches. |
| Interpolation state | For each branch, deterministic 1/3-step replay → candidate AABB per client tick. Candidate sets are merged into a bounding AABB *plus* the discrete set (bounded at N candidates, configurable, overflow → bounding box only, flagged as "low resolution"). |
| Attacker eye | Segment between previous and current tick position (mouse-over is computed at a frame with partial ticks ∈ [0,1)), inflated by 0.03 when position omitted, two eye heights during sneak transitions. |
| Rotation | Previous-tick and current-tick rotation; look vector computed for both vanilla and fast-math tables (or bounded by an angular tolerance). |
| Numeric | Float vs double error bounded by a documented epsilon (measured, not guessed). |

### 4.3 Combat simulation primitive

One shared function, used by Reach, Hitbox and KillAura, implemented allocation-free in `geometry`:

```
AttackGeometry evaluate(AttackEvent atk, SelfState self, TrackedEntity target)
  → minDistance        // min over (eye segment × candidate boxes) of eye-to-box distance  (rotation-independent lower bound)
  → minRayDistance     // min over (eye × rotation candidates × boxes) of ray entry distance, +inf if every ray misses
  → rayHitsAny         // does any legitimate ray intersect any candidate box at all?
  → angularMiss        // smallest angle between any look vector and any box (0 if hit)
  → resolution         // FULL or BOUNDING_ONLY, plus which uncertainty dominated
```

The answer is always "the most favourable legitimate interpretation". A check flags only when even that interpretation exceeds vanilla limits. This is what makes the checks explainable: the debug output is the interpretation that came closest and how far it still was.

### 4.4 Latency and network analysis (module G)

- RTT from transactions (fine-grained, per tick) and keepalives (coarse, server-driven). Disagreement between the two is itself a signal (some cheats answer keepalives on time but delay transactions, or vice versa).
- Rolling median / p95 RTT and jitter per player; spike detector; "combat-correlated latency" metric (RTT while in combat vs. out of combat, with sample size).
- Server lag detector: tick duration from the platform; ticks > 50 ms open an exemption window for timing-sensitive checks.

---

## 5. Detection module designs

Common to all checks:

- A check consumes core events and `AttackGeometry`, emits `Evidence {checkId, subtype, confidence ∈ [0,1], magnitude, interpretationDump}`. It **never** punishes directly.
- Each check has its own config section, its own state (inside `PlayerContext`), debug output (`/ac debug <player> <check>` streaming the interpretation dumps), a written limitations section and a regression test folder.
- Thresholds are config defaults justified by a note in `docs/checks/<check>.md` (rationale + measured distribution once traces exist). Until measured, defaults are conservative and labelled provisional.

### 5.A Reach (top priority)

**Behaviour.** Attacks registered on a target farther than the client's 3.0 entity reach under every legitimate interpretation.

**Model.** For each `C02 ATTACK` on a player entity:
1. Bind the attack to the attacker's client tick (attack precedes that tick's flying packet [verify]).
2. Compute `AttackGeometry`. Primary metric: `minRayDistance` when rotations are trusted; fallback/independent metric: `minDistance` (rotation-free lower bound, very robust).
3. `excess = metric − (3.0 + ε)` where ε covers numeric error only. Not "3.1 because it feels safe".

**Required data.** SelfState history ≥ 3 ticks, TrackedEntity history covering max acked latency + 3 ticks, transaction brackets, sneak state, game mode.

**Normal constraints.** Vanilla can never exceed 3.0 along the ray. Every legitimate source of "apparent" extra reach (latency, interpolation, 0.03 omission, sneaking, encoding precision, fast math) is already inside the interpretation set, so legitimate players should produce `excess ≤ 0` deterministically. **Any legitimate `excess > 0` found in traces is a model bug** and becomes a regression test, never a threshold bump.

**Edge cases.** Target teleport just before hit; target in vehicle; target spawn/respawn (`S0C`) in the window; attacker teleport pending; creative/spectator; very high or unstable ping making candidate sets large; transaction loss on disconnect; Via-translated clients; NPC entities (exempt by default unless registered as player-like).

**Confidence.** Function of `excess` and `resolution` (FULL vs BOUNDING_ONLY). Bounding-only evidence is down-weighted because it is less tight but still legitimate-favourable.

**Scoring.** Per-attack evidence into a buffer: `buffer += f(excess)`, `buffer −= decay` per legitimate attack (not per time, so idle players don't "recover" into a ban). Flag when buffer passes a configured level with ≥ k distinct attacks in the window. Single attack never sufficient.

**Mitigation.** Cheapest reversible action first: cancel the hit (drop `C02`) once buffer is high; alerts; punishment only via the ViolationEngine (§5.H).

**FP safeguards.** Exempt during server lag window, join grace, teleport-pending, transaction backlog > configured ticks (we cannot reconstruct reliably), Bedrock players.

**Tests.** Unit: geometry exact cases (box corners, eye inside box, sneak, 1/32 rounding). Replay: legit traces at 0/50/150/300 ms ± jitter; synthetic reach 3.05–4.0 at the same latencies; teleport/respawn edge traces.

**Debug.** Per attack: chosen interpretation (eye pos, rotation, target box, which update branch), metric, excess, resolution.

**Performance.** Candidate count bounded; evaluation O(eyes × rotations × boxes) with small constants (≤ 2 × 2 × N). Measured in JMH.

**Limitations.** Reach within ε of 3.0 is undetectable by design. Under backtrack-induced large windows the check becomes weaker (handled by 5.B). Accuracy is only as good as the 1.8.9 reference in §2.5.

### 5.D Hitbox manipulation (top priority, built together with Reach)

**Behaviour.** Client enlarges target hit-boxes (or "aim assist to box edge") so rays that miss the vanilla 0.8-wide box register hits.

**Model.** Same `AttackGeometry`. Signals:
- `rayHitsAny == false` → no legitimate rotation could have hit the box. `angularMiss` and the equivalent box expansion needed (`requiredExpansion`) quantify by how much.
- Distribution signal: over many hits, the ray entry point of the best interpretation is unusually concentrated near box edges, or hits arrive with `requiredExpansion` consistently in a narrow band (typical of a fixed expansion setting). This is statistical and lower weight.

**Why separate from Reach.** A hitbox cheat can stay well inside 3.0, so Reach never sees it; a reach cheat can aim at the box centre, so Hitbox never sees it. Independent signals → stronger combined evidence.

**Edge cases.** Rotation omitted in the next flying packet (look-only/no-look ticks); turning very fast between frames (rotation interpolation between prev and current is legitimate → include intermediate angles, bounded by the delta); OptiFine fast math; mods that change FOV do not change the ray; "zoom" lowers sensitivity, irrelevant here.

**Confidence / scoring / decay.** As Reach; `requiredExpansion` replaces `excess`. Hard per-hit signal only above numeric tolerance; statistical signal accumulates over ≥ M hits.

**Limitations.** Small expansions (< ~0.05) sit inside rotation-interpolation tolerance and are not reliably detectable per hit; the statistical signal is provisional until measured.

### 5.C KillAura (top priority)

KillAura is not one behaviour; it is a family. Design as independent sub-checks, each with its own evidence, so the scoring engine can require several *independent* families before acting.

| Sub-check | Behaviour detected | Model | Weight |
|---|---|---|---|
| **C1 Packet order / post** | Attacks sent after the tick's flying packet (aura running in motion-update event) or without the preceding swing | Per tick: vanilla order is `C0A → C02 → flying` [verify]. Flag attack-after-flying with small arrival delta; flag `C02` without `C0A` in the same tick. Network can coalesce packets but cannot reorder TCP, so order is robust; only timing deltas are noisy. | High for missing swing (deterministic), medium for post |
| **C2 Multi-target** | Attacking two different entities in one client tick | One mouse-over per tick in vanilla → at most one attack target per tick... **but** one click can produce multiple `clickMouse` calls per tick at low FPS / high CPS [verify]. Flag different targets within one tick only if both targets cannot be on one ray. | High when geometry confirms |
| **C3 Aim geometry** | Hits without facing the target (rotation-independent aura, "silent" rotations) | `AttackGeometry.rayHitsAny` with rotation candidates; shared with Hitbox but tuned for large angular misses | High |
| **C4 Rotation quantisation (GCD)** | Rotations not produced by a mouse | 1.8 mouse delta: `f = sens·0.6 + 0.2; step = f³·8·0.15` degrees per mouse count [verify]. Legit yaw/pitch deltas are integer multiples of `step`. Estimate `step` per player by robust GCD over recent deltas; flag rotations that break it. Must handle sensitivity changes, cinematic camera, zoom mods, OptiFine smooth camera, teleport-induced rotation, and server-set rotations (`S08`). | Medium; good signal, known FP sources |
| **C5 Rotation dynamics** | Snap-to-target, perfectly smooth or constant-acceleration aim, aim locked to box centre | Statistical features over windows: jerk, ratio of yaw to pitch change, aim error vs target motion, correlation of rotation change with target movement. Off-thread. | Low individually; only contributes, never sole cause |
| **C6 Click pattern** | Inhuman CPS consistency, impossible attack-while-blocking ordering | Inter-click interval stats (variance, kurtosis, outlier rate) over large samples; block-hit ordering against `C07/C08`. Autoclickers and legit butterfly/jitter clicking overlap heavily → low weight, never alone. | Low |
| **C7 Interaction state** | Attacking while inventory open, while eating/using item where vanilla cannot | State machine over `C08/C07/C0D/C0E` and window opens [verify each rule] | Medium |

**Scoring rule.** KillAura verdict requires evidence from ≥ 2 independent families (e.g., C3 + C4, or C1 + C5), each over its own buffer. A single family can only produce alerts or hit cancellation.

**Limitations.** Well-made "legit" auras with mouse-quantised, humanised rotations and correct packet order are only catchable statistically (C5/C6) and through geometry (C3 when they cut corners). That is honest state of the art; claims beyond that need evidence.

### 5.B Backtrack

**Behaviour.** Client holds back incoming entity-position packets so the target is shown (and hit) at an older position. Variants: (1) selective — delay only entity moves; (2) global — delay everything inbound (like lag) during combat; (3) outbound fake-lag/blink of own packets.

**Model.**
- *Selective:* Transactions and entity moves share one TCP stream and are processed in order by vanilla. If the client acknowledges `S32(post)` of tick *T* but then hits a target position only valid **before** the updates of tick *T*, it processed the transaction before the entity update → reordering → deterministic evidence. Implemented as a constraint inside the Reach interpretation set: Backtrack evaluates the same attack with "acked means applied" enforced strictly vs. relaxed; hits that are only legitimate under the relaxed version are backtrack evidence.
- *Global:* Not distinguishable per event. Signals: RTT increase correlated with combat (vs. the player's own out-of-combat baseline), RTT spikes starting right before attacks and ending right after, keepalive/transaction disagreement. Statistical, low weight, mitigation = clamp the interpolation window used by Reach to a configured maximum latency (so the cheat gains nothing beyond that).
- *Outbound blink:* Flying packets burst after silence → Timer/cadence module (5.E) sees it.

**Limitations.** Global backtrack on a player who genuinely has unstable ping is indistinguishable; we limit the advantage instead of trying to prove it.

### 5.E Timer

**Behaviour.** Client runs its tick loop faster (or slower) than 20 Hz.

**Model.** Balance accumulator: each flying packet costs 50 ms of "client time"; elapsed real time is credited. `balance = Σ50ms − (now − start)`. A legit client oscillates around 0 with jitter; timer drifts positive.
- Network clumping produces bursts that are compensated by earlier gaps → balance must be bounded below (cap negative balance, e.g. − X ms, so a player can't "bank" time by lagging and then spend it).
- Use transaction acks to separate "packets delayed in the network" from "client produced more ticks".
- Teleport confirmations (`C06` after `S08`) are excluded from the cost.
- Server lag windows: credit uses arrival time, which is unaffected by server ticks, but processing delays in Netty under load are possible → exempt when the adapter detects event-loop saturation.
- Slow timer (< 20 Hz) is reported as a separate low-weight subtype (also caused by low-end clients and frozen windows).

**Limitations.** Timer < ~1–2% over 20 Hz takes a long window to separate from clock drift; detection time grows as speed-up shrinks. Documented with the measured curve.

### 5.F/G Shared simulation, latency — see §4.

### 5.H Violation scoring and mitigation

- Per check: buffer with documented increment, decay (per legitimate event, plus slow time decay), cap.
- Aggregate: risk per *family* (Reach, Hitbox, KillAura families, Backtrack, Timer). Families are treated as independent evidence; combination by noisy-OR on calibrated per-family confidence, but **only after calibration from traces**. Before calibration: simple rule tables in config.
- Mitigation ladder (configurable per family): log → silent hit cancellation / damage reduction → staff alert → kick → ban via external punishment plugin command. Auto-ban disabled by default; requires ≥ 2 families or a deterministic family (Reach FULL resolution) above high level.
- Every decision stores its evidence chain (check, interpretation dumps, latency stats) → explainable on review.

- **Auto-ban: OFF by default** (owner decision). It is a toggle in the menu with adjustable thresholds per family, a minimum number of independent families and a configurable ban command.

### 5.J Check naming and control menu (owner requirement)

**Naming.** Every sub-check gets a stable ID `<Family><Letter>`, documented in `docs/checks/`:

| Family | Planned sub-checks |
|---|---|
| Reach | ReachA (ray distance, full resolution), ReachB (rotation-free distance lower bound), ReachC (statistical near-limit distribution) |
| Hitbox | HitboxA (no legitimate ray hits the box), HitboxB (statistical edge-concentration) |
| KillAura | KillAuraA–G = C1–C7 in §5.C (order/post, multi-target, aim geometry, GCD, rotation dynamics, click pattern, interaction state) |
| Backtrack | BacktrackA (selective reordering), BacktrackB (combat-correlated latency) |
| Timer | TimerA (fast balance), TimerB (slow) |
| Later | Fly*, Speed*, … (Phase 9), FakeLag* (Phase 10) |

IDs never change meaning once released; a replaced algorithm gets a new letter, so logs and ban records stay interpretable.

**Menu.** `/ac` (or `/ac menu`) opens a chest GUI (permission `anticheat.admin`):
- Page 1: one item per family; click toggles the whole family; lore shows enabled sub-checks and live flag counts.
- Family page: one item per sub-check with toggles for **enabled**, **alerts**, **mitigation (hit cancel/setback)**, **counts towards auto-ban**; shift-click cycles sensitivity presets; lore shows the current thresholds.
- Global page: **auto-ban on/off**, minimum families required, risk threshold, ban command template, alert cooldown.
- Every change is written to `config.yml` atomically, applied via immutable config swap (§3.3), and logged with who changed what. The same settings are available as `/ac set <check> <key> <value>` for console and scripts.
- The GUI runs on the main thread and only swaps config; it never touches check state directly.

### 5.I Diagnostics and metrics

- `/ac debug`, `/ac trace start|stop <player>`, `/ac info <player>` (latency, buffers, exemptions).
- Metrics: per-check evaluation time (histogram), evidence rate, exemptions rate, per-player memory, event-loop time. Export via a simple interface (Prometheus adapter optional, no dependency in core).

---

## 6. Testing and benchmarking strategy

### 6.1 Trace format (`replay` module)

Binary, versioned, one file per player session: header (protocol version, client brand, server fork, config hash), then records `{nanos, direction, packetId, normalized payload}` plus server tick markers and Bukkit facts (game mode, potion changes). Recorded by the platform adapter; replayable offline into `core` without a server. This is the backbone for every number we report.

### 6.2 Trace corpus

| Set | Source | Ground truth |
|---|---|---|
| Legit combat | Real players on a test server / opted-in production players (consent + privacy, §9) | Labelled legit by source; provisional |
| High ping / unstable | Same players behind netem/Toxiproxy profiles (50–400 ms, jitter, loss, burst) | Legit |
| Server lag | Server with injected tick stalls (plugin that sleeps on main thread at chosen rates) | Legit |
| Edge cases | Scripted scenarios: teleports, respawn, vehicles, sneaking at reach limit, knockback chains, block-hitting, rod/projectile combos | Legit |
| Synthetic adversarial | `testkit` generators: reach 3.05–4.0, hitbox expansion 0.05–0.5, aura rotation profiles, timer 1.01–1.5×, selective backtrack 50–500 ms | Exact labels |
| Controlled real cheats | Cheat clients run by us on our own private test server only | Labelled cheat; provisional (settings unknown precisely) |
| FP regression | Every confirmed FP becomes a trace + test, never deleted | Legit |

### 6.3 Unit and property tests

- Geometry: exact ray/AABB cases, randomised property tests ("vanilla ray generated at distance ≤ 3.0 must never flag" across random poses, latencies, interpolation states).
- Interpolation replayer vs. a reference implementation transcribed from the decompiled client.
- Each check: table tests per edge case listed in its design.

### 6.4 Integration tests

- Headless 1.8 bot client (protocol library or own minimal client [verify which library still supports protocol 47]) connecting to a real fork server in CI (Docker), performing scripted combat under netem profiles. Asserts zero flags for legit scripts and expected flags for adversarial scripts.

### 6.5 Accuracy metrics

Per check and per family: true-positive rate at fixed FP budget, FP per 1,000 player-hours, time-to-detect (attacks until flag) as function of cheat strength and latency, evidence ROC from synthetic sets. Every report states corpus size, source and whether ground truth is provisional.

### 6.6 Performance

- JMH: per-event cost of each check, allocation rate (`-prof gc`), geometry kernels.
- Load: N bots (configurable 10–500) in combat on the reference server; measure TPS, Netty event-loop utilisation, CPU (JFR), heap and GC, per-player memory. Baseline run without the anti-cheat for comparison.
- CI fails on > X% regression vs. stored baseline (X set after first baseline).

---

## 7. Acceptance criteria per phase (summary)

| Phase | Done when |
|---|---|
| 1 Core | Verification list closed; trace record/replay works; interpolation replayer matches reference on test vectors; transaction bracket on the real fork; zero-alloc steady state shown in JMH; bot harness in CI. |
| 2 Reach + Hitbox | Zero flags on whole legit corpus incl. high-ping and lag; detection curves for synthetic reach/hitbox published with latency breakdown; debug output reviewed. |
| 3 KillAura | Each sub-check has its own FP rate on the legit corpus; family-combination rule produces zero verdicts on legit corpus; detection on synthetic + controlled real cheats reported as provisional. |
| 4 Backtrack | Selective backtrack detected deterministically in synthetic traces at ≥ configured delay; zero flags on unstable-network corpus; global-backtrack advantage limited to config max (demonstrated). |
| 5 Timer | Detection-time curve vs. timer speed; zero flags under lag/jitter corpus; balance can't be banked. |
| 6 Scoring | Calibrated or rule-based combination documented; mitigation ladder tested end-to-end. |
| 7–8 | Adversarial round, profiling, reproducible benchmark scripts and docs. |

---

## 8. Prioritised roadmap and parallel work

The owner's priority (Reach, Hitbox, KillAura first) changes the order from the original brief: **Reach+Hitbox move up and are built together**, KillAura runs in parallel, Timer moves to the end because it is simplest and independent.

```
Phase 1  CORE (one thread, sequential — the contracts everything else depends on)
   1a  1.8.9 + fork reference docs (§2.5)
   1b  Gradle skeleton, core events, PlayerContext, platform adapter, PacketEvents hook
   1c  LatencyTracker + transaction bracket, SelfState, ViewerEntityTracker + interpolation replayer
   1d  geometry kernel + AttackGeometry contract
   1e  trace recorder/replayer + bot harness + metrics skeleton
   ── interfaces frozen (changes after this go through the core owner) ──

Parallel after 1d/1e:
   Thread A  [HIGHEST]  Reach + Hitbox            (Phase 2)   needs 1c, 1d, 1e
   Thread B  [HIGHEST]  KillAura C1–C4            (Phase 3)   needs 1c, 1d, 1e
   Thread C  [HIGH]     Test corpus + testkit generators + netem/lag profiles   needs 1e
   Thread D  [MEDIUM]   Violation engine + mitigation + config/diagnostics      needs Evidence contract (1b)
   then:
   Thread A2            Backtrack                  needs Reach done (reuses its interpretation set)
   Thread B2            KillAura C5–C7 statistical needs corpus from Thread C
   Thread E  [LOW]      Timer                      needs 1c only; can start any time after Phase 1
Final: Phase 7–8 adversarial round, profiling, benchmarks (one thread, cross-cutting)
   Thread D also delivers the check-toggle menu and auto-ban settings (§5.J) in Phase 6.

Later, low priority (owner request):
Phase 9   Movement engine: 1.8 movement prediction + per-player block cache from chunk packets,
          then Fly, Speed, Step/NoFall-type checks. Big phase; own design review before starting.
Phase 10  FakeLag / Blink detection (builds on LatencyTracker, Timer and Backtrack signals). Last.
```

**Backlog added by the owner (2026-10-20), after Phases 1–6:**

| Item | Notes | Builds on |
|---|---|---|
| Autoclicker (advanced) | Owner wants a very advanced system. Own phase: large click corpus from legit players (butterfly, jitter, drag clicking), distribution + sequence models, per-player baselines. KillAuraF is the seed. | Trace corpus, CombatLog |
| Blink | Outbound packet holding; overlaps Phase 10. | LatencyTracker, Timer balance |
| Lag range | Fake-lag used to close distance/extend reach window. Same family as Blink/FakeLag. | Backtrack, Timer, Reach |
| Velocity (anti-knockback) | Needs movement prediction after `S12` → Phase 9 engine. | Phase 9 |
| Fast Break | Block-break timing vs. tool/enchant/effect/ground state; needs block state at dig position. | Block cache (Phase 9) |
| Aim assist | Subtler than KillAura: humanised rotations biased towards targets. Statistical, extends KillAuraE. | KillAura C5, corpus |
| **Anti-ESP / information hiding** | Defeat Nametags/health-indicator/gear-ESP mods by not sending the data: spoof health in entity metadata to other players, strip enchantment/durability details from other players' equipment, optionally hide entities not in line of sight. Owner wants names of players obscured/replaced (e.g. "Anticheat") for cheat clients. **Research needed** (prior art exists in public anti-ESP plugins); trade-off: legit players also lose that info, and must not break HolographicDisplays/TAB/Teams nametags. Packet-level, independent of detection → can be built in parallel with any phase. | Platform adapter (outbound packet rewrite) |

**On running several agents at once (owner's proposal):** Yes, it fits, but under three rules:
1. **Phase 1 is single-owner.** It defines `PlayerContext`, events, `AttackGeometry`, `Evidence` and the trace format. Parallel threads before that would each invent their own.
2. **Effort is weighted by priority.** Reach+Hitbox and KillAura get their own dedicated threads with the deepest review and the largest test budgets; Timer gets one small thread late.
3. **One repository, one branch per module, contract tests in core.** A module thread that needs a core change asks the core owner instead of editing core itself. Merge order: core → A/B/C/D → A2/B2/E.

Realistic parallelism: 4 threads after Phase 1, 6 at peak. More than that mostly creates merge and review load.

---

## 9. Minimum questions

**Answered by the owner (2026-10-20):** platform = PaperSpigot 1.8.8 build 445; plugin list provided; private test server and cheat clients available; auto-ban off now but configurable in the menu; custom damage, no custom knockback; technical decisions delegated (→ PacketEvents, Gradle, alerts + hit cancellation first).

Java 8 (`1.8.0_412`) confirmed from `latest.log`. `spigot.yml` has `bungeecord: true` → the server sits behind a BungeeCord-compatible proxy. Checks run on this backend; measured RTT includes the proxy hop (consistent per player, so it only shifts baselines). Player IPs come via Bungee IP forwarding.

**Still open:** GitHub repository (Q3, GitHub must be connected first), proxy in front (Q5), and whether opted-in legit traces from real players may be recorded (Q6, second half).

Original list:

1. **Server platform:** which exact server do 1.8.9 players connect to?
   - (a) A native 1.8.8 fork — name it (Spigot / PaperSpigot / PandaSpigot / other). **Recommended.**
   - (b) A modern server with ViaVersion/ViaRewind.
2. **Java version** on production servers (8 / 11 / 17 / 21)?
3. **Repository:** new GitHub repository for this project, or an existing one? (Name it, and it will be attached.)
4. **Dependencies:** may we depend on PacketEvents? (Yes recommended / No → own Netty handler.)
5. **Other combat-affecting plugins and proxy:** knockback/combat plugins, NPC plugins, BungeeCord/Velocity, Geyser? A list is enough.
6. **Testing resources:** do you have a private test server where we may run cheat clients for labelled traces, and can we record opted-in legit player traces?
7. **Punishment policy:** auto-ban allowed at high confidence, or mitigation + staff alerts only? (Recommended: alerts + hit cancellation first, auto-ban off until calibrated.)

---

## 10. Known risks

- Unverified 1.8.9 details (§2.1 [verify] items) — mitigated by Phase 1a reference docs; any wrong fact found later becomes a regression test.
- Fork differences (tick loop, packet flush, knockback) can break transaction bracketing — mitigated by naming one supported fork.
- Interaction with other plugins that inject Netty handlers or use transactions.
- Ground truth for "legit" and "real cheat" traces is provisional; reported numbers will say so.
- Statistical KillAura signals are the most FP-prone part; they never act alone.
