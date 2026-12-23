# JumpA: the jump key of 1.21.2+ clients

| Check | Fails | Targets |
|---|---|---|
| JumpA | a ground jump under 10 ticks after the last one with the jump key down all the way between | NoJumpDelay |

Every other client is held to the delay by PredictionA (NoJumpDelay in `input-rules.md`): its jump key is not sent, so
only a run of early jumps no hand makes fails there. Until 2026-12-23 that was JumpA too.

A 1.21.2+ client sends its keys (`PLAYER_INPUT`, on change, after the tick's movement and before its movement packet;
`LocalPlayer.tick`). ViaVersion drops the packet for a 1.8 server, so Cryon reads it in front of ViaVersion
(`ViaInputTap`, `PlayerContext.inputKeys`, `docs/CLIENT-1.9.md`). Then NoJumpDelay is exact and needs no prediction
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
  (`PlayerContext.stillUseRotations`: never too few ticks). A key released in such a tick is seen
  (`PlayerContext.inputKeysThroughout`, the keys held in every input state of the span).
- Teleports, respawns, riding, a possible flight (`S39`) and creative/spectator (both may fly) start over.
- Each early jump fails (weight 1, `margin` adds early jumps in a row that still pass); a counted jump that waited
  passes. Flag only (`CheckService.viaFlagOnly`), as every 1.9+ branch.

Measured (`JumpChecksTest`, a client running 1.21.11's rule): held key under a ceiling 0.7 above the head (lands after
5 ticks) 0 failures in 600 ticks, NoJumpDelay there 99 early jumps and flagged (6 ticks after the last); open-field
jumps never early; releasing the key a tick (also in a use-rotation tick) allows the early jump; consecutive
use-rotation ticks while waiting count; a cut rise and a teleport are never judged. Needs a real 1.21.x trace with
keys.

## Red team (`nojumpdelay`, `nojumpdelay-random`, scope: Jump)

- Fixed delay: caught at 7 ticks saved and more (the cap at 0-3: every jump right at landing under a 2-block ceiling).
  The hole is a delay of 4 (6 ticks saved): the jump then waits a tick on the ground, which is what a hand that
  re-presses a tick late does (`legit-jumpspam-ceiling-01`: 19 of 76 jumps 4-5 ticks after the last).
- Random delay drawn from 0-9 per jump: not caught. At most a few jumps in a row come at landing before one waits, the
  same pattern as a fast hand. Open by design: the advantage is what a hand mashing space gets too.
