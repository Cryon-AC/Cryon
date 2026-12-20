# Cryon (AntiCheat189) test build 162: install guide

Test build for servers that want to try Cryon next to their current anticheat. Built from commit e2440d8 (open source, GPL-3.0: https://github.com/Cryon-AC/Cryon).

**Download:** [AntiCheat189-0.1.0-build162-e2440d8.jar](https://github.com/Cryon-AC/Cryon/raw/claude/project-thread-4r78se/download/AntiCheat189-0.1.0-build162-e2440d8.jar) (no GitHub account needed). Nothing else from Cryon is needed.

## Install (alert-only, next to another anticheat)

1. Server: Spigot or Paper **1.8.8**, Java 8 or newer.
2. Install **PacketEvents 2.14.0 or newer** (the Spigot jar, e.g. `packetevents-spigot-2.14.0.jar`) from https://modrinth.com/plugin/packetevents into `plugins/`. Skip this if it is already installed as a plugin.
3. Put `AntiCheat189-0.1.0-build162-e2440d8.jar` into `plugins/`.
4. Start the server once, so it writes `plugins/AntiCheat189/config.yml`, then stop it.
5. In `plugins/AntiCheat189/config.yml`, change these existing keys to `false` (edit the lines that are already there; do not paste a second copy of a section):
   ```yaml
   mitigation:
     validate-hits: false
     cancel-impossible-hits: false
     cancel-lagged-hits: false
     sword-block-fix: false
     cancel-hits: false
     setback: false
     setback-first-fail: false
     timer-drop: false
     blink-setback: false
   client-version:
     kick: false
     kick-unknown: false
   anti-esp:
     health: false
     effects: false
     equipment: false
   client:
     forge-mod-list: false
   ```
   This turns off everything that changes gameplay: no hits are cancelled, nobody is set back, no packets of a player are dropped, no client is kicked for its version, and other players' health, effects and gear are sent unchanged. Auto-bans (`punishment.auto-ban`) are already off. Cryon then only alerts and logs.
6. Start the server (a restart, not `/reload`). The log shows `Build: 0.1.0-build162-e2440d8`.
7. Ops get alerts in chat. For other staff, give the permission `anticheat.alerts` (and `anticheat.admin` for `/ac`). `/ac` opens a menu with every check.

Running both anticheats at once is fine: Cryon only reads packets, plus one ping (transaction) packet per player per tick, like other modern anticheats.

## Sending results back

Send these files privately to the person who gave you the plugin. They contain player names, so do not post them publicly; names are removed before anything is published.

- `plugins/AntiCheat189/violations.log`: every flag.
- `plugins/AntiCheat189/replays/`: short recordings saved automatically around confirmed flags.
- A recording of one player: `/ac trace <player>` starts it, the same command again stops it. The file lands in `plugins/AntiCheat189/traces/`. Add `legit` or `cheat` (and the client, if known) to the file name. A trace of a trusted player who gets flagged is the most useful thing you can send.
- `plugins/AntiCheat189/telemetry/`: one small file per day with counts per check.

Zip the files before sending.
