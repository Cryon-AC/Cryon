# Configuration reference

The plugin creates `plugins/Cryon/config.yml` on first start. Edit it and use `/ac reload`, or use `/ac menu`
(which rewrites the file). Restart is required for the startup-only settings marked below. The defaults in this table
are the **shipped file defaults**, not a promise that a manually removed key has the same fallback in every reader.
Numerical limits are code-enforced unless described as recommended. Do not copy real credentials, addresses, names
or raw trace contents into issues, PRs or example configuration. Keep upload credentials and webhook URLs private.

## Checks

`checks: {}` is the shipped default. A key left out uses the built-in value in `CheckConfig` and `CheckFileValues`;
`/ac checks <check>` and `/ac menu` show the values in use. The [22 checks](CHECKS.md) are made of rules, and a value is
set for a whole check or for one rule:

```yaml
checks:
  Reach:
    alerts: false        # every Reach rule
    rules:
      A:
        margin: 0.05     # only rule A (ReachA)
      MisplaceA:
        enabled: false   # a rule from another family keeps its whole name
```

| Key | Set for | Meaning / valid values |
| --- | --- | --- |
| `enabled`, `alerts` | check or rule | Boolean; whether to judge and whether to show staff alerts (logs remain). |
| `mitigate` | check or rule | Boolean; permit the configured mitigation, subject to global policy. |
| `setback-vl` | check or rule | Integer ≥1 (default 1), for rules that set back: from this confirmed violation this session on. For PredictionA a value above 1 replaces `mitigation.setback-first-fail`; for Blink (with `mitigation.blink-setback`) 1 keeps the setback on every failure. |
| `ban-vl`, `ban-weight` | check or rule | Nonnegative count/points; 0 means never or no contribution. Counted per rule. Only affects enabled auto-ban. |
| `threshold` | rule | Buffer needed to confirm, >2. |
| `decay` | rule | Amount removed per passed event, ≥0. |
| `margin` | rule | Extra allowance ≥0; units depend on the rule. |

How the two levels combine:

- `enabled`, `alerts`, `mitigate`: `false` for the check is off for all its rules. Otherwise each rule's own value or
  default counts, so `true` for a check never turns on a rule that is off by default.
- `ban-vl`, `ban-weight`, `setback-vl`: the rule's own value, else the check's, else the rule's default. A rule that never
  bans by default (0) ignores the check's `ban-vl` and `ban-weight`; only a value of its own makes it ban.

A config.yml from before the merged checks (`checks.ReachA`) is rewritten at the first start: every rule keeps exactly the
values it had, a check whose rules were all off gets one `enabled: false`, and the file as it was is kept as
`config-before-merge.yml`. An old name added later is moved at the next start or `/ac reload`.

Do not manually change migration markers. New checks are alert-only until approved. Changes to released defaults
must follow the project migration policy.

## `client`

[Client checks](checks/client.md).

| Key | Shipped default | Meaning and range | Runtime reader |
| --- | --- | --- | --- |
| `client.forbidden-brands` | `["wurst", "liquidbounce", "sigma", "jigsaw", "huzuni", "wolfram", "aristois", "novoline", "vape"]` | List of brand substrings to report; strings. | `ClientRules` |
| `client.forbidden-mods` | `["xray", "freecam", "killaura", "aimbot", "aimassist", "autoclick", "triggerbot", "wurst", "liquidbounce", "vape", "cheat"]` | List of Forge mod ID substrings to report; strings. | `ClientRules` |
| `client.forbidden-channels` | `["wdl\|", "wurst", "liquidbounce", "vape"]` | List of plugin-channel substrings to report; strings. | `ClientRules` |
| `client.forge-mod-list` | `true` | Request the Forge mod list when supported; boolean. | `ClientRules` |
| `client.brand-channels` | `["lunarclient=lunar"]` | List of brand-part=channel-part mappings; strings. | `ClientRules` |
| `client.score-threshold` | `3` | ClientI aggregate score threshold; integer, 0 disables. | `ClientRules` |

## `client-version`

[Client versions](CLIENT-1.9.md).

| Key | Shipped default | Meaning and range | Runtime reader |
| --- | --- | --- | --- |
| `client-version.kick` | `true` | Whether the version gate rejects 1.9+ clients; boolean. | `VersionGate` |
| `client-version.kick-unknown` | `true` | Reject unknown negotiated versions; boolean. | `VersionGate` |
| `client-version.kick-message` | `"&cThis server only allows Minecraft 1.8.9 and 1.7.10.\n&7You joined with %version%. Switch version and join again."` | Rejection message; text, & color codes, literal \n for newline, %version% placeholder. | `VersionGate` |

## `alerts`

| Key | Shipped default | Meaning and range | Runtime reader |
| --- | --- | --- | --- |
| `alerts.cooldown-ms` | `0` | Minimum interval for the same player/check staff alert; nonnegative milliseconds; log retains failures. | `CheckService` |

## `rating`

| Key | Shipped default | Meaning and range | Runtime reader |
| --- | --- | --- | --- |
| `rating.half-life-minutes` | `5` | Evidence half-life; minimum 0.5 minutes. | `CheckService` |
| `rating.alerts` | `true` | Notify staff on rating milestones; boolean. | `CheckService` |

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
| `mitigation.validate-hits` | `true` | Validate eligible hits server-side; boolean. | `CheckService` |
| `mitigation.cancel-impossible-hits` | `true` | Reject proven impossible hits; boolean. | `CheckService` |
| `mitigation.cancel-lagged-hits` | `true` | Reject proven lagged hits; boolean. | `CheckService` |
| `mitigation.sword-block-fix` | `true` | End stale sword blocks on relevant actions; boolean. | `CheckService` |
| `mitigation.item-use-fix` | `true` | End a meal, drink or bow draw the server goes on with when the player attacks in it; boolean. | `CheckService` |
| `mitigation.cancel-hits` | `true` | Allow configured combat-check hit cancellation; boolean. | `CheckService` |
| `mitigation.cancel-hits-ms` | `2000` | Cancellation duration; nonnegative milliseconds. | `CheckService` |
| `mitigation.cps-cap` | `false` | Enable separate CPS rate cap; boolean. | `CheckService` |
| `mitigation.cps-cap-limit` | `17` | Attack rate limit; 5–40 clicks/s, clamped. | `CheckService` |
| `mitigation.setback` | `true` | Allow configured movement setbacks; boolean. | `CheckService` |
| `mitigation.setback-first-fail` | `true` | PredictionA setback on first proven failure; boolean. | `CheckService` |
| `mitigation.setback-loop.max-unanswered` | `3` | Setbacks the client has not processed (answered, or passed with the transaction after it) before more are held back until it processes one; 1–32, clamped. | `SetbackRules` |
| `mitigation.setback-loop.window-seconds` | `5` | Only setbacks sent within this window count toward the limit; ≥0 seconds, 0 = all since the last processed one. | `SetbackRules` |
| `mitigation.setback-resync-blocks` | `true` | Before each setback's `S08`, send the world's 3x3x3 around the target again (`S22`; settled blocks stay settled via `BlockSync.resent`; ghosts and moving pistons skipped); boolean. | `WallService` |
| `mitigation.setback-keep-rotation` | `true` | Setbacks (safe position, PredictionA, Blink) send their `S08` with relative yaw/pitch 0, so the client keeps its own look instead of snapping to the server's last known rotation; not for 1.7 clients; boolean. | `WallService`, `OutboundBridge` |
| `mitigation.setback-newer-clients` | `false` | The movement checks set 1.9-1.21 clients (ViaVersion) back too; off: they only flag them; boolean. | `CheckService` |
| `mitigation.timer-drop` | `true` | Drop proven excess TimerA ticks; boolean. | `CheckService` |
| `mitigation.blink-setback` | `true` | Allow configured Blink setbacks; boolean. | `CheckService` |

## `velocity-probe`

[Velocity](checks/velocity.md).

| Key | Shipped default | Meaning and range | Runtime reader |
| --- | --- | --- | --- |
| `velocity-probe.enabled` | `false` | Enable server-side velocity probing; boolean. | `CheckService` |
| `velocity-probe.interval-seconds` | `60` | Nominal randomized probe interval; minimum 10 seconds. | `CheckService` |
| `velocity-probe.vertical` | `0.15` | Vertical probe velocity; 0.1–0.42 blocks/tick, clamped. | `CheckService` |

## `replay`

[Tracing](TRACING.md) and [Viewer](VIEWER.md).

| Key | Shipped default | Meaning and range | Runtime reader |
| --- | --- | --- | --- |
| `replay.enabled` | `true` | Save automatic replays; boolean. | `ReplaySettings` |
| `replay.min-rating` | `50` | Minimum staff rating for saving; 0–100 percent. | `ReplaySettings` |
| `replay.before-seconds` | `20` | Pre-event buffer target; 2–120 seconds. | `ReplaySettings` |
| `replay.after-seconds` | `10` | Post-event capture; 0–60 seconds. | `ReplaySettings` |
| `replay.cooldown-seconds` | `60` | Per-player replay cooldown; 0–3600 seconds. | `ReplaySettings` |
| `replay.max-files` | `200` | Maximum ordinary replay files; 1–100000. | `ReplaySettings` |
| `replay.max-age-days` | `14` | Maximum replay age; 0 disables age pruning, maximum 3650. | `ReplaySettings` |
| `replay.max-kb-per-player` | `512` | Per-player replay memory bound; 64–16384 KiB. | `ReplaySettings` |
| `replay.test-mode` | `false` | Record test-mode replays; boolean. | `ReplaySettings` |
| `replay.test-cooldown-seconds` | `5` | Test-mode replay cooldown; 0–3600 seconds. | `ReplaySettings` |
| `replay.test-max-files` | `1000` | Maximum test replay files; 1–100000. | `ReplaySettings` |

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
| `anti-esp.fake-name` | `"ANTICHEAT"` | Shared pseudonym; 1–16 characters [A-Za-z0-9_], invalid falls back to default. | `ShieldSettings` |

## `guard-clone`

[KillAura](checks/killaura.md).

| Key | Shipped default | Meaning and range | Runtime reader |
| --- | --- | --- | --- |
| `guard-clone.guard-permissions` | `["cryon.lasthit"]` | List of permissions that designate guards; strings. | `GuardCloneService` |
| `guard-clone.max-clones` | `16` | Maximum simultaneous clones; nonnegative integer. | `GuardCloneService` |
| `guard-clone.rotate-seconds` | `15` | Nominal clone rotation age; nonnegative seconds recommended. | `GuardCloneService` |
| `guard-clone.keep-seconds` | `6` | Nominal keep time after last hit; nonnegative seconds recommended. | `GuardCloneService` |
| `guard-clone.max-distance` | `8.0` | Maximum distance for keeping a clone; nonnegative blocks recommended. | `GuardCloneService` |
| `guard-clone.mode` | `"behind-guard"` | Placement mode: behind-guard or behind-attacker. | `GuardCloneService` |
| `guard-clone.depth` | `0.5` | Nominal placement depth; effective depth clamped to 0.05–2 blocks. | `GuardCloneService` |
| `guard-clone.low-health` | `4.0` | Health threshold for low-health mode; 0–20 health points recommended. | `GuardCloneService` |
| `guard-clone.spawn-mode` | `"low-health"` | Clone timing: low-health or early. | `GuardCloneService` |
| `guard-clone.health-offset` | `1.0` | Nominal display-health offset; minimum 0.5 health points. | `GuardCloneService` |
| `guard-clone.identities` | `["borrow", "fake", "own"]` | Ordered identity strategies: borrow, fake, own; list of strings. | `GuardCloneService` |
| `guard-clone.borrow-min-distance` | `128.0` | Minimum distance for borrowing identity; nonnegative blocks recommended. | `GuardCloneService` |
| `guard-clone.hide-nametag` | `true` | Hide clone nametag where supported; boolean. | `GuardCloneService` |
| `guard-clone.staff-messages` | `true` | Log clone events for staff; boolean. | `GuardCloneService` |

## `blinkg-proxy`

[Network](NETWORK.md).

| Key | Shipped default | Meaning and range | Runtime reader |
| --- | --- | --- | --- |
| `blinkg-proxy.secret` | `""` | Shared secret matching the proxy plugin; empty unconfigured. Restart required. | `TcpQueueProbe` |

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
| `alts.discord` | `true` | Send informational alt alerts to Discord when enabled; boolean. | `AltService` |

## `punishment`

[Punishment](checks/punishment.md).

| Key | Shipped default | Meaning and range | Runtime reader |
| --- | --- | --- | --- |
| `punishment.auto-ban` | `false` | Enable automatic bans; boolean; keep off until approved. | `CheckService` |
| `punishment.mode` | `"simple"` | simple per-check counts or advanced weighted scoring. | `BanRules` |
| `punishment.simple.count-flags` | `false` | Allow unconfirmed flags to count in simple mode; boolean. | `BanRules` |
| `punishment.advanced.ban-score` | `100` | Points needed for advanced automatic ban; minimum 1. | `BanRules` |
| `punishment.advanced.half-life-minutes` | `10` | Advanced score half-life; minimum 0.1 minutes. | `BanRules` |
| `punishment.advanced.flag-factor` | `0.0` | Fraction of weight for unconfirmed flags; 0–1. | `BanRules` |
| `punishment.advanced.combo-bonus` | `0.25` | Cross-family bonus factor; nonnegative. | `BanRules` |
| `punishment.memory-minutes` | `30` | Idle expiry of punishment counters; minimum 1 minute. | `BanRules` |
| `punishment.ban-minutes` | `15` | Default ban length; nonnegative minutes, 0 permanent. | `CheckService` |
| `punishment.escalation` | `[]` | Ordered list of ban durations (minutes); 0 permanent, empty uses ban-minutes. | `CheckService` |
| `punishment.ban-command` | `"ban {player} [Cryon] Unfair advantage ({check})"` | Console command template for permanent ban; {player}, {check}, {vl}, {detail}, {reason} supported. | `CheckService` |
| `punishment.ban-wave.enabled` | `false` | Queue auto-bans for a wave; boolean. | `BanService` |
| `punishment.ban-wave.interval-minutes` | `60` | Wave base spacing; minimum 1 minute. | `BanWave` |
| `punishment.ban-wave.random-minutes` | `30` | Additional randomized spacing; nonnegative minutes. | `BanWave` |
| `punishment.ban-wave.min-queue-minutes` | `10` | Minimum queue age for a wave; nonnegative minutes. | `BanWave` |

## `discord`

| Key | Shipped default | Meaning and range | Runtime reader |
| --- | --- | --- | --- |
| `discord.enabled` | `false` | Enable webhook posting; boolean. | `DiscordWebhook` |
| `discord.webhook-url` | `""` | Private HTTPS webhook URL; empty unconfigured. Secret. | `DiscordWebhook` |
| `discord.username` | `"Cryon"` | Display label for webhook posts; text. | `DiscordWebhook` |
| `discord.alerts` | `true` | Include alerts in webhook posts; boolean. | `DiscordWebhook` |
| `discord.confirmed-only` | `true` | Only include confirmed alerts; boolean. | `DiscordWebhook` |
| `discord.min-player-percent` | `0` | Minimum staff rating for webhook alerts; 0–100 percent. | `DiscordWebhook` |
| `discord.batch-seconds` | `10` | Batch interval; minimum 2 seconds. | `DiscordWebhook` |
| `discord.bans` | `true` | Include ban and ban-wave messages; boolean. | `DiscordWebhook` |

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
| `upload.max-file-mb` | `40` | Compressed file size limit; minimum 1 MiB. | `UploadService` |
| `upload.interval-minutes` | `5` | Upload scan cadence; minimum 1 minute. | `UploadService` |

## `migrations`

| Key | Shipped default | Meaning and range | Runtime reader |
| --- | --- | --- | --- |
| `migrations.knockback-displace-off` | `true` | Internal completed-migration marker; boolean, do not edit. | `CheckService` |
| `migrations.short-config` | `true` | Internal sparse-config migration marker; boolean, do not edit. | `CheckFileValues` |
| `migrations.client-version-kick` | `true` | Internal version-gate migration marker; boolean, do not edit. | `CheckService` |
| `migrations.prediction-a-setback` | `true` | Internal setback migration marker; boolean, do not edit. | `CheckService` |
| `migrations.cancel-hits-on` | `true` | Internal hit cancellation migration marker; boolean, do not edit. | `CheckService` |
| `migrations.guard-clone-max-clones` | `true` | Internal clone-limit migration marker; boolean, do not edit. | `CheckService` |
| `migrations.anti-esp-names-on` | `true` | Internal name-shield migration marker; boolean, do not edit. | `CheckService` |
| `migrations.retired-defaults` | `52` | Internal applied default migration version; nonnegative integer, do not edit. | `CheckFileValues` |
