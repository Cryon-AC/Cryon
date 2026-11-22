# AutoRespawnA

Code: `core/.../check/autorespawn/AutoRespawnChecks` (`PlayerContext.HealthListener`, `TickListener`,
`StatusListener`). New check: alerts and `violations.log` only, nothing is punished (ban-vl 0).

| Check | Fails | Targets |
|---|---|---|
| AutoRespawnA | a respawn (`C16 PERFORM_RESPAWN`) after fewer than 20 flying packets since the death `S06` (minus `margin`) | AutoRespawn modules (LiquidBounce, Wurst, Rise, Sigma and others respawn in the first tick); a clean sign of a cheat client |

## Model

The 1.8.9 client can respawn in one way only: `GuiGameOver`'s respawn button, which calls `respawnPlayer()` and
sends `C16 PERFORM_RESPAWN`.

- `Minecraft.runTick` opens `GuiGameOver` in the first tick after the `S06` that set the health to 0 (no screen open
  and health <= 0). If another screen is open (chat, inventory), it opens later, never earlier.
- `GuiGameOver.initGui` disables every button. `updateScreen` counts the ticks and enables the buttons when the
  count reaches 20. A disabled button ignores clicks.
- `runTick` handles the screen (input first, then `updateScreen`) before the world tick that sends the flying packet.
  So the tick that opens the screen sends flying packet 1, the tick that enables the buttons sends flying packet 20,
  and the earliest click comes in the next tick, after 20 flying packets.
- The dead player keeps ticking and sending flying packets until `onDeathUpdate` removes it at `deathTime == 20`. That
  is the same tick, so a legit respawn always comes after exactly 20 or more flying packets.

The server counts flying packets from the client's answer to the transaction written just before the death `S06`. The
client processed the `S06` after that answer, so the count can only be too high, never too low. A respawn without a
death the server saw, or before the client answered that transaction (a respawn forced by a plugin, or a death screen
left from before), is not judged. One judgement per death. Each failure adds 2 (threshold 2.5), so the second early
respawn is confirmed. O(1) per packet.

Grim, Vulcan and Karhu have no check for this as far as I know. It is specific to the 1.8 death screen.

## Results

- Unit test (`AutoRespawnChecksTest`): a respawn after exactly 20 ticks passes. Respawns after 0, 1 and 19 ticks fail.
  Respawns without a seen death, or before the death was processed, are not judged.
- Corpus: earlier builds did not record `C16 PERFORM_RESPAWN`, so no trace has a respawn yet. From this build, traces
  record it. Needed traces: a legit one with 5 deaths and respawning as fast as possible, and one with an AutoRespawn
  module.

## Known false positives

- A death in a chunk the client has not loaded: the player does not tick there (`isBlockLoaded`), so it sends fewer
  flying packets while the screen timer still runs. This is very rare (death far outside the loaded area). Raise
  `margin` if it shows up.
- A client mod that changes the death screen (not vanilla 1.8.9) would fail. Not yet confirmed on Forge, Lunar or
  Badlion; a legit trace from each is wanted.
