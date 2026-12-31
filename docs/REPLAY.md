# Auto-replay on flag

When a player flags **confirmed** (red `!`) and the player's internal [cheat rating](checks/rating.md) is at least `replay.min-rating` (default
50 %), the plugin automatically saves a trace of the time before and after the flag. The file is an ordinary
`.actrace`, so it can be replayed in the corpus and sent to Claude just like `/ac trace`.

## Where and how
- Folder: `plugins/Cryon/replays/<nr>_<player>-<time>-<checks>.actrace`, e.g.
  `0012_alfa-20261117-201500-ReachA+HitboxA.actrace`.
- Staff with `cryon.alerts` get a chat message when a replay is saved.
- `/ac replays [player]`: the 10 newest. `/ac replays keep <nr>`: moves it to `replays/kept/`, which is never cleaned.
  (Before the English release the folder was `replays/gemt/`; it is renamed on startup.)
- `/cryon play <nr>`: the fight again in the game, for you alone ([PLAYBACK.md](PLAYBACK.md)).
- `/ac view <nr>`: a web page that replays it in 3D ([VIEWER.md](VIEWER.md)).
- On/off: `/ac` → Settings → *Auto-replay on flag*, or `replay.enabled` in `config.yml`.

## Test mode (`/ac test`)
For hunting false positives: a group of legit players do random things (PvP, water, Clumsy lag), and **every** flag from
**every** player is saved as a replay, also unconfirmed ones and regardless of cheat rating.
- `/ac test on` / `/ac test off` (or right-click *Auto-replay on flag* in Settings). Stored in `config.yml`
  (`replay.test-mode`), so it survives a restart. Also works when ordinary auto-replay is off.
- Folder: `plugins/Cryon/replays/test/<nr>_<player>-<time>-<checks>.actrace`. Normal replays are not mixed
  with the test files.
- Same window as otherwise (`before-seconds`/`after-seconds`); several checks in the window go into the name. Then
  `test-cooldown-seconds` (5) before the next replay for the same player. At most `test-max-files` (1000), the oldest
  are deleted.
- Blocks are sampled for all players (at most 32 at a time), since a flag can come without warning.
- `/ac test`: status and count. `/ac test list [player]`: the 10 newest. `/ac test zip`: packs all of them into
  `replays/test-<time>.zip` for upload. `/ac test clear`: deletes them. `/ac replays keep <nr>` also works on test
  replays.

## Contents
- `before-seconds` (20) up to 1.5 times as much before the flag, and `after-seconds` (10) after. Several checks in the
  same window go into the name. Then `cooldown-seconds` (60) before the next replay for the same player.
- Blocks around the player (like `/ac trace`) are included as long as the player has flagged within the last 30 s
  (at most 16 players at a time). If someone flags confirmed without an earlier flag, the blocks are missing at the start.

## Performance
- Each player has a ring buffer of 3 segments (`max-kb-per-player`, default 512 KB in total). The buffers are 8 KB
  chunks shared by the three (`ChunkBytes`), so growing wastes no memory. Each segment starts
  with a keyframe (own position, effects, visible players, game mode etc.), so a clip replays exactly like a trace
  started in the middle of a session. The buffers are reused; recording allocates nothing per packet.
- A keyframe (and `/ac trace` on a player already online) writes each visible player and mob as a spawn at its
  server position, followed by `traceEntityView` (2026-12-22): the box of every position the client may still show
  it at (the live tracker's branches with their radius, their targets and every update not yet applied). The replay
  turns the spawn's branch into the ball around that box, which shrinks with the interpolation from the next move on.
  Without it the replay took the client to show the server position exactly, and a hit in the first ticks of a trace
  could fail by the client's interpolation (MisplaceA on `legit-bow-taps-echo-foxtrot-01`, 0.0095 off at tick 4).
  Older traces get a box of 1.5 blocks horizontally and 1 vertically around such a spawn (`PlayerContext`).
- It also writes the sneak and sprint the client has then (`SelfState.write`, 2026-12-28), which the client sends only
  when they change. In an older trace that starts while the player sprints, PredictionA takes the sprint for speed until
  the first stop: 24 confirmed flags on one honest recording, none with the sprint written into it.
- Files are written on one background thread (queue of 16); cleanup (`max-files` 200, the oldest of the player with the most first; `max-age-days` 14) in the same
  place.
- Block scanning only runs for players with flags in the last 30 s.
