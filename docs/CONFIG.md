# Configuration reference

The plugin creates `plugins/Cryon/config.yml` on first start. Edit it and use `/ac reload`, or use `/ac menu`
(which rewrites the file). Restart is required for the startup-only settings marked below. The defaults in this table
are the **shipped file defaults**, not a promise that a manually removed key has the same fallback in every reader.
Numerical limits are code-enforced unless described as recommended. Do not copy real credentials, addresses, names
or raw trace contents into issues, PRs or example configuration. Keep upload credentials and webhook URLs private.

## `watch-only`

`watch-only: false` is the shipped default. With `true` Cryon flags, alerts, logs and records as always, and does nothing to
any player, whatever the rest of this file says: no setback, refused hit, dropped or changed packet, probe, fake bite,
last-hit trap, anti-ESP, sword or item fix, kick or ban. Use it to try Cryon on a server without risk.

- Turn it on and off with `/cryon watch on|off`, in `/cryon menu`, or here with `/cryon reload`. The other settings keep
  their values and count again the moment it is off.
- To start on a live server without anything happening first: write `watch-only: true` in `plugins/Cryon/config.yml`
  before the first start (that one line is enough), or start once without players and run `/cryon watch on` in the
  console.
- The startup log says when it is on, and staff with `cryon.alerts` are told when they join.
- `/cryon watch` shows what Cryon would have done since it was turned on, in total and for the ten players it would have
  done the most to. Setbacks within a second of each other count as one, and a player is banned once. It is kept in
  `plugins/Cryon/watch-only.txt` over restarts, and starts again from zero the next time watch-only is turned on.
- The ban counts start again when it is turned on or off, so nobody is banned for what they did during the trial.
- Crash packets go through too: only watching means that Cryon protects the server from nothing.
- Cryon still sends its own pings (window confirmations, keep-alives), which the checks need. The client answers them by
  itself and shows nothing. No client is asked for its mods (ClientB, ClientJ).
- With [anti-ESP names](checks/anti-esp.md) on, players who are online keep the names they were told until they join again.
- A value that is not `true` or `false` counts as on, also in a config.yml that does not parse at the start.

## Checks

`checks: {}` is the shipped default. A key left out uses the built-in value in `CheckConfig` and `CheckFileValues`;
`/ac checks <check>` and `/ac menu` show the values in use. The [25 checks](CHECKS.md) are made of rules, and a value is
set for a whole check or for one rule:

```yaml
checks:
  Reach:
    alerts: false        # every Reach rule
    rules:
      A:
        margin: 0.05     # only rule A (ReachA)
      AntiFireballA:
        enabled: false   # a rule from another family keeps its whole name
```

| Key | Set for | Meaning / valid values |
| --- | --- | --- |
| `enabled`, `alerts` | check or rule | Boolean; whether to judge and whether to show staff alerts (logs remain). |
| `mitigate` | check or rule | Boolean; permit the configured mitigation, subject to global policy. |
| `setback-vl` | check or rule | Integer ≥1 (default 1), for rules that set back: from this confirmed violation this session on. For PredictionA a value above 1 replaces `mitigation.setback-first-fail`; for Blink (with `mitigation.blink-setback`) 1 keeps the setback on every failure. |
| `ban-vl`, `ban-weight` | check or rule | Nonnegative count/points; 0 means never or no contribution. Counted per rule, its signs together. Only affects enabled auto-ban. |
| `threshold` | rule | Buffer needed to confirm, >2. |
| `decay` | rule | Amount removed per passed event, ≥0. |
| `margin` | rule | Extra allowance ≥0; units depend on the rule. |

How the two levels combine:

- `enabled`, `alerts`, `mitigate`: `false` for the check is off for all its rules. Otherwise each rule's own value or
  default counts, so `true` for a check never turns on a rule that is off by default.
- `ban-vl`, `ban-weight`, `setback-vl`: the rule's own value, else the check's, else the rule's default. A rule that never
  bans by default (0) ignores the check's `ban-vl` and `ban-weight`; only a value of its own makes it ban.
- A rule's further signs ([CHECKS.md](CHECKS.md)) follow these keys of their rule in the same way: `ReachB` is off with
  `checks.Reach.rules.A.enabled: false`. To set one sign apart, give it its own section (`checks.Reach.rules.B`).
  `threshold`, `decay` and `margin` are each sign's own.

A config.yml from before the merged checks (`checks.ReachA`) is rewritten at the first start: every rule keeps exactly the
values it had, a check whose rules were all off gets one `enabled: false`, and the file as it was is kept as
`config-before-merge.yml`. The same holds for rules that later came to another check or became signs of a rule. An old name added later is moved at the next start or `/ac reload`.

Do not manually change migration markers. New checks are alert-only until approved. Changes to released defaults
must follow the project migration policy.

## `client`

[Client checks](checks/client.md).

| Key | Shipped default | Meaning and range | Runtime reader |
| --- | --- | --- | --- |
| `client.forbidden-brands` | `["wurst", "liquidbounce", "sigma", "jigsaw", "huzuni", "wolfram", "aristois", "novoline", "vape"]` | List of brand substrings to report; strings. | `ClientRules` |
| `client.forbidden-mods` | `["xray", "freecam", "killaura", "aimbot", "aimassist", "autoclick", "triggerbot", "wurst", "liquidbounce", "vape", "cheat", "meteor-client", "thunderhack", "autoaim", "autototem", "cheststealer"]` | List of mod ID substrings to report; strings. | `ClientRules` |
| `client.forbidden-channels` | `["wdl\|", "wdl:", "wurst", "liquidbounce", "vape"]` | List of plugin-channel substrings to report; strings. | `ClientRules` |
| `client.mod-texts` | 30 `name=key` pairs (`ClientRules.DEFAULT_MOD_TEXTS`) | A mod and the key of a text in its own language file, or `bind:` and the name of its key binding; 1.19.4+ clients on a modern server are asked for them once, `[]` asks nobody; strings. | `ClientRules` |
| `client.forge-mod-list` | `true` | Request the Forge mod list when supported; boolean. | `ClientRules` |
| `client.brand-channels` | `["lunarclient=lunar"]` | List of brand-part=channel-part mappings; strings. | `ClientRules` |
| `client.score-threshold` | `3` | ClientI aggregate score threshold; integer, 0 disables. | `ClientRules` |

## `client-version`

[Client versions](CLIENT-1.9.md).

| Key | Shipped default | Meaning and range | Runtime reader |
| --- | --- | --- | --- |
| `client-version.kick` | `false` | Whether the version gate rejects 1.9+ clients; boolean. | `VersionGate` |
| `client-version.kick-unknown` | `true` | Reject unknown negotiated versions; boolean. | `VersionGate` |
| `client-version.kick-message` | `"&cThis server does not allow your Minecraft version.\n&7You joined with %version%. Switch to 1.8.9 and join again."` | Rejection message; text, & color codes, literal \n for newline, %version% placeholder. | `VersionGate` |

## `menu`

| Key | Default | Meaning / valid values | Read by |
| --- | --- | --- | --- |
| `menu.hide-unused` | `true` | The menu leaves out the checks and rules that nobody who can join this server can fail, such as Crystal on 1.8.8 or the jump key rules where only 1.8 clients join. It reads the server's version and whether other versions can join (ViaVersion, or a proxy in front). Only the view changes: what runs, its settings, alerts and `/cryon checks` stay the same. The Detections page has a switch and shows how many are hidden, each page which. | `CheckService` |

## `alerts`

| Key | Shipped default | Meaning and range | Runtime reader |
| --- | --- | --- | --- |
| `alerts.cooldown-ms` | `0` | Minimum interval for the same player/check staff alert; nonnegative milliseconds. Also at 0 the same rule of one player alerts 10 times at once and then every 3 seconds at most (`xN` counts them all); `violations.log` gets 100 lines at once and then one a second, and says how many it left out. At about 20 MB it becomes `violations.1.log`; five old ones are kept. | `ServerSettings` |
| `alerts.technical` | `false` | `false`: alerts in plain words, technical details on hover. `true`: one technical line in chat; boolean. The console always has the technical line. | `ServerSettings` |
| `alerts.discord-webhook` | `""` | Discord webhook that gets the flags (player names included), except for checks with `alerts: false`; `alerts.cooldown-ms` does not apply. Empty sends nothing. Secret: never logged. | `DiscordFlags` |
| `alerts.discord-group-seconds` | `10` | A player's flags within this time become one Discord message; 2–300 seconds. The same flags again wait twice as long each time (up to 32 times); a new kind of flag does not. | `DiscordFlags` |

## `rating`

| Key | Shipped default | Meaning and range | Runtime reader |
| --- | --- | --- | --- |
| `rating.half-life-minutes` | `5` | Evidence half-life of the internal cheat rating ([rating](checks/rating.md)); minimum 0.5 minutes. | `ServerSettings` |

## `adaptive`

[Adaptive strictness](checks/adaptive.md).

| Key | Shipped default | Meaning and range | Runtime reader |
| --- | --- | --- | --- |
| `adaptive.enabled` | `true` | Enable adaptive strictness; boolean. | `StrictnessSettings` |
| `adaptive.start` | `0.25` | Suspicion fraction at which tightening starts; 0 ≤ start < full. | `StrictnessSettings` |
| `adaptive.full` | `0.8` | Suspicion fraction for full tightening; start < full ≤ 1. | `StrictnessSettings` |
| `adaptive.clean-bonus` | `0.15` | Additional start allowance for qualifying clean history; nonnegative fraction. | `StrictnessSettings` |
| `adaptive.clean-sessions` | `20` | Clean-session count needed for bonus; nonnegative integer. | `StrictnessSettings` |
| `adaptive.threshold` | `1.0` | Share of permitted threshold tightening; 0–1. | `StrictnessSettings` |
| `adaptive.decay` | `0.5` | Share of decay removed at full tightening; 0–1. | `StrictnessSettings` |
| `adaptive.history-cap` | `0.6` | Maximum history contribution; 0–1. | `StrictnessSettings` |
| `adaptive.history-half-life-days` | `7` | History evidence half-life in days; >0. | `StrictnessSettings` |

## `mitigation`

[Punishment and mitigation](checks/punishment.md).

| Key | Shipped default | Meaning and range | Runtime reader |
| --- | --- | --- | --- |
| `mitigation.validate-hits` | `true` | Judge every hit on the server and refuse those that miss, reach too far, go through walls or land only where the target no longer was; boolean. | `ServerSettings` |
| `mitigation.cancel-impossible-hits` | `true` | Reject proven impossible hits; boolean. | `ServerSettings` |
| `mitigation.cancel-lagged-hits` | `true` | Reject proven lagged hits; boolean. | `ServerSettings` |
| `mitigation.sword-block-fix` | `true` | End stale sword blocks on relevant actions; boolean. | `ServerSettings` |
| `mitigation.sword-wear-waits` | `true` | Send the wear of a 1.7/1.8 client's sword after its block instead of in it, so every block ends with the client's own release; boolean. | `ServerSettings` |
| `mitigation.item-use-fix` | `true` | End a meal, drink or bow draw the server goes on with when the player attacks in it; boolean. | `ServerSettings` |
| `mitigation.cancel-hits` | `true` | Allow configured combat-check hit cancellation; boolean. | `ServerSettings` |
| `mitigation.cancel-hits-ms` | `2000` | Cancellation duration; nonnegative milliseconds. | `ServerSettings` |
| `mitigation.cps-cap` | `false` | Enable separate CPS rate cap; boolean. | `ServerSettings` |
| `mitigation.cps-cap-limit` | `17` | Attack rate limit; 5–40 clicks/s, clamped. | `ServerSettings` |
| `mitigation.setback` | `true` | Allow configured movement setbacks; boolean. | `ServerSettings` |
| `mitigation.setback-first-fail` | `true` | PredictionA setback on first proven failure; boolean. | `ServerSettings` |
| `mitigation.setback-loop.max-unanswered` | `3` | Setbacks the client has not processed (answered, or passed with the transaction after it) before more are held back until it processes one; 1–32, clamped. | `SetbackRules` |
| `mitigation.setback-loop.window-seconds` | `5` | Only setbacks sent within this window count toward the limit; ≥0 seconds, 0 = all since the last processed one. | `SetbackRules` |
| `mitigation.setback-resync-blocks` | `true` | Before each setback's `S08`, send the world's 3x3x3 around the target again (`S22`; settled blocks stay settled via `BlockSync.resent`; ghosts and moving pistons skipped); boolean. | `WallService` |
| `mitigation.setback-keep-rotation` | `true` | Setbacks (safe position, PredictionA, Blink) send their `S08` with relative yaw/pitch 0, so the client keeps its own look instead of snapping to the server's last known rotation; not for 1.7 clients; boolean. | `WallService`, `OutboundBridge` |
| `mitigation.timer-drop` | `true` | Drop proven excess TimerA ticks; boolean. | `ServerSettings` |
| `mitigation.blink-setback` | `true` | Allow configured Blink setbacks; boolean. | `ServerSettings` |
| `mitigation.newer-clients` | `true` | Stop cheating 1.9+ clients (ViaVersion) as 1.8.9 ones: setbacks, cancelled hits, dropped ticks; off: only flag them; boolean. | `ServerSettings` |

## `velocity-probe`

[Velocity](checks/velocity.md).

| Key | Shipped default | Meaning and range | Runtime reader |
| --- | --- | --- | --- |
| `velocity-probe.enabled` | `false` | Enable server-side velocity probing; boolean. | `ServerSettings` |
| `velocity-probe.interval-seconds` | `60` | Nominal randomized probe interval; minimum 10 seconds. | `ServerSettings` |
| `velocity-probe.vertical` | `0.15` | Vertical probe velocity; 0.1–0.42 blocks/tick, clamped. | `ServerSettings` |

## `arrow-path-blocker`

[Arrow path blocker](checks/arrow-path.md).

| Key | Shipped default | Meaning and range | Runtime reader |
| --- | --- | --- | --- |
| `arrow-path-blocker.enabled` | `false` | End the line of arrow path mods a few blocks ahead while a bow is drawn; boolean. | `ServerSettings` |

## `last-hit`

The last-hit trap, [KillAuraL](checks/killaura.md).

| Key | Shipped default | Meaning and range | Runtime reader |
| --- | --- | --- | --- |
| `last-hit.players` | `chosen` | `chosen`: only the players of `/cryon lasthit`; `everyone`: all who fight a guard. | `LastHitSettings` |
| `last-hit.guard-permissions` | `[cryon.lasthit]` | Players with one of these are guards; list. | `LastHitSettings` |
| `last-hit.low-health` | `4.0` | The guard's health at which the copy comes up; sooner if a hit in the fight did more. | `LastHitSettings` |
| `last-hit.max-copies` | `32` | Copies shown at once on the server. | `LastHitSettings` |
| `last-hit.staff-messages` | `true` | The result per tested player to staff with alerts on when a guard dies; boolean. | `LastHitSettings` |

## `replay`

[Tracing](TRACING.md) and [Viewer](VIEWER.md).

| Key | Shipped default | Meaning and range | Runtime reader |
| --- | --- | --- | --- |
| `replay.enabled` | `true` | Save automatic replays; boolean. | `ReplaySettings` |
| `replay.min-rating` | `50` | Minimum internal cheat rating for saving; 0–100 percent. | `ReplaySettings` |
| `replay.before-seconds` | `20` | Pre-event buffer target; 2–120 seconds. | `ReplaySettings` |
| `replay.after-seconds` | `10` | Post-event capture; 0–60 seconds. | `ReplaySettings` |
| `replay.cooldown-seconds` | `60` | Per-player replay cooldown; 0–3600 seconds. | `ReplaySettings` |
| `replay.max-files` | `200` | Maximum ordinary replay files; 1–100000. Beyond it the player with the most loses their oldest. | `ReplaySettings` |
| `replay.max-age-days` | `14` | Maximum replay age; 0 disables age pruning, maximum 3650. | `ReplaySettings` |
| `replay.max-kb-per-player` | `512` | Per-player replay memory bound; 64–16384 KiB. | `ReplaySettings` |
| `replay.test-mode` | `false` | Record test-mode replays; boolean. | `ReplaySettings` |
| `replay.test-cooldown-seconds` | `5` | Test-mode replay cooldown; 0–3600 seconds. | `ReplaySettings` |
| `replay.test-max-files` | `1000` | Maximum test replay files; 1–100000. | `ReplaySettings` |

## `recording`

[Constant recording](RECORDING.md).

| Key | Shipped default | Meaning and range | Runtime reader |
| --- | --- | --- | --- |
| `recording.enabled` | `false` | Record every player all the time; boolean. | `RecordingSettings` |
| `recording.max-disk-mb` | `2048` | Size limit of the folder, oldest files deleted first; 50–1000000 MiB. | `RecordingSettings` |
| `recording.max-age-days` | `14` | Maximum age; 0 disables age pruning, maximum 3650. | `RecordingSettings` |
| `recording.file-minutes` | `60` | Longest single file; 5–360 minutes. | `RecordingSettings` |

## `report`

[Tester reports](REPORT.md).

| Key | Shipped default | Meaning and range | Runtime reader |
| --- | --- | --- | --- |
| `report.enabled` | `true` | Enable tester self-reporting; boolean. | `ReportSettings` |
| `report.minutes` | `2` | Target trace history; 1–10 minutes. | `ReportSettings` |
| `report.max-kb-per-player` | `2048` | Per-tester bounded buffer; 256–16384 KiB. | `ReportSettings` |
| `report.cooldown-seconds` | `300` | Per-tester reporting interval; 0–86400 seconds. | `ReportSettings` |
| `report.upload-url` | `""` | Private HTTPS destination; empty keeps reports local. Secret. | `ReportSettings` |
| `report.max-upload-kb` | `8000` | Maximum compressed upload size; 64–100000 KiB. | `ReportSettings` |
| `report.max-files` | `100` | Maximum kept reports; 1–100000. | `ReportSettings` |
| `report.blocks` | `true` | Record nearby blocks in report buffers; boolean. | `ReportSettings` |

## `anti-esp`

[Anti-ESP](checks/anti-esp.md).

| Key | Shipped default | Meaning and range | Runtime reader |
| --- | --- | --- | --- |
| `anti-esp.health` | `true` | Enable health masking for other players; boolean. | `ShieldSettings` |
| `anti-esp.effects` | `true` | Enable potion-effect masking for other players; boolean. | `ShieldSettings` |
| `anti-esp.equipment` | `false` | Enable equipment metadata masking for other players; boolean. | `ShieldSettings` |
| `anti-esp.names` | `true` | Enable name masking for eligible clients; boolean. Applies on join. | `ShieldSettings` |
| `anti-esp.behind-walls` | `sneaking` | Do not send players the client cannot see behind full blocks: `off`, `sneaking` (only players who sneak), `all`. | `ShieldSettings`, `BehindWalls` |
| `anti-esp.fake-name` | `"ANTICHEAT"` | What the made-up names end in; 1–16 characters (the first 9 are used) [A-Za-z0-9_], invalid falls back to default. | `ShieldSettings` |

## `kernel-tcp`

[Network](NETWORK.md).

| Key | Shipped default | Meaning and range | Runtime reader |
| --- | --- | --- | --- |
| `kernel-tcp` | `"auto"` | Kernel TCP access mode: auto or off; restart required. | `TcpQueueProbe` |

## `drain-threads`

[Performance](PERFORMANCE.md).

| Key | Shipped default | Meaning and range | Runtime reader |
| --- | --- | --- | --- |
| `drain-threads` | `"auto"` | auto or 0–16 workers, clamped; 0 means main thread only. Restart required. | `AntiCheatPlugin` |

## `client-blocks`

[Each client's own blocks](design/player-blocks.md).

| Key | Shipped default | Meaning and range | Runtime reader |
| --- | --- | --- | --- |
| `client-blocks` | `true` | PredictionA, Phase, Wall and Interact read the blocks each 1.8 client has; boolean. Restart required. | `AntiCheatPlugin` |

## `chest-stealer-in-menus`

[ChestStealer](checks/cheststealer.md).

| Key | Shipped default | Meaning and range | Runtime reader |
| --- | --- | --- | --- |
| `chest-stealer-in-menus` | `false` | ChestStealer also judges windows plugins make (NPC menus, shops, crates); boolean. | `ServerSettings` |

## `local-network-test`

[Network](NETWORK.md).

| Key | Shipped default | Meaning and range | Runtime reader |
| --- | --- | --- | --- |
| `local-network-test` | `false` | Private test server network measurement mode; boolean. Never enable on public servers; restart required. | `StatusPingProbe / TcpQueueProbe` |

## `history`

| Key | Shipped default | Meaning and range | Runtime reader |
| --- | --- | --- | --- |
| `history.enabled` | `true` | Persist flag history; boolean. | `HistoryService` |
| `history.retention-days` | `30` | Age limit since the most recent flag; minimum 1 day. | `HistoryService` |

## `alts`

[Alt tracking](checks/alts.md).

| Key | Shipped default | Meaning and range | Runtime reader |
| --- | --- | --- | --- |
| `alts.enabled` | `true` | Enable account similarity tracking; informational only, boolean. | `AltService` |
| `alts.alert-score` | `60` | Minimum similarity score for alert; minimum 1. | `AltService` |
| `alts.strong-score` | `85` | Strong similarity threshold; at least alert-score. | `AltService` |
| `alts.retention-days` | `90` | Ordinary retention; minimum 1 day. | `AltService` |
| `alts.banned-retention-days` | `365` | Banned-account retention; at least ordinary configured retention. | `AltService` |

## `punishment`

[Punishment](checks/punishment.md).

| Key | Shipped default | Meaning and range | Runtime reader |
| --- | --- | --- | --- |
| `punishment.auto-ban` | `false` | Enable automatic bans; boolean; keep off until approved. | `ServerSettings` |
| `punishment.mode` | `"simple"` | simple per-check counts or advanced weighted scoring. | `BanRules` |
| `punishment.simple.count-flags` | `false` | Allow unconfirmed flags to count in simple mode; boolean. | `BanRules` |
| `punishment.advanced.ban-score` | `100` | Points needed for advanced automatic ban; minimum 1. | `BanRules` |
| `punishment.advanced.half-life-minutes` | `10` | Advanced score half-life; minimum 0.1 minutes. | `BanRules` |
| `punishment.advanced.flag-factor` | `0.0` | Fraction of weight for unconfirmed flags; 0–1. | `BanRules` |
| `punishment.advanced.combo-bonus` | `0.25` | Cross-family bonus factor; nonnegative. | `BanRules` |
| `punishment.memory-minutes` | `30` | Idle expiry of punishment counters; minimum 1 minute. | `BanRules` |
| `punishment.ban-minutes` | `15` | Default ban length; nonnegative minutes, 0 permanent. | `ServerSettings` |
| `punishment.escalation` | `[]` | Ordered list of ban durations (minutes); 0 permanent, empty uses ban-minutes. | `ServerSettings` |
| `punishment.ban-command` | `"ban {player} [Cryon] Unfair advantage ({check})"` | Console command template for permanent ban; {player}, {check}, {vl}, {detail}, {reason} supported. | `ServerSettings` |
| `punishment.ban-wave.enabled` | `false` | Queue auto-bans for a wave; boolean. | `BanService` |
| `punishment.ban-wave.interval-minutes` | `60` | Wave base spacing; minimum 1 minute. | `BanWave` |
| `punishment.ban-wave.random-minutes` | `30` | Additional randomized spacing; nonnegative minutes. | `BanWave` |
| `punishment.ban-wave.min-queue-minutes` | `10` | Minimum queue age for a wave; nonnegative minutes. | `BanWave` |

## `telemetry`

[Telemetry](TELEMETRY.md).

| Key | Shipped default | Meaning and range | Runtime reader |
| --- | --- | --- | --- |
| `telemetry.enabled` | `true` | Collect daily aggregate statistics; boolean; restart required. | `AntiCheatPlugin` |
| `telemetry.keep-days` | `90` | Retention limit; minimum 1 day. | `TelemetryService` |

## `upload`

[Telemetry and upload](TELEMETRY.md).

| Key | Shipped default | Meaning and range | Runtime reader |
| --- | --- | --- | --- |
| `upload.enabled` | `false` | Enable background upload to the configured private destination; boolean. | `UploadService` |
| `upload.repository` | `"Cryon-AC/Cryon-data"` | Private repository in owner/repository form; required when enabled (runtime fallback for omitted key is empty). | `UploadService` |
| `upload.token` | `""` | Private write credential; empty uses configured environment fallback if available. Secret. | `UploadService` |
| `upload.branch` | `""` | Destination branch; empty uses repository default. | `UploadService` |
| `upload.server-name` | `"server"` | Non-identifying destination folder label; text. | `UploadService` |
| `upload.traces` | `true` | Upload finished traces; boolean. | `UploadService` |
| `upload.replays` | `true` | Upload finished replays; boolean. | `UploadService` |
| `upload.test-replays` | `true` | Upload finished test replays; boolean. | `UploadService` |
| `upload.telemetry` | `true` | Upload finished telemetry days; boolean. | `UploadService` |
| `upload.recordings` | `false` | Upload finished constant recordings (`recording.*`), a lot of data; boolean. | `UploadService` |
| `upload.max-file-mb` | `40` | Compressed file size limit; minimum 1 MiB. | `UploadService` |
| `upload.interval-minutes` | `5` | Upload scan cadence; minimum 1 minute. | `UploadService` |

## `migrations`

| Key | Shipped default | Meaning and range | Runtime reader |
| --- | --- | --- | --- |
| `migrations.short-config` | `true` | Internal sparse-config migration marker; boolean, do not edit. | `CheckFileValues` |
| `migrations.client-version-let-in` | `true` | Internal version-gate migration marker; boolean, do not edit. | `ConfigMigrations` |
| `migrations.prediction-a-setback` | `true` | Internal setback migration marker; boolean, do not edit. | `ConfigMigrations` |
| `migrations.cancel-hits-on` | `true` | Internal hit cancellation migration marker; boolean, do not edit. | `ConfigMigrations` |
| `migrations.anti-esp-names-on` | `true` | Internal name-shield migration marker; boolean, do not edit. | `ConfigMigrations` |
| `migrations.retired-defaults` | `52` | Internal applied default migration version; nonnegative integer, do not edit. | `CheckFileValues` |
