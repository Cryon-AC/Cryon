# Constant recording

Records every player's packets from login to logout, so false flags and the lag checks can be studied on ordinary players
and connections without anyone running `/cryon trace`. Off by default.

A server without Cryon can record its fights with a [small plugin of its own](RECORDER.md).

## Use

- `/cryon record on` and `/cryon record off` (or `recording.enabled` in `config.yml` and `/cryon reload`). It starts at
  once, also for players who are online. `/cryon record` shows the state, the number of files and the space used.
- Files: `plugins/Cryon/recordings/<time>_player-xxxxxxxx.actrace.gz`, one per session and at most
  `recording.file-minutes` (60) long. A name that ends in `.part` is still being written.
- A file is a gzipped trace like any other ([TRACING.md](TRACING.md)). Run a whole folder through the checks with
  [the report](#report); look closer at one file with [the summary](TRACE-SUMMARY.md).
- To send them: copy the folder, or set `upload.recordings: true` ([TELEMETRY.md](TELEMETRY.md)). The upload is off by
  default because this is far more data than the rest. Keep the files private.

## Report

One short list for a whole folder of recordings: which checks flag, on whom, where, and over how much fighting.
```
./gradlew :replay:recordings -Drecordings=<folder or file> [-Drecordings.legit=<names>|*] [-Drecordings.cheat=<names>|*] \
    [-Drecordings.out=<file>]
```
- Takes `recordings/`, `/cryon trace` files and both mixed, packed or not, subfolders too. Use absolute paths. Without
  `recordings.out` the report is `replay/build/recordings-report.md`.
- `recordings.legit` and `recordings.cheat`: who played honestly and who cheated, as the player names in the files
  (`player-xxxxxxxx`), separated by commas; `*` is everybody. Otherwise the file name decides (`legit...`, `...cheat...`), and the rest
  is listed as unknown. A `labels.csv` in the folder ([RECORDER.md](RECORDER.md)) counts as well. Only the honest group's minutes say how often a check flags wrongly.
- Real names become `tester1`, `tester2`, ... Keep the report private like the files.
- Every rule runs as the plugin runs it, with the default settings. The report also has the server's own flags from the
  recording, with the build and settings it had.
- Rules that need something the file lacks are not judged, and the report lists them. `/cryon record` keeps no blocks, so
  there the movement, phase and wall rules are left to the server's own flags. From modern
  servers (1.20+) those rules are left to them too: the report does not rebuild a client's blocks there yet.
- `*` after a rule: replayed on blocks rebuilt from the trace, which can be a tick off. A flag the server does not have
  proves nothing there.
- A block the player placed stays, also when a busy server got to the click a few ticks later. A trace from before
  2026-12-28 that starts in the middle of a sprint does not say so; the report takes it from the client's first stop. Both
  failed PredictionA for honest players: 10 confirmed flags on 189 recordings of bots are now 0, and 106 on 51 of real
  players 79, of which 77 are one recording without chunks at the join.
- The same file twice counts once. A `/cryon trace` made while `/cryon record` was on is another file of the same play, so
  give the two folders in separate runs, or the minutes count double.

## Size

About 4-8 MB per player and hour, measured by recording the test traces again (few players in view, 1-3 minutes each). Many
moving players in view make it larger: 24 MB in a crowd of 80 who all fight. The 2 GB default holds roughly 250-500
player hours, or 80 in such a crowd.

- `recording.max-disk-mb` (2048): the folder does not grow past it; the oldest files are deleted first.
- `recording.max-age-days` (14): older files are deleted (0 = never).
- Nothing is written while the disk has less than 1 GB free, or the open files alone fill the limit. Recording goes on by
  itself when there is room. The free space is looked at whenever a file starts or ends and every 16 MB.

## Privacy

- The name and UUID never reach the disk. The header and the file name carry `player-` and 8 hex digits of
  HMAC-SHA256(`pseudonym.key`, UUID): the same player has the same pseudonym on one server, and only the server's key
  leads back to them.
- Flag texts are left out; the check, its count and its size are kept. Other players are entity ids.
- No IP addresses, chat or items' texts. What is left is how the player moved, clicked and answered pings, where in the
  world, and when.

## Threads and cost

- Network threads: each event is written into a 32 KB chunk per player (`ContinuousRecorder`), in reused arrays.
- One background thread (`Cryon-recordings`) compresses and writes full chunks (`RecordingStore`): about half a second of
  its time per player and hour. At most 256 chunks (8 MB) wait for a slow disk; beyond that recordings pause.
- Main thread: nothing. So the blocks around the player are not recorded: use `/cryon trace` or
  `/cryon test on` when a movement check needs its world.
- Every piece on the disk is complete, so a crash loses at most the last chunk (some seconds) of each open file.
