# Trace summary (read traces cheaply)

Fix threads **always read the summary first** and only open the full trace (dumps, own tests, raw records) if the
summary does not answer the question. A summary is typically 15-25 KB and is made in under a second; replaying and
analysing whole traces from scratch in every thread costs far more.

## Run
```
./gradlew :replay:traceSummary -Dsummary=<file.actrace or folder> [-Dsummary.check=ReachA,Timer] \
    [-Dsummary.window=10] [-Dsummary.windows=6] [-Dsummary.out=<file or folder>]
```
- Reads `.actrace` and `.actrace.gz`, subfolders too. For a whole folder of recordings, start with
  [the report](RECORDING.md#report).
- Without `summary.out`, `<trace>.actrace.summary.txt` is written next to the trace. A folder (e.g. an unpacked
  `/ac test zip` or `replays/`) gives one summary per `.actrace`.
- `summary.check`: only flags from checks whose ID starts with one of the values (`Reach` = ReachA+ReachB). Without a
  filter all are shown.
- Use absolute paths (Gradle runs in `replay/`).

## Contents
1. Header: player, client version, comment, duration, ticks, attacks, transactions out/in, whether the trace has blocks, median RTT.
2. `stats:` the corpus line for the trace (same replay as `CorpusTest`, default settings), only checks with something
   to say (`ID failures/violations (details)`), plus the cheat rating.
3. `flags:` number of flags per check (and confirmed). PredictionA is skipped without blocks.
4. `## flags`: up to 40 flags with tick, seconds, buffer, magnitude, ping and the check's own detail.
5. `## ticks around flags`: only the ticks ±`window` around each flag (overlapping windows are merged, at most
   `windows`). One line per Flying: tick, ms since the last, `P`/`L` (position/look sent), position, delta, yaw/pitch,
   `G` (onGround) and the packets since the last tick (`A<id>` hit, `S` swing, `tx>4` 4 transactions out, `vel(...)`
   own velocity, `TP(...)` server teleport, `ea3` sprint start, ...). `FLAG <ID>` stands on the tick the check flagged.

## Limits
- The replay is the corpus replay: checks that need the server's world (InteractA) are not judged. WallA, WallC
  and hit validation's wall rule are only judged on traces with blocks (`walls (blocks recorded): ...` in the stats
  line).
- There is no client brand in traces; it is in the file name/comment.
