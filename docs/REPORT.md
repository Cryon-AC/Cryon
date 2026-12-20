# /cryon report

Testers send the last minutes of their own trace to the staff without anyone running `/ac trace`.

## Use

- Permission `cryon.report` (default: op). Players with it keep a rolling buffer of their own packets, like
  auto-replay (`ReplayRecorder`, 3 segments, no allocation per packet after warm-up, `report.max-kb-per-player`).
- `/cryon report [reason]` hands out the buffer at once: at least `report.minutes` (up to 1.5 times as much) before
  the command. One report per `report.cooldown-seconds`.
- The trace is written in `plugins/AntiCheat189/reports/<nr>_tester-xxxxxxxx-<time>.actrace.gz` and, if
  `report.upload-url` is set, sent there: a Discord webhook gets a message with the file attached, any other https
  endpoint gets a `POST` with the gzip as body (`application/gzip`, file name in `X-Cryon-Report`). Without a URL,
  or above `report.max-upload-kb`, the file stays on the server. Oldest files beyond `report.max-files` are deleted.

## Privacy

- Name and UUID in the header are replaced by `tester-` + 8 hex digits of HMAC-SHA256(`pseudonym.key`, UUID) and a
  UUID derived from the same HMAC (`TraceAnonymizer`). The same tester gets the same pseudonym on one server; it
  cannot be reversed without the key.
- The reporter's and every online player's name are removed from flag details and from the reason (replaced by
  `player`); colour codes and control characters are dropped; the reason is cut at 120 characters.
- Traces hold no IP addresses, chat or other players' names (other players are entity ids), so nothing else
  identifies anyone. The raw trace is never written to disk.
- `report.upload-url` holds the webhook's secret: it is only read from `config.yml`, only used over https, and never
  written to the log or a message (errors name only the HTTP status or exception type).

## Threads and cost

- Recording: the player's network thread (a `ConnectionEventsTee` in `Session`, only for reporters).
- Main thread: a permission scan every 5 s (`/ac perf`: other) and, with `report.blocks`, the blocks around at most
  16 reporters per tick (`/ac perf`: trace blocks).
- Pseudonymizing, gzip, file and upload: one background thread with a queue of 4 (`AntiCheat189-reports`).

## Reading a report

`gunzip` it, then use it like any trace (`./gradlew :replay:traceSummary -Dsummary=<file>`, `/ac view`). Sorting into
the corpus works as in [TRACING.md](TRACING.md).
