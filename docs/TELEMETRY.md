# Telemetry, upload and thresholds (A2, A3, F6)

Three parts that work together:

1. **Telemetry (A3)** counts what every check does on a live server, for every player, every day.
2. **Upload (A2)** sends finished traces, replays and telemetry days to a private GitHub repository, so nobody has to
   rename, zip and send files by hand.
3. **Thresholds (F6)** fits the legit tail of the telemetry with extreme value theory and says how strict each limit
   can be at a chosen false-positive rate.

## Telemetry

On by default (`telemetry.enabled`, needs a restart). One file per day in the server's time zone:
`plugins/Cryon/telemetry/<yyyy-MM-dd>.tsv`, saved every 5 minutes and read back after a restart. Days older
than `telemetry.keep-days` (90) are deleted. `/ac telemetry` shows today so far.

Per day:
- `sessions` (player sessions that ended that day) and `minutes` (player minutes, split at midnight).
- Per check: `failures` (every judged failure), `flags` (confirmed failures), failed and flagged sessions, and the
  **highest failure magnitude of every session that failed but was never flagged** by that check (the largest 128
  kept, plus how many there were). From these: flags per 1,000 player minutes and the share of sessions flagged.
- Per `/ac margins` metric (`reach.ray`, `reach.point`, `prediction.offset`, `knockback.hold`, `cps.5s`,
  `cps.1s`, `ping.excess`, `ping.hold`, `movefix.window`, `steal.1s`): **each session's highest legit value** (sessions that failed
  the metric's check offer none), the largest 256 kept, plus the count and the limit at the time.

Cost: one atomic increment per failure plus a synchronized update of the session's own record (allocated at its first
failure; most sessions never fail anything). Session end adds the session in O(failed checks). Saving and the day
change run on one daemon thread. Nothing per tick or per packet.

Format (`core/.../telemetry/TelemetryDay.java`, tab-separated, `#` lines are comments):

```
# Cryon telemetry 1
day       2026-12-16
server    main
build     0.1.0-build612-abc1234
sessions  1834
minutes   61234.5
check     ReachA  <failures> <flags> <failed sessions> <flagged sessions> <unflagged sessions with a failure> <values, largest first>
metric    reach.ray ReachA blocks 3 <sessions measured> <values, largest first>
```

A day holds what ended that day: a session that runs over midnight counts its minutes on both days, its sessions,
failed/flagged sessions and margin values on the day it ends.

## Upload

Off until it has a token. In `config.yml`:

```yaml
upload:
  enabled: true
  repository: "Cryon-AC/Cryon-data"
  token: "github_pat_..."   # or the environment variable ANTICHEAT189_GITHUB_TOKEN
  server-name: "main"
```

The token is a **fine-grained personal access token** with access to that one repository only and the permission
**Contents: Read and write** (nothing else). Anyone with the token can write to that repository, so keep `config.yml`
private.

Every `interval-minutes` (5) one daemon thread scans:

| Folder | Uploaded to | When |
|---|---|---|
| `traces/*.actrace` | `<server>/traces/<name>.gz` | the trace is stopped (`/ac trace` again or the player left) |
| `replays/*.actrace`, `replays/kept/` | `<server>/replays/`, `<server>/replays/kept/` | written (`upload.replays`) |
| `replays/test/*.actrace` | `<server>/replays/test/` | written (`upload.test-replays`) |
| `recordings/*.actrace.gz` | `<server>/recordings/` | finished (`upload.recordings`, off by default) |
| `telemetry/<day>.tsv` | `<server>/telemetry/<day>.tsv` | the day is over |

Traces and replays are gzipped (`gunzip` gives the `.actrace` back). Each file is uploaded once and remembered in
`plugins/Cryon/upload-index.txt` (a replay moved to `kept/` is not sent again). The request body is streamed from
disk, so memory does not grow with the file; files over `max-file-mb` (40, after gzip) are skipped. Uploads are 1.5 s
apart (GitHub limits content creation per minute). A refused token or repository (401/403/404) stops uploads until the
settings change; a rate limit waits 15 minutes; any other error is retried at the next scan. `/ac upload` shows the
state, `/ac upload now` scans at once. Settings changes apply within a minute of `/ac reload`.

Labels: an uploaded trace keeps its server name (`012_Bravo1-20261216-183000.actrace.gz`). Write in the project chat
what it was. In the public repository it gets a neutral name ([TRACING.md](TRACING.md), "Names").

## Thresholds (F6)

```
./gradlew :replay:thresholds -Dtelemetry=<folder or .tsv> [-Dtelemetry.rate=1e-4] [-Dtelemetry.out=<file>]
```

`telemetry` can be a clone of the upload repository: every `.tsv` below it is merged (all servers, all days). `rate`
is the false-positive target per player hour: `1e-4` (default) = one legit session past the level per 10,000 player
hours. Writes `thresholds.md` next to the input (or `telemetry.out`) and prints it.

Method (peaks over threshold, `replay/.../telemetry/TailFit.java`):
- The values are per-session maxima, so their upper tail follows a generalized Pareto distribution. The `k` largest
  (10 % of the sessions, at least 10, at most the kept values minus one) are fitted over the next value `u` with
  probability-weighted moments (Hosking and Wallis 1987), which are stable for bounded tails (`xi < 0`, a hard ceiling
  at `u - sigma / xi`).
- The level `x` with `k * P(X > x | X > u) = rate * player hours` is the value legit sessions pass at the target rate.
  It never goes below `u` (the data show no room below the values seen) and never above the fitted ceiling.
- Merging days keeps each day's 128/256 largest values: their union is exactly the largest of all days.

Reading the report:
- Metrics: `tighten` = the level is below the current limit, so the limit can move down to it (within the corpus
  check: 0 legit failures in `SimulatorTest`); `keep` = within 2 %; `at limit` = legit reaches the limit at the
  target rate.
- The metric tails are cut at the limit (a session that failed the check offers no value), so a fit can prove room to
  **tighten**, never that **loosening** is safe. For that, read the check's flags per 1,000 minutes and flagged
  sessions, then look at the uploaded replays of those flags.
- Checks: the level is in the check's own magnitude (how far past its limit a failure went), the largest a legit
  session reaches at the target rate.
- Fewer than 11 values give no fit (`too few sessions`).

Changing a default from the report follows the normal rules: corpus and `SimulatorTest` first, then
`ConfigMigrations.RETIRED_DEFAULTS` for a released default.
