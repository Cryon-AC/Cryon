<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/assets/logo/cryon-logo-moerk.svg">
    <img src="docs/assets/logo/cryon-logo-lys.svg" alt="Cryon" width="360">
  </picture>
</p>
<p align="center">
  <a href="https://discord.gg/6aqV7Pb8nK"><img src="https://img.shields.io/badge/Discord-join%20the%20community-5865F2?logo=discord&logoColor=white" alt="Discord"></a>
</p>

# Cryon

Server-authoritative anticheat for **Minecraft 1.8.9 clients** (protocol 47) on **PaperSpigot 1.8.8**, with 1.7.10
clients through ViaRewind judged by 1.7.10's own rules. Every check models the exact client (packet order, physics,
float rounding) and is tuned against a corpus of real legit and cheat traces, so the defaults are strict without
flagging legitimate players.

Design: [`docs/design/phase0-architecture.md`](docs/design/phase0-architecture.md) ·
Client facts: [`docs/reference/client-1.8.9.md`](docs/reference/client-1.8.9.md) ·
Progress: [`STATUS.md`](STATUS.md) · The 24 checks: [`docs/CHECKS.md`](docs/CHECKS.md) · Measurements: [`docs/checks/`](docs/checks/)

## What it detects

24 checks, each made of rules that look at one kind of cheat from different sides ([`docs/CHECKS.md`](docs/CHECKS.md)):

- **Combat:** Reach, Hitbox, KillAura (packet order, multi-target, rotations, triggerbot, AutoBlock, bait/clone
  probes), Aim, Wall, AutoClicker, Criticals, KeepSprint, WTap, BlockHit, HitSelect, Velocity, Knockback delay and
  displacement.
- **Lag abuse:** Backtrack, FakeLag, Blink (optional proxy plugin for BungeeCord/Velocity), PingSpoof, Timer, TickBase.
- **Movement:** full 1.8.9 movement prediction (PredictionA) with setbacks, Speed, Fly, Step, Phase, Jump, NoSlow,
  GroundSpoof, Sprint, HorseJump. Vehicle flight and speed for modern servers are built, not yet active.
- **Player/world:** InventoryWalk, ChestStealer, AutoPot, Refill, FastBreak, FastPlace, Nuker, Scaffold,
  Tower, FastBow, AutoFish, AutoRespawn, Interact, BadPackets, Crasher, client brand checks.
- **Anti-ESP:** hides other players' health, effects, gear details and (optionally) names from cheat clients.

## Project status

Developed with the help of AI. Every change is tested against recorded fights, simulated cheats and bots on a real
Paper 1.8.8 test server.

Cryon is not yet proven on a live server with real players. Read this before you rely on it:

- **Alerts only by default.** Every check alerts and writes `violations.log`; automatic bans are off
  (`punishment.auto-ban: false`, and new checks have `ban-vl: 0`). A confirmed violation (several failures in a row,
  usually a few failures, but setback checks such as PredictionA and the Blink checks can act on one) cancels the
  player's hits or sets them back; checks STATUS lists as alert/log only never mitigate.
- **What is tested.** 44 rows of [`STATUS.md`](STATUS.md) catch real cheat traces with 0 failures on every legit
  trace (about 180 traces from a handful of players, replayed by `SimulatorTest` on every build). 95 are tested on unit tests and the
  replay simulator only and wait for cheat traces; 22 need a live test (they depend on the live server's world or
  network); 11 cannot be measured on traces at all. Live tested so far: Anti-ESP, the menu and AutoFishB.
- **Where false positives may still show up.** Every check document in [`docs/checks/`](docs/checks/) lists its known
  false-positive risks and the legit traces it has been run on (ping, jitter, packet loss). [`STATUS.md`](STATUS.md)
  has one row per check.

If a legit player flags: with `cryon.report` (default: op; give it to trusted testers) the player runs
`/cryon report <reason>` right after the false flag, which saves their own last minutes pseudonymized in
`plugins/Cryon/reports/` ([`docs/REPORT.md`](docs/REPORT.md)); staff can instead record `/ac trace <player>`
([`docs/TRACING.md`](docs/TRACING.md)). Open a **False flag** issue with the trace. Bypasses go privately through [SECURITY.md](SECURITY.md), never into a public issue.

## Requirements

| | |
|---|---|
| Server | PaperSpigot/Spigot 1.8.8, Java 8 or newer |
| Clients | 1.8.9 (protocol 47): every check. 1.7.10 through ViaRewind: every check with 1.7.10's rules ([`docs/CLIENT-1.7.md`](docs/CLIENT-1.7.md)). 1.9+ through ViaVersion: kicked by default (`client-version.kick`); let in, they get Reach, Hitbox, Timer, Velocity, KillAura (A, B, I) and AutoClicker with their own version's geometry ([`docs/CLIENT-1.9.md`](docs/CLIENT-1.9.md)) |
| Dependency | None: [PacketEvents](https://github.com/retrooper/packetevents) 2.14.0 is shaded and relocated into the jar |
| Proxy (optional) | BungeeCord/Waterfall (Java 8) or Velocity (Java 11+), only for BlinkG |
| ViaVersion/ViaRewind | On the 1.8.8 server itself, never only on the proxy: with Via on BungeeCord/Velocity every client arrives as 1.8.9, so 1.9+ and 1.7 clients get every 1.8.9 check and `client-version.kick` cannot see them (the plugin warns at startup) |

## Download

**Releases** (recommended): the repository's [Releases](https://github.com/Cryon-AC/Cryon/releases) page has
`Cryon-<version>.jar` (the server plugin), `Cryon-Proxy-<version>.jar` (the optional proxy plugin), their SHA-256 sums
and a changelog. Every release is built from a commit on `main` whose full test suite passed
([`docs/RELEASING.md`](docs/RELEASING.md)).

**Test builds:** every push and pull request is built by GitHub Actions. Open the repository's **Actions** tab, pick
the newest green **build** run on `main`, and download the artifact `Cryon-build<run>-<sha>`. The zip contains
`Cryon-0.1.0-build<run>-<sha>.jar` and `Cryon-Proxy-0.1.0-build<run>-<sha>.jar`.

The version is shown in the startup log (`Build: ...`), by `/ac version` and in `/ac menu`.

## Modules

| Module | Purpose |
|---|---|
| `geometry` | Allocation-free math: vanilla trig, look vectors, AABB and ray queries. |
| `core` | Platform-independent model: latency, attacker state, other players as each client sees them, attack geometry. |
| `replay` | Trace recording/replay of the normalized packet stream. |
| `platform-spigot18` | Bukkit plugin: PacketEvents bridge, transaction pings, commands, menu, `config.yml`. |
| `proxy-protocol` | Wire format and HMAC of the BlinkG proxy probe, shared by server and proxy. |
| `platform-proxy` | `Cryon-Proxy`: one jar for BungeeCord and Velocity. |

## Build

```
./gradlew build
```

Requires JDK 17 (bytecode targets Java 8) and network access to Maven Central, `hub.spigotmc.org` and
`repo.codemc.io`. The plugin jar is `platform-spigot18/build/libs/Cryon-<version>.jar`, the proxy jar
`platform-proxy/build/libs/Cryon-Proxy-<version>.jar`. The Velocity part of the proxy jar is only built with
`-Pvelocity` (its API lives on `repo.papermc.io`); CI always builds it.

## Install

1. Drop `Cryon-<version>.jar` into `plugins/` and restart the server (not `/reload`). PacketEvents is built in:
   no separate plugin is needed, and another plugin's own PacketEvents (standalone or shaded, e.g. Grim) can stay.
   Coming from AntiCheat189 (the old name): delete the old `AntiCheat189-*.jar`; `plugins/AntiCheat189/` moves to
   `plugins/Cryon/` on the first start, and the old `anticheat.*` permissions keep working.
2. Optional, for BlinkG behind a proxy: drop `Cryon-Proxy-<version>.jar` into the proxy's `plugins/` folder (it keeps
   the secret from an old `AntiCheat189-Proxy` folder).
3. Edit `plugins/Cryon/config.yml` if needed and run `/ac reload`. New checks only alert and log; automatic
   bans are off unless `punishment.auto-ban` is turned on.
4. Run `/ac menu` in game to see every check, its live numbers and its settings.

### First week on a server

1. Keep the defaults: alerts on, auto-ban off. Give staff `cryon.alerts`.
2. Play normally and watch `/ac margins`: it shows how close legit players came to each limit. A check that flags a
   player you trust: record `/ac trace <player>` and report it before you raise its `margin`.
3. 1.9+ clients are kicked by default, because they slip past most checks. Set `client-version.kick: false` only if
   you need them. ViaVersion may run on the server or on the proxy: the startup log line `Client versions: ...` says
   which setup was found (with ViaVersion on the proxy, see [`docs/checks/client.md`](docs/checks/client.md)).
4. Only then consider `punishment.auto-ban` and per-check `ban-vl`, starting with the exact checks (the ones whose
   document says "Exact"). `/ac preset ClaudeConfig` writes the strictest margins the corpus allows.

## Commands

See [staff command help](docs/COMMANDS.md), also available as `/ac help`.

Every command needs `cryon.admin` (default: op). Plain `/ac` opens the menu.

| Command | What it does |
|---|---|
| `/ac menu` | Chest menu with every check by category (Combat, Movement, Lag, Players), toggles and settings. |
| `/ac checks [check]` | Lists the 24 checks, or the rules of one with their settings. |
| `/ac toggle <check>` | Turns a check (`Reach`) or one of its rules (`ReachA`) on or off (saved to `config.yml`). |
| `/ac alerts` | Turns your own chat alerts on or off (receiving alerts needs `cryon.alerts`). |
| `/ac reload` | Reloads `config.yml`. |
| `/ac version` | Shows the build (also in the startup log). |
| `/ac preset ClaudeConfig` | Writes the strictest settings the trace corpus allows ([`docs/checks/claudeconfig.md`](docs/checks/claudeconfig.md)). |
| `/ac info <player>` | Live numbers of every check for one player. |
| `/ac debug <player>` | Live attack geometry (reach, hitbox, look rays) in chat. |
| `/ac trace <player>` | Starts/stops a replayable trace in `plugins/Cryon/traces/` ([`docs/TRACING.md`](docs/TRACING.md)). Arms it for the next join if the player is offline. |
| `/ac view <nr>` / `/ac view trace <nr>` | Writes a web page that replays that auto-replay or trace in 3D with flags and reach lines, for staff and appeals ([`docs/VIEWER.md`](docs/VIEWER.md)). Works from the console. |
| `/ac lookup <player> [entries]` | Flag history, also for offline players: totals per check and the newest flags with evidence. |
| `/ac profile <player>` | Long-term combat profile over all stored sessions. |
| `/ac alts <player>` | Accounts most like this one (client, settings, sensitivity, ping, hashed IP) ([`docs/checks/alts.md`](docs/checks/alts.md)). |
| `/ac replays [player\|keep <nr>]` | Automatic replays saved around confirmed flags; `keep` stores one for good. |
| `/ac test [on\|off\|list [player]\|zip\|clear]` | Test mode: every flag of every player saves a replay. |
| `/ac probe <player> autofish\|killaura\|lasthit\|velocity` | Forces one decoy probe on a suspect, also with its check off. |
| `/ac banwave [run\|cancel <player>\|add <player> [reason]\|clear\|on\|off]` | The ban wave queue ([`docs/checks/punishment.md`](docs/checks/punishment.md)). |
| `/ac discord [test\|on\|off]` | The Discord webhook for alerts and bans. |
| `/ac perf [reset\|detail [seconds]]` | CPU and memory the anticheat uses, in total or per check. |
| `/ac margins [reset]` | The closest any legit player came to each limit. |
| `/ac net [player]` | How each connection is classified and whether kernel TCP data can be read (BlinkG, PingSpoof). |
| `/ac telemetry` | Today's live telemetry: failures, flags per 1,000 player minutes, share of sessions flagged ([`docs/TELEMETRY.md`](docs/TELEMETRY.md)). |
| `/ac upload [now]` | Automatic upload of traces, replays and telemetry to a private GitHub repository; `now` scans at once. |

| Permission | Default | Meaning |
|---|---|---|
| `cryon.admin` | op | All `/ac` commands. |
| `cryon.alerts` | op | Receive alerts in chat. |
| `cryon.bypass` | false | Never auto-banned or set back (hits are still cancelled). |
| `cryon.report` | op | `/cryon report [reason]`: sends the last minutes of one's own trace, pseudonymized ([`docs/REPORT.md`](docs/REPORT.md)). |
| `cryon.lasthit` | false | Marks a guard for KillAuraL's clone (`guard-clone.guard-permissions`). |

## Configuration

See the [complete configuration reference](docs/CONFIG.md) for every shipped setting and its range.

`plugins/Cryon/config.yml` is written on first start and documents every key in comments. Change it and run
`/ac reload`, or change values in `/ac menu` (which rewrites the file). Checks run with built-in defaults, so the file
only holds the per-check values you change; a default improved in a later build reaches every value you left alone.
A config.yml from before this (every check listed) is cut down to your own changes once, at the first start. The
main sections:

| Section | Purpose |
|---|---|
| `checks.<Check>` | Only what you change. For one of the [24 checks](docs/CHECKS.md): `enabled`, `alerts`, `mitigate` (cancel hits or set back), `ban-vl`, `ban-weight`, `setback-vl`. For one of its rules (`checks.Reach.rules.A`) also `threshold` (buffer for a confirmed violation), `decay` and `margin` (extra tolerance beyond vanilla, default 0). `/ac checks <check>` lists the rules with their current values. |
| `client`, `client-version` | Forbidden brands, Forge mods and channels; what to do with non-1.8 clients joining through ViaVersion. |
| `alerts`, `rating` | Alert cooldown in chat; the cheat rating (0-100 %) shown to staff. |
| `mitigation` | Server-side hit validation, hit cancelling, Timer packet dropping, CPS cap. |
| `anti-esp` | Hides other players' health, effects, gear details and (optionally) names from cheat clients. |
| `guard-clone`, `velocity-probe` | Decoy probes for KillAura and Velocity. |
| `blinkg-proxy`, `kernel-tcp` | BlinkG behind BungeeCord/Velocity (shared secret from the proxy plugin) and kernel TCP reading. |
| `replay`, `history`, `alts` | Automatic replays, flag history and alt tracking storage. |
| `punishment` | Auto-ban (off by default), simple or weighted mode, ban command, ban waves. |
| `discord` | Webhook URL (https only) for alerts and bans. |

Defaults are as strict as the trace corpus allows with zero legit false positives. A new check only alerts and logs
until it has been proven on live servers.

Checks raise alerts and write `plugins/Cryon/violations.log`. Confirmed violations cancel hits or set the player
back, and with `punishment.auto-ban` on a check's `ban-vl` runs the ban command
([`docs/checks/punishment.md`](docs/checks/punishment.md)). Anti-ESP: [`docs/checks/anti-esp.md`](docs/checks/anti-esp.md).

## Trace corpus

Real traces from the test server live in `replay/src/test/resources/corpus/` with labels in `corpus.tsv`, and
`CorpusTest` replays all of them on every build. To inspect one trace:

```
java -cp replay/build/classes/java/main:core/build/classes/java/main:geometry/build/classes/java/main \
  com.rajozost.anticheat.replay.TraceReport <file.actrace> [--attacks]
```

## Contributing

Bug reports, false positives and traces are welcome. Read [CONTRIBUTING.md](CONTRIBUTING.md) first. Report bypasses
privately, as described in [SECURITY.md](SECURITY.md).

## License and credits

Cryon is free software under the [GNU General Public License v3.0](LICENSE). Code and ideas taken from other
projects (mainly [GrimAC](https://github.com/GrimAnticheat/Grim), GPL-3.0), and the licenses of every bundled or build
library, are listed in [CREDITS.md](CREDITS.md).

Minecraft is a trademark of Mojang/Microsoft. This project is not affiliated with Mojang or Microsoft.
