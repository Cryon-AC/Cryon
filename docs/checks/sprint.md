# Sprint (SprintA, SprintB, SprintC)

| Check | Catches | How |
|---|---|---|
| SprintA | OmniSprint (sprinting sideways/backwards), sprinting with 6 or less food | The physics engine (PredictionA) and hunger confirmed through transactions |
| SprintB | Sprint that continues after a wall bump, and sprint start with Blindness | The physics engine proves the wall bump; Blindness confirmed through transactions |
| SprintC | Sprint while sneaking (sprint speed with the sneak's 0.3 input) | The physics engine proves no input at walk speed explains the tick |

## Rule (1.8.9 `EntityPlayerSP.onLivingUpdate`)
Before the movement in every tick the client stops the sprint if `moveForward < 0.8` (no forward key, or sneaking/using
an item), if it collided horizontally, or if the food is 6 or less (and the client is not allowed to fly). The stop (`C0B STOP`) is sent
in the same tick before the flying packet. A tick the client reported as "sprinting" therefore had the forward key down
and over 6 food.

**OmniSprint:** PredictionA tried sprint speed with all keys, so sprinting sideways/backwards passed. Now: in a strict
tick (state known, tolerance 1E-5) that sprints and does not sneak, and where the chosen input does not have the forward
key, the same tick is run again with only forward keys (forward, forward+left, forward+right) and all other inputs
(jump, item, sprint hit, velocity, Fast Math). If none ends within the tolerance, SprintA fails. Ticks where the
server's S20 may have changed the sprint modifier (`speedEither`) are not judged.

**Hunger:** the server's `S06` is bound to the transaction written after it. When the client has answered it, it has
the food (the client lowers the food itself on exhaustion, but never raises it, so it has at most the server's number).
Sprinting in a tick with confirmed food ≤ 6 fails, but only when no `S06` with more food (eating) is on the way. On
respawn/join the new player starts with 20, so nothing is judged before its own `S06` is processed. The client's own
`allowFlying` (`S39` flag 4, processed or maybe processed) lifts the limit as in `EntityPlayerSP.onLivingUpdate`; since
2026-12-19 the server's `setAllowFlight` alone no longer exempts (double-jump hubs). Exempt: creative, riding, dead.

A failure adds 1, a passed sprint tick subtracts 0.02; confirmed at the 3rd. Alerts only (ban-vl 0, no mitigation).

## SprintB (2026-11-22)
Same method (`EntityPlayerSP.onLivingUpdate`), two more rules:

**Wall:** the stop test uses `isCollidedHorizontally` from the last tick and comes after the start rules, so a tick
right after a movement a wall clipped is never "sprinting". Cheats with Sprint/"keep sprint on collide" and many
OmniSprint modules keep going. The physics engine stores how much of the wanted horizontal movement the wall took
(`PlayerPhysics.clipH`). A tick only counts as a wall bump when it was strict (tolerance 1E-5), landed exactly, no other
input ended in the same place (`spread` 0), nothing was uncertain, and **no input that did not hit a wall ends within
the tolerance** (pushing into a wall and walking along it can end in the same place). Clips under 1E-6 are not judged.
The next tick fails if it is reported sprinting and is also exact. An `S1C` echo cannot fool the rule: the echo sets
sprint before the next stop test, which then stops again.

**Blindness:** the start rules require no Blindness. `S1D`/`S1E` for effect 15 are bound to the transaction after them;
a `START` (false→true) while Blindness is confirmed and no change is on the way fails. A sprint that ran before the
blindness may continue. After a `STOP` the server's own metadata (`S1C`) can send the old sprint state back and set the
client's flag without the start rules, so a `START` is only judged once the client has answered a transaction written
after the stop. Respawn/join resets (a new player without effects), also when `S1D`/`S06` come before the first tick.

Same buffer as SprintA (failure +1, passed sprint tick -0.02, confirmed at 3), alerts, ban-vl 0.

**Model fixes found along the way** (the simulator's legit client now stops sprinting at walls, which gave new paths):
- An exact tick the engine missed now gets the cobweb flag from the client's real position (`PlayerPhysics.webAt`), not
  from the predicted one (could give a wrong jump height right by a cobweb).
- A sneaking tick on the ground the engine missed may have been held at an edge the corrected movement does not hit:
  the movement behind it is unknown, so the state is counted as edge-held (not strict, slack 0.15).
- None of them change a single number on the 255 traces.

## SprintC (2026-12-20, red team)
`MovementInputFromOptions.updatePlayerMoveState` scales a sneaking player's input by 0.3, so `moveForward` is at most
0.3 and `EntityPlayerSP.onLivingUpdate` stops the sprint before the move (`moveForward < 0.8`) and cannot start it; the
`C0B STOP_SPRINTING` goes out before the tick's flying packet, ahead of the `START_SNEAKING`. 1.7.10 has the same order.
So no 1.8.9 tick is reported sprinting and sneaking at once.

**The hole.** PredictionA tries the reported sprint, and SprintA skips sneaking ticks, so a client that kept reporting
the sprint while sneaking moved at sprint speed (x1.3 on the sneak's input, and sprint-jumps) and kept the sprint for
the server (sprint knockback on hits) with no movement check flagging it. Red team `sneak-sprint`: the sprint kept on
every sneaking tick passed every movement family (`MOVEMENT_FULL_SCOPE`) on all seeds; only NoSlowA saw it when an item
was in use at the same time.

**Rule.** In a strict tick (tolerance 1E-5) reported sprinting and sneaking, outside flight and without `speedEither`,
the same tick is run again at walk speed with every other input (keys, jump, item, sprint hit, velocity, sine tables,
attribute and effect alternatives, Depth Strider, on-ground, either air-sprint state of the tick before). If none ends
within the tolerance, SprintC fails. A tick where the move does not depend on the sprint (standing still, a wall) is
never judged, so a stale server-side sprint flag (respawn, world change) cannot fail it. The result belongs to the tick
it was found in: `MovementPredictor` clears it first in every tick, so the ticks that relearn the state (unknown ticks
such as a game-mode change or a pending teleport, flying packets without a position, the new start after them) judge
nothing, and a tick with two dug blocks tried only all-or-nothing is no proof (as WTapC).

Same buffer as SprintA (a failure adds 1, a tick the search judged and explained subtracts 0.02, confirmed at 3). Alerts
only (ban-vl 0, no mitigation).

Measured: simulator (`MovementSimulationTest.sprintWhileSneakingIsSprintC`) 112-181 flags per 5-minute walk with the
sprint kept while sneaking, 0 PredictionA; legit walks (16 seeds, `legitFailsNothing`) 0. The closest walk-speed move
ends 0.006-0.009 blocks away per tick (900x the tolerance). Red team `sneak-sprint`: see `docs/REDTEAM.md`.
`SprintCTest` (client = `PlayerPhysics`, S20 echo after every sprint change): the sprint kept while sneaking fails
(straight, and sideways with jumps), the vanilla stop in the sneak's own tick, sneaking without a sprint and a respawn
while sprinting pass with 0 SprintC and 0 PredictionA, and a failure followed by a game-mode change, ticks without a
position and a new start counts once (`relearningAfterAFailureDoesNotRepeatIt`; the result was read again on the
relearning tick before #69's review). A client that flips the reported sprint every sneaking tick is caught by
PredictionA and SprintC (`MovementSimulationTest.sprintToggledWhileSneakingIsCaught`).

## Measured
- SprintB, simulator: a client sprinting into walls is caught in 256 of 396 sprint ticks right after a wall bump (the
  rest are ticks where the wall bump was not proven). The legit client (stops at walls): 0 of 73,145 strict ticks over
  40 seeds. `SprintBlindTest`: start with Blindness fails, effect/removal on the way 0, sprint from before 0, start
  right after stop (echo) 0, respawn 0.
- SprintB on all 255 traces (55 legit, 77 cheat): 0 failures. None of them has a wall sprint cheat.
- Simulator (`MovementPredictorTest`): OmniSprint 3,182 of 3,239 strict sideways/backwards sprint ticks caught
  (PredictionA caught 0). The legit client: 0 of 73,093 strict ticks over 40 seeds.
- `SprintHungerTest`: sprint above 6 food 0, sprint after processed hunger fails, unprocessed hunger and food on the way
  0, respawn 0.
- All traces (corpus + 145 project traces, incl. 27 legit and all KeepSprint/WTap/velocity traces): 0 failures. None
  of them has OmniSprint, and only traces from 2026-11-19 have `S06`.

## SprintA on 1.21.2+ (from 2026-12-22): the forward key itself

A 1.21.2+ client sends its keys (`PLAYER_INPUT`, read in front of ViaVersion: `ViaInputTap`, `docs/CLIENT-1.9.md`), so
OmniSprint needs no movement engine (`check/sprint/SprintChecks`, Via on this server only). Decompiled 1.21.11
`LocalPlayer.aiStep`: after the tick's keys, a sprinting player that is not swimming stops without the forward impulse
(`shouldStopRunSprinting`: forward and not backward) or when it cannot sprint (food 6 or less without flight,
`isSprintingPossible`; a swimming one stops on food too, `shouldStopSwimSprinting`). The stop goes out in the same
tick before its movement packet (`sendIsSprintingIfNeeded`), after the keys (`LocalPlayer.tick`). So:

- A tick that ends sprinting (the last `C0B`) without the forward impulse in its keys fails, unless water may explain
  it: the box it moved through (prev and new position, 0.35 to each side, 1.85 high) must be clear and settled on the
  server (`MotionView.clear`, judged on the main thread by `WallService`, as NoSlowA). Swimming keeps the sprint
  without the key.
- With food certainly 6 or less (an `S06` the client answered a transaction after; it never changes its food itself)
  and no possible flight, any sprinting tick fails, in water too.
- Weight 1 per tick; a sprinting tick with the forward key passes (`decay` 0.02). Riding, a possible flight, teleports,
  respawns (food back to 20), a world that still loads (the new player has the old one's sprint and does not tick) and a
  sprint state never sent since the last reset are not judged. Flag only.

Measured (`SprintChecksTest`, a client running 1.21.11's rules): 30 rounds of walking, strafing, W+S and diagonal
sprinting: 0 failures in over 400 judged sprinting ticks; OmniSprint (left+sprint) every tick; water never judged; hunger fails only once the
`S06` was processed, not with flight allowed, and a respawn restores the food. Needs a real 1.21.x trace with keys.

## Known false positives
None known. Possible: blocks the physics engine does not know yet (then the tick is uncertain and not judged), and a
server plugin that sets the food without `S06`. Requires more testing and an OmniSprint/Sprint trace (Vape Sprint "Omni",
Raven Sprint "All directions", hunger bypass). SprintB: a server that removes Blindness without `S1E` (e.g. a plugin
sending packets itself), and a clip at the rounding limit (not judged under 1E-6). Needs a trace with a Sprint module
that keeps sprint against walls (e.g. Vape Sprint with "Keep sprint", Raven "Ignore collisions").

## 1.9+ clients (2026-12-22)

SprintA/B/C judge 1.9+ on the release's own prediction with its own rules (flag only; `docs/CLIENT-1.9.md`): 1.9-1.13.2
stop the sprint as 1.8.9; 1.14+ keep a running sprint while sneaking or using an item and only refuse to start it, so
SprintC judges there only a start crouched (the pose of the tick before, no idle tick between), and 1.21.4 stops it for
the pose or an item again; from 1.18 a wall within 8 degrees of the keys (`isHorizontalCollisionMinor`) keeps the
sprint, so SprintB proves a wall only if no input that ends there left a minor one, and never after idle ticks the
client may have run. Simulated clients of 13 releases (`ModernMovementChecksTest`): 0 legit failures; OmniSprint, wall
sprint and sneak sprint flagged on every release.
