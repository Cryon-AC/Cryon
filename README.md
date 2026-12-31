<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/assets/logo/cryon-logo-moerk.svg">
    <img src="docs/assets/logo/cryon-logo-lys.svg" alt="Cryon" width="360">
  </picture>
</p>
<p align="center">
  <a href="https://discord.gg/3TKUHVuaU"><img src="https://img.shields.io/badge/Discord-join%20the%20community-5865F2?logo=discord&logoColor=white" alt="Discord"></a>
</p>

# Cryon

Server-authoritative anticheat for **Minecraft 1.8.9 clients** (protocol 47) on **PaperSpigot 1.8.8**, with 1.7.10
clients through ViaRewind judged by 1.7.10's own rules. Every check models the exact client (packet order, physics,
float rounding) and is tuned against a corpus of real legit and cheat traces, so the defaults are strict without
flagging legitimate players.

Client facts: [`docs/reference/client-1.8.9.md`](docs/reference/client-1.8.9.md) ·
Progress: [`STATUS.md`](STATUS.md) · The 22 checks: [`docs/CHECKS.md`](docs/CHECKS.md) · Measurements: [`docs/checks/`](docs/checks/)

## What it detects

22 checks, each made of rules that look at one kind of cheat from different sides ([`docs/CHECKS.md`](docs/CHECKS.md)):

- **Combat:** Reach, Hitbox, KillAura (packet order, multi-target, rotations, triggerbot, AutoBlock), Aim, Wall, AutoClicker, Criticals, KeepSprint, WTap, BlockHit, HitSelect, Velocity, Knockback delay and
  displacement.
- **Lag abuse:** Backtrack, FakeLag, Blink, PingSpoof, Timer, TickBase.
- **Movement:** full 1.8.9 movement prediction (PredictionA: speed, fly, step, spider, strafe) with setbacks, Phase, Jump, NoSlow,
  GroundSpoof, Sprint, HorseJump. Experimental: flight and speed of boats and mounts on modern servers.
- **Player/world:** InventoryWalk, ChestStealer, AutoPot, Refill, FastBreak, FastPlace, Nuker, Scaffold,
  Tower, FastBow, AutoFish, AutoMine, Interact, BadPackets, Crasher, client brand checks.
- **Anti-ESP:** hides other players' health, effects, gear details and (optionally) names from cheat clients.

## Project status

Cryon is in active development and testing.

Developed with the help of AI. Every change is tested against recorded fights, simulated cheats and bots on a real
Paper 1.8.8 test server.

- **Tested on every build of `main`:** all recorded legit and cheat traces are replayed and must give no new false flag
  and lose no detection. Simulated cheats, a red team search and a packet fuzzer look for gaps, and bots, legit and
  cheating, play on a real Paper 1.8.8 server.
- **Per check:** [`STATUS.md`](STATUS.md) marks each check *Tested* (catches real cheat traces, 0 failures on legit
  ones) or *Requires more testing*. Measurements are in [`docs/checks/`](docs/checks/).
- **What it does by default:** every check alerts and writes `violations.log`. A confirmed violation cancels the
  player's hits or sets them back; checks marked alert/log only never do. Automatic bans are off
  (`punishment.auto-ban: false`).
- **Before you turn on bans:** Cryon requires more testing with real players on live servers. Watch the alerts on your
  own server first, and read [the ban notes](STATUS.md#before-you-turn-on-automatic-bans).

If a legit player flags: with `cryon.report` (default: op; give it to trusted testers) the player runs
`/cryon report <reason>` right after the false flag, which saves their own last minutes pseudonymized in
`plugins/Cryon/reports/` ([`docs/REPORT.md`](docs/REPORT.md)); staff can instead record `/cryon trace <player>`
([`docs/TRACING.md`](docs/TRACING.md)). Open a **False flag** issue with the trace. Bypasses go privately through [SECURITY.md](SECURITY.md), never into a public issue.

## Requirements

| | |
|---|---|
| Server | PaperSpigot/Spigot 1.8.8, Java 8 or newer |
| Clients | 1.8.9 (protocol 47): every check. 1.7.10 through ViaRewind: every check with 1.7.10's rules ([`docs/CLIENT-1.7.md`](docs/CLIENT-1.7.md)). 1.9-1.21 through ViaVersion: the same checks with their own version's rules ([`docs/CLIENT-1.9.md`](docs/CLIENT-1.9.md)). Requires more testing |
| Dependency | None: [PacketEvents](https://github.com/retrooper/packetevents) 2.15.1 is shaded and relocated into the jar |
| Proxy (optional) | BungeeCord/Waterfall or Velocity; nothing to install there. What each setup costs: [`docs/NETWORK.md`](docs/NETWORK.md) |
| ViaVersion/ViaRewind | Best on the 1.8.8 server itself. With Via only on the proxy, each client's version is known only if the proxy names it (Velocity does: [`docs/checks/client.md`](docs/checks/client.md)) |

## Download

**Releases** (recommended): the repository's [Releases](https://github.com/Cryon-AC/Cryon/releases) page has
`Cryon-<version>.jar`, its SHA-256 sum and a changelog. Every release is built from a commit on `main` whose full test suite passed
([`docs/RELEASING.md`](docs/RELEASING.md)).

**Test builds:** every push and pull request is built by GitHub Actions. Open the repository's **Actions** tab, pick
the newest green **build** run on `main`, and download the artifact `Cryon-build<run>-<sha>`. The zip contains
`Cryon-0.1.0-build<run>-<sha>.jar`.

The version is shown in the startup log (`Build: ...`), by `/cryon version` and in `/cryon menu`.

## Modules

| Module | Purpose |
|---|---|
| `geometry` | Allocation-free math: vanilla trig, look vectors, AABB and ray queries. |
| `core` | Platform-independent model: latency, attacker state, other players as each client sees them, attack geometry. |
| `replay` | Trace recording/replay of the normalized packet stream. |
| `platform-spigot18` | Bukkit plugin: PacketEvents bridge, transaction pings, commands, menu, `config.yml`. |

## Build

```
./gradlew build
```

Requires JDK 17 (bytecode targets Java 8) and network access to Maven Central, `hub.spigotmc.org` and
`repo.codemc.io`. The plugin jar is `platform-spigot18/build/libs/Cryon-<version>.jar`.

## Install

1. Drop `Cryon-<version>.jar` into `plugins/` and restart the server (not `/reload`). PacketEvents is built in:
   no separate plugin is needed, and another plugin's own PacketEvents (standalone or shaded, e.g. Grim) can stay.
   Coming from AntiCheat189 (the old name): delete the old `AntiCheat189-*.jar`; `plugins/AntiCheat189/` moves to
   `plugins/Cryon/` on the first start, and the old `anticheat.*` permissions keep working.
2. Edit `plugins/Cryon/config.yml` if needed and run `/cryon reload`. New checks only alert and log; automatic
   bans are off unless `punishment.auto-ban` is turned on.
3. Run `/cryon menu` in game to see every check, its live numbers and its settings.

### First week on a server

1. To try Cryon without any risk, write `watch-only: true` in `plugins/Cryon/config.yml` before the first start, or run
   `/cryon watch on`. It then flags, alerts and logs, and does nothing to any player. `/cryon watch` shows what it would have
   done; `/cryon watch off` lets it act ([details](docs/CONFIG.md#watch-only)).
2. Keep the other defaults: alerts on, auto-ban off. Give staff `cryon.alerts`.
3. Play normally and watch `/cryon margins`: it shows how close legit players came to each limit. A check that flags a
   player you trust: record `/cryon trace <player>` and report it before you raise its `margin`.
4. 1.9+ clients may join through ViaVersion; `client-version.kick: true` keeps them out. The startup log line
   `Client versions: ...` says whether ViaVersion was found on the server or the proxy
   ([`docs/checks/client.md`](docs/checks/client.md)).
5. Only then consider `punishment.auto-ban` and per-check `ban-vl`, starting with the exact checks (the ones whose
   document says "Exact"). `/cryon preset ClaudeConfig` writes the strictest margins the corpus allows.

## Commands

See [staff command help](docs/COMMANDS.md), also available as `/cryon help`.

Every command needs `cryon.admin` (default: op). Plain `/cryon` opens the menu. `/ac` is a short
alias; if another plugin already owns `/ac` on your server, use `/cryon`.

| Command | What it does |
|---|---|
| `/cryon menu` | Chest menu with every check by category (Combat, Movement, Lag, Players), toggles and settings. |
| `/cryon checks [check]` | Lists the 22 checks, or the rules of one with their settings. |
| `/cryon toggle <check>` | Turns a check (`Reach`) or one of its rules (`ReachA`) on or off (saved to `config.yml`). |
| `/cryon alerts` | Turns your own chat alerts on or off (receiving alerts needs `cryon.alerts`). |
| `/cryon reload` | Reloads `config.yml`. |
| `/cryon version` | Shows the build (also in the startup log). |
| `/cryon preset ClaudeConfig` | Writes the strictest settings the trace corpus allows ([`docs/checks/claudeconfig.md`](docs/checks/claudeconfig.md)). |
| `/cryon info <player>` | Live numbers of every check for one player. |
| `/cryon debug <player>` | Live attack geometry (reach, hitbox, look rays) in chat. |
| `/cryon trace <player>` | Starts/stops a replayable trace in `plugins/Cryon/traces/` ([`docs/TRACING.md`](docs/TRACING.md)). Arms it for the next join if the player is offline. |
| `/cryon play <nr>` | Plays a saved replay of a flagged fight again in the world, visible only to the staff member who asked ([`docs/PLAYBACK.md`](docs/PLAYBACK.md)). Requires more testing. |
| `/cryon view <nr>` / `/cryon view trace <nr>` | Writes a web page that replays that auto-replay or trace in 3D with flags and reach lines, for staff and appeals ([`docs/VIEWER.md`](docs/VIEWER.md)). Works from the console. |
| `/cryon lookup <player> [page]` | The player's flags with date and time, newest first, also for offline players. Totals and evidence show with the mouse over a line. |
| `/cryon profile <player>` | Long-term combat profile over all stored sessions. |
| `/cryon alts <player>` | Accounts most like this one (client, settings, sensitivity, ping, hashed IP) ([`docs/checks/alts.md`](docs/checks/alts.md)). |
| `/cryon replays [player\|keep <nr>]` | Automatic replays saved around confirmed flags; `keep` stores one for good. |
| `/cryon test [on\|off\|list [player]\|zip\|clear]` | Test mode: every flag of every player saves a replay. |
| `/cryon lasthit [add <player>\|remove <player>\|list\|clear]` | Choose who is tested with the last-hit trap at the next guard kill. |
| `/cryon lasthit [add <player>\|remove <player>\|list\|clear]` | Chooses who is tested with the last-hit trap (KillAuraL, experimental) at the next guard kill. |
| `/cryon probe <player> autofish\|automine\|lasthit\|velocity` | Forces one decoy probe on a suspect, also with its check off; `lasthit` needs no guard. |
| `/cryon banwave [run\|cancel <player>\|add <player> [reason]\|clear\|on\|off]` | The ban wave queue ([`docs/checks/punishment.md`](docs/checks/punishment.md)). |
| `/cryon perf [reset\|detail [seconds]]` | CPU and memory the anticheat uses, in total or per check. |
| `/cryon margins [reset]` | The closest any legit player came to each limit. |
| `/cryon net [player]` | How each connection is classified and whether kernel TCP data can be read (BlinkG, PingSpoof). |
| `/cryon telemetry` | Today's live telemetry: failures, flags per 1,000 player minutes, share of sessions flagged ([`docs/TELEMETRY.md`](docs/TELEMETRY.md)). |
| `/cryon upload [now]` | Automatic upload of traces, replays and telemetry to a private GitHub repository; `now` scans at once. |

| Permission | Default | Meaning |
|---|---|---|
| `cryon.admin` | op | All `/cryon` commands. |
| `cryon.alerts` | op | Receive alerts in chat. |
| `cryon.bypass` | false | Never auto-banned or set back (hits are still cancelled). |
| `cryon.lasthit` | false | A guard of the last-hit trap ([KillAuraL](docs/checks/killaura.md)). |
| `cryon.report` | op | `/cryon report [reason]`: sends the last minutes of one's own trace, pseudonymized ([`docs/REPORT.md`](docs/REPORT.md)). |

## API

Other plugins can listen to flags, stop setbacks and bans, and exempt a player for a moment:
[`docs/API.md`](docs/API.md).

## Configuration

See the [complete configuration reference](docs/CONFIG.md) for every shipped setting and its range.

`plugins/Cryon/config.yml` is written on first start and documents every key in comments. Change it and run
`/cryon reload`, or change values in `/cryon menu` (which rewrites the file). Checks run with built-in defaults, so the file
only holds the per-check values you change; a default improved in a later build reaches every value you left alone.
A config.yml from before this (every check listed) is cut down to your own changes once, at the first start. The
main sections:

| Section | Purpose |
|---|---|
| `watch-only` | `true`: flag, alert and log only; nothing happens to any player. |
| `checks.<Check>` | Only what you change. For one of the [22 checks](docs/CHECKS.md): `enabled`, `alerts`, `mitigate` (cancel hits or set back), `ban-vl`, `ban-weight`, `setback-vl`. For one of its rules (`checks.Reach.rules.A`) also `threshold` (buffer for a confirmed violation), `decay` and `margin` (extra tolerance beyond vanilla, default 0). `/cryon checks <check>` lists the rules with their current values. |
| `client`, `client-version` | Forbidden brands, Forge mods and channels; what to do with non-1.8 clients joining through ViaVersion. |
| `alerts`, `rating` | Alert cooldown in chat; how long a flag counts towards adaptive strictness and auto-replay. |
| `mitigation` | Server-side hit validation (experimental), hit cancelling, Timer packet dropping, CPS cap. |
| `anti-esp` | Hides other players' health, effects, gear details and (optionally) names from cheat clients, and does not send sneaking players behind walls (1.8.8 servers). |
| `last-hit` | The last-hit trap (KillAuraL): who is tested, who is a guard. |
| `velocity-probe` | Decoy probe for Velocity. |
| `arrow-path-blocker` | Ends the line of mods that draw where an arrow will hit ([experimental](docs/checks/arrow-path.md)). |
| `kernel-tcp` | Kernel TCP reading for BacktrackH, BlinkG/H and PingSpoofC/D. |
| `replay`, `history`, `alts` | Automatic replays, flag history and alt tracking storage. |
| `punishment` | Auto-ban (off by default), simple or weighted mode, ban command, ban waves. |

Defaults are as strict as the trace corpus allows with zero legit false positives. A new check only alerts and logs
until it has been proven on live servers.

Checks raise alerts and write `plugins/Cryon/violations.log`; with your own webhook in `alerts.discord-webhook` the flags
also go to your Discord. Confirmed violations cancel hits or set the player
back, and with `punishment.auto-ban` on a check's `ban-vl` runs the ban command
([`docs/checks/punishment.md`](docs/checks/punishment.md)). Anti-ESP: [`docs/checks/anti-esp.md`](docs/checks/anti-esp.md).

## Trace corpus

Real traces from the test server live in `replay/src/test/resources/corpus/` with labels in `corpus.tsv`, and
`CorpusTest` replays all of them on every build. To inspect one trace:

```
./gradlew :replay:traceSummary -Dsummary=<absolute path to the .actrace>
```

See [`docs/TRACE-SUMMARY.md`](docs/TRACE-SUMMARY.md).

## Contributing

Bug reports, false positives and traces are welcome. Read [CONTRIBUTING.md](CONTRIBUTING.md) first. Report bypasses
privately, as described in [SECURITY.md](SECURITY.md).

## License and credits

Cryon is free software under the [GNU General Public License v3.0](LICENSE). Code and ideas taken from other
projects (mainly [GrimAC](https://github.com/GrimAnticheat/Grim), GPL-3.0), and the licenses of every bundled or build
library, are listed in [CREDITS.md](CREDITS.md).

Minecraft is a trademark of Mojang/Microsoft. This project is not affiliated with Mojang or Microsoft.
