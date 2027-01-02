# ReachA, ReachB, ReachC, ReachD, HitboxA, HitboxB, HitboxD

Some checks named in the measurements below are gone since 2026-12-22: [removed.md](removed.md).

All three read the same `AttackResult` (`core/.../combat/AttackGeometry.java`): for every attack, the most
favourable legitimate interpretation of where the attacker's 1.8.9 client looked from, where it looked and where it
showed the target (design §4.3). A legitimate client therefore fails none of them. **A legitimate failure is a model
bug and becomes a regression trace, never a reason to raise a threshold.**

| Check | Fails an attack when | Magnitude |
|---|---|---|
| ReachA | some legitimate ray hits the target, but every one enters its box beyond the reach limit | `minRayDistance - limit` |
| ReachB | even the nearest point of the target's box (any direction) is beyond the reach limit | `minPointDistance - limit` |
| HitboxA | no legitimate ray touches the target's box at all | `requiredExpansion` (box growth needed for a hit) |
| HitboxB | some legitimate ray hits the box, but only beyond the reach limit, the box's nearest point is within it, and the player shows no reach that only longer reach explains (see below) | `reachExpansion` (box growth needed for a hit within the limit) |

Reach limit: 3.0, or 6.0 while the client may be in creative (`GameModeTracker`, transaction-bracketed).
A longer reach that a client answering within the BacktrackE window would no longer have (creative ended, a modern server
lowered the attribute) is judged as a held view's (`AttackResult.freshReachLimit`, 2026-12-28): the hit is refused, and
BacktrackE reports holds that repeat. A single stall of the line had made HitboxB and ReachA report an honest player.
Attacks are skipped (no buffer change) when the attack could not be evaluated (unknown target, target not yet on the
client, attacker state unknown, degraded tracking) or the client may be in spectator mode. A pending teleport alone no
longer skips it (2026-12-20, external review): the client answers an `S08` the moment it handles it, before any later
attack (TCP order), so an attack while the answer is still on its way was aimed from the position the client reported.
When the client holds its answers longer than its window allows (the spawn or the teleport was sent before what a
client answering within the BacktrackE window had answered), the attack is `HELD`: only BacktrackE judges it, on the
fresh view (what a client within the window shows), and hit validation refuses it when it lands only beyond that.
From 2026-12-22 (#336) that view is a second copy of the target's model, stepped with the answers such a client would
have given by each tick (`TrackedPlayer.fresh`, `docs/checks/backtrack-fakelag.md`), not a set of points around its
positions; the branches Reach and Hitbox judge are untouched.
Before, holding the spawn's transaction (`NOT_ON_CLIENT`) or the teleport's `C06` (`NO_ATTACKER_STATE`) kept every
such hit unjudged.
ReachA only judges attacks where some ray hits; a full miss is HitboxA evidence. ReachB is weaker but independent of
rotations, so it survives rotation-model mistakes.

## Reach or Hitboxes (HitboxB, 2026-10-25)

A Hitboxes cheat grows the box the client ray-traces in `getMouseOver`, against the unchanged 3.0. With a small value
(hitbox-cheat-03) the ray almost always still touches the vanilla box, just a little farther away: it enters the grown box
within 3.0 but the vanilla box at 3.02-3.10. Before HitboxB such hits were ReachA failures (34 of 40 attacks in the
hitbox-cheat-03 trace, 0 HitboxA). Per hit this is genuinely ambiguous: longer reach and a grown box explain it equally well.
Two kinds of hit are not ambiguous:

- nearest point beyond reach (ReachB fails): only longer reach explains it. A box grown around the target that is hit
  within 3.0 always has its nearest point within 3.0, and the vanilla box is inside it.
- ray misses the vanilla box (HitboxA fails): only a grown box explains it.

So an ambiguous hit (ray beyond the limit, nearest point within) goes to ReachA if the player made a nearest-point-beyond-reach
hit within the last 20 evaluated attacks (`CombatChecks.REACH_EVIDENCE_ATTACKS`), else to HitboxB with the magnitude
`reachExpansion`: the smallest uniform growth of the (already favourably grown) box for which some legitimate ray
enters it within the limit (`Intersections.requiredExpansionWithin`, bisection to 0.0001). The check the hit does not
go to leaves its buffer unchanged. Reach cheats in the corpus make nearest-point hits about as often as ambiguous ones
(reach-cheat-01: 12 and 7), so their ambiguous hits stay ReachA; a Hitboxes cheat never makes them.

Effect on the corpus: hitbox-cheat-03 ReachA 34/32 -> 0/0, HitboxB 0 -> 34/32. Reach traces lose 0-2 ReachA
failures each (the ambiguous hits before their first nearest-point hit), which become HitboxB failures without a
confirmed violation; every reach trace still confirms ReachA. killaura-cheat-06 (rays up to 3.36, every
nearest point within 3.0) moves from ReachA 22 to HitboxB 22. Legit corpus: `reachExpansion` is 0 on every attack.

A reach cheat whose every hit is ambiguous is reported as HitboxB instead of ReachA; it is still flagged. Reach plus Hitboxes together are
reported as ReachA once a nearest-point hit occurs. HitboxB has the same false-positive exposure as ReachA had for
these hits (same model, same favourable interpretation), so no new legitimate failures are possible.

## Lag compensation and exact look vectors (2026-11-18)

The target is lag-compensated by transactions, not by time: the server writes an own transaction at the start of
each tick and one right after every entity packet to the player (`OutboundBridge.schedulePostTransaction`). Each
entity update carries the last transaction written before it. When the client ends a tick having answered
transaction `A`, updates before `A` are certainly applied, updates after `A+1` certainly not, and the ones in between
may or may not be; `TrackedPlayer` keeps each possibility as a branch and runs the client's 3-step interpolation on
each, so the hit is judged against every position the attacker's client could have shown (merged branches carry a
radius). This was already in place; same idea as Grim, own implementation.

What changed: the look vector. Before, only the vanilla sine table was tried, and 0.005 blocks of slack covered other
trig (OptiFine Fast Math). Now every legit look vector is tried exactly: the vanilla table, OptiFine's Fast Math table
(also Lunar, Badlion, BetterFps' Riven table; `geometry/FastMath`) and an accurate sine rounded to float (BetterFps
java/taylors), each for every yaw/pitch candidate. The eye, the target's interpolated position and the box are the
client's own doubles, so the slack (`AttackGeometry.REACH_SLACK`) is now 1e-6 instead of 0.005. Fast Math turned out
to differ from exact trig by up to 3.2e-3 rad (the table truncates toward zero), about 0.01 blocks at reach: more
than the old slack covered, so the old model could in principle fail a Fast Math player at an edge; the new one
cannot.

Measured (all 145 project traces + corpus): legit max ray 2.9967 (before 2.9915), still 0 legit
failures on all 14 legit traces with attacks (low ping, 75-340 ms lag, packet loss, 25 min at 200 ms). Each trig
variant alone also gives 0 legit failures (max 2.9975). Cheat traces gain failures: reach-cheat-06 ReachA
27 -> 30, killaura-cheat-05 HitboxA 245 -> 255, killaura-cheat-01 HitboxA 513 -> 516, killaura-cheat-06 118 -> 121.

## Reach in blocks (2026-12-25)

`getMouseOver` compares `vec3.distanceTo(hitVec)` with 3.0: blocks from the eye to the hit point. The look vector of a
sine table is not quite unit length (vanilla 0.99992-1.00005, both Fast Math tables 0.9988-1.0008), and the ray distance
counted how many look vectors fit in between, up to 0.004 blocks off at reach. `PickLooks` now scales every look to
unit length, so ReachA, HitboxB, MisplaceB, BacktrackE and hit validation measure blocks. 1.7.10 has no such
comparison: its ray ends 3.0 look vectors from the eye, and its clients are still measured that way.

Found by a legit Lunar player's MisplaceB alert: a hit 2.9999 blocks away counted as 3.0002. The player's own reading
(Lunar's table, current yaw) now explains all of its 3,100 recorded hits; before, one more was 0.0001 beyond
(`LunarFastMathReplayTest`). The simulated clients counted look vectors too, so no simulated fight could show it; they
now measure blocks and can use any table (`PickDistanceTest`, `MisplaceChecksTest`).

`ReachEdgeTest` hits from the last double the client's own `getMouseOver` still picks from: 335,000 hits all around the
target, at the middle, edges and corners of every side, standing and sneaking, with each sine table and yaw, as 1.7.10,
1.8.9, 1.10, 1.12.2 and 1.21.11. Reach, Hitbox, Misplace, Backtrack and hit validation allow every one; before, half of a
1.8.9 client's were beyond reach by its own look. It also found that the nearest point (ReachB, MisplaceB) lacked
`REACH_SLACK`: the client rounds the distance to a float, so a hit straight at the target may be 3.00000012 blocks away.
What is left is in the player's favour: 0.000001 blocks, a little more for a look almost along the side it enters by.

## External review (2026-12-06)

- **Lunar's trig.** Lunar ships the newer Fast Math table (`geometry/ModernFastMath`: no half-step offset, no
  right-angle patch), which PredictionA already used but the look vectors did not. It differs from the other three by
  more than 1e-4 rad (`LookVectorTest`), so it is now a fourth exact variant (`PickLooks.TRIG_MODERN`, also in
  walls, scaffold and interact). Legit max ray with it alone 2.9972; all traces 0 legit failures.
- **Only real rotations.** The look set was every yaw candidate times every pitch candidate, so `(current yaw,
  previous pitch)`, which no client holds, could connect an aura's hit. Now: each yaw candidate (previous, current,
  previous tick-ending after a teleport answer) with the live pitch, plus the whole previous tick-ending rotation after
  a teleport answer. All 175 project traces + corpus: 0 legit failures, legit max ray 2.9967 -> 2.9972; cheats gain a
  few (killaura-cheat-01 HitboxA 516 -> 522, killaura-cheat-06 121 -> 125, reach-cheat-01 ReachA 17 -> 18).
- **Lost tracking resumes.** A target whose reconstruction was lost (queue overflow after 12.8 s without answers,
  32 incompatible branches, or a merged branch on both sides of the client's near-teleport test) stayed `DEGRADED`
  (hits allowed) until it stood still for 3 ticks. Now `TrackedPlayer` keeps the box of every position the client can
  show from that moment (branches with radius, every queued target since) and, after 3 ticks with one branch that
  applied every update, resumes with that box's diagonal as radius, which then shrinks with the interpolation.
  From 2027-01-01 it no longer waits for that: above a tick of ping an entity that keeps moving always has an update on
  its way, so the 3 ticks never came and the box grew with every move. The branches start over as balls holding the box
  as soon as the client has answered past what was lost (a dismount included), and the target stays `DEGRADED`, judged
  on the box of those balls, until they are smaller than 0.1. Viewers from 26.3 on, which walk a queue of steps, still
  wait for the 3 ticks. `LostTrackingTest`.
- Checked and not changed: the transaction after every entity burst means a stalled client's updates are certainly
  unapplied, not ambiguous (no branch explosion); `PlayerContext` sets `DEGRADED`; creative reach is bounded by the
  acknowledged game-mode packets; 1.8.9 sends a flying packet every tick over TCP, so the tracker cannot fall behind
  the client's ticks; BacktrackE on a floor above 80 ms judges only with a known calm jitter and a window of at least
  half the floor (see backtrack-fakelag.md).

## Review (2026-12-20)

- **Degraded targets.** A target whose reconstruction lost updates (`DEGRADED`) was allowed unjudged however far away.
  The box of every position the client can show from that moment is already kept (`TrackedPlayer.hullBox`); ReachB
  now judges the nearest point of it, grown by half the player's width and height and the 0.1 border, from both eye
  heights (sneaking unknown) with the omitted-position ball: beyond reach + ReachB's margin it fails ReachB (fail
  only, no pass) and hit validation refuses the hit. ReachA and the Hitbox checks still skip it (no exact ray).
  `DegradedTargetTest`, `CombatChecksTest` `degradedTargetBeyondReachFailsOnlyReachB`.
- **Respawn.** An `S07` cleared every tracked entity, the own state and the pending attacks when it was written, so
  attacks the client sent before processing it were never judged (hit validation let them through unknown). Now every
  entity is destroyed at the transaction before the `S07` (kept until the client certainly processed it, like an
  `S13`), pending attacks resolve as usual, and the own state (position, look, sneak, sprint) is reset only when a
  transaction written after the `S07` is answered, or the answer to an `S08` written after it arrives (from the new
  player entity). `RespawnTest`. A same-dimension respawn keeps the client's entities (`WorldClient.removeAllEntities`
  only drops dead ones); the server spawns them again right after, so the gap is the few ticks between.

## Second review: hit validation and geometry (2026-12-20)

- **Eye heights.** The arrival-time point distance (cancel at arrival), the right-click distances (ReachC) and the
  fresh-view point distance (BacktrackE) took the nearer of both eye heights even with a known sneak state; up to
  0.08 blocks for a target below the eye. They now use the sneak state's eye (both only while it may have changed),
  like the rays and ReachB already did. Simulator: ReachC 158 -> 160 on `sim-autoblock-range-6`, nothing else moved.
- **Hit points that are not numbers** (`INTERACT_AT`; no client computes one) are infinitely far for ReachC and
  infinitely outside the box for HitboxD (AutoBlockD and MisplaceA already failed them). NaN or infinite rotations never
  reach the checks: CrasherD drops those flying packets first.
- **Look vectors** are kept for the last rotations: one attack asked for the same 12-16 vectors up to four times
  (evaluation, fresh view, hit point, HitSelectA's pick probe). The look arrays are sized from the trig variant count.
- Checked and not changed: the verdict table is written and read on the connection's network thread (the hit hold
  releases right after the flying packet that resolved its attacks), and a hold carries at most 16 attacks against 64
  slots; `requiredExpansionRounded` returns its maximum (3 blocks), never infinity, so a wild miss fails HitboxA; the
  hit-point checks only run for players (mobs never reach the player box); ReachA and HitboxB are two checks with their
  own margins, and a hit either refuses fails one of them; STALLED refusing unjudgeable attacks of a client that
  stopped answering for a second is the rule's purpose.

## Third review: riding, mob cap, game-mode windows (2026-12-21)

- **Riding.** Attacks of or on a rider (`VEHICLE`) were allowed unjudged. A 1.8.8 server sends a rider no positions
  of its own: the client puts it at its vehicle's position plus the vehicle's mount offset and the rider's own
  (`EntityPlayer` -0.35; most vehicles 0.75 of their height, spiders 0.5, a horse up to 0.7 forward and 0.15 up while
  rearing). `RidingReach` judges ReachB from the box of every eye the client can have (on foot from its own position
  while the mount may not be processed, on each possible vehicle's tracked box plus seat and eye height) to the box of
  every hitbox the target can show (its own branches while it may be on foot, its vehicle's box plus seat otherwise).
  The riding tracker keeps the vehicle id and the previous state until the client certainly processed a change. A
  dismount puts the rider on its vehicle's top (`Entity.mount(null)`), so the model's box of that rider is grown over
  it until its own updates catch up (`TrackedPlayer.seatWithin`). Vehicles whose position or seat the model does not
  have stay unjudged (NaN). `RidingReachTest` (11 cases), facts from the decompiled 1.8.8 server.
- **The end of a ride (2026-12-22).** A ride also ends when the client removes the vehicle or the rider (`S13`,
  `World.removeEntity`); before, the rider counted as riding until its next vehicle or world. A target put off a
  vehicle the model does not have (a boat, a minecart, a seat of armor stands) is unjudged until the client may have
  handled its next absolute position (`S18`); from there the model is a ball around that position that shrinks with the
  interpolation (`TrackedPlayer.onPutOff`): before, hits on it in those ticks were judged at the place where it had
  mounted. Against a simulated client (`PutOffTest`: 3,000 rides, 9 releases, up to 12 packets of backlog, the target
  moving on at once) the ball always holds the shown place, and it is gone after 14 ticks in the median and 30 at most
  on 1.8. The attacker's own eye is unknown until its first tick after the ride. `RideEndTest`.
- **Game-mode windows.** Creative reach and the spectator exemption lasted until the client's answers proved the change
  processed, so a client that held its answers kept them for as long as it held. A change a client answering within
  the window (the fresh-view floor) would have processed now counts as processed (`GameModeTracker.possiblyAtPick`
  with the fresh sequence). `HeldAnswersTest`.
- **Mob cap.** Mobs spawned while 96 were already tracked were unknown targets (allowed unjudged). They are now kept as
  the box of every server position they were sent at (`MobHulls`, 1,024 per player, ~70 bytes each): a mob's client
  position only moves towards its latest position, so it stays in that box. ReachB judges hits on them like a degraded
  target, and a mob gets the full model back with its box once there is room. `MobHullsTest`. The box only grows, so
  a mob that wanders far while outside the full model is judged ever more leniently (never falsely).
- Checked and not changed: degradation needs a client that answers no transaction for many ticks (each burst is
  bracketed by two, and compatible branches merge at the cap; `LegitLagBranchesTest` runs a jittering client with
  split bursts against a running target: no loss); the fresh view's unknown window is capped at 1 s, not 2.

## Red team 2: small reach, interpolation, transaction timing, attack order (2026-12-22)

A second search for 1.8.9 bypasses after the reviews above (riders, mobs over 96 and game-mode windows
not repeated). Nothing in the hit model changed; one new red-team attack.

- **Small reach and expand** (3.05-3.1 blocks, 0.05-0.1 expand, on every hit or a share of them): the red team's
  `reach-*` and `hitbox-*` attacks are unchanged.
- **Interpolation.** The decompiled 1.8.9 client (`NetHandlerPlayClient.handleEntityTeleport`) puts a teleported
  target at `serverPos / 32` with no offset, as the model does; relative moves and the 3-step interpolation match
  `TrackedPlayer`. An interpolation the client skips or slows only shows positions the branches already hold.
- **Transaction timing.** Answers held while hitting is a ping spoof by construction: the view is legit for the round trip the answers show (PingSpoofC/D
  judge that round trip). Answers held after a respawn or a teleport (`spawnhold`, `teleporthold`): 0.
- **Attack after its tick's move** (C02 after the flying packet of its tick): resolved at the next flying packet with
  that tick's position and rotation, so it gains no reach; KillAuraA and BadPacketsK flag the order.
- **Attack ahead of held ticks ("tick bank", new red-team attacks `tickbank-20ms` and `tickbank-80ms`).** The client
  attacks on its fresh view, then holds that tick's flying packet and the next ticks' while it keeps answering
  transactions, and sends the hit with the held ticks right before its next tick. The model judges the hit on the
  view of its tick, which is right; the server only registers it a hold later, a backtrack of the hold through the
  uplink. The hold looks like an uplink stall (BacktrackE gives those credit); what tells it apart is TickBase's proof:
  answers written after the hold began arrive before the hit. Vanilla combat simulator, hold every 20 ticks, ±15 ms
  jitter, 2 seeds per cell:

  | Hold | Longest hit beyond the target shown at release | Flags (20 / 40 / 80 ms) |
  |---|---|---|
  | 2 ticks | 0.17-0.31 | TickBaseB confirmed / TickBaseB confirmed / TickBaseB flagged |
  | 3-4 ticks | 0.31-0.57 | TickBaseA confirmed (+ HitboxA from 3) |

- **The target's own updates** (red team 3, after the per-release entity view): reach and expand while the target
  turns its head every other server tick (rotation-only packets, which restart 1.8.9's interpolation:
  `reach-headturn-40ms`, `hitbox-headturn-40ms`) or teleports on a quarter of its updates (the near rule:
  `reach-teleports-40ms`, and on 1.7.10 with its 1/64 lift and no near rule: `reach-teleports-1.7-40ms`). Holes 0,
  caught from the first step (0.005-0.006 blocks) like the plain attacks.
- **The attacker's own line and frames** (red team 3): reach behind self-made jitter (15-200 ms, `reach-jitter-40ms`),
  behind own frame stalls (up to 600 ms, `reach-stalls-40ms`) and between two fast players at 150 ms
  (`reach-fasttarget-150ms`), where the most views of the target are possible at once. Holes 0, caught from 0.006-0.012
  blocks.

## Uncertainty per hit (2026-12-08)

Every hit is already judged on its own possible distance with margin 0: the target from the transaction-bracketed
branches (no ping or jitter allowance anywhere), the eye from the last sent position. Measured over all 175 project
traces (24,558 judged attacks), only two things still widen a hit:

- **Branches** (8% of attacks have more than one, 4.6% differ by more than 0.01 blocks, up to 1.5 blocks under lag
  and packet loss): an entity update written after transaction `A` may already be applied while the client has not
  answered `A+1`. Tried: never apply such an update early (the narrowest model jitter could ever justify). Cheats
  gain almost nothing (reach-cheat-03 ReachA 107 -> 109, killaura-cheat-01 HitboxA 522 -> 524), and two legit lag traces
  fail (`legit-player-lag-340ms` 4 ReachA, `legit-player-lag75-drop3` ray up to 3.248): a client really does show
  an update before the transaction after it under lag and loss (TCP delivers the burst, the transaction's segment
  comes later). So the branches stay; narrowing them by ping or jitter would flag legit players and catch nothing.
- **Omitted position** (15% of attacks): the client skips its position when it moved at most 0.03 from the last
  one it sent (`d^2 <= 9.0E-4`), so the eye is anywhere in a **ball** of radius 0.03. The box used to be grown by 0.03
  on every axis, a cube that also admits eyes up to 0.052 away at its edges and corners. Now the ray is tested
  against the box grown by the ball (`Intersections.rayEntryDistanceRounded`: the three one-axis growths, 12 edge
  cylinders and 8 corner balls; a face entry, the usual case, needs one box test). Hit validation
  (`mitigation.validate-hits`) and HitboxA/HitboxB's expansions use the same shape. The ball's centre is the client's
  `lastReportedPos`: a teleport answer does not move it (`SelfState.baseX`), so after a small setback the old centre is
  used, which the cube around the teleport target did not always contain.

Effect (all 175 traces): HitboxA +24 failures on aura traces (killaura-cheat-06 125 -> 132 and
257 -> 268, AimAssist + aura 24 -> 26, killaura-cheat-01 522 -> 525, hitbox-cheat-01 247 -> 248); 5 ReachA failures become
HitboxA (the ray now misses). Legit: no change, 0 failures, max ray unchanged on every legit trace.

### A piston near the hit (2026-12-31)

A piston's blocks push players after the client's own move: the client sends the tick's position, and its tile entities
(`TileEntityPiston.update`) then move the player 0.5 + 1/16 blocks along the piston. The next tick's clicks aim from
there, and the client shows other players pushed the same way until the server's next update has moved them back. Legit
hits read as far as 3.48 blocks (the attacker pushed) and 4.13 (the target pushed) and failed ReachA and B.

For two seconds after a piston's `S24` (`PistonEvents.row`, `Attacker.against`) every rule on the eye or the target allows
for that push, only for a player who stands in the row of the piston's blocks with nobody before it:

- the attacker: no more than its tick's own position moved plus 1/16, and at most 0.5625;
- the target: 1.375, two whole pushes and the last quarter.

Known and left: blocks that hang on slime beside the row. `PistonHitTest`: both hits failed before and pass now; the same
hits beside another row, after the piston or without the attacker's own move still fail.

## Alerts, buffer and confirmation

Every failed attack is reported: a chat alert to staff with `cryon.alerts` (orange check name) and a line in
`violations.log` (owner requirement: every reach hit shows up). Per player and check (`CheckSettings`) a buffer
decides whether it is **confirmed**: a failed attack adds `1 + min(1, magnitude / 0.25)`, a passed attack removes
`decay` (0.01), and a failed attack that leaves the buffer at or above `threshold` (2.01) is confirmed (red check name
and `!`). One attack can never be confirmed; two failed attacks within about 100 hits are. Until 2026-12-04 the
defaults were 2.5 / 0.05 (only ClaudeConfig used 2.01 / 0.01). The model is exact (0 legit failures on every trace),
so a single failure is already strong evidence: small reach (3.03-3.1) that measures beyond 3.0 only now and then is
now confirmed too. Effect on all traces: reach-cheat-02 HitboxA confirmed for the first time, reach-cheat-06 ReachA 23 ->
27 and ReachB 18 -> 22 confirmed, reach-cheat-01 first confirmed 9.0 -> 8.0 s; 0 legit confirmations (no legit failures).
Old `config.yml` values are migrated (`ConfigMigrations.RETIRED_DEFAULTS`). Only confirmed violations will count towards punishment (Phase 6).
`alerts.cooldown-ms` (default 0) can thin out chat alerts; the log always gets every one.

## Hit cancellation

`mitigation.cancel-impossible-hits` (on by default from 2026-12-16; an existing `config.yml` is switched on once) drops an attack before the server processes it when even the
nearest point of the target is beyond reach at the moment the attack arrives
(`PlayerContext.lastAttackPointExcess`). The bound needs no rotation, uses the eye of the previous tick at both eye
heights, the client's view of the target before this tick and the most lenient game mode, so no legitimate hit can
exceed it. The attack is still judged and reported by the checks. Corpus: 0 cancelled legit attacks; cancelled
cheated attacks: reach-cheat-01 12, reach-cheat-02 16, reach-cheat-03 96, reach-cheat-04 23, KillAura 250, hitbox-cheat-01 160. ReachA-only and
HitboxA-only hits (look ray too far or missing while the box is within 3.0) are not cancelled, since their verdict
needs the rotation from the next flying packet. Idea taken from Grim's `block-impossible-hits` (ideas only; Grim is
GPL, no code copied).

## Server-side hit validation (`mitigation.validate-hits`, default on, 2026-12-04)

**Active from 2026-12-26 (#247).** Before, PacketEvents counted every packet as rewritten and no attack was
held. `cancel-hits` still takes the hits after a confirmed check; this takes the ones before it, and the rare ones.

- Live (`LiveHumansTest` `pvp`, 46 legit bots, up to 300 ms, jitter, loss, low fps, 60 s): 1,956 hits passed, 0 refused
  (`HeldHits` checks it on every run). `LiveLagTest` (100-300 ms, 2 % loss): 728 passed, 0 refused.
- 39 legit traces (10,087 ticks with a hit): the flying packet comes 0.03 ms after the hit (median;
  90 % 0.65 ms, 99 % 32 ms). 98 % of the hits reached the server in the same server tick as before, the others one
  later; 6 % came later on the worst Wi-Fi. From 2027-01-02 most hits do not wait ("What it costs an honest player").
- A player whose connection hangs can lose a hit made meanwhile, when the target had long left (BacktrackE).

The server decides every hit itself. A 1.8.9 client sends a tick's attacks (`C02`) before the flying packet that
carries the tick's rotation, so the ray of an attack is known only when that flying packet arrives. `HitHoldBridge`
(PacketEvents `MONITOR`, after every other plugin) therefore holds each attack that reached the checks uncancelled,
together with every packet after it, until the flying packet that ends its client tick; then `HitValidator` has the
attack's `AttackResult` and the held packets go on to the server in their original order (a sprint stop after a hit
never overtakes it), without the attacks that do not connect. An attack that connects as the client last aimed is not
held at all ("What it costs an honest player" below).

An attack is refused when no legitimate interpretation connects (every eye, rotation, Fast Math variant and
transaction-tracked target position already tried by `AttackGeometry`): nearest point beyond reach (ReachB), every
ray entering the box only beyond reach (ReachA / HitboxB), or no ray entering it (HitboxA). Each rule uses its
check's margin and is off while the check is disabled. One failed attack is enough, no buffer, no flag. Attacks that
cannot be evaluated (status not OK, spectator) pass. A 1.9+ client is held too, on every server ("Clients that skip idle
ticks" below). A packet another plugin rewrote (`markForReEncode`) is not
copied: what is held goes on first and that packet passes unchanged. More than 64 packets without a flying packet
release the hold and drop attacks without a verdict. `/ac info <player>` shows passed and refused hits.

Corpus (refused / attacks): reach-cheat-01 19/189, reach-cheat-02 24/147, reach-cheat-03 106/239, reach-cheat-04 27/107,
killaura-cheat-01 629/708, -02 32/117, -04 94/144, -03 249/472, -05 259/425, -06 143/227, -08 4/517, -07 24/303,
hitbox-cheat-01 323/335, -03 35/40. Before (arrival-only
`cancel-impossible-hits`) the aura and hitbox-cheat-03 traces lost 0 hits. Legit: 0 refused in the corpus and on all
171 project traces. Walls are not judged here: WallA needs the main thread and a second look at the blocks.

### What it costs an honest player (2027-01-02)

The gap between a click and the end of its tick is normally 0.03 ms on the wire. But a slow tick makes it several ms, and
when the flying packet is the one a line loses, the attack waits for it to be sent again. A 1.8 server reads what came once
a tick, so a hit that waits over that moment lands a tick later, or as late as the flying packet.

So an attack does not wait if it connects as the client last aimed (`AttackQueue.ifIdle`), which most of an honest player's
do; only the others are held for the rotation of their tick. A client whose answers are late, or come late more often than
a line's, still waits: BacktrackE judges it at the end of the tick. So does a 1.21.2+ client on a modern server, which
applies a hit the moment it comes, before WallC could know how it was aimed.

| 4,970 hits of honest 1.8 players, recorded (21 traces; good lines, wifi, 3-4 % loss, 190-340 ms) | Every hit held | Now |
|---|---|---|
| wait at all | 100 % | 17 % |
| wait more than 1 ms | 11.2 % | 2.2 % |
| wait more than 50 ms (the longest: 420 ms) | 32 hits | 6 hits |
| land a server tick later than without Cryon | 2.1 % | 0.4 % |
| refused | 0 | 0 |

On a real 1.8.8 server with fighting bots on bad lines (`rough`, two runs of 150 s): 13,280 honest hits, none refused,
98.7 % without waiting. The hit itself costs the network thread about 10 microseconds, its whole tick included.

`OldHitHoldTest` plays a fight through the hold: every honest hit reaches the server in its order, over 80 % of them at
once, and none from 3.2 to 3.6 blocks does. `/ac info` counts those that did not wait.

### Modern servers (2026-12-30)

A 1.21.2+ client says when each of its ticks ends (`CLIENT_TICK_END`, or `ViaInputTap` on a server before 1.21.2), also a
tick in which it neither moved nor turned. `ClientTicks` makes the flying packet of 1.8 of that, the attacks of the tick
have their verdict, and `HitHoldBridge.tickDone` lets go of what was held before the server gets the tick's end. A client
that leaves the world to be configured again (`CONFIGURATION_ACK`) gets what is held before that.

- `HitHoldBridgeTest` (1.21.2, 1.21.11 and 26.1 clients, from the bytes up): all 5,343 honest hits of each, and every
  other packet, reach the server in their order; none of 232 hits from 3.2 to 3.6 blocks does.
- `ModernServerCombatTest`: no honest hit of any release from 1.20.1 to 26.4 is refused, on six kinds of line, with poses,
  scales and reach that change, spears and clients of another release than the server.
- `LiveModernServerTest` and `LiveModernDuelTest` on Paper 1.21.11, `LiveModernLineTest` on 1.20.6 with 1.21.11 clients:
  1,690 honest hits, on lines of up to 180 ms, with loss, uploads and hangs, all reached the server; of a reach and a
  multi-target bot none did.

### Clients that skip idle ticks (1.9 to 1.21.1, 2026-12-30)

They send nothing in a tick in which they neither move nor turn, so the end of such a tick is never told. But they answer a
transaction between two ticks (`Minecraft.runTick`: the server's packets first, then the ticks), and one comes every
tick. So an attack that still waits when an answer comes was made in an idle tick, aimed as the client last said
(`PlayerContext.idleTickOver`), and has its verdict then, up to 50 ms after the click.

An honest hit does not wait for that: one that connects as the client last aimed goes on at once, as a 1.8 client's does, so
does one on something no rule judges (a crystal, a boat), and only a miss is held. If its tick turned the client, the
flying packet right behind it lets it go. Keep-alives never wait (the network thread answers them while the game hangs).

- `HitHoldBridgeTest` (1.20, 1.20.5, 1.21; from the bytes up): all of some 5,000 honest hits of each reach the server in
  their order, about 2 % of them held for a moment; none of 232 hits from 3.2 to 3.6 blocks does. With idle ticks between
  the hits half of such hits do, because the target may be ticks further than the client's last packet tells.
- 88 recorded legit runs of 1.12.2, 1.16.5 and 1.20.1 clients (up to 300 ms, with loss): 1 of 4,427 hits refused, the
  same one as without this (a lost packet held its answers).

## The aim reading a player's hits narrow to (was HitboxC, removed 2026-12-22; MisplaceB judges on it)

HitboxA/B judge each hit on the union of every legitimate interpretation: both yaw sources (previous tick, vanilla
head yaw; current tick, mouse-delay fix) times four trig tables (vanilla, OptiFine Fast Math, precise, Lunar). A real
client aims with one of them, always the same. A Hitboxes cheat with a small value, or a reach cheat, lands some hits
that only another interpretation explains; A/B let them through. `AttackResult.reachInterpretations` holds, per hit,
the interpretations (bits `yawSource * 4 + trig`) whose ray enters a legitimate box within reach. The rotation of a
teleport-answer tick (T6) stands for every yaw source.

| Edge hit | Rule |
|---|---|
| ruled-out interpretation | the hit's bits share none with the intersection of the bits of every hit in this and the previous block of 64 hits within reach |
| forgiven growth | `requiredExpansion` (miss) or `reachExpansion` (ambiguous long ray, HitboxB's) above HitboxC's `margin` and at most HitboxA's/HitboxB's margin |

Each edge hit adds 1, any other hit removes `decay`: default threshold 2.01 / decay 0.01, so 3 edge hits within ~100
hits confirm. With HitboxA/B at margin 0 (default) only the first kind occurs; the second covers servers that raise
those margins. The block lets a client that changes its interpretation mid-session (Fast Math toggled) settle within
two blocks. 1.9+ clients are judged from 2026-12-22 with their release's interpretations: the yaw source and the trig
implementation up to 1.10, the trig implementation alone from 1.11 (it picks with the current yaw).

Measured (2026-12-08, over the corpus and all 175 traces in the project folder):

- Legit: 0 edge hits on every trace (34 legit corpus traces, incl. 200-340 ms ping, Clumsy lag 75/150, drop 3-4,
  bad Wi-Fi). On every legit trace one interpretation explains every hit within reach.
- Cheat traces (HitboxC failed / confirmed): killaura-cheat-05 65/62, reach-cheat-06 23/21,
  killaura-cheat-01 6/4, killaura-cheat-02 3/1, reach-cheat-03 2/0, -01 1/0, -02 1/0, hitbox-cheat-02 1/0.
  hitbox-cheat-01 and -03: 0 (their outside hits need growth beyond every interpretation, which HitboxA/B already flag).

Known false positives: none on the traces. A client that switches interpretation mid-session can raise edge hits until the
following block ends (not seen in any trace). New check: alerts only (`ban-vl 0`, `mitigate` false).

## Mobs (2026-12-11)

Until now a hit on anything but a player was `UNKNOWN_TARGET` and never judged: Reach, Hitboxes and KillAura with
"mobs" on (zombies, golems, villagers, animals) went through. Mobs spawned with `S0F` are now tracked like players
(`PlayerContext.mobs()`, a separate `EntityTracker`, the same branch model) and ReachA/B, HitboxA/B and hit validation
judge hits on them with the mob's own 1.8.9 box. Every other check still sees such a hit as `UNKNOWN_TARGET`
(`AttackListener.acceptsMobs`), so nothing else changes.

Why the player model fits: the 1.8.9 client moves a mob only by the server's updates, 3 interpolation increments like
a player (`EntityLivingBase.setPositionAndRotation2` / `onLivingUpdate`); `moveEntityWithHeading` runs physics only
when `isServerWorld()`, which is false on the client. Spawn sets the position directly (`handleSpawnMob`). The
collision border is 0.1 for every entity.

Boxes (`MobSizes`, held to Mojang's own 1.8.8 and 1.7.10 mobs by `MobSizeOracleTest`, `docs/PHYSICS-ORACLE.md`): the
largest a type can have on a 1.8.9 client, and babies' own (below). The skeleton uses the wither skeleton's 0.72 x 2.535, and 0.42 to every side until its
first update (`MobSizes.spawnHalfWidth`): the client grows it from the corner of a skeleton's box, so a wither skeleton
that has not moved since it spawned reaches 0.06 further to one side (found by the oracle 2026-12-28; before, hits on
that edge were refused). Tracked: creeper, skeleton, spider, zombie, pig zombie,
enderman, cave spider, silverfish, blaze, witch, endermite, pig, sheep, cow, chicken, wolf, mooshroom, snow golem,
ocelot, iron golem, horse, rabbit, villager. Not tracked: giant, ender
dragon (parts), and mobs with client-side movement (ghast, bat, squid, guardian, wither). Armor stands are objects
(`S0E`). At most 96 mobs per player get the full model (`EntityUpdates.MAX_MOBS`); beyond that new ones are kept
as the box of their server positions (ReachB only, up to 1,024; see the third review above).
**Slimes and magma cubes (2026-12-28).** Their size comes from the metadata (`serverSlimeSize`, trace
record 107): 0.51 a step wide and high. A new size keeps the box's lowest corner until the next update, so until then
the box is the largest the client can show (`EntitySize.onMobSize`); a slime that splits is removed and the small ones
spawn with their own size. Hops are the server's moves, as for every mob: a 1.8 client does not move a slime itself.
`MobSizeOracleTest` compares every pair of sizes 1-10 with Mojang's own slimes. 1.9+ clients (since 2026-12-28)
have the same size up to 1.13, 0.5202 a step from 1.14 and 0.52 from 1.20.5, and from 1.15 the box is around the
slime at once (`MobSizes.slimeReach`). A 1.7 client's are 0.6 a step, and it moves a slime that gets its size: the box
keeps its lowest corner, at the spawn that of a random size 1, 2 or 4, and the next tick puts the position in the middle
of it, until an update's steps take that away (`OwnMotion.onShift`). Traces from before have no size.

**Babies (2026-12-28).** Before, a baby was judged on its grown box, so a calf could be hit 0.225 beside it. Its age comes
from the metadata (`serverMobBaby`, trace record 109; `MobMetadata`). Half the grown box for pig, sheep, cow, chicken,
wolf, mooshroom, ocelot, rabbit and villager; zombies and pig zombies too on 1.9+, but a 1.8 or 1.7 client gives baby
zombies the grown box. From 26.1 zombies and villagers have 0.49 x 0.99 (0.98 from 26.2), chickens 0.3 x 0.4 and rabbits
0.24 x 0.4. When a baby grows up:
- 1.8: the client changes the size each tick and keeps the box's lowest corner until the next update. A cow that grew up
  standing still reached 0.225 further to one side than its box here, and hits there were refused; fixed with this.
- 1.7: the same corner, but the cow is moved to the middle of the box (`OwnMotion.onShift`), as a slime.
- 1.9+: at once with the metadata; the corner is kept up to 1.16.5, and from 1.17 the box is around the animal.

While a change may or may not have arrived, the box is the largest of both. Foals keep the grown horse's box: theirs
differs by age and release. A 1.7 client's rabbit is shown as a chicken and keeps that box. No box became larger than a
client's own: `docs/PHYSICS-ORACLE.md`, "Mob boxes".

A 1.7 client also moves every mob by its own motion between the updates (its spawn packet's, `S12`, falling), which 1.8
does only on the server. `OwnMotion` keeps where that may put it, as an offset and a radius on every candidate, from the
mobs' `S12`s (recorded for 1.7 viewers since 2026-12-28) and the `onGround` of their moves. A mob that stands gets 0.05
at most, one knocked away comes no nearer the attacker. Measured in `docs/PHYSICS-ORACLE.md`. With 96 mobs tracked, a
1.7 client's hits on any more are not judged. Not modelled: a mob that falls off an edge or steps up it on the client
only, or climbs or swims there.

1.7 and 1.9+ clients track the other mobs with their own release's boxes (`MobSizes`; 1.9+ since 2026-12-22, #376): 4,608
two-minute fights with a zombie on 1.12.2 and 1.21.11, 10-60 fps and four lines, no Reach, Hitbox or Misplace flag.

**End crystals (2026-12-22, 1.9+ clients only).** The end crystal (`S0E` type 51) is 2 x 2 in every release and never
moves, so a 1.9+ client's hits on it are judged like a mob's: ReachA/B, HitboxA/B and hit validation. One that a plugin moves is forgotten (the client shows it at the new place at once, not
in steps). For 1.8.9 clients crystals stay unknown targets, as before. On a 1.8 server they stand in the End only;
`serverSpawnObject` (trace record 84) is also what a modern server will feed.

Not judged for mobs: HitboxC (aim interpretations, players only) and the arrival-time cancel. BacktrackE judges
mobs since 2026-12-20 (external review: the fresh view is the same branch model, with the mob's box; red team
Backtrack on a zombie 500+ ms -> 294 ms, simulator 400 ms on a zombie: most hits refused, legit 0), and so do
BacktrackA-D/F/G (their timing does not depend on the target); the tick-end hit validation does refuse impossible hits on mobs. Alerts name the mob
("... on a Zombie"). Traces record mob spawns from now on (record 62); older traces have none, so the corpus is
unchanged.

**Measured** (simulator, `VanillaCombatSimulation` with a mob target): legit reach 3.0 on a zombie at 40 ms (1182 hits),
a spider at 150 ms with jitter 80 (1226) and an iron golem at 300 ms (1412): 0 failures. Reach 3.4 (only hits beyond
3.05): zombie ReachA 150 of 151, spider 105 of 122 (+ HitboxB 9).

## ReachC: right clicks beyond reach (2026-12-11)

Aura AutoBlock "interact" modes right-click the target before blocking (AutoBlockD). The vanilla server accepts a
right click on an entity up to 6 blocks while it is in line of sight (`PlayerConnection`: squared distance below 36, 9 without sight), so an aura with a long
block range (OpenMyau `AutoBlockRange` 6.0) sends them far beyond the hit range, and AutoBlockD passes them when the
aura ray-traces its own hit point and sends both packets in order.

A 1.8.9 client right-clicks only `objectMouseOver` (`rightClickMouse`), which `getMouseOver(1.0F)` sets at the start
of the tick: an entity only when the look ray enters its box (grown by the border) within 3.0 of the eye (6.0 in
creative, `extendedReach`). `C02 INTERACT_AT` carries that hit point relative to the entity's client position
(`PlayerControllerMP.isPlayerRightClickingOnEntity`). So the eye-to-hit-point distance is the ray's entry distance,
exact and independent of the rotation.

**Rule** (judged when the packet arrives, `PickBounds.interactExcess`, the same state as the arrival-time cancel):
for every client view of the target (branch), the distance from the eye of the last sent position (both eye heights,
+0.03 if the position was omitted) to branch position + hit point, less the branch radius, `REACH_SLACK` and
1e-5 for the float hit point. The click fails when the smallest is beyond 3.0 (6.0 if the client may be in creative).
An INTERACT without INTERACT_AT directly before it has no hit point and is judged on the nearest point of the grown
box. The INTERACT that follows its INTERACT_AT is not judged again. Players and tracked mobs (`MobSizes`); skipped
unknown or untracked target, target not yet on the client, pending teleport, degraded tracking, riding, spectator.
Native 1.8 clients only.

Magnitude = blocks beyond reach, weight 1-2 like ReachA (full at 0.25), threshold 2.5, decay 0.05: the second click
beyond reach is confirmed. Alerts only, ban-vl 0.

**Measured:** unit tests (`ReachCTest`): right clicks at 2.9125 pass ten times, 3.0375 and 4.1 fail, INTERACT alone at
4.1 fails, creative 5.1 passes, a spider's near face 2.8 passes, a zombie at 4.1 fails. Simulator
(`VanillaCombatSimulation`, right click on 40 % of ticks with the vanilla hit point): legit at 40 ms, 300 ms and on a
spider at 150 ms with jitter 80: 0 failures; AutoBlock range 6.0: ReachC 158, closet range 3.3 at 120 ms: ReachC 71.
Real traces: 134 right-click packets in 7 traces, all on mobs recorded before mob spawns were traced, so none could be
judged.

## HitboxD: block-hit point outside the vanilla box (2026-12-19)

A right click's `C02 INTERACT_AT` hit point is where the client's ray met the box it ray-traced, relative to the
target's client position. On a vanilla client it lies on the player box grown by the 0.1 border (the exit face when
the eye is inside the box; inside it only for a dead or sleeping target), whatever the lag, because both are
client-side. Outside it by more than
1e-5 (float rounding): the client ray-traced a bigger box. Exact, rotation-free and lag-free; judged on block-hits
only (players, 1.8.9 clients). Simulator: 0 legit failures on 17,872 hit points; +0.01: 18 of 18 fights confirmed.
Method, numbers and the MisplaceA residual that uses the same hit point: `misplace.md`. Alerts only.

## ReachD: block-hit point on a box moved closer (2026-12-20)

Some Reach modules (by their hit points) do not lengthen the ray: they move the target's box towards the
player and keep its position. The block-hit point (relative to that position) then lies outside the vanilla box on the
attacker's side, on the look ray, which until now failed HitboxD and AutoBlockD (rule 2: "off the box"): one reach
cheat, three families. `HitPointGeometry.movedBox` asks whether a move of the box towards the attacker puts the
point on it: horizontally from the target towards the attacker, or back along the ray through the hit point, each line
off by up to 0.1 rad plus the view's own uncertainty per block moved (two linear bounds per axis, no allocation). A
grown box also puts points above, below or behind the box, where no such move reaches.

What tells a grown box from a moved one is the distance outside the box (`CombatAttribution.outsidePoint`): a grown
box puts every hit point exactly its growth outside, on whichever face the ray enters (float precision, 1e-5); a moved
box puts it the move times the cosine to that face, which changes as the players move. Two successive outside points
as far outside on different faces, three on one face, or one point no move explains: HitboxD. Two that differ by more
than 0.001: ReachD. Until then the first outside points fail both quietly (buffered, not reported); four without
evidence count as moved. Same settings as HitboxD (threshold 2.01, decay 0.01, margin 0). Alerts only (no ban, no
mitigation).

## One cheat, one family (2026-12-20)

Longer reach, a grown box (Hitboxes) and a target shown closer (Misplace) make the same attacks fail: a ray or a
nearest point beyond 3.0, an edge hit. Before, one cheat raised alerts in all three families (reach-cheat-06:
ReachA 28, ReachB 24, HitboxB 4, HitboxC 23, MisplaceB 33 confirmed). Now `CombatAttribution` names one owner per
player and the other families buffer their failures quietly (`SubCheck.failQuietly`) while the owner catches the cheat
(a reported confirmed failure within the last 200 attacks and hit points):

- A block-hit's hit point says it exactly: on the vanilla box and a look ray (longer ray, or a clean click: no hitbox,
  no misplace) is Reach; outside the box is Hitbox (grown) or Reach (moved, ReachD); off every ray is Misplace. It
  owns the next 100 attacks and hit points.
- Without one, attacks decide as before: Reach while a nearest-point-beyond-reach hit is recent (20 attacks), or while
  Reach is catching, at least 15 % of the player's long hits (about the last 16) were reach-only and no ray missed the
  box; Hitbox otherwise. A reach cheat's reach-only hits come in bursts at the edge of its range (reach-cheat-01: more than
  its ambiguous ones); a grown box makes them only on its corners. Misplace has no attack-only evidence.
- A failure of another family than the owner, while the owner does not catch yet, is held (at most 20 attacks or
  5 s, 32 reports) and then reported only if the owner still catches nothing: no detection is lost, a quiet check
  confirms at once when it has to report on its own. Hitbox and Misplace reports of an attack no evidence names yet
  are held the same way, so a reach cheat's first long rays do not alert as HitboxB.
- A ray that misses the box (HitboxA) is always reported for a longer-ray owner, which cannot explain it.

Measured (simulator, 3 fights of 2 min each per row, 40 and 150 ms; reports per check, all of them, confirmed or not):

| Cheat (40 ms) | Before (main) | Now |
|---|---|---|
| Reach 3.14, block-hits | ReachA 60, ReachB 44, ReachC 35, HitboxB 89, HitboxC 155, MisplaceB 153 | ReachA 149, ReachB 44, ReachC 35, MisplaceB 3 (unconfirmed) |
| Box moved 0.14, block-hits | ReachA 59, ReachB 44, HitboxB 75, HitboxC 270, HitboxD 838, MisplaceB 142, AutoBlockD 954 | ReachA 134, ReachB 44, ReachD 835 |
| Hitbox 0.1, block-hits | HitboxB 81, HitboxC 203, HitboxD 875, AutoBlockD 875, MisplaceB 120, ReachA 29, ReachB 22 | HitboxB 88, HitboxC 203, HitboxD 870 |
| Misplace 0.1, block-hits | MisplaceA 864, MisplaceB 118, HitboxB 84, HitboxC 513, ReachA 16, ReachB 11, ReachC 28 | MisplaceA 864, MisplaceB 115, ReachA 6, ReachC 3 |
| Reach 3.3, no block-hits | ReachA 302, ReachB 226, HitboxB 51, HitboxC 200, MisplaceB 361 | ReachA 348, ReachB 226, HitboxB 2, MisplaceB 2 |
| Reach 3.14, no block-hits | ReachA 54, ReachB 43, HitboxB 83, HitboxC 58, MisplaceB 140 | ReachA 93, ReachB 43, HitboxB 42, HitboxC 8, MisplaceB 5 |
| Hitbox 0.1, no block-hits | HitboxB 78, HitboxC 127, MisplaceB 108, ReachA 21, ReachB 14 | HitboxB 71, HitboxC 121, MisplaceB 7, ReachA 26, ReachB 14 |
| Legit, block-hits on 40 % of ticks (40 and 150 ms) | 0 | 0 |

At 150 ms the block-hit rows are the same (Reach 3.14: ReachA 107, ReachB 29, ReachC 31, MisplaceB 2 unconfirmed; box
moved 0.14: ReachA 119, ReachB 35, ReachD 797); without block-hits small values are split as before. Red team: no hole
grew; Grim benchmark: no family fell behind.

Real traces: reach-cheat-06 now reports ReachA and ReachB only (corpus asserts `-HitboxA,-HitboxB,-HitboxC,
-MisplaceB`); every cheat trace that lost a cross-family check (MisplaceB on reach and KillAura traces, HitboxB/C on
reach traces) is still confirmed by its own family; 0 legit failures. New simulator patterns `sim-reach-3.14-blockhit`,
`sim-reach-movedbox-0.14-blockhit`, `sim-hitbox-0.1-blockhit`, `sim-misplace-0.1-blockhit` assert the other families
never report (`-ID`).

Limits: without block-hits a small reach (≤ ~3.15), a small hitbox (≤ ~0.1) and a small misplace look the same on every
hit; such a cheat is still caught, but may be named after another of the three. A large hitbox (≥ ~0.3) makes
nearest-point-beyond-reach hits and is named Reach until a block-hit shows the grown box. The first hits of a fight,
before any evidence, can still alert in another family.

## The target's view per client release (2026-12-22)

The 1.8.9 model was checked against the decompiled 1.8.9 client and is exact (relative moves, teleports and their
near rule, rotation-only restarts, `p + (t - p) / n`). Other releases apply the same packets differently, so
`TrackedPlayer` now follows the viewer's own release (`UpdateRules`; facts, sources and measurements in
`docs/CLIENT-1.9.md` "Other entities" and `docs/CLIENT-1.7.md`): 1.7's teleports 1/64 higher and without the near
rule, no near rule from 1.16.2, a rotation-only packet that stops the entity (1.15-1.20.1, 1.21.5-1.21.8) or keeps it
going (1.20.2-1.21.4, 1.21.9+), 1.20.2+ rounding, 1.21.2+ far teleports put there at once, 1.21.9+ updates that
restate the target, and ViaVersion's rotation-only packet after a teleport on 1.9-1.14.4. The rotation-only packet
(`S16`) is its own event and trace record (75) for this. Simulated, with each release's own client code: 0 legitimate
hits out of reach or off the box on 20 releases (about 290,000 hits); judged with 1.8.9's rules, about 100 per 14,000
were off the box on the releases whose entity stops.

26.4+ (`SteppedInterpolationHandler` under ViaVersion) is modelled with its own float fractions and the speed-up of a
rotation-only packet, and a mob's box is its type's in the viewer's release (1.7.10, 1.9-1.21.11, 26.1+;
`MobSizes`): a 1.9+ viewer's cow is 0.1 higher, its iron golem 0.2 lower; a 1.7 viewer's zombie 0.15 lower.

26.3 queues the updates and walks the queue faster the longer it is, so its players see others up to a few ticks
further behind than any other release does. Its branches are queues (`StepRows`); before, a legitimate 26.3 player could
fail ReachA/B without any ping (simulated: 163 of 21,534 hits beyond reach, up to 3.44, now 0).

From 2026-12-23 the tick after a teleport's answer, which ViaVersion hides when a 1.21.2+ client did not move in it
(`PlayerContext.answersHideTicks`), is a tick that may have run: the target's positions with and without it, and a hit's
aim as the answer or as the next packet says. Before, the target was one tick behind for a few ticks after a pearl or a
setback. In 1,000 fuzzed connections with about 280 teleports each, the place the client showed was outside the model at
some tick in 282 of those with a 1.21.2+ client, by up to 1.6 blocks (with several hidden ticks in a row), and in one
with a 1.8 client: a tick in the air, between two setbacks to one place, whose packet looks like the second one's answer.
Now 0 in 3,000. Nothing changes without a teleport.

Also fixed: a 1.9-1.21.1 client that may have run ticks without a flying packet (`coverUnseenTicks`) made each such
branch the ball around the box of the balls, whose radius grows by up to `sqrt(3)` every time. An entity at rest under
an idling client grew without bound (over 10,000 blocks in `longIdleStretchesAndStallsFailNothing`), so its hits were
judged on a ball that held any reach. Now the ball holds the same balls and targets with the radius they need, and
covering them again keeps it. Simulated 1.12.2 reach cheat leaving out flying packets: reach 3.6 walking, every 5
ticks, 42 % → 45 % of hits beyond 3.0; sprinting 55 % → 56 %; 0 legitimate failures.

## Modern servers (from 2026-12-22)

On a modern server (`docs/design/multi-server-version.md`; behind `-Dcryon.modernServer=true`) 1.20+
clients are judged by the same model, fed by the server's own packets instead of ViaVersion's translation of 1.8 ones:

- **Positions** are as exact as the client's: relative moves in 1/4096 blocks on the base `VecDeltaCodec` keeps (an axis
  that did not move keeps its exact value), position syncs in doubles, and 1.21.2+ teleport packets, which move the
  shown target but not that base. The tracker keeps blocks in doubles for both servers (1/32 is exact in them).
- **Reach** is the client's own `entity_interaction_range` (3.0; the server adds creative's 2.0 and whatever a plugin or
  item changes), as it had it when it attacked; while a change is on its way the larger value counts. A client before
  1.20.5 has no such attribute, nor a scale: 3.0, creative 6.0. A server before 1.20.5 sends none to a newer client
  either: 3.0, and in creative the 5.0 ViaVersion tells it.
- **Box and eye**: other players' pose comes from the server (standing 1.8, crouching 1.5, gliding, swimming, crawling
  and a riptide spin 0.6, sleeping and dying 0.2), their `scale` counts from their next tick; the own eye follows the
  own scale and pose, and an elytra start at once. That glide ends with the server's flags alone, also on the ground: a
  client that opened it right before it landed lies until the answer comes (from 2026-12-31; before, five ticks, a false
  HitboxA at a slow connection). While two own scales are possible, each pose is measured at both.
- **The way in steps**: a 26.3+ server says in every move how the entity got there, in steps with their ticks, and
  26.3 and 26.4 clients walk that queue, each in its own way (`StepRows`, `WeightRows`). The model walks it with them.
  After a hit or a push a 26.4 server tells a 26.4 client to drop the queue and go on from what it shows (`Restarts`).
- **No item pick**: ViaVersion's 1.8 `attack_range` component (0.1 more box) does not exist here, so nothing is added.
  Except in the tick a spear leaves the hand (below).
- **Riders** sit where a vehicle that is not followed puts them: not judged until their first position sync after it.
- **Mobs** (2026-12-30) that walk on their own feet are judged on one box around every place the client may show them at
  (`Bodies.mob`, which PredictionA keeps for their pushes): the places sent that it may not have reached yet, with the
  server's own size for the type. A mob that stands has its exact box five ticks later. Reach, Hitbox and the hit
  validation judge it as a player; no lag check looks at its earlier places. Not judged: one that rides, boats,
  minecarts, armor stands, shulkers, ravagers and the ender dragon. The mount a player just got off is where its client
  steered it last, up to a trip further than the server took it (from 2026-12-31; before, a false HitboxA).
- **Room around the player.** A client under a low ceiling crouches (eye 1.27) or lies (0.4) without a key, up to a round
  trip before the server says so; one that is inside a block keeps the pose it had; one that sprints may swim if there is
  water. A hit that only those eyes explain waits for the next drain (`SwimHits`, as for 1.9+ clients on 1.8.8), which
  asks the blocks as the client saw them in the tick before (`ClientSight.lowestPose`, with its scale). A right click
  waits for no block: its hit point lies on the ray of one eye only, so all of them are tried (from 2026-12-31).
- **The server's word for its pose** replaces the one of its keys until its next tick ends (`ModernSelf.otherPoseCame`).
- **Put back.** A client whose dig or placement is refused is back where it stood when it acted, and no packet tells
  before that tick is over. A hit that fails is measured from there too (`ReturnedEyes`, `ClientBlocks.returns`), and so
  is a right click.
- **Right clicks** (ReachC, ReachD, HitboxD and MisplaceA) are judged here too from 2026-12-31, on the same views, eyes,
  poses and scales as hits.

| Measured | Result |
|---|---|
| Simulated legit clients of every release 1.20.5-26.4, six networks (`ModernServerCombatTest`) | ~163,000 hits judged, 0 failures; the model's box around where the client shows its target is 0.0003 on average for clients that end every tick with a packet |
| The same with a client of another release than its server (1.20-26.4 on 1.20.5-26.4, older and newer; 70 pairs) | ~119,000 hits judged, 0 failures |
| 26.3 and 26.4 clients on a server that states steps, 3,000 fuzzed connections | the place the client shows is always inside the model; off by at most 1.3 mm (26.3) and 2.6 mm (26.4) in 99 % of the ticks |
| Reach 3.3 on such a server, hits from 3.15 on | measured beyond 3.0: 98 % (26.3) and 92 % (26.4); 87-92 % on 1.21 and 1.21.11 |
| Two legit 1.21.11 clients on Paper 1.21.11 (`LiveModernServerTest`), running, sneaking, one with reach 4.5, one of scale 1.6 | 196 of 196 hits judged, 0 flags |
| 1.21.11 player among blocks that it, the server and others change (`ModernWallTest`, 9,300 fights of 60 s, 0-300 ms) | 733,000 hits, 0 failures |
| The same with a reach of 3.3, or up to 0.3 beside the box | 94 % and 73 % of the cheated hits fail (the margin hides most of the rest beside the box) |
| A client that reaches 1.2 farther | 23 of 25 hits fail ReachA, nothing but ReachA/B |
| Three honest players who chase cows on Paper 1.21.11, 3-180 ms ping, loss (`LiveModernHuntTest`) | 692 hits on mobs judged, 0 flags of Reach, Hitbox, Misplace, KillAura, Backtrack or FakeLag |
| A client with boxes grown by 0.3 | 55 of 62 hits fail HitboxA, nothing but HitboxA |

Not judged yet: hits on mobs, clients before 1.14 and sessions that began after their player joined
(`/reload`: the reach and scale the client was told are unknown). An item with a custom `attack_range` component would let
a legit client hit farther than its attribute says: vanilla has it only on spears; a server that gives it to other weapons
needs ReachA/B and HitboxA/B off.
A boat or a shulker over a player's head makes it crouch as a block does, but is not looked for: until the server says
so (a round trip) such a hit is measured from 1.62.

### A spear changed in the click (2026-12-23)

"Spear reach swap": with a spear in the hand, a player presses the key of a mace, axe or sword in the tick of the click.
A 1.21.11+ client runs its mouse-over at the start of the tick with the spear's `attack_range` (`Minecraft.tick`,
`LocalPlayer.raycastHitResult`): a ray of 4.5 (6.5 in creative) plus its motion along the head's look, boxes grown by
0.125. The hotbar key comes after it, and `startAttack` checks the hit point only against the item now in the hand, which
has no range of its own. The attack goes out with the other weapon and the server takes it (its limit is the reach plus
3.0), but it failed ReachA and ReachB.

The bridge tells the core when a slot change takes a spear out of the hand (`traceUsedItem` with `ITEM_SPEAR`), and that
tick's attacks are judged by the spear's pick (`AttackGeometry.setSpear`), with no more motion than the last tick's move
and a knockback it cannot show yet allow. Every other hit stays on the reach. 49,000 simulated hits of 1.21.11-26.4
clients on six networks (`ModernServerCombatTest`), 23,000 of them with the spear's range: 0 failures; a longer ray than
the spear's shows. A spear dropped in the tick of the click (a hit with the bare hand) is not followed.

**Right clicks with a spear (2026-12-31).** Whoever charges a spear at a player in reach right-clicks that player first, and
the hit point is the spear's: where its ray begins, two blocks from the eye, if that is inside the box, and else on the ray
or, for a look that passes the box by up to 0.125, on the line from there to the box's centre. The bridge tells the core of
the spear before such a click too, and MisplaceA, HitboxD, ReachC, ReachD and AutoBlockD (`autoblock.md`) judge it so. Before,
the real 1.21.11 game with a spear was flagged within minutes: AutoBlockD (confirmed), MisplaceA and ReachC.

## Red team of the 1.9+ branches (2026-12-22, #236)

The version branches judged a hit on whatever a 1.9+ client could have had, also where its packets say more. Searched
with 1.12.2, 1.21.1 and 1.21.11 clients (`docs/REDTEAM.md`, `via-*`) and closed:

- **The swimming eye without water** (HitboxA, ReachA/B). Any sprinting 1.13+ client could have its eye 0.4 above its
  feet, so a hit over the target's head was explained by it: on 1.21.1 a box grown 1.5 blocks upwards (the most
  searched) passed with the crosshair in the air above the target, on 1.21.11 one grown 0.47. Now such a hit waits, a
  tick at most, until the main thread has looked for water or a low block around the attacker (`SwimHits`, `SwimPose`,
  `BukkitMotionView.upright`). From 2026-12-23 a client under a low block is asked about in the same way: it crouches,
  lies or stays low there without a packet ("No room" in `docs/CLIENT-1.9.md`). With 1.5 blocks of room a 1.14+ client
  crouches, so its hits get the crouching eye there and not the lying one, 0.87 lower.
- **An eye never exact, and the previous rotation always allowed** (ReachA, HitboxA/B), for 1.9-1.21.1: up to 0.029
  blocks of reach or box on 1.12.2, and a rotation a tick old. Now only for spans that may hold a skipped tick
  (`EyeSlack.setSpan`).
- **Both sneaking heights within a tick of a change**: now the one of the state last sent before each attack.
- **A target left alone by an idling client**: its box grew with every idle second, up to where every hit was within
  it. Exact again (`TrackedPlayer.coverUnseenTicks` per branch; `UnseenTicksTest`).

Facts, limits and measurements: "The eye of a 1.9+ client" in `docs/CLIENT-1.9.md`. Cooldown abuse gives no reach: a 1.8
server has no attack cooldown, and the hit is measured the same.

## Limitations

- The legit corpus is still small: one 25-minute trace at ~200 ms ping (447 hits, 0 failures), the rest low ping.
  Jitter/packet-loss traces and high ping against a moving player are still needed (Phase 2 acceptance).
- A reach cheat that only extends reach a little (≤ ~0.05 beyond 3.0) or only on a few hits is detected slowly or not
  at all, by design.
- Global backtrack / fake lag that delays transactions too makes the client's view genuinely older; the hit then
  looks legitimate here. That is BacktrackA/B's job (Phase 4).
- 1.7 clients (ViaRewind) get every check like 1.8.9 since 2026-12-13, with the 1.7.10 rules in `docs/CLIENT-1.7.md`
  (eye height, aim before the tick's packets). 1.7.10's look is the live yaw with the vanilla sine table, one of the
  1.8.9 interpretations, so HitboxC's fixed-interpretation rule holds for it too.
- Clients joining through ViaVersion (1.9+) get every check of this family (ReachA-D, HitboxA-D, MisplaceA/B and
  BacktrackE; C, D and the hit points from 2026-12-22, "1.9+ hit points and edges" below), with their release's geometry
  (`AttackGeometry.setVersion`, facts and sources in `docs/CLIENT-1.9.md`, from 2026-12-20): no pick border from 1.9,
  the crouching eye 1.27 from 1.14 (standing too while it may fly), the swimming eye 0.4 for a 1.13+ client that may
  sprint and stands near water (from 2026-12-22, `docs/CLIENT-1.9.md`, "The eye of a 1.9+ client"), the current
  rotation only from 1.11 (head yaw up to 1.10), the 1.13+ look formula and the 1.21.11+ double table index, an omitted position within 0.0002 from 1.18.2, and a sneaking target 1.5 high from 1.14 (once its flag
  is certainly processed), and for 1.21.11+ the item pick ViaVersion 5.7+ switches on (from 2026-12-22, details in
  `docs/CLIENT-1.9.md`): with the head yaw into the box grown by 0.1F, the client's own hit point within 3.1F, every
  attack's nearest point 0.1F farther; before, such hits beyond 3.0 failed ReachA (simulation: the first legit run
  failed at 3.04). Measured (`AttackGeometrySimulationTest`): 1.21.11 and 26.4.1 standing, walking and sprinting with
  and without the tick-end packet over six networks, with an item and with fists: 0 of 52,733 judged hits fail, 806 of
  them beyond 3.0; 400,000 random rays: every one of 240,076 attacks the client's own code sends (53,873 on the margin
  only) is admitted. Cheats over it: reach 3.4 (hits beyond 3.15) 90 % of hits caught, a box grown 0.15 more 4 %.
  Known leniency: the ray length (3 plus the motion along the look) is not bounded, so a hit point up to 3.1 counts
  even where the client's ray was too short. 1.9-1.21.1 skip idle ticks: only where the packets prove a span of one
  tick is their eye exact and the previous tick's whole rotation no further look (from 2026-12-22); every attack is judged (from 2026-12-21; before,
  `SteadyTickGate` dropped every attack after a tick without a flying packet, so leaving out one packet a second hid
  every hit). 1.21.2+ end every tick with a flying packet when ViaVersion 5.13+ on this server turns
  `CLIENT_TICK_END` into one, and are then judged with one tick per packet and an exact eye; with an older ViaVersion
  (or on the proxy) like 1.9-1.21.1. How the entity model follows ticks without a packet:
  - **How many** (`SkippedTicks`): a flying packet's arrival minus 50 ms per packet since gives a clock that a
    skipped tick moves on by 50 ms and a delay by the delay. Over the last 20 packets, the most ticks the client can
    have skipped is how far the clock moved on beyond the earliest of them, plus 20 ms slack (measured: simulated
    networks up to 200 ms of jitter fail nothing down to 0). Timing alone cannot tell a skip from a delay that grew,
    so this is an upper bound, if one of the twenty came in time. From 2026-12-22 (#243) how far behind the server the
    client was tells that. After an uplink stall of over a second none did: the client's answers bound the ticks
    instead, and no skip clock (below) limits them. Until then legit fights failed ReachA, ReachB and HitboxB after
    stalls of 2.5 s, and their hits could be refused (33 of 36 simulated fights, now 0; `docs/CLIENT-1.9.md`, "When a
    span is proven one tick").
  - **Which views**: the skipped ticks are optional entity ticks over the acknowledged sequences since the last
    packet (each branch both ticked and not), at most 5 one by one; beyond, the branches whose clock allows it become
    the ball around every position and target they can reach. Each branch has a skip clock: it may take a skipped
    tick only if the time since the packets its ticks were counted against allows one more, so a delay is never
    counted twice and a branch that already took the deficit cannot take it again.
  - **Moving proves no skip** (`IdleSkips`): a vanilla client skips a tick only while it moves less than the
    threshold from the last position it sent, so the tick after starts nearly at rest. If a packet's horizontal move
    from the last sent position is more than the threshold, the carried velocity (0.06), one tick of input (the
    speed attribute × 0.98, × 1.3 while it may sprint), a sprint jump (0.2, only if it may have jumped: it rose, its
    head touches a block, or it ended on a floor no higher without being on the ground, as the step up a block beside
    the jump leaves it), water flow (0.02) and 0.0708 per entity close enough to push, no tick was skipped. Only while
    nothing but its own movement moved it (not riding or flying, every velocity, explosion and teleport processed
    before the last sent position).
    A piston that moves within 16 blocks proves nothing until a second after the client knew of it (from 2026-12-30).
    On a modern server `ModernMoveProof` has its own bound (`docs/CLIENT-1.9.md`).
  - **Beyond 16 attacks** before the next flying packet (`UNAIMED`): judged when they arrive, on the nearest point in
    any direction (ReachB only), after the entities took the ticks the client may have skipped.
  - Merged branches are the smallest ball holding both (the centre moves), also for 1.8 clients.
  Measured (2026-12-21, `AttackGeometrySimulationTest`, `GrimViaComparisonTest`): legit 1.12.2/1.18.2/1.21.4 clients
  running, stopping and standing still over six networks (up to 300 ms, 200 ms jitter, stalls): 0 of 42142 judged
  attacks fail (20 of 42162 wait for a later packet); the legit corpus replayed as a skipping 1.21 client: no attack is
  farther than with one tick per packet (`ViaTraceTest`). Red team, a 1.12.2 reach cheat that leaves out a flying
  packet every 20 or every 5 ticks while it runs (4 networks): hits beyond 3.0 found for sprinting 66/57/40 % at 3.3
  and 82/74/55 % at 3.6 (no gap / every 20 / every 5), walking 66/43/20 % and 82/66/42 %; Grim's 1.9+ rules on the
  same streams 30/29/22, 51/49/40, 34/28/17 and 53/48/40 %. Known holes: a walking cheat that leaves out packets
  moves too little for the proof, so its view stays a range of ticks; attacks beyond 16 in one span are only judged
  for reach, not for aim (a cheat could aim them anywhere).
  - **A teleport after an idle tick**: attacks that wait when the answer to an `S08` arrives came from idle ticks that
    were over before the client handled it, so they are judged there, from the last sent position and rotation. Before,
    they were judged from where the teleport put the player (HitboxA on legit fights, two clicks in the tick confirmed
    it): now 0 flags in 360 simulated fights with teleports on 9 releases. ViaVersion's rotation packet before a 1.21+
    use-item packet judges the tick's pending attacks with its rotation and, when it may have been an idle tick's only
    packet, lets the entities be a tick on or not (`optionalTick`). With ViaVersion on the proxy the same rules apply
    once the proxy names the version (`LateViaCombat`, idle until then; attacks in the first ≤2 s before that are not
    judged). No impossible-hit cancelling for them. Measured: the Foxtrotplayer trace (1.9+ client, 2026-10-26, replayed
    as 1.21.9) has all 529 attacks judged, ReachA 252 failed / 251 flags, ReachB 245/244 (through the gate: 503 judged,
    ReachA 214/213).
- **1.9+ hit points and edges (2026-12-22).** ReachC, HitboxD, ReachD and MisplaceA judge a 1.9+ client's right
  clicks on its release's pick box (no border from 1.9, the target's crouching height from 1.14), HitboxC and MisplaceB
  its attacks with the release's interpretations. From 1.13 a right click whose eye is inside the target's box sends
  the eye as its hit point (`AABB.clip` tries only the faces the ray enters; up to 1.12.2 `calculateIntercept` gives the
  exit face as on 1.8.9, `Protocols.hitPointAtEyeInside`): a point inside the box, not judged (as a made-up one). A
  right click of a client that skips idle ticks is judged at arrival after the entities took the ticks it may have
  skipped. With ViaVersion on the proxy `LateViaCombat` passes the right clicks on too. Measured
  (`ViaHitPointChecksTest`, 1.9, 1.11.2, 1.12.2, 1.13.2, 1.14.4, 1.16.5, 1.20.1, 1.21.1 skipping idle ticks, 1.21.4
  and 1.21.11 with the tick end, 6 networks up to 300 ms and 200 ms jitter, idle stretches and frame stalls, random
  walk and sprinting): legit 0 failures of ReachA-D, HitboxA-D, MisplaceA/B over about 12,000 attacks and 7,000 hit
  points per release. Misplace 0.05 with block-hits: MisplaceA confirms every fight on every release (fails 20-77 % of
  the hit points on skipping releases while sprinting, 100 % with the tick end, 99 % on 1.8.9). A box grown 0.05 with
  block-hits: HitboxD confirms every fight; a box moved 0.4: caught every fight; right clicks to 3.6: ReachC confirms
  every fight. A box grown 0.04 on attacks alone: every fight with the tick end and on 1.8.9, 3-6 of 6 on skipping
  releases (a span that may hold a skipped tick is judged on every view it may have shown), 5 of 6 on 1.21.11 (an
  attack is allowed along the item pick's yaw and the normal one). A 1.21.11+ hit point that came through the item
  pick's margin is traced back to where the look entered it (`docs/CLIENT-1.9.md`, "The 1.21.11+ item pick").
- Citizens NPCs are checked like players (they are spawned as players); this is useful for testing and has shown no
  false flags. Block occlusion (hits through walls) is not modelled.
- Camera: attacks are not judged when the client may have been looking through another entity (`S43`, spectating
  or a plugin camera) since its previous flying packet (status `CAMERA`): it sends no flying packets then, and its
  clicks aim from the other entity's eyes.
- After a teleport that turns the player, the first tick still aims with the head yaw from before it (T6), so that
  rotation is an extra candidate for that tick.
- Riding: attacks of or on a rider are judged by ReachB only (status `VEHICLE`, the box of every place the vehicles
  can put the riders; third review above). Not judged (NaN) where the model has no position or seat for the vehicle.
