# anticheat-189

Server-authoritative combat anti-cheat for Minecraft 1.8.9 clients on PaperSpigot 1.8.8.

Design: [`docs/design/phase0-architecture.md`](docs/design/phase0-architecture.md) ·
Client facts: [`docs/reference/client-1.8.9.md`](docs/reference/client-1.8.9.md) ·
Progress: [`STATUS.md`](STATUS.md)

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
3. Commands (permission `anticheat.admin`):
   - `/ac checks` lists every check with its settings; `/ac toggle <check>` turns one on or off (saved to
     `config.yml`); `/ac reload` reloads `config.yml`.
   - `/ac alerts` turns your own alerts on or off (alerts need `anticheat.alerts`).
   - `/ac info <player>`, `/ac debug <player>` (live attack geometry), `/ac trace <player>` (record a replayable trace
     to `plugins/AntiCheat189/traces/`).
   - `/ac lookup <player> [entries]` shows what a player was flagged for, also offline: totals per check (highest VL,
     furthest beyond the limit) and the newest flags with evidence (e.g. the reach distance). Also under Spillere in
     `/ac menu`. Stored per UUID in `plugins/AntiCheat189/history/` (section `history` in `config.yml`).
   - `/ac alts <player>` lists the accounts most like a player (client, settings, sensitivity, ping, hashed IP); staff
     are told when a new account looks like a banned one ([`docs/checks/alts.md`](docs/checks/alts.md)).

Checks raise alerts and write `plugins/AntiCheat189/violations.log`. Confirmed violations cancel hits or set the player
back, and with `punishment.auto-ban` on a check's `ban-vl` runs the ban command
([`docs/checks/punishment.md`](docs/checks/punishment.md)). The `anti-esp` section of
`config.yml` hides other players' health, effects, gear details and (optionally) names from cheat clients
([`docs/checks/anti-esp.md`](docs/checks/anti-esp.md)).

## Trace corpus

Real traces from the test server live in `replay/src/test/resources/corpus/` with labels in `corpus.tsv`, and
`CorpusTest` replays all of them on every build. To inspect one trace:

```
java -cp replay/build/classes/java/main:core/build/classes/java/main:geometry/build/classes/java/main \
  com.rajozost.anticheat.replay.TraceReport <file.actrace> [--attacks]
```

## Credits

The movement prediction (PredictionA, `core/.../movement/`) reproduces the 1.8.9 client's own movement code. OptiFine's
1.8 "Fast Math" sine table in `FastMath.java` follows GrimAC's `LegacyFastMath`, and the newer one Lunar uses
(`ModernFastMath.java`) its `OptifineFastMath`
([GrimAnticheat/Grim](https://github.com/GrimAnticheat/Grim), GPL-3.0); the idea of predicting every input and
following the client's position is Grim's as well. The plugin will be released under the GPL. Every borrowed idea and copied piece of code is listed in
[CREDITS.md](CREDITS.md).
