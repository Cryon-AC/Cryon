# PredictionA: the client's own input rules

Code: `core/.../movement/InputRule`, `InputJudge`, `RuleJudge.brokenRule`.

PredictionA looks for any input that ends where the client says it is. An input the client's own code never makes in that
tick is no input, however well it fits. So a tick some input explains is held to the rules below, and where the best
input breaks one, every start, velocity, hit, item, jump and key combination the search knows is tried again with only
the inputs every rule of the tick allows. If none ends within the tolerance, PredictionA fails, and its detail begins with
the rule's name. Until 2026-12-23 these were checks of their own (table), each with a search and a buffer of its own.

| Name in the alert | Rule (1.8.9) | Was |
|---|---|---|
| NoSlow | An item in use scales both keys by 0.2 (`EntityPlayerSP.onLivingUpdate`) | NoSlowB |
| InventoryWalk | A screen holds every key up (`displayGuiScreen`: `unPressAllKeys`) | InventoryWalkC |
| SneakSprint | Sneaking scales the keys by 0.3, and the sprint stops before the move at `moveForward < 0.8` | SprintC |
| OmniSprint | Without the forward key the sprint stops, for the same reason | SprintA |
| KeepSprint | A hit on a player, sprinting or with a Knockback item, takes 40 % of the attacker's sideways motion before the move | new |
| NoStop | The sprint stops only for a reason: here none was left but the forward key, and that was down | WTapC |
| WallSprint | A move that hit a wall (`isCollidedHorizontally`) stops the sprint before the next one | SprintB |
| HungrySprint | The sprint stops at 6 food or less, unless the client may fly | SprintA |
| BlindSprint | No sprint starts with Blindness | SprintB |
| WrongKeys | A 1.21.2+ client moves by the keys it reports (`LocalPlayer.tick` sends `PLAYER_INPUT` right before the movement packet) | new |
| AutoSprint | A 1.21.2+ client starts a sprint only by the sprint key or a double tap of the forward key (`LocalPlayer.aiStep`) | new |
| NoJumpDelay | A held jump key jumps again 10 ticks after the last jump | JumpA |

The first six and WrongKeys are decided by where the tick ends, the others by the packets or a run of ticks. A failure
weighs 1, for the first group up to 2 by how far the closest allowed input ends from the position (2 at 0.1 blocks). NoSlow and InventoryWalk
set the player back like any other PredictionA failure; the rest only flag, since the position itself is one vanilla
reaches. JumpA and InventoryWalkC live on for 1.21.2+ clients whose keys are reported (`jump.md`,
`inventory.md`): there the keys are judged, not guessed.

## When a tick is held to a rule

Only a strict tick (the state is known, tolerance 1E-5) that landed. Blocks the engine does not know, a teleport on its
way, a position left out or a respawn make a tick unstrict, so none of them needs an exemption of its own.

- **NoSlow**: the item is surely in use (`SureUse`): a `C08` of a judged kind that no packet of either side
  may have ended, no slot switch, no window. Also at walls, on ice, in water and under knockback.
  Modern servers: a shield, a crossbow and whatever else may be refused at the click from the server's flag byte on
  (`docs/CLIENT-1.9.md`, "On a modern server").
  A meal ends with the status that finishes it (`serverUseDone`); the server's flag byte follows a tick later.
- **InventoryWalk**: a window was on the screen for the whole tick: open at the end of the last tick and of this one and
  proven by `C16` or a click since it opened, or proven in this tick and still open at its end (`runTick` opens and clicks
  screens before the move). 1.21.2+ clients report their keys instead.
- **SneakSprint**: reported sprinting and sneaking, and no change of the speed attribute under way. Two dug blocks that
  were only tried both or neither are no proof (the same for NoStop).
- **OmniSprint**: reported sprinting, not sneaking.
- **KeepSprint**: the tick has a hit on a player's entity (never a mob: those do not slow), the client sprinted in the tick
  before (the hit comes before the tick's own sprint report), has no Weakness it may just have got, and no echo of its own
  flag byte may have stopped the sprint unseen (`SprintEchoes`). 1.9+: only a hit at full charge, with no idle tick
  before it. The search always allowed 0 to all hits to slow; now at least one must have.
  **Knockback items** (from 2026-12-26): their level alone makes the hit slow (`attackTargetEntityWithCurrentItem`:
  `i > 0`), sprinting or not and at any charge, up to 1.20.6 (1.21 leaves an item's knockback to the server). The client surely hits
  with one (`HeldItem.surelyKnockback`) when it answered a transaction written after the `S2F` or `S30` that put it in the
  slot of its last `C09`, and neither side may have changed that slot since: a click, a drop, a respawn or a slot of
  another window makes it unknown until the server writes the slot again, which a sword's wear does at every hit. Not in
  creative, not a stack a use takes from the hand, nor one within 64 hits of breaking (`ItemKeys.hitsWithKnockback`). Written to
  traces as record 104 (`serverSlotKnockback`); older traces and servers newer than 1.8 name none, so only sprinting hits
  are judged there.
- **NoStop**: a `STOP_SPRINTING` with no hit, no wall in the box swept by the move before (grown by 1E-4 and the slack), no
  sneak, no item, food above 6, a sprint younger than 600 ticks and no sprint-off echo that may have been processed in
  this tick. An echo written after transaction `j` is processed between the answers to `j` and `j + 1`. Traces from before
  2026-12-19 have no echo reports, and guess them within 3 transactions of a flag packet.
- **WallSprint**: the last tick surely hit a wall: strict, landed exactly, more than 1E-6 clipped, and no input that missed
  every wall ends there too (pressing into a wall and walking along it can end in the same place).
- **HungrySprint**: the client answered a transaction written after an `S06` with 6 food or less, and no `S06` with more is on
  its way. It lowers its food itself but never raises it. A respawn starts at 20. `allowFlying` lifts it.
- **BlindSprint**: a start while Blindness is processed and no change of it is on its way. A sprint from before goes on. A
  start is only judged once the client answered a transaction written after its last stop, since the server's echo may
  hand back the old sprint.
- **WrongKeys** (from 2026-12-28): the client's keys and its tick ends are read (`ViaInputTap`, 1.21.2+ servers), so the
  last `PLAYER_INPUT` holds for this tick, and it does not ride. Only if no input with the reported forward and strafe
  keys ends there, whatever the item, jump, hit or knockback. Not while it may fly. Where the reported keys break
  OmniSprint or NoStop themselves, those fail instead: the client was honest about its keys. The search tries the
  reported keys first.
- **AutoSprint** (from 2026-12-28): a sprint start (`C0B`) in a tick whose keys are known, as the tick before's
  (`SprintKeys`), with the sprint key up and no second press of the forward key within 6 ticks of the last one (9 from
  1.21.9, the most its option allows). Up to 1.21.4 the client looks at the scaled impulse, so a sneak or an item that
  ends counts as a press. Never while the server's own sprint flag may be on its way back (as BlindSprint), nor in the
  first tick after a ride or a respawn.
- **NoJumpDelay**: the jump key is not sent, and one tick with the key up clears the delay, so an early jump proves a
  re-press and no cheat. Under a 2-block ceiling the next jump can come 3 ticks after the last: the key must go up and
  down again within 2 ticks, which a hand mashing space misses now and then (`legit-jumpspam-ceiling-01`: 57 of 76, 16 in
  a row at most). From the 17th in a row every one fails, once 41 came without one that waited on the ground (pauses do
  not count as waiting). A jump that waited on the ground, 1.5 s without such a
  jump, a teleport or an unknown tick ends the run; one jump in the open between two head-hitters does not.

## Other versions

The rules follow the release (`docs/CLIENT-1.9.md`).

- 1.7.10 has every rule as 1.8.9.
- 1.14+ sneak by the pose, which is the shift key of the tick before: they are held to SneakSprint only right after a tick
  that sent the sneak, with no idle tick between. They keep a running sprint crouched and only never start one, and
  1.21.4 stops it again.
- 1.18+ keep the sprint at a wall within 8 degrees of the keys (`isHorizontalCollisionMinor`), so a wall counts only if no
  input that ends there left a minor one.
- 1.9 dropped the 600-tick timer. 1.21.4 stops for the crouching pose and an item too, 1.21.9+ for Blindness.
- WrongKeys and AutoSprint need the keys, which only 1.21.2+ clients send, read on a 1.8.8 server with ViaVersion on it
  and on modern servers; not behind a proxy's ViaVersion.
- After idle ticks a client may have run without a packet neither walls nor stops are judged, and each of them counts as a
  tick of the jump delay.

## Measured

2026-12-23, together with what `prediction.md` round 7 lists:

- **Legit**: 0 broken rules on the corpus (`PredictionTraceTest`, 1,973 judged ticks on legit traces, 2,858 on the
  others, where 110 broke one: KeepSprint 23, NoJumpDelay 87), in the packet fuzzer's vanilla clients, and for Mojang's own movement code: `VanillaClientTest` with
  seeds 0-11 and 20000-20399 of every scenario and mix of server events, and `oracle17Test` for 1.7.10.
- **Red team** (PredictionA without the checks above): NoSlow and Sprint while eating fail in the first tick, as before.
- **Knockback items** (2026-12-26): 0 failures for Mojang's movement code hitting with swords and bows that gain and lose
  Knockback on their way (`VanillaClientTest`, 6,500 connections of 600 ticks with slot switches, drops and lag), and for
  45 honest bots on a 1.8.8 server, 10 of them with Knockback II swords. The same 10 bots keeping their speed: all confirmed.
- **WrongKeys and AutoSprint** (2026-12-28): 0 failures for 1,440 simulated clients of 1.21.2-26.4 (12 releases, 6,000 ticks
  each: every surface, items, screens, a line that loses packets, 19 fps; 5.75 million ticks held to the reported keys,
  7,767 sprints started by a double tap) and for 1,500 fuzzed connections with respawns, teleports and modern servers. A
  target strafe that reports the held keys and a sprint without the key fail on every release (`ReportedKeysTest`). No
  trace of a real client with keys and tick ends yet: requires more testing.
- **NoJumpDelay, 41 jumps without a late one** (2027-01-01, #991): a hand that taps every 150 ms lands in time with the
  ceiling and makes runs over 16 by luck. Simulated honest hands (`MovementSimulation.tapHand`), 60 sessions of 5 minutes
  each, that failed (were confirmed) by the run of 16 alone: 39 (23) at an evenness of 0.12, 19 (3) at 0.16, 8 (1) at 0.2.
  Now 0 of 540 sessions at 140-160 ms. The evenness is that of the corpus's clicking hands; no trace has a longer
  jump spam. Of the simulated modules over head-hitters, 15 of 16 are still caught.
- `nojumpdelay-ceiling-01`: 87 failures, 84 of them flags, the first after 3.4 s; 42 failures since 2027-01-01.

## Open

- A delay between jumps that waits a tick on the ground, or a random one, looks like a hand re-pressing the key
  (`nojumpdelay-random`). The jump key of 1.21.2+ settles it, for 1.8.9 nothing does.
- AutoSprint: a client mod that sets the sprint itself instead of holding the sprint key looks the same as the cheat.
- NoStop in the hit's own tick has the hit as its reason, and one in the single tick an echo may land in has the echo.
- Jump bound to the scroll wheel can re-press in every short airtime, like the cheat.
- A server that removes Blindness or sets the food without a packet would fail a legit sprint.
- Traces without recorded blocks are judged in a world inferred from where the player stood. Next to its walls most
  ticks are not strict there, so live judges more than a trace shows.
