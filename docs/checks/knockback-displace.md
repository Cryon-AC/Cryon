# KnockbackDisplace: KnockbackDisplaceC, KnockbackDisplaceD

A HitFlick (Knockback Displace) module turns the look away for just the hit, so that the target flies to the side. C fails
turned angles that no mouse makes. D weighs how the flicks are made, over many of them. A and B, which failed the pattern
itself, are gone: honest players flick by hand for the same push ([removed.md](removed.md)).

Code: `core/.../check/knockbackdisplace/`: `KnockbackDisplaceChecks` (the hits and ticks), `LookTrail` (the last looks),
`MouseSteps` (the mouse step), `AddedAngle` (C), `FlickShape` (D). Judged on the network thread.

## The pattern

`EntityHuman.attack` pushes the target along the attacker's yaw for every knockback level (sprinting counts as one):
`-sin(yaw) * level * 0.5, 0.1, cos(yaw) * level * 0.5`, with the yaw of the last flying packet before the `C02`. A module
sends a yaw turned by 30-360 degrees in the packets before the hit, holds it for up to 5 ticks and sends the real yaw in
the hit's tick.

A hand does the same with clients that pick with the yaw of the current frame: 1.11 and later, and 1.8.9 with a mouse
delay fix (most PvP clients). The player looks away, snaps back and clicks within one tick. So yaws that go away and
come back prove nothing, and neither do the angle, the hold and how often it happens.

## KnockbackDisplaceC: an angle no mouse makes

Every frame the client adds whole mouse steps to its float yaw: `0.15 * (float) (counts * f1)`, `f1 = f^3 * 8`,
`f = sensitivity * 0.6 + 0.2`. A module that adds its angle to the real yaw jumps by something else.

The step comes from calm pitch turns (no attack in the 10 ticks before; `MouseStep`, as KillAuraD), refined by least
squares over at least 16 of them. A hit fails when:

| Condition | Why |
|---|---|
| The yaw turned at least `margin` (15) degrees away, was held up to 10 ticks and came back in the hit's tick, all but 3/4 of the turn | the pattern |
| Up to 1.10: the ray along the turned yaw misses the target | the client aims along it, so it cannot have hit. From 1.11 the attack's tick must be proven one tick instead |
| The jump away or back is off whole steps by more than the float rounding, the step's error and, on 1.13-1.20.4, half an ulp for each cursor event | no mouse made it |
| The last 8 ticks with small turns before the flick were whole steps | a cinematic camera, a zoom, an aim assist and a sensitivity just changed are off the learnt step there too |
| The look did not rest for 20 ticks since then | the sensitivity may have been changed in the options |

Threshold 2.5, decay 0.05; alerts on, mitigates. Tolerances that reach a quarter of a step (a very large yaw, a poor
estimate) are not judged.

A module that rounds its angle to whole steps passes C.

## KnockbackDisplaceD: flicks made as no hand makes them

### What a hand and a module do

Measured on every recording we have (554, 917,000 ticks; 3,010 turns of 30+ degrees in one tick by
players without the module) and on the module's four:

| | Module | Hand |
|---|---|---|
| Both turns are one jump: the ticks beside them carry on at most a fifth of it | 91-97 % | 1 % of the ordinary turns, 40 % for a player who flicks on purpose |
| The turn back changes the pitch by nothing (at most 0.005 of it) | 60-82 % | 0-10 % for most, 59 % for one with a mouse that straightens lines |
| The hit comes in the tick the look is back | all | most, some a tick or two late |

A tick is 50 ms and a flick's stroke 60-100 ms, so a hand's jump shows its start or its end in the ticks beside it more
often than not.

### Rule

Every flick for a hit (30+ degrees, back within 6 ticks to at most half of the smaller jump, a hit in the tick of the turn
back or the two after it) adds to `Evidence`: the logarithm of how much likelier a module makes such a flick than a hand.

| Of a flick | Module | Hand |
|---|---|---|
| One jump each way | 0.93 | 0.6 |
| Hit in the tick of the turn back | 0.98 | 0.9 |
| Turn back level (0.005) | 0.75 | the share of level turns among the player's other turns of 20+ degrees, from 0.2 to 0.75 |
| Turn back with a slope up to 0.06 / steeper | 0.2 / 0.05 | 0.65 / 0.35 of the rest |

The hand's shares are more than any hand reached, not what most do. The player's own turns count for the last two, so a
mouse that straightens lines speaks for nobody. Two sums run: the shape alone, and the shape with the level turns. A
report takes evidence of a million to one, the next ones ten to one more; two confirm (threshold 3, weight 2).

Not judged:

- frame rates under 20 fps: any flick is one step there. Two packets within 25 ms with the same look are taken for one
  frame's, and D waits 40 ticks after them;
- flicks with a skipped tick in them (1.9+), a rotation from the server, or a pitch of 89 degrees and more.

Alerts and `violations.log` only: no setback, no dropped hits, no ban. Requires more testing.

### Measured

| Trace | Hits | C failed / confirmed | D failed / confirmed |
|---|---:|---:|---:|
| hitflick-cheat-01 | 39 | 28 / 27 | 7 / 6 |
| hitflick-cheat-02 | 38 | 31 / 30 | 13 / 12 |
| hitflick-cheat-03 | 65 | 18 / 17 | 8 / 7 |
| hitflick-cheat-04 | 43 | 26 / 25 | 9 / 8 |
| the 546 other recordings | 57,000 | 0 | 0 |

`HitFlickSimulation` plays whole fights frame by frame (`FlickShapeTest`). The hand's flick is two minimum-jerk strokes of
80 degrees with a pause between. 200 flicks in a row for each of 14 hands, evidence of the 13.8 a report takes:

| Hand | Most evidence |
|---|---:|
| 45 ms strokes | 1.4 |
| 40 ms strokes with no pause (12 turns a second) | 5.0 |
| 45 ms strokes, always the same, never late | 4.9 |
| a mouse that straightens lines | 1.4 |
| 14 and 18 fps / 20 and 23 fps / 35 fps | 0 / 4.5 / 3.0 |
| 60 ms of jitter | 1.4 |
| 1.9 to 26.4 clients, through ViaVersion and on modern servers | 1.4 |

A module in whole mouse steps is confirmed in all 14 fights of 60 flicks, after about 30: with 80 degrees, 30 to 180
degrees, held 1, 2-3 or 4-5 ticks, or with a pitch of its own; on every release.

## 1.9+ clients and modern servers

The server pushes along the yaw of the last packet before the attack for every client. Up to 1.10 the client aims with
that yaw too (the head yaw, MC-67665), from 1.11 with the one it sends after the attack (`Protocols.picksWithHeadYaw`).
1.13-1.20.4 round on every cursor event: C allows half an ulp for each a mouse can have sent since the packet before the
previous one (8 per millisecond). Holds count the most ticks they may span (an idle 1.9-1.21.1 tick sends nothing), and
ViaVersion's idle packet is no tick.

`KnockbackDisplaceChecksTest` with ten releases from 1.8.9 to 1.21.1 and four modern servers, each with its own mouse
arithmetic, 1-40 counts per event, six sensitivities and stalled frames: a hand's flick 0 failures of C, 90-98 % of the
added angles fail (sensitivity 35 % and up, yaw within a turn). A real Paper: `LiveModernDuelTest` in
[LIVE-TEST.md](../LIVE-TEST.md).
