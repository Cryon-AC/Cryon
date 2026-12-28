# Watching a flagged fight in the game

`/cryon play <nr>` plays a saved [auto-replay](REPLAY.md) again in the world, for the staff member who asked and nobody
else. Requires more testing on real clients.

## Use
- When a replay is saved, staff with `cryon.admin` get a **[Play]** button in the chat. `/cryon replays` lists the numbers.
- You become a spectator beside the place of the fight. After a second it plays, from 10 seconds before the flag to 5 after
  it (`/cryon play <nr> <seconds>`: up to 30 before, as far back as the file goes).
- The flagged player wears red under its own name, up to four players it hit wear blue. Sparks: the flagged player attacked
  here. A red flash: the server hurt the player.
- Above the hotbar: the time to the flag, clicks per second, ping, and how far away the last hit was (red: over 3.0). Flags
  come in the chat as they fired.
- Buttons in the chat, or `/cryon play pause | slow | again | eyes | stop`: stop the time, a quarter of the speed, from
  the start, through the next player's eyes (or click a player; sneak to leave), back to where you were.

## What you see
- The flagged player tick by tick as its client moved, also in a burst after a lag spike or a blink. A silence is shown as
  standing still.
- The others **where the flagged player's client had them**, not where the server did, since that is what a hit is judged
  by. The reach is the checks' own number: the shortest that explains the hit. For the server's positions beside it:
  `/cryon view <nr>` ([VIEWER.md](VIEWER.md)).
- The others' looks, their swings and the red flashes are in replays from 2026-12-28 on. In older ones the others face the
  flagged player, and the world is the one you are in.
- Skins only for a flagged player who is online. Swords and tunics are not what the players had: a trace holds no gear.
- The blocks are the world's as it is now.

## How it works
- **No recorder of its own.** The auto-replay's file is read by `ClipReader` through a `PlayerContext` of its own, on one
  background thread (a normal replay: 5-100 ms). The two records it added to the traces, `serverEntityLook` and
  `serverEntityCue`, are written only for players within 12 blocks and are read by no check.
- **Only one client.** The figures (`PlaybackFigure`) are packets to that one connection, written past every plugin; the
  server has no entity for them. A click on one never reaches the server.
- **The staff member** is a real spectator, so the figures cannot push it and it cannot hit or be seen by the players who
  are there now. Its place and game mode are kept in `plugins/Cryon/playback.properties` until it is back, so a lost
  connection or a stopped server does not leave it there. Another game mode or world ends the replay.
- **Cost:** nothing while nobody watches. While someone does, the main thread hands one task per viewer and tick to that
  viewer's network thread (`/cryon perf`: auto-replay), which writes only what changed. A slow connection skips ticks.

Test: `ClipReaderTest` (the opponent stands exactly where a simulated 1.8.9 client showed it), `PlaybackTest`, and on a real
server `-Dlive.scenario=playback` ([LIVE-TEST.md](LIVE-TEST.md)).
