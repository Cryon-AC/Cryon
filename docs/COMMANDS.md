# Staff commands

`/ac` opens the menu in game and shows help in the console. `/ac help` lists commands, and `/ac help <command>`
shows usage for one command. Tab completion recognizes command names, check IDs, supported subcommands and applicable
player or replay arguments. `/ac` commands require `anticheat.admin` (default: operators); receiving alerts also requires
`anticheat.alerts`. The menu, personal alerts and live debug output are in-game only.

| Command | Purpose |
| --- | --- |
| `/ac help [command]` | Command guide. |
| `/ac menu` | Open settings and check menu. |
| `/ac checks` | List checks and effective settings. |
| `/ac toggle <check>` | Toggle a check and persist its setting. |
| `/ac alerts` | Toggle your own chat alerts. |
| `/ac reload` | Reload configuration; a failed reload retains current settings. |
| `/ac version` | Show installed build. |
| `/ac preset ClaudeConfig` | Apply the named preset (changes configuration). |
| `/ac info <player>` | Live check statistics. |
| `/ac debug <player>` | Toggle live combat diagnostic output. |
| `/ac trace <player>` | Toggle a trace; offline players can be armed for their next join. |
| `/ac lookup <player> [entries]` | Stored flag history, including offline players. |
| `/ac profile <player>` | Long-term combat profile. |
| `/ac alts <player>` | Informational account similarity, not a ban verdict. Alias: `alt`. |
| `/ac replays [player]` or `/ac replays keep <nr>` | List or retain a replay. Alias: `replay`. |
| `/ac view <nr>` or `/ac view trace <nr>` | Generate a staff replay/trace viewer page. |
| `/ac test [on\|off\|list [player]\|zip\|clear]` | Manage test capture. `clear` deletes test replay files. |
| `/ac probe <player> <autofish\|killaura\|lasthit\|velocity>` | Force one authorized diagnostic probe; `autofish` accepts a variant and `lasthit` an optional duration. |
| `/ac banwave [run\|cancel <player>\|add <player> [reason]\|clear\|on\|off]` | Manage the ban queue. `run` executes queued bans; `clear` empties the queue. Alias: `bw`. |
| `/ac discord [test\|on\|off]` | Inspect, test or toggle webhook delivery. |
| `/ac perf [reset\|detail [seconds]]` | Inspect total or per-check performance. |
| `/ac margins [reset]` | Inspect measured check margins. Alias: `margin`. |
| `/ac net [player]` | Network measurement status. |
| `/ac telemetry` | Daily aggregate check statistics. |
| `/ac upload [now]` | Inspect private uploader; `now` requests a scan. |

Testers with `cryon.report` can use `/cryon report [reason]` to save a pseudonymized self-report. Do not share raw traces,
player details, webhook credentials or unpatched bypass reports publicly. See [tracing](TRACING.md), [viewer](VIEWER.md),
[tester reports](REPORT.md) and [security reporting](../SECURITY.md) for private handling. See the shipped [config.yml](../platform-spigot18/src/main/resources/config.yml) for settings.
