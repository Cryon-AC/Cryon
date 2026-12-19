# Sprint (SprintA, SprintB)

| Check | Catches | How |
|---|---|---|
| SprintA | OmniSprint (sprinting sideways/backwards), sprinting with 6 or less food | The physics engine (PredictionA) and hunger confirmed through transactions |
| SprintB | Sprint that continues after a wall bump, and sprint start with Blindness | The physics engine proves the wall bump; Blindness confirmed through transactions |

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

## Known false positives
None known. Possible: blocks the physics engine does not know yet (then the tick is uncertain and not judged), and a
server plugin that sets the food without `S06`. Needs a live test and an OmniSprint/Sprint trace (Vape Sprint "Omni",
Raven Sprint "All directions", hunger bypass). SprintB: a server that removes Blindness without `S1E` (e.g. a plugin
sending packets itself), and a clip at the rounding limit (not judged under 1E-6). Needs a trace with a Sprint module
that keeps sprint against walls (e.g. Vape Sprint with "Keep sprint", Raven "Ignore collisions").
