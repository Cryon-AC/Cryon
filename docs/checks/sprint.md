# SprintA: the forward key of 1.21.2+ clients

| Check | Catches | How |
|---|---|---|
| SprintA | OmniSprint (sprinting sideways/backwards), sprinting with 6 or less food | The keys the client reports |

Every other client is held to the same rules by PredictionA, with sprinting at walls, blind and while sneaking
(OmniSprint, HungrySprint, WallSprint, BlindSprint and SneakSprint in `input-rules.md`). Until 2026-12-23 they were
SprintA, SprintB and SprintC.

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
