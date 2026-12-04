# AntiCheat189

Server-authoritative anticheat for **Minecraft 1.8.9 clients** (protocol 47) on **PaperSpigot 1.8.8**. Every check
models the exact 1.8.9 client (packet order, physics, float rounding) and is tuned against a corpus of real legit and
cheat traces, so the defaults are strict without flagging legitimate players.

Design: [`docs/design/phase0-architecture.md`](docs/design/phase0-architecture.md) ·
Client facts: [`docs/reference/client-1.8.9.md`](docs/reference/client-1.8.9.md) ·
Progress: [`STATUS.md`](STATUS.md) · Checks: [`docs/checks/`](docs/checks/)

## What it detects

- **Combat:** Reach, Hitbox, KillAura (packet order, multi-target, rotations, triggerbot, AutoBlock, bait/clone
  probes), Aim, Wall, AutoClicker, Criticals, KeepSprint, WTap, BlockHit, HitSelect, Velocity, Knockback delay and
  displacement.
- **Lag abuse:** Backtrack, FakeLag, Blink (optional proxy plugin for BungeeCord/Velocity), PingSpoof, Timer, TickBase.
- **Movement:** full 1.8.9 movement prediction (PredictionA) with setbacks, Speed, Fly, Step, Phase, Jump, NoSlow,
  GroundSpoof, Sprint, HorseJump.
- **Player/world:** InventoryWalk, ChestStealer, AutoPot, Refill, FastBreak, FastPlace, Nuker, Scaffold,
  Tower, FastEat, FastBow, Regen, AutoFish, AutoRespawn, Interact, BadPackets, Crasher, client brand checks.
- **Anti-ESP:** hides other players' health, effects, gear details and (optionally) names from cheat clients.

## Requirements

| | |
|---|---|
| Server | PaperSpigot/Spigot 1.8.8, Java 8 or newer |
| Clients | 1.8.9 (protocol 47); the checks model this client only |
| Dependency | [PacketEvents](https://modrinth.com/plugin/packetevents) 2.14.0 or newer, installed as its own plugin |
| Proxy (optional) | BungeeCord/Waterfall (Java 8) or Velocity (Java 11+), only for BlinkG |

## Download

Every push and pull request is built by GitHub Actions. Open the repository's **Actions** tab, pick the newest green
**build** run on `main`, and download the artifact `AntiCheat189-build<run>-<sha>`. The zip contains:

- `AntiCheat189-0.1.0-build<run>-<sha>.jar`: the server plugin.
- `AntiCheat189-Proxy-0.1.0-build<run>-<sha>.jar`: the optional proxy plugin.

The build number is shown in the startup log (`Build: ...`), by `/ac version` and in `/ac menu`.

## Modules

| Module | Purpose |
|---|---|
| `geometry` | Allocation-free math: vanilla trig, look vectors, AABB and ray queries. |
| `core` | Platform-independent model: latency, attacker state, other players as each client sees them, attack geometry. |
| `replay` | Trace recording/replay of the normalized packet stream. |
| `platform-spigot18` | Bukkit plugin: PacketEvents bridge, transaction pings, commands, menu, `config.yml`. |
| `proxy-protocol` | Wire format and HMAC of the BlinkG proxy probe, shared by server and proxy. |
| `platform-proxy` | `AntiCheat189-Proxy`: one jar for BungeeCord and Velocity. |

## Build

```
./gradlew build
```

Requires JDK 17 (bytecode targets Java 8) and network access to Maven Central, `hub.spigotmc.org` and
`repo.codemc.io`. The plugin jar is `platform-spigot18/build/libs/AntiCheat189-<version>.jar`, the proxy jar
`platform-proxy/build/libs/AntiCheat189-Proxy-<version>.jar`. The Velocity part of the proxy jar is only built with
`-Pvelocity` (its API lives on `repo.papermc.io`); CI always builds it.

## Install

1. Install [PacketEvents](https://modrinth.com/plugin/packetevents) 2.14.0 or newer as a plugin.
2. Drop `AntiCheat189-<version>.jar` into `plugins/` and restart the server (not `/reload`).
3. Optional, for BlinkG behind a proxy: drop `AntiCheat189-Proxy-<version>.jar` into the proxy's `plugins/` folder.
4. Edit `plugins/AntiCheat189/config.yml` if needed and run `/ac reload`. New checks only alert and log; automatic
   bans are off unless `punishment.auto-ban` is turned on.
5. Commands (permission `anticheat.admin`):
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

## License and credits

AntiCheat189 is free software under the [GNU General Public License v3.0](LICENSE). Code and ideas taken from other
projects (mainly [GrimAC](https://github.com/GrimAnticheat/Grim), GPL-3.0) are listed in [CREDITS.md](CREDITS.md).

Minecraft is a trademark of Mojang/Microsoft. This project is not affiliated with Mojang or Microsoft.
