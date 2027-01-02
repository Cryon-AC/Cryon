# Staff commands

The command is `/cryon`. `/ac` is a short alias, but another plugin may already own it on your server; `/cryon` always
works. `/cryon report [reason]` is the testers' command
(`cryon.report`, [REPORT.md](REPORT.md)); everything else is staff.

`/cryon` opens the menu in game and shows help in the console. `/cryon help` lists commands, and `/cryon help <command>`
shows usage for one command. Tab completion recognizes command names, check IDs, supported subcommands and applicable
player or replay arguments. `/cryon` commands require `cryon.admin` (default: operators); receiving alerts also requires
`cryon.alerts`. The menu, personal alerts and live debug output are in-game only. On a server newer than 1.8.8 `play`
is not there yet, and `lasthit` and the `lasthit` and `velocity` probes are for 1.8 clients only.

Permissions: `cryon.admin`, `cryon.alerts` (default: operators), `cryon.bypass`
and `cryon.report` (default: operators), and `cryon.lasthit` for the guards of the last-hit trap (default: nobody). The names from before the rename (`anticheat.admin`, `anticheat.alerts`,
`anticheat.bypass`, `anticheat.lasthit`) still work: each grants its `cryon.*` permission.

| Command | Purpose |
| --- | --- |
| `/cryon help [command]` | Command guide. |
| `/cryon menu` | Open settings and check menu. |
| `/cryon checks [check]` | List the [25 checks](CHECKS.md), or one check's rules with their settings. |
| `/cryon toggle <check>` | Toggle a check (`Reach`) one of its rules (`ReachA`) or one sign of a rule (`ReachB`) and persist it. |
| `/cryon watch [on\|off]` | [Watch only](CONFIG.md#watch-only): flag, alert and log without doing anything to a player. Without an argument the state and what Cryon would have done. |
| `/cryon alerts` | Toggle your own chat alerts. |
| `/cryon reload` | Reload configuration; a failed reload retains current settings. |
| `/cryon version` | Show installed build and the server it runs on. |
| `/cryon preset ClaudeConfig` | Apply the named preset (changes configuration). |
| `/cryon info <player>` | Live check statistics. |
| `/cryon debug <player>` | Toggle live combat diagnostic output. |
| `/cryon trace <player>` | Toggle a trace; offline players can be armed for their next join. |
| `/cryon lookup <player> [page]` | The player's flags with date and time, newest first, also for offline players. Flags of the same kind within 5 minutes of each other share a line (the newest 100 lines are kept); the mouse over it shows the explanation and the evidence, over the name the totals. The console prints both. |
| `/cryon profile <player>` | Long-term combat profile. |
| `/cryon alts <player>` | Informational account similarity, not a ban verdict. Alias: `alt`. |
| `/cryon replays [player]` or `/cryon replays keep <nr>` | List or retain a replay. Alias: `replay`. |
| `/cryon play <nr> [seconds]`, then `pause\|slow\|again\|eyes\|stop` | [See the fight again](PLAYBACK.md) in the world; only you see it. |
| `/cryon view <nr>` or `/cryon view trace <nr>` | Generate a staff replay/trace viewer page. |
| `/cryon test [on\|off\|list [player]\|zip\|clear]` | Manage test capture. `clear` deletes test replay files. |
| `/cryon record [on\|off]` | [Record every player](RECORDING.md) all the time, under pseudonyms; without an argument the state and the space used. |
| `/cryon lasthit [add <player>\|remove <player>\|list\|clear]` | Choose who is tested with the [last-hit trap](checks/killaura.md) at the next guard kill. |
| `/cryon probe <player> <autofish\|automine\|lasthit\|totem\|velocity>` | Force one authorized diagnostic probe; `autofish` accepts a variant, `automine` shows a digging player's client one fake block behind it, `lasthit` shows the player a fake guard that is about to die, `totem` asks whether a program keeps the off hand filled (AutoTotemB's look-alikes, 1.21.2+; the player keeps the real totem and sees no difference); `totem pop`, and `totem` for clients before 1.21.2, shows the player 5 totem pops that did not happen ([how to read it](checks/autototem.md#pops-staff-can-show-a-player)). |
| `/cryon banwave [run\|cancel <player>\|add <player> [reason]\|clear\|on\|off]` | Manage the ban queue. `run` executes queued bans; `clear` empties the queue. Alias: `bw`. |
| `/cryon perf [reset\|detail [seconds]]` | Inspect total or per-check performance. |
| `/cryon margins [reset]` | Inspect measured check margins. Alias: `margin`. |
| `/cryon net [player]` | Network measurement status. |
| `/cryon telemetry` | Daily aggregate check statistics. |
| `/cryon upload [now]` | Inspect private uploader; `now` requests a scan. |

Testers with `cryon.report` can use `/cryon report [reason]` to save a pseudonymized self-report. Do not share raw traces,
player details, credentials or unpatched bypass reports publicly. See [tracing](TRACING.md), [viewer](VIEWER.md),
[tester reports](REPORT.md) and [security reporting](../SECURITY.md) for private handling. See the shipped [config.yml](../platform-spigot18/src/main/resources/config.yml) for settings.
