# Staff viewer (trace player in the browser)

A single offline web page that replays an `.actrace` (an auto-replay or an `/ac trace`) in 3D, so staff can judge a
flag in half a minute without a Minecraft client, and show the clip to a player on appeal.

## Use
- `/ac view <nr>`: auto-replay `#nr` (also kept and test replays). `/ac view trace <nr>`: the `/ac trace` file with that
  number. Works from the console. Writes `plugins/AntiCheat189/viewer/<file name>.html` with the trace inside; open it
  with a double click. It needs no internet and no server, so it can be sent on (Discord, mail) as one file.
- The plain page `plugins/AntiCheat189/viewer/viewer.html` (written at startup) opens any `.actrace` by drag-and-drop or
  “Open trace”. The same file is `platform-spigot18/src/main/resources/viewer/viewer.html` in the repository.
- Keys: space play/pause, ← → one tick (Shift: 1 s), N / P next/previous flag, H next hit (Shift+H previous),
  1 / 2 / 3 camera follow / player's eyes / from above, B blocks, S server positions, G target history, L labels.
  Drag turns the camera, the wheel zooms. Timeline: top bar the whole trace, bottom bar ±5 s around the cursor
  (yellow = hit, red = hit over 3.0 or flag, orange = unconfirmed flag, blue = teleport, violet = knockback).

## What it shows
- The player (blue box, yellow look line) and every other player or mob **where the player's client had it** (orange):
  a server move counts from the client's answer to the next transaction or keep-alive sent after it, then slides over
  3 client ticks as in 1.8. Grey dashed frames: where the server had them at the same moment. The difference is the lag
  (or a Backtrack) the player fought with.
- Each hit: a line from the eye to the nearest point of the target's hit box (grown by 0.1) where the client had it,
  green up to 2.9, yellow up to 3.0, red above; dotted: how far along the look the ray enters the box. The panel adds the
  distance to the server's position and the nearest **earlier** server position (within 1.5 s) with its age, which is
  where backtracked hits land. These are the viewer's own estimates (eye of the last two ticks, look of this and the next
  tick, target of the last two ticks); the checks use the exact geometry (`AttackGeometry`), and their numbers are in the
  flags.
- Flags (red = confirmed, orange = not) with the check's own detail and ping, as a banner at the moment they fired, in
  the list and on the timeline. Traces and replays store the flags from 2026-12-16 (record 64, `traceFlag`); older files
  show no flags.
- Blocks around the player (traces with blocks, from 2026-11-17), the player's state (ground, sprint, sneak, speed,
  ping from transaction answers, clicks per second, health) and an event list (hits, sprint/sneak, teleports, knockback,
  deaths, inventory, digging, item use) around the cursor.

## Limits
- Estimates, not verdicts: a legit hit can show up to ~3.25 in the viewer under heavy loss (6 of 4497 legit corpus hits
  above 3.0); the checks allow for that. Ban on flags, use the viewer to see them.
- Block shapes are simplified (full cubes, slabs, snow, carpets, fences as posts; plants are not drawn).
- Other players have no names in traces (entity ids only), so a page can be shown to the reported player.
- Tested: all 120 corpus traces and 63 archive/Via traces parse (largest, 25 min, in about 50 ms).
