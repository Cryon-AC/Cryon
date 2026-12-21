# Cryon (AntiCheat189) beta build 231: install guide

Beta build for servers that want to try Cryon next to their current anticheat. Built from commit bad8e3a
(open source, GPL-3.0: https://github.com/Cryon-AC/Cryon).

## Downloads (both are required, no GitHub account needed)

1. **Cryon:** https://github.com/Cryon-AC/Cryon/raw/downloads/build231/AntiCheat189-0.1.0-build231-bad8e3a.jar
2. **PacketEvents 2.14.0 or newer**, the Spigot jar (`packetevents-spigot-2.14.0.jar` or newer): official download at
   https://modrinth.com/plugin/packetevents (or https://github.com/retrooper/packetevents/releases). Cryon does not
   start without it. If PacketEvents is already installed as its own plugin, keep it.

Both jars go into `plugins/`.

## Install (alert-only, next to another anticheat)

1. Server: Spigot or Paper **1.8.8**, Java 8 or newer. Players on 1.8.9 (and 1.7.10 through ViaRewind) get every
   check; newer clients through ViaVersion get Reach and Hitbox.
2. Put the PacketEvents jar into `plugins/`, unless PacketEvents is already there as its own plugin.
3. Put `AntiCheat189-0.1.0-build231-bad8e3a.jar` into `plugins/` too. Remove any older AntiCheat189 jar first.
4. Start the server once, so it writes `plugins/AntiCheat189/config.yml`, then stop it. (Updating from an older
   build: keep your config.yml; Cryon cleans up old values by itself at startup.)
5. In `plugins/AntiCheat189/config.yml`, change these existing keys to `false` (edit the lines that are already
   there; do not paste a second copy of a section):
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
     names: false
   client:
     forge-mod-list: false
   ```
   This turns off everything that changes gameplay: no hits are cancelled, nobody is set back, no packets of a player
   are dropped, no client is kicked for its version, and other players' health, effects, gear and names are sent
   unchanged. Auto-bans (`punishment.auto-ban`) are already off. Cryon then only alerts and logs.
6. Start the server (a restart, not `/reload`). The log shows `Build: 0.1.0-build231-bad8e3a`.
7. Ops get alerts in chat. For other staff, give the permission `anticheat.alerts` (and `anticheat.admin` for
   `/ac`). `/ac` opens a menu with every check; `/ac version` shows the build.

Running both anticheats at once is fine: Cryon only reads packets, plus one ping (transaction) packet per player per
tick, like other modern anticheats.

## Sending results back

Send these files privately to the person who gave you the plugin. They contain player names, so do not post them
publicly; names are removed before anything is published.

- `plugins/AntiCheat189/violations.log`: every flag.
- `plugins/AntiCheat189/replays/`: short recordings saved automatically around confirmed flags.
- A recording of one player: `/ac trace <player>` starts it, the same command again stops it. The file lands in
  `plugins/AntiCheat189/traces/`. Add `legit` or `cheat` (and the client, if known) to the file name. A trace of a
  trusted player who gets flagged is the most useful thing you can send.
- `plugins/AntiCheat189/telemetry/`: one small file per day with counts per check.
- `/ac lookup <player>` shows what a player was flagged for, also offline (useful to tell us which flags were wrong).

Zip the files before sending.
