# Punishment: cancel hits, setback, suspects and auto-ban

Only **confirmed** violations (buffer ≥ threshold) are punished. The code is in `Punisher.punish` (network thread,
O(1), no allocation before a ban), `Setbacks.guard` (setback on the main thread) and `Punishments` (settings per
check).

## Per check or rule (`checks.<check>` or `checks.<check>.rules.<rule>`)

Counted per rule; how a check's value and a rule's own combine: [CONFIG.md](../CONFIG.md#checks). `{check}` in the ban
command is the check (`Reach`), the ban reason names the rule (`Reach (A) 10 VL`).

| Key | Default | Effect |
|---|---|---|
| `mitigate` | per rule | Combat checks: the player's hits are dropped for `mitigation.cancel-hits-ms`. Movement checks: setback. |
| `setback-vl` | `1` | Setback checks: set back from this confirmed violation of the check (this session) on. |
| `ban-vl` | `20` | Simple mode: confirmed violations (or all flags with `punishment.simple.count-flags`) of the check before a ban. 0 = never. |
| `ban-weight` | `25`/`15`/`0` | Advanced mode: points per confirmed violation. 25 for exact checks (Reach, HitboxA, KillAuraA, PingSpoof, BadPacketsA, FastPlaceB, TimerA), 0 for log-only/no ban (KnockbackDisplace, FastPlaceA, Scaffold), otherwise 15. |

Setback: TimerA, PredictionA, PhaseA-D, BlinkB/D/E/F. No mitigation: FastBreakA (the break has
happened). All others (Reach, Hitbox, KillAura, Wall, Backtrack, FakeLag, TimerB, Velocity, AutoClicker, Criticals,
KeepSprint, KnockbackDelay/Displace, PingSpoof, BadPackets): cancel hits.

**Only alert and log until real traces have proven them** (from 2026-12-23): rules that judge a pattern, a rate or timing
and still say "Requires more testing" in `STATUS.md`: KillAuraD, KillAuraG, KillAuraI, KillAuraM, InventoryWalkA,
CriticalsC, CriticalsD, BadPacketsB, BacktrackH, BlinkG, BlinkH, PingSpoofC, AutoClickerC and AutoClickerG. By default they cancel no hits,
set nobody back and count towards no ban. Rules that prove something a client cannot do (PredictionA, Reach, Phase,
packet order) still act. `mitigate: true` lets one act (InventoryWalkA, BlinkH: setback, the others: cancelled hits). An older
config.yml that still holds the old defaults for them is updated once at start. A rule that proves itself gets
`.mitigates()` back in its `CheckType` entry (`CheckTest.unprovenStatisticalRulesOnlyFlag`).

## Global

| Key | Default | |
|---|---|---|
| `mitigation.cancel-hits` | `true` | Turn hit cancelling on/off for all checks. |
| `mitigation.cancel-hits-ms` | `2000` | How long hits are dropped after the latest confirmed combat check. |
| `mitigation.cps-cap` | `false` | CPS limit: a hit that is click number `cps-cap-limit`+1 or more within the last second of client time (20 client ticks, so lag and packet bursts never raise the count) is dropped, and the player gets "Your hits do not count above N CPS - click below N CPS" in chat (at most every 3 s). Not a check: no flag. 1.8 clients only. Hits legit players who click faster than the limit (legit corpus max 18.6 clicks/s over 5 s) - that is the point. |
| `mitigation.cps-cap-limit` | `17` | The limit (5-40). Menu: Settings → CPS limit (click on/off, right-click +1, shift-click -1). |
| `mitigation.setback` | `true` | Turn setback on/off for all checks. |
| `mitigation.setback-loop.max-unanswered` / `.window-seconds` | `3` / `5` | Setback loop limit (see Setback). |
| `mitigation.setback-resync-blocks` | `true` | Resend the blocks around a setback target. |
| `mitigation.setback-keep-rotation` | `true` | Setbacks keep the client's look (relative yaw/pitch 0). |
| `punishment.auto-ban` | `false` | Auto-ban on/off. |
| `punishment.mode` | `simple` | `simple` or `advanced` (see below). |
| `punishment.simple.count-flags` | `false` | `true`: every flag (every alert) counts towards `ban-vl`, not only confirmed ones. |
| `punishment.advanced.ban-score` | `100` | Ban at this score. |
| `punishment.advanced.half-life-minutes` | `10` | The score halves this often. |
| `punishment.advanced.flag-factor` | `0.0` | Share of `ban-weight` an unconfirmed flag gives. |
| `punishment.advanced.combo-bonus` | `0.25` | Extra per other check family in the score (at most 3). |
| `punishment.memory-minutes` | `30` | Counters and score are kept across rejoins until the player has been without flags this long. |
| `punishment.ban-minutes` | `15` | An auto-ban lasts this many minutes (Bukkit's ban list with expiry). 0 = permanent via `ban-command`. Used when `escalation` is empty. |
| `punishment.escalation` | `[]` | Minutes for the 1st, 2nd, 3rd ... auto-ban of the same player; the last value applies to all later ones, 0 = permanent. Earlier bans are counted from the history (otherwise this uptime). E.g. `[60, 1440, 10080, 0]`. |
| `punishment.ban-command` | `ban {player} [Cryon] Unfair advantage ({check})` | Permanent ban. `{player}`, `{check}`, `{vl}` (count or score), `{detail}` (latest evidence, e.g. `ray 3.412 > 3.0`), `{reason}` (e.g. `score 104: Reach (A) 60, Aim (P) 44`). |

## Suspects: weaker hits, harder knockback (`mitigation.suspects`, off by default)

Experimental. A milder answer than cancelled hits: a suspect's hits on players do 20 % less damage (arrows too), and
players' hits push it 15 % further sideways. Code: `SuspectWindow` (core, who is a suspect), `SuspectRules` (settings),
`SuspectHits` (the two events, main thread).

- **Who:** a player confirmed by two independent checks in the last 3 minutes (`checks`, `seconds`), also by checks that
  only alert. It ends by itself when fewer are left in the window, and with the session. The cheat rating is not used.
- **Honest players:** one check that is wrong never makes a suspect, however often it confirms. Checks one mistake can fail
  together count as one: Reach/Hitbox/Misplace (the target's position), Timer/Backtrack/Blink/PingSpoof/KnockbackDelay and
  every lag-sensitive rule (the connection), Movement/Phase/Velocity/InventoryWalk (the movement engine). Client and
  Crasher count for nothing. Paused while Cryon may be wrong about a client after a packet it failed to read. If two
  checks are wrong all the same, the player can still fight and win.
- **Knockback and the checks:** the push is changed in `PlayerVelocityEvent`, before the server writes the `S12`. The client
  and Cryon get the same packet, so PredictionA and Velocity judge the knockback the client really got. The vertical part is
  left alone: no longer falls, and the rules that know a hit by its rise see what they always saw. Only the knockback of
  a player's hit, never another plugin's push.
- 1.8.8 fires a hit's `PlayerVelocityEvent` with the motion from before the hit, so scaling the event's own vector would
  replace the knockback with next to nothing. `SuspectHits` scales the player's motion at that moment, or the event's when
  another plugin set it.
- `/cryon info` shows staff whether a player is a suspect now and what it cost; the player is told nothing.
- Live test (`-Dlive.scenario=suspects`, [LIVE-TEST.md](../LIVE-TEST.md)): a KillAura becomes a suspect and then fights by
  hand for 40 s with the push at its top, 100 %: every push arrived doubled (0.80 and 1.80 blocks a tick against 0.40
  and 0.90), and no check flagged either player. Requires more testing.

## Auto-ban: simple and advanced (`BanTracker`, core)

- **Simple:** a check that reaches its `ban-vl` bans. E.g. ReachA `ban-vl: 10` = ban at the 10th confirmed Reach (or
  the 10th Reach flag with `count-flags: true`).
- **Advanced:** one score per player. Confirmed violation: `+ban-weight`; unconfirmed flag: `+ban-weight * flag-factor`.
  The score halves every `half-life-minutes`, so scattered flags never become a ban, while an outburst does. A flag
  from a family other than those already in the score (≥ 1 point) counts `1 + combo-bonus` per other family (at most
  3): cheating rarely hits only one family. Reach, Hitbox and Misplace count as one family here: they fail together when
  the target's position is wrong ([rating.md](rating.md)). Default: 4 confirmed Reach within seconds = ban; 7 statistical ones (e.g.
  Velocity) = ban, but only 5 if they come from three families.
- Both: counters/score are kept per UUID across rejoins (`memory-minutes`) and reset after a ban. Only while auto-ban is
  on. O(1) per flag in simple, O(number of checks) in advanced, no allocation before a ban; trackers for players without
  flags in `memory-minutes` are removed when someone logs out.
- A server packet Cryon failed to read (an error of its own, logged as `Reading the server's ... failed`): the checks may
  be wrong about that client until the server repeats itself, so violations count towards no ban for 60 s, at most
  3 minutes a session. Alerts, cancelled hits and setbacks go on, and `violations.log` says so on each flag. A client's
  packet that fails never does this, so a cheat cannot ask for it (`MissedPackets`, from 2026-12-24).
- Escalation: on a ban, the player's earlier bans are looked up in the history (off the main thread), and the length is
  picked from `escalation`. `cryon.bypass` is checked first.
- The ban message shows the mode's reason (`Reach (A) 10 VL` or `score 104: Reach (A) 60, Aim (P) 44`), number
  (`2. auto-ban`) and latest evidence. `/ac info <player>` shows score/counters and escalation.

`cryon.bypass` (default nobody): never banned or set back; hits are still cancelled.

## Ban waves

`punishment.ban-wave.enabled` (default off). An auto-ban verdict is not carried out at once, but queued; everyone in the
queue is banned together at the next wave. The cheater cannot see which check or which moment caught them, and collects
more evidence until then. Mitigation (cancelled hits, setback) runs as normal while waiting.

- Schedule: next wave = previous + `interval-minutes` (60) + random 0..`random-minutes` (30). A ban queued less than
  `min-queue-minutes` (10) before the wave waits for the next one.
- One entry per player: a new verdict while the player is queued only updates the reason (not the queue time).
- Escalation (number of earlier bans) and `cryon.bypass` are read at the wave itself.
- The queue and the time of the next wave are stored in `plugins/Cryon/banwave.txt` (written on the log thread,
  temp file + rename) and survive a restart. If ban waves are turned off, the queue is kept and still runs at the next
  wave. At most 1000 queued; beyond that, bans happen at once.
- `/ac banwave` (queue and next wave), `run` (everyone now), `cancel <player>`, `add <player> [reason]` (manual, runs at
  the next wave), `clear`, `on|off`. Menu: Settings → Ban waves (click on/off, shift-click run now).

## Setback

- Safe position: every server tick when the player stands on the ground (the client's onGround), is not flying, not
  riding, and no movement check has failed (confirmed or not) for 1 s. PredictionA and GroundSpoofA judge a client
  tick three ticks late, so the place first waits as a candidate (`SafePlace`) and becomes safe once they have judged
  past its tick; a failure until then drops it. So ground claimed in the air never becomes safe (GroundSpoofA fails it
  and counts here, though its own mitigation is the fall damage). Also safe, at once: where the
  server itself puts the player, on join, respawn and a teleport with a cause (plugin, command
  naming a player, ender pearl, portal, spectate; `SetbackRules.placesSafely`). Not a teleport with cause
  `UNKNOWN`: the server's own corrections ("moved wrongly" returns the player to where the server had accepted it,
  which a cheat may have reached), a redirected `PlayerMoveEvent`, the vanilla `/tp` with coordinates and our own
  setbacks. Until 2026-12-21 the 1 s test overflowed for a player who had never failed (`now - Long.MIN_VALUE`), so
  the position was set only after a first failure and a second without one, and a cheat failing from its first tick
  had none: the checks below never set it back ("no safe position" in `/ac info`). `SetbackRules.failedWithin`,
  `SetbackRulesTest.neverFailedIsNotFailedLately`.
- Setback: teleport to the safe position (S08 with absolute coordinates resets the client's motion). Only in the same
  world; without a safe position nothing happens.
- The client keeps its own look (`mitigation.setback-keep-rotation`, from 2026-12-22, #276): every setback (safe
  position, PredictionA, Blink) goes through `player.teleport`, whose `S08` carries the server's last known yaw/pitch
  as absolute values, the look of half a round trip ago; the view snapped back by whatever the player turned since
  (a camera jerk on every setback in a fight). `SetbackRotation` marks the setback's exact target on the main thread
  and `OutboundBridge` sends that one `S08` with relative yaw/pitch 0 (the client adds 0 and wraps yaw to +-360: the
  same direction); the server takes the rotation from the answer, and `TeleportQueue` does not judge a relative
  rotation. Every other teleport keeps its rotation. 1.7 clients keep the absolute one (ViaRewind's handling of the
  relative flags not verified). `LiveLagTest` fails a cheat bot whose setbacks never kept its look.
- Fall distance (#334): the 1.8.8 server counts a fall from the client's moves only, and `CraftPlayer.teleport` keeps
  the distance. The way down by setbacks counted nothing (a hovering client brought down by PredictionA landed without
  damage), and Blink's setback cleared it in mid-air. Every setback now leaves what a vanilla player would have there:
  PredictionA's target adds the drop of the tick it ends (up: takes back the way fallen too far), Blink's the distance
  at the stall's start, the safe position the whole fall down to it for a player already falling
  (`SetbackRules.fallAt*`). Limits: a target run on along a knockback adds only its last tick, and a player launched up
  from the safe position and set back before it has fallen a block takes nothing.
  Real server (`LiveServerTest`, CheatHover, 14 blocks down by setbacks alone): 0 damage before, now at least 8 half
  hearts, asserted for every time it lands (a setback may keep it on the platform instead).
- TimerA and InventoryWalkA (when it may set back) judge the time or the window, not the position: confirmed in a real fall,
  they do not lift the player to a safe position above it (the ledge it was knocked off); "would lift out of a fall" in
  `/ac info`. On the ground, or asked by a check that judges the position, the setback goes out as before.
- 1.9+ clients (ViaVersion) are set back, lose hits and have extra ticks dropped by the same rules as 1.8.9 ones (from
  2026-12-26, `docs/CLIENT-1.9.md`, "What a flag does"). `mitigation.newer-clients: false` only flags them.
- A check that judges the position does not lift a player out of a real fall either (from 2026-12-22): the removed FlyA
  was confirmed in the second tick of a hover, PredictionA judges three ticks late, so a cheat that fell 11 blocks and
  hovered right above the ground was put back on the platform unhurt (15-16 times in 20 s on the real server). Now it
  goes on falling until PredictionA's target takes over, which goes on down (0 times, 11 half hearts; `LiveServerTest`,
  CheatLateHover). Where PredictionA does not judge, the 10th ask in the fall (`SetbackRules.FALL_ASKS`) goes to the safe
  position with the fall distance kept, so the damage comes there.
- One reused `Location` per tick; a setback allocates one.
- `checks.<check>.setback-vl` (default `1`): a setback check sets back from its n-th confirmed violation this session on;
  1 = every confirmed one (as before). PredictionA with `mitigation.setback-first-fail` sets back on every failure
  while its own `setback-vl` is 1; a higher value replaces first-fail for PredictionA. Blink (A-F, with
  `mitigation.blink-setback`) sends back to the stall's start on every failure while its `setback-vl` is 1, and from
  the n-th confirmed violation with a higher value (`Punishments.setsBack`/`blinkSetsBack`, `SetbackRulesTest`).
- Another plugin's `PlayerTeleportEvent` listener: a cancelled setback is not counted and records nothing (no safe
  position, no loop-limit entry); PredictionA lets its target go after 2 s without an answer. A redirected one records
  where the server put the player (the Blink setback's new safe position), not the target (`SetbackTeleport`,
  `SetbackTeleportTest`). The block resync before it stays: it wrote the world's own state of settled or desynced
  blocks (ghosts are skipped), which is right for the client whether or not the teleport followed.
- `/ac info <player>` shows the setbacks sent and where the requested ones went (loop limit, no safe position yet,
  PredictionA's target in flight, PredictionA's target stale, cancelled by a plugin, exempt: dead, riding or bypass).
- PredictionA's target never follows one of our other setbacks (to the safe position, or Blink's) that the client has
  not processed yet (`SetbackFlight`, from the teleport until the client answered or passed that very `S08`). The
  target comes from the first failure since the last answer, so until then it is from ticks the client sent before
  it got the other setback: sent after it, the client would land on the other setback (often the ground) and then be
  put back where it cheated, still on the ground as far as 1.8.9 knows (`onGround` survives an `S08`), so it could
  jump from there. Seen live under 300 ms (`LiveLagTest`, the glide bot 1.1 blocks above a legit jump's peak). The
  target lets go with that setback's answer; a failure after it holds a new one.
  PredictionA judges its ticks 3 late, so for up to 4 ticks after that answer the old target was still held and no longer
  covered: another check's failure (FlyA on the last gliding tick) sent it, and the client, standing on the ground by
  then, jumped from it (#340: y 6.420 against 5.249, 1 of 24 glide bots in a minute, 0 of 72 since). A target from a tick before the
  last teleport the client processed now counts as stale too (`PredictionChecks.setbackStale`).
- Nor does it come from a tick the client sent while a teleport was on its way to it (`PredictionChecks.setbackBeyond`,
  #486): the server takes no move until the client stands at that teleport, so the target would be a place the player
  never reached there. It mattered on lines whose answer takes over 2 s, where PredictionA lets its first target go: the
  next failure, on the far side of a wall, became a target there. Such a setback goes to the safe position. Live
  (`LagPhaseSlow1-3`, a 3 s line): 5 of 16 Phase bots stood past their wall before, 0 of 17 since.
  From 2026-12-23 also where the server's player could not get to the target (`ServerBlocks.between`: a block the server
  holds is in the way on the straight line and on both ways round it): the teleport that keeps it out may not be written
  yet when the client's next moves come. Simulated (`SlowLineWallTest`: the 1.8.8 server's own check, a 3 s line, the
  main thread stopped for up to 5 s now and then): 32 of 200 minutes ended past the wall before, 0 of 200 since.
- Loop limit (`mitigation.setback-loop`, `SetbackGovernor`): at most `max-unanswered` (3) setbacks the client has not
  processed within `window-seconds` (5); then none until it processes a teleport (any, also a server one), logged at
  most once a minute. Processed = answered, or passed: the client answered the transaction after it without the
  answer's shape (`TeleportQueue` counts it unanswered), so a client that skips the answer cannot stop the setbacks.
  A lag storm never turns into a teleport per tick, and holding back is safe: the 1.8.8 server ignores the client's
  moves until it answers its last teleport (`PlayerConnection.checkMovement`).
- Block resync (`mitigation.setback-resync-blocks`, on): right before each setback's `S08` the 3x3x3 blocks around the
  target's feet (floor, feet and the layer above) are sent again from the world (one `S22` per chunk column the 3x3
  touches: 1 to 4 packets, 27 blocks at most; the client applies each record as an `S23`), so the client holds
  them when it handles the teleport and a block it had out of sync without the server knowing (a ghost block it stood
  on) cannot cause the next failure. Each cell is announced to `BlockSync.resent` first: where the client already
  holds the world's state, the write changes nothing and the block stays settled, so PredictionA still judges the
  ticks after the setback (a plain block change would leave the 27 blocks unknown for 3 s, and an unknown block makes
  a tick unjudged and its motion relearned: the setback would hand the cheat free ticks). A block changed in the last
  3 s settles 3 s after that change, however many setbacks send the same state again in between (until 2026-12-22 each
  one started its 3 s over, so beside a block placed just before the first setback PredictionA judged nothing as long as
  the setbacks went on: the live test's hover bot, on a platform built 3 s before). Skipped: unloaded chunks,
  ghosts (a block another plugin showed this player, such as a combat-tag wall, is never overwritten) and moving
  pistons (block 36 is only valid with the piston's tile entity).

## Known false positives and testing

- Corpus (`CorpusTest`): 0 failed (and so 0 confirmed) violations on all legit traces (ping 0-340 ms, jitter, Clumsy
  loss) for all checks except TimerA/B, WallA and WallC, which are not replayed on legit traces. SpeedB and FlyB need
  blocks and are only tested with the simulator: start with `mitigate` off on them if live shows failures.
- Auto-ban is off by default. Test players with cheats must have `cryon.bypass` or have auto-ban turned off.
- Advanced mode with `flag-factor > 0` also counts unconfirmed flags; the corpus has 0 legit flags on all checks that
  are replayed (Timer, WallA/C, SpeedB and FlyB are not replayed on legit).
- Requires more testing.
