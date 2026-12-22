# AutoRespawnA

Code: `core/.../check/autorespawn/AutoRespawnChecks` (`PlayerContext.HealthListener`, `TickListener`,
`StatusListener`). New check: alerts and `violations.log` only, nothing is punished (ban-vl 0).

| Check | Fails | Targets |
|---|---|---|
| AutoRespawnA | a respawn (`C16 PERFORM_RESPAWN`) after fewer than 20 flying packets since the first death packet (own `S1C` health 0, `S19` status 3 or `S06` health 0, minus `margin`) | AutoRespawn modules (LiquidBounce, Wurst, Rise, Sigma and others respawn in the first tick); a clean sign of a cheat client |

## Model

The 1.8.9 client can respawn in one way only: `GuiGameOver`'s respawn button, which calls `respawnPlayer()` and
sends `C16 PERFORM_RESPAWN`.

- `Minecraft.runTick` opens `GuiGameOver` in the first tick after the first packet that set the health to 0 (no screen
  open and health <= 0). `getHealth()` reads the data watcher, so that is usually the tracker's `S1C` metadata for
  the own entity with health (index 6) 0, written with the world tick right after the killing hit. `S19` status 3
  does the same (`handleStatusUpdate(3)` runs `setHealth(0)`), though vanilla 1.8.8 `EntityPlayerMP.onDeath` does not
  send it. The `S06` health 0 only comes at the player's next health sync, up to a server tick later (2 client ticks
  at 10 TPS).
- `GuiGameOver.initGui` disables every button. `updateScreen` counts the ticks and enables the buttons when the
  count reaches 20. A disabled button ignores clicks.
- `runTick` handles the screen (input first, then `updateScreen`) before the world tick that sends the flying packet.
  So the tick that opens the screen sends flying packet 1, the tick that enables the buttons sends flying packet 20,
  and the earliest click comes in the next tick, after 20 flying packets.
- The dead player keeps ticking and sending flying packets until `onDeathUpdate` removes it at `deathTime == 20`. That
  is the same tick, so a legit respawn always comes after exactly 20 or more flying packets.

The server counts flying packets from the client's answer to the transaction written just before the first death
packet. The client processed that packet after the answer, so the count can only be too high, never too low. A respawn without a
death the server saw, or before the client answered that transaction (a respawn forced by a plugin, or a death screen
left from before), is not judged. One judgement per death. Each failure adds 2 (threshold 2.5), so the second early
respawn is confirmed. O(1) per packet.

Grim, Vulcan and Karhu have no check for this as far as I know. It is specific to the 1.8 death screen.

Because the dead player stops ticking at `deathTime == 20`, a legit respawn shows exactly 20 however long the player
waits. Counting from the `S06` (builds up to 479) and then from `S19`/`S06` (build 480 until this fix) therefore failed every legit respawn on a
slow server with 20 minus the gap, 17 to 19 at 10 TPS. Replay `0008_alfa-20261129-102602` (mc-test) shows it: 2
flying packets with the death screen open before the `S06` was written, then 18 more and nothing after.

## 1.9+ clients (from 2026-12-22)

Every release up to 1.21.11 enables the buttons after the same 20 screen ticks. Two things differ: the combat event
`S42` ENTITY_DIED for the own player opens the screen as well (the platform reports it as a death packet for these
clients), and flying packets do not count the ticks (ViaVersion stops passing them on for a dead player, and an idle
client sends none). So they are judged by time:

- The screen was open for at most `arrival of the C16 - writing of the death packet - fastest recent round trip`.
- 20 ticks take at least 19 x 50 ms less the length of the frame that opened the screen, since a client that stalled
  catches up with at most ten ticks at once. That frame began after the client's last answer in an earlier frame.
- Less than that (minus `margin` ticks and 25 ms) fails; the weights are the same.

A calm connection has a limit of about 880 ms, one that just stalled at least 425 ms. ViaVersion's
`use-1_15-instant-respawn` (read from this server's `config.yml`) makes 1.15+ clients respawn at once: not judged then.
Numbers: `docs/CLIENT-1.9.md`. Flags only (`CheckService.VIA_FLAG_ONLY`).

## Results

- Unit test (`AutoRespawnChecksTest`): a respawn after exactly 20 ticks passes. Respawns after 0, 1 and 19 ticks fail.
  Respawns without a seen death, or before the death was processed, are not judged. A first death packet (`S1C`/`S19`) 2 ticks
  before the `S06` (10 TPS) still counts 20.
- Live: the owner (legit, mc-test at ~10 TPS, ping 22 ms) failed with 17-19 on every respawn before the `S1C` fix.
  Replays `0007`/`0008` lie in `/mnt/project-files/traces/autorespawn/`; they have no `S1C` record (older build), so
  they stay out of the corpus.
- Corpus: earlier builds did not record `C16 PERFORM_RESPAWN`, so no trace has a respawn yet. From this build, traces
  record it. Needed traces: a legit one with 5 deaths and respawning as fast as possible, and one with an AutoRespawn
  module.

## Known false positives

- ViaVersion on a proxy with `use-1_15-instant-respawn: true`: the server cannot read that option, so 1.15+ clients fail
  at every death.
- A death in a chunk the client has not loaded: the player does not tick there (`isBlockLoaded`), so it sends fewer
  flying packets while the screen timer still runs. This is very rare (death far outside the loaded area). Raise
  `margin` if it shows up.
- A client mod that changes the death screen (not vanilla 1.8.9) would fail. Not yet confirmed on Forge, Lunar or
  Badlion; a legit trace from each is wanted.
