# Status

## Phase 1 — Protocol instrumentation, player state, test infrastructure (in review)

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
- No checks, scoring or mitigation yet (Phase 2+). Nothing is flagged.
- Not yet run on the real PaperSpigot 1.8.8 server. Needed: verify transaction ordering on build 445, that
  PacketEvents and ProtocolLib/ViaVersion/LightAntiCheat coexist, and that `/ac debug` distances match real hits.
- Clients joining through ViaVersion (not protocol 47) are tracked but must be exempt from combat checks.
- Mobs and non-player entities are not tracked (only `S0C` players, including Citizens NPCs).
- Block occlusion (hitting through walls) is not modelled.
- Trace files are written on the network thread through a 64 KB buffer; meant for the test server.
