# JumpA and JumpB: the jump key of 1.21.2+ clients

| Check | Fails | Targets |
|---|---|---|
| JumpA | a ground jump under 10 ticks after the last one with the jump key down all the way between | NoJumpDelay |
| JumpB | a ground jump in a tick whose keys do not have the jump key | modules that make the jump themselves: jump reset, bunny hop, criticals |

Every other client is held to the delay by PredictionA (NoJumpDelay in `input-rules.md`): its jump key is not sent, so
only a run of early jumps no hand makes fails there. Until 2026-12-23 that was JumpA too.

A 1.21.2+ client sends its keys (`PLAYER_INPUT`, on change, after the tick's movement and before its movement packet;
`LocalPlayer.tick`). ViaVersion drops the packet for a 1.8 server, so Cryon reads it in front of ViaVersion
(`ViaInputTap`, `KeyInput.inputKeys`, `docs/CLIENT-1.9.md`). Then NoJumpDelay is exact and needs no prediction
(`check/jump/JumpChecks`, Via on this server only):

- 1.21.11 `LivingEntity.aiStep`: the delay counts down first; a ground jump needs the key (`jumping =
  input.keyPresses.jump()`, auto-jump presses it there too) and a delay of 0, and sets 10; a tick without the key (or
  flying, or immobile: dead, asleep) clears it. So a ground jump under 10 ticks after the last one, with the key down
  in every tick between, never happens in vanilla.
- A jump counts only where the client stood on the ground at the end of the tick before, is in the air now and rose by
  exactly the jump power (`(double) (0.42F + 0.1F * level)`, `jumpFromGround`; the jump boost level the client may
  have, the one before until it answered a transaction after the change). A ceiling cutting the jump tick, a higher
  motion (knockback, a bounce), honey or water only hide a jump, and a hidden jump only makes the next look later.
- Ticks: one flying packet per tick (ViaVersion 5.13+'s tick end, `PlayerContext.tickEndReported`); a use rotation
  that was a still tick's only flying packet counts as a tick of its own, each of them
  (`UseTicks.stillUseRotations`: never too few ticks). A key released in such a tick is seen
  (`KeyInput.inputKeysThroughout`, the keys held in every input state of the span).
- Teleports, respawns, riding, a possible flight (`S39`) and creative/spectator (both may fly) start over.
- Each early jump fails (weight 1, `margin` adds early jumps in a row that still pass); a counted jump that waited
  passes.

Measured (`JumpChecksTest`, a client running 1.21.11's rule): held key under a ceiling 0.7 above the head (lands after
5 ticks) 0 failures in 600 ticks, NoJumpDelay there 99 early jumps and flagged (6 ticks after the last); open-field
jumps never early; releasing the key a tick (also in a use-rotation tick) allows the early jump; consecutive
use-rotation ticks while waiting count; a cut rise and a teleport are never judged. Needs a real 1.21.x trace with
keys.

## JumpB: a jump without the jump key (2026-12-28)

`LivingEntity.aiStep` jumps only where `jumping` is set, and the player's `jumping` is `input.keyPresses.jump()` of the same
tick, the keys `LocalPlayer` sends right after it (decompiled 1.21.3, 1.21.4, 1.21.5, 1.21.8, 1.21.11, 26.4; auto-jump
presses the key in `input` too). A module that calls `jumpFromGround` leaves the key up, and the client itself says so.

- A jump as JumpA counts it: from the ground, a rise of exactly the jump power to 1e-9. A knockback of 0.42 is another
  number, as a short (0.42) and as `LpVec3` (0.42001), and no block is that high.
- Not judged: before the first key packet of a session and after each respawn (one packet has every key; a session that
  began with a reload does not know a key held since before it), while the client may look through another entity (it
  keeps the `jumping` it had), and wherever JumpA starts over.
- Exact, so a failure weighs 2 and the second is confirmed; a jump by the key takes 0.05 off. Alerts only.

Measured: 0 in 38,856 jumps of simulated 1.21.2 to 26.4 clients between walls, slabs, ladders, ceilings, knockbacks and
explosions, 0 in the packet fuzzer, 0 for legit 1.21.4 bots on a real 1.8.8 server with ViaVersion (PvP, parkour, deaths).
A jump reset module that calls the jump on one knockback in ten is confirmed in 29 of 30 fights of five minutes; on the
real server a bot with it was confirmed at its second jump. Requires more testing with a real 1.21.x client.

**On a modern server (2026-12-30)** both judge a 1.21.2+ client. A server from 1.21.2 on gets its keys itself; on an older
one `ViaInputTap` reads them. A plugin that changes `jump_strength` gives another rise: such a jump is not counted.
`LiveModernPacketsTest`: a client that holds the key 0 flags, one that jumps without it is confirmed.

A module that presses the key is VelocityE's and I's ([velocity.md](velocity.md)).
