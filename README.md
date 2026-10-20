# anticheat-189

Server-authoritative combat anti-cheat for Minecraft 1.8.9 clients on PaperSpigot 1.8.8.

Design: [`docs/design/phase0-architecture.md`](docs/design/phase0-architecture.md) ·
Client facts: [`docs/reference/client-1.8.9.md`](docs/reference/client-1.8.9.md) ·
Progress: [`docs/STATUS.md`](docs/STATUS.md)

## Modules

| Module | Purpose |
|---|---|
| `geometry` | Allocation-free math: vanilla trig, look vectors, AABB and ray queries. |
| `core` | Platform-independent model: latency, attacker state, other players as each client sees them, attack geometry. |
| `replay` | Trace recording/replay of the normalized packet stream. |
| `platform-spigot18` | Bukkit plugin: PacketEvents bridge, transaction pings, diagnostics commands. |

## Build

```
./gradlew build
```

Requires network access to Maven Central, `hub.spigotmc.org` and `repo.codemc.io`. The plugin jar is
`platform-spigot18/build/libs/AntiCheat189-<version>.jar`.

## Install (test server)

1. Install [PacketEvents](https://modrinth.com/plugin/packetevents) 2.14.0 or newer as a plugin.
2. Drop `AntiCheat189-<version>.jar` into `plugins/`.
3. `/ac info <player>`, `/ac debug <player>` (live attack geometry), `/ac trace <player>` (record a replayable trace
   to `plugins/AntiCheat189/traces/`).

Phase 1 only measures; it does not flag or punish.
