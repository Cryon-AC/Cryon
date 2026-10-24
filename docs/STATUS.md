# Status

## Anti-ESP / anti-Nametags (in progress, own branch)

- Outbound rewrite of what clients are told about other players, documented in `docs/checks/anti-esp.md`: fixed
  health and no absorption, no potion effects, stripped armor/held item (durability, enchantments, NBT; glint kept
  optionally), and optional per-viewer pseudonyms with team/score rewriting. Config section `anti-esp`, toggles in
  `/ac menu`. Pure logic in `core/.../shield` with unit tests; runs after the core has seen the real packets.
- Positions are not hidden (no visibility culling); names still leak through chat and tab-complete.
- Still needed: live test on the server (PacketEvents re-encode of 1.8 player info and team packets, ViaVersion
  clients, Citizens NPCs, team-colored leather armor, death animation).

## Backtrack / FakeLag (in progress, own branch)

- BacktrackA (inbound holds while fighting) and FakeLagA (outbound holds and bursts while fighting) in
  `core/.../check/lag/LagChecks`, documented with measured results in `docs/checks/backtrack-fakelag.md`. New additive
  core hook `PlayerContext.TransactionListener` (every own transaction answer with its round trip).
- Combat-vs-calm baseline (combat hold rate must be 4x (BacktrackA) or 3x (FakeLagA) the player's calm rate, with a prior) after a false BacktrackA on a legit
  player with bad wifi. Zero failures on all legit traces, including that one (`LagTraceTest`). Detected: Vape Backtrack, Drip Backtrack 100 and 250, Drip LagRange,
  Drip FakeLag with Legit mode + Flush, Vape FakeLag Dynamic (6 of 8). Not detectable: constant-delay FakeLag (Vape
  Latency, Drip Static), which looks exactly like real ping.
- Detection is slower with the baseline (first failure 18-63 s). Still needed: a Clumsy Drop-only legit trace, live
  check on the test server.

## AutoClicker (in progress, own branch)

- AutoClickerA (click-rate cap, 5 s average of clicks per client tick) in `core/.../check/autoclicker/`, documented in
  `docs/checks/autoclicker.md`. Corpus: 0 failures on legit traces (highest 18.6 clicks/s).
- AutoClickerB (rhythm: 2-tick gaps that never come in pairs). Catches Vape Normal; 0 failures on hotel, delta002,
  Charli and the legit corpus.
- AutoClickerC (bursts: over 40 clicks/s across 10 ticks). 100 clicks/s alerts after 0.25 s, confirmed after 0.5 s.
- Still needed: traces labelled human vs. clicker for the rhythm checks.

## Velocity (in progress, own branch)

- VelocityA (vertical) and VelocityB (horizontal) in `core/.../check/velocity/VelocityChecks`, documented in
  `docs/checks/velocity.md`. The first tick after a knockback must match the velocity up to one key input, a jump and
  the 0.6 slowdown of hitting back; judged only in open air (main-thread block check).
- New contract events (additive): `serverEntityVelocity`, `serverExplosion`, `serverEntityEffect`,
  `serverRemoveEntityEffect`; trace records 32-35.
- Zero failures in 4 simulated hours across 4 network profiles; partial-knockback clients (down to 90%) confirmed.
- Still needed: real legit traces with knockback and Vape/Drip Velocity traces.

## Timer (in progress, own branch)

- TimerA (fast) and TimerB (slow) in `core/.../check/timer/TimerChecks`, documented with measured results in
  `docs/checks/timer.md`. Balance clamped to the client clock lower bound from transaction answers, so network
  clumping cannot cause flags and lagging cannot bank time; vanilla catch-up ticks (10 per frame) are allowed.
- Zero failed ticks on the whole corpus and in 22.5 simulated hours across 9 hostile network/fps profiles; corpus
  traces sped up 1-10% are detected (1%: 15-26 s to the first alert, 10%: 1-7 s).
- Still needed: real high-ping / low-fps legit traces, a real timer client trace, live check on the test server.

## KillAura (in progress, own branch)

- KillAuraA (packet order: no swing, after sprint/sneak, after the tick), KillAuraB (two targets in one tick) and
  KillAuraD (combat rotations that are not whole mouse steps), documented with measured results in
  `docs/checks/killaura.md`. KillAuraC (aim geometry) is left to HitboxA.
- WallA (hits through walls of full opaque blocks, judged on the main thread against the blocks the client had),
  documented in `docs/checks/wall.md`.
- Zero failures on all 5 legit corpus traces (up to ~340 ms ping) and in 8 simulated hours across 21 hostile profiles.
  Simulated auras: A and B confirmed within 1 s of the first fight, D within 15 s. On the real Vape v4 traces B confirms
  the two-target tests (all 230 two-target ticks of test 2); the low-angle and wall tests are caught by HitboxA (Vape
  sent vanilla packet order and no rotations of its own).
- Still needed: a live test of WallA on the server, a real trace of a rotating aura, and a click-pattern check for
  auras that only hit what is under the crosshair.

## Phase 2 — Reach and Hitbox (in progress)

### Done
- Checks ReachA, ReachB, HitboxA (`core/.../check/CombatChecks`) with per-check buffers and settings, documented in
  `docs/checks/reach-hitbox.md` with measured results.
- Game mode tracking (`GameModeTracker`): creative raises the reach limit to 6.0, spectator attacks are skipped.
  New contract event `serverGameMode` and trace record type 28.
- Plugin: `config.yml` per check (enabled, alerts, threshold, decay, margin), `/ac checks|toggle|alerts|reload`,
  staff alerts (`anticheat.alerts`) and `violations.log`. Only native 1.8.x clients are checked.
- Real trace corpus (8 traces: 2 legit, 6 cheats from Vape v4 and Drip) replayed on every build by `CorpusTest`:
  legit attacks must never fail a check, cheats must flag.
- Traces started mid-session now begin with a snapshot (visible players and game mode).

### Still needed for Phase 2 acceptance
- Legit traces at high ping / jitter / packet loss (owner records with Clumsy).
- Live check on the test server that alerts and `/ac toggle` behave as expected.

## Phase 1 — Protocol instrumentation, player state, test infrastructure (accepted 2026-10-20)

### Done
- Gradle multi-module build, Java 8 bytecode (`geometry`, `core`, `replay`, `platform-spigot18`).
- 1.8.9 behaviour reference with source locations: `docs/reference/client-1.8.9.md`.
- `geometry`: vanilla sine table and look vector, AABB, ray entry distance, point distance, required expansion.
- `core`:
  - `ConnectionEvents`: the normalized packet contract (also the trace format).
  - `LatencyTracker`: own transaction pings with sequence numbers, RTT, keep-alive RTT, protocol anomalies.
  - `SelfState`: attacker pose from flying packets, 0.03 omission, sneak state, teleport answers.
  - `TrackedPlayer`/`EntityTracker`: other players as each viewer's client sees them, with transaction-bracketed
    uncertainty branches and radius-bounded merging.
  - `AttackGeometry`/`AttackResult`: most favourable legitimate interpretation of every attack (ray distance,
    point distance, required hitbox expansion), resolved at the end of the attack's client tick.
- `replay`: binary trace format, writer, reader, tee.
- `platform-spigot18`: PacketEvents bridge (inbound at LOWEST, outbound at MONITOR), tick-start and post-burst
  transaction pings, session lifecycle, `/ac info|debug|trace <player>`.
- Tests: geometry properties, tracker forking/convergence, latency anomalies, trace round trip, and a simulated
  1.8.9 client (`core/src/testFixtures/.../VanillaCombatSimulation`) fighting through 6 network profiles.

### Measured (synthetic, provisional)
Simulated vanilla client vs. the reconstruction, server-side wire log only:
- 26,758 legitimate attacks across 0–300 ms RTT and up to 200 ms jitter: **0** with favourable ray distance above 3.0,
  **0** needing hitbox expansion. Worst favourable distance 2.994.
- Per-hit share of cheating hits (true distance 3.1–4.0) measured above 3.0: 78–100% depending on network profile
  (lowest at extreme jitter). This is per single hit, before any buffering.

These numbers come from a simulator written from the same reference, so they prove internal consistency, not
real-world accuracy. Real traces from the test server are the next validation step.

### Not done in Phase 1 / known risks
- Not yet run on the real PaperSpigot 1.8.8 server. Needed: verify transaction ordering on build 445, that
  PacketEvents and ProtocolLib/ViaVersion/LightAntiCheat coexist, and that `/ac debug` distances match real hits.
- Clients joining through ViaVersion (not protocol 47) are tracked but must be exempt from combat checks.
- Mobs and non-player entities are not tracked (only `S0C` players, including Citizens NPCs).
- Block occlusion (hitting through walls) is not modelled.
- Trace files are written on the network thread through a 64 KB buffer; meant for the test server.
