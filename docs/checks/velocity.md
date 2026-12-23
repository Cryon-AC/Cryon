# Velocity (anti-knockback): VelocityA, VelocityB, VelocityC, VelocityE, VelocityF, VelocityG, VelocityH, VelocityI, VelocityJ

Some checks named in the measurements below are gone since 2026-12-22: [removed.md](removed.md).

Code: `core/.../check/velocity/VelocityChecks`, platform half in `platform-spigot18/.../BukkitMotionView` (judged on the
main thread from `WallService`). Client facts: `docs/reference/client-1.8.9.md` V1-V8.

Threads: the network thread hands judgements to the main thread through a lock-free single-producer ring
(`core/.../util/SpscRing`) and gets them back through a second one; judgements and velocities are pooled, details are
formatted only on a failure. 0.5 B allocated per knockback (`VelocityAllocationTest`); before 2026-12-20 about 3.8 KB
and a `synchronized` queue shared with the main thread.

## Idea

When the client handles `S12 EntityVelocity` for itself it replaces its motion (V1). In the next tick it moves by exactly
that motion before friction or gravity touch it (V3). The only legitimate changes in open air are:

| Change | Bound | Fact |
|--------|-------|------|
| Components under 0.005 are zeroed | exact | V3 |
| Every attack the client makes in that tick while it can knock back multiplies x/z by 0.6 | 0.6^attacks | V5 |
| A jump sets y to 0.42 (+0.1 per jump boost level) and, sprinting, adds 0.2 along the yaw | exact | V4 |
| One input acceleration (`moveFlying`) along one of the 8 key directions relative to the yaw | 0.13 x (1 + 0.2 x speed level) on ground, 0.026 in air | V4 |

So the check knows the displacement it must see within the client's position precision (exact, or 0.03 when the client
omitted a position, M2), and a client that keeps only part of the knockback cannot hide behind input: holding S
(back) only removes up to 0.13 blocks, and only along a key direction.

- **VelocityA** (vertical): the first tick moved up less than the vertical velocity (a jump only raises it), or, for
  a velocity down (from 2026-12-21), fell by anything but the velocity: in open air nothing adds to the first tick's
  fall.
- **VelocityB** (horizontal): no combination of the rows above explains the horizontal move.

Velocities under 0.1 blocks/tick on an axis (up or down) are not judged on that axis.

## Timing

A velocity written after transaction s is applied once s is answered at the earliest, and certainly once a later
transaction is answered (the plugin writes one right before and one right after every `S12` for the player). Every tick in that window is
tried and the closest one counts. VelocityB and F keep the eight that may come closest; where more fit into the window
(an answer lost and sent again), the space of those left out must be clear along the velocity's larger axis and none of
them may explain it there (since 2026-12-23: the real tick, stopped by a wall on the small axis, was left out for one that
only fitted that axis, 2 of 2,000 legit runs on a line that loses packets). It is settled at the first tick at which it was
certainly applied. If a later
velocity may have replaced it before any tick ran (combos), it is dropped unless it matched on every judged axis.
A vertical miss needs open air around every tick of the window, not only around the closest one (all versions, since
2026-12-22: `VelocityOmittedStartTest`, a knockback that leaves a cobweb and is followed by an omitted position).

## VelocityC: the ticks after

For 10 ticks after a knockback, every tick whose move and the move before it started in the air must follow from the
previous displacement: x/z times 0.91 (friction is chosen from onGround *before* the move), times 0.6 per sprinting
attack, plus at most one air input of 0.026. Catches cheats that keep the first tick and cut the knockback a few
ticks later (Vape `Ticks`, Drip `Delay Ticks`). Judged only when the space around both moves is clear: from 1E-6 above
the feet (`MotionView.INSET`; before 2026-12-23 from 0.001, so a block whose top was 0.0003 over the feet of a player
falling beside it stopped the move unseen, one legit fight in 150; KeepSprint, NoSlow and Sprint too).

## A jump in the knockback tick

`EntityLivingBase.jump` sets `motionY` to 0.42 (+0.1 per jump boost level), so it replaces a higher knockback
(0.435 is common with KB plugins). VelocityA accepts exactly that motion when the player was on the ground.

A sprint jump also adds 0.2 along the yaw, which VelocityB/F accept only when the tick's height is a jump. With both
axes clear nothing stepped up, so the height is the plain move: only the jump motion (or less, under a ceiling) is a
jump, never the knockback's own height above it. One axis judged alone (the other blocked) may have stepped up a
block, which hides the jump's height: there any height from 0.42 still allows it. Before 2026-12-20 every height of
0.42 or more counted as a jump, and a sprint hit on the ground sends 0.46 up (0.36 + 0.1), the test server's plugin
0.435: on those knockbacks a cheat could take 0.2 off along its look without jumping (`phantomSprintJumpIsConfirmed`:
0 failures before, VelocityB 9 failed / 5 confirmed after; red team `velocity-phantomjump`).

## When it does not judge

VelocityB keeps every tick the velocity may have arrived in (up to 8) and judges, per tick, the axes whose sweep was
clear; the closest tick counts, and a tick with both axes blocked explains anything. Before 2026-11-23 it judged only
the tick closest on both axes, which with ping and a wall on one axis could be the wrong tick (found by
`VanillaMovementTest` (core): knockback into a wall at 100 ms, `moved 0.250 along 0.400 velocity (63%)`).

- Blocks, per axis (`moveEntity` moves y, then x, then z, each clipped on its own):
  - VelocityA: the column above the player in the air; on the ground also every horizontal sweep (stepping up
    changes y). A velocity down adds the column below as deep as the fall, no boat or minecart may be near, and it is
    judged only when every tick it may have come in started and ended in the air (a floor stops it at once).
  - VelocityB: x is judged when the box can sweep along x to every motion the client may have intended (knockback
    after attack slowdowns, plus input and sprint jump) without touching a block, on the side that motion points
    to; z likewise after the observed x move. A wall behind a player knocked away from it does not hide the
    knockback, and a wall on one axis still leaves the other judged.
  - Both from where the tick may have started: when the tick before left its position out (a move under the 0.03
    threshold), the start may be up to 0.03 off the last sent position on every axis, plus the drift of skipped idle
    ticks on 1.9+. Before 2026-12-22 (#252) each sweep had it along its own axis, and the z sweep on its x side, but
    the x sweep's z side (1.8 order) and VelocityA's column (in the air none, on the ground only its 0.05 margin) took
    the last sent box, so a block 0.01-0.03 beside it could stop the knockback while the axis counted as clear. The
    boxes are shrunk by 1E-6 on their sides (before 2026-12-22 by 0.001: a ceiling 0.0006 in over the player stopped a
    knockback and VelocityA counted the column as clear).
    Packet fuzzer (the earlier generator, seed 337, 1 in 600): a client 0.018 off its sent position was knocked into
    the block beside it and VelocityB failed it ("moved 0.237 along 0.400 velocity"). `VelocityOmittedStartTest`: the
    knockback into the block and the rise under a ceiling beside an omitted start are not judged (each failed 4 of 4
    before); the same cuts from a sent start still fail.
  - Walls, ceilings, liquids, cobwebs, ladders, vines, snow layers, carpets and anything else with a collision box or
    a movement effect count; fences and walls in the layer below too. Blocks must also be settled on the client
    (`BlockSync`) and unchanged recently. Unclear boxes are neither a pass nor a failure.
- Sneaking on the ground: `moveEntity` clamps x and z while the box moved 1 down would touch nothing (edge). From
  2026-12-20 the horizontal axes are judged when the layer under the feet is a full, settled cube under every box the
  sweep can reach (`MotionView.solidFloor`, no clamping possible there) and both positions were sent; such a
  knockback counts only as a failure (VelocityB, VelocityF), never as a pass, so judging it cannot wear down what the
  others build up. Elsewhere unjudged; before, every sneaking ground tick was, so a sneak tap in the knockback tick
  hid a cut from B/F (red team `velocity-sneak`, caught without PredictionA too: `sneakTapCutsAreConfirmedOnAFullFloor`,
  95 % kept: VelocityB 90, VelocityF 92 confirmed; legit sneaking on a full floor: 0 failures).
- Flying or allowed to fly, riding, creative or spectator, pending teleports.
- Explosions (`S27` adds to a motion the check does not know): velocities around one are not judged, from the
  transaction before the first explosion still in flight to the one after the last. Before 2026-12-22 a second
  explosion replaced the first's transaction (two TNT a tick apart): a client that took the first push a tick before the
  transaction written after it was followed as if nothing had pushed it, and VelocityC/J failed the push (every client
  version; `VelocityWindowTest.legitPassesTntAfterAKnockback`, 1.8.9: 4 failures before, 0 now; 1.9-1.21.11 in
  `ModernVelocityTest`).
- The death: from the transaction before `S19` status 3 / `S06` health 0 until one after the respawn (`EntityPlayer.onDeath` sets the motion to 0.1 up and 0.1 sideways, input is blocked, the box is 0.2); VelocityC stops following the knockback there.

## The knockback share in PredictionA's detail (was VelocityD, removed 2026-12-22)

PredictionA fails the same ticks; its detail names the share of the knockback that explains them. The section below
was written for VelocityD.

VelocityA/B/C judge only in open air. VelocityD uses PredictionA's 1.8.9 movement engine (`MovementPredictor`), which
knows every block shape, water, lava, ladders, cobweb and the ground, so it judges where A/B/C must stay silent:
knocked into a wall, along a wall, under a ceiling, in water, on stairs. 1.9+ clients from 2026-12-21 with their
release's movement code (see "1.9+ clients" below).

- **When** (also while flight is allowed or the client flies, since 2026-12-19): a tick PredictionA fails with the
  state fully known (three exact positions in a row, tolerance 1e-5), in
  which an `S12` for the player may have arrived (or certainly had), or up to 10 ticks after one the client took in
  full. Explosions (`S27`) count too since 2026-12-05 (see below).
- **How**: the tick is run again with every key, jump and sprint-hit count, but with only a share of the knockback:
  `motion = share x velocity`, the horizontal share h and the vertical share v apart (Vape/Drip "horizontal 0 %,
  vertical 100 %" and the like), or, once the velocity was certainly applied, the packet dropped altogether (the
  motion the client had before). In the ticks after, the start's horizontal motion is scaled instead (a cut a few
  ticks late, Vape `Ticks`). Until a block clips it, a position is linear in the share: h is solved from shares 0 and 1
  per axis and as a projection on x/z, v from y, and the solution is run once more and must land within the tolerance.
- **No over-fitting**: more coordinates must depend on the share at the solution than shares are fitted (checked by
  moving each share 0.05 at the solution). With one axis stopped by a wall, a fitted h would match any key input on the
  other axis; then the tick is only judged if the share is not fitted on y as well (y is then the check).
- **Following**: the client is followed from the explaining tick (its motion and on-ground), so one cut does not leave
  the engine with a motion the client does not have.
- Shares are 0..1 (more knockback than sent, or a reversed one, is PredictionA's). A cut after the velocity tick by
  exactly 0.6 or 0.36 is taken for a sprinting hit the server counted in another tick, not a knockback cut.

**Explosions (2026-12-05).** `S27` (TNT, fireballs, creepers, end crystals) adds its push to the motion
(`NetHandlerPlayClient.handleExplosion`) instead of setting it, and PredictionA already judged such ticks exactly.
VelocityD left them out, so an anti-knockback that drops or scales explosion packets (Bedwars fireball/TNT jumps)
only showed up as PredictionA misses. Now the same share search runs with `motion = motion before + share x push`
(still linear in the share), and the packet dropped altogether once it was certainly applied. The alert says
"explosion push". Only the explosion tick itself: the ticks after an explosion are not traced back to it (the motion
before it is not the push's). Measured (`MovementPredictorTest`, 10 seeds x 3000 ticks, 464 explosions per cheat):
explosion dropped 0 -> 229 found (share 0), 50 % horizontal 0 -> 228 found (share 0.500); a legit client taking every
push in full, 20 seeds: 0 PredictionA failures, 0 shares (`legitExplosionsAreNeverAShare`). All traces with blocks in
`/mnt/project-files/traces`: VelocityD only on the velocity cheat tests (`test3`, `test5`, `test8.1`, `test8.2`,
`test10`), 0 on legit.

Reported share = min(h, v). A failure adds `1 + missing share`, a velocity taken in full in a strict tick takes `decay`
off; threshold 2.5, decay 0.05, margin 0.0 (missing share accepted). Alerts only (`NO_BAN`, mitigation none).
Diagnostics: `/ac info` line "VelocityD".

Measured: `MovementPredictorTest` arena (walls, slabs, stairs, fences, cobweb, ice, soul sand, water, snow, low
ceilings), 10 seeds x 3000 ticks, 464 knockbacks per cheat:

| Cheat                                  | Ticks found | Shares reported |
|----------------------------------------|-------------|-----------------|
| Packet dropped                         | 174         | 0 (ignored)     |
| 50 % horizontal, 100 % vertical        | 204         | 0.50 .. 0.83    |
| 80 % horizontal, 0 % vertical          | 208         | 0 .. 0.81       |
| Full first ticks, 30 % after 3 ticks   | 226         | 0.30 .. 0.50    |

Legit: 40 seeds x 3000 ticks with knockback, 0 found (it only runs on ticks PredictionA fails, which a legit client
never does). Real traces with blocks: 0 legit failures; traces carry few knockbacks the engine can judge (most are
without blocks or without the player's own entity id). No anti-knockback trace exists yet. Requires more testing with an
AntiKB at a wall and in water.

Known false positive (fixed 2026-11-29): a client whose sine table PredictionA does not know misses every tick by a
few 1E-5, and VelocityD explained that miss as a 99.99 % knockback (Charli on Lunar, test-mode replay #14: six
failures, confirmed, "took 100% horizontal / 100% vertical"). Cause and fix are PredictionA's (Lunar's sine table,
`prediction.md`); VelocityD's share search runs with the table from before the miss. `LunarFastMathReplayTest`: replay
#14, 6 VelocityD failures to 0, 0 PredictionA failures after the start (ping ~18 ms).

 (`velocity-probe`, default off, 2026-11-19)

`VelocityProbe` (platform): every `interval-seconds` (60, randomised ±50 %) a player standing on the ground in open
air (air in the two blocks above the head at all four box corners; no liquid, ladder, vine or web at the feet), out
of combat for 5 s (no damage dealt or taken), not sneaking, flying, allowed to fly, riding or dead, in survival or
adventure, gets `setVelocity(0, vertical, 0)` (0.15, a hop of about 0.2 blocks). It is an ordinary own S12, so the
transaction after it and VelocityA's whole model apply unchanged; nothing in the check knows it is a probe. An
anti-knockback that drops or scales every own velocity packet fails VelocityA outside fights, where no wall, combo or
hit back blurs it. A cheat that only cancels velocity while hurt (hurt time > 0) is not caught by it. Toggle in
`/ac menu` > Indstillinger. Native 1.8 clients only, never players with `cryon.bypass`. Requires more testing with
an AntiKB at vertical 0 and with legit players.

## VelocityE: jump reset modules (2026-11-23)

"Legit" velocity modes (Drip Velocity Legit, Raven/LiquidBounce JumpReset) do not cut the knockback: they jump in the
tick the client applies it. `EntityLivingBase.jump` sets `motionY` to 0.42 and, sprinting, adds 0.2 along the yaw, so
the knockback's lift is replaced and the player lands sooner. Every coordinate is vanilla, so A-D accept it.

What separates the module from a hand is the timing. The client applies `S12` at the start of a frame and runs the
tick right after; a module reads the packet and presses jump for that tick. A human cannot react inside 50 ms
(the hurt animation comes in the same frame as the knockback), so a hand hits the tick only by anticipating the
opponent's hit, and anticipation misses on both sides: some jumps come 1-3 ticks early (the knockback then lands in
the air), others too late (no jump at all).

- **Placing the knockback**: the plugin writes a transaction right before and right after every `S12`, so a knockback is placed in a
  tick only when the transaction before it was not answered before that tick and the one after it was answered by the
  end of it. Knockbacks whose window spans more than one tick, ticks that are not usable (teleport, riding, creative,
  death) and knockbacks whose vertical motion equals a jump's (0.42 + 0.1 per jump boost level) are left out.
- **Outcome** per knockback: *reset* when the player was on the ground before the tick and the tick's move rose by
  exactly a jump (both positions sent, not omitted); *early* when it jumped 1-3 ticks before; *none* when it stood on
  the ground and did not jump. Knockbacks in the air without an early jump say nothing and are not recorded.
- **Judged** at each reset over the last 50 recorded knockbacks: 18+ resets with at most `margin` (0) early jumps per
  reset fail. Weight 1, threshold 2.5, every other recorded knockback takes `decay` (0.1). Alerts only, ban-vl 0.
  O(1) per tick, fixed arrays; the 50-entry count runs once per knockback.

**Measured** (all 169 traces in `/mnt/project-files/traces`, `ScoreboardTest`):

| Trace | Ground knockbacks | Resets | Early | VelocityE |
|---|---|---|---|---|
| `velocity-drip-legit-alfa` (requested Drip Legit, Chance 100) | 83 | 44-46 | 1 | 21 failed / 19 confirmed, first at 86 s, confirmed at 90 s |
| Charli's Vape tests 6 and 7 (some hand jumps) | 48 / 67 | 7 / 4 | 7 / 2 | 0 |
| every other trace (legit, Backtrack, KB delay, ...) | up to 180 | 0-3 | 0-3 | 0 |

Simulation (`JumpResetTest`, 100 knockbacks per run on flat ground): a module jumping in half of the knockback ticks
fails; a human aiming at the tick with an error of -3..+3 ticks (300 seeds), and a near-perfect one hitting 60 % of
the ticks with 20 % one tick early and 20 % late (300 seeds), are never confirmed. With `margin` 0.05 the near-perfect
human was confirmed once in 300 runs, so the default is 0.

**Known risks:** a human who jump-resets at 40+ % and never jumps early in 50 knockbacks; nothing in the traces comes
close (most resets by hand: 7 of 48, with 7 early). No legit trace from a player who practices jump resetting exists
yet. A module that sometimes jumps 1-3 ticks early on purpose, or resets fewer than 18 of 50, passes. Wanted:
`velocity-legit-jumpreset` (a good PvP player jump-resetting on purpose for 2 minutes) and Raven/Slinky/Vape
JumpReset modules. A module that also jumps at random in fights is VelocityI's (2026-12-20).

## VelocityF: closet anti-knockback behind an input no key gives (2026-11-30)

VelocityB accepts one input of **any** length from 0 up to the strongest key (0.13 on the ground, 0.026 in the air).
A real 1.8.9 input has only a few lengths (`Entity.moveFlying`, client float arithmetic):

| Factor | Values |
|---|---|
| Keys | x0.98 (`onLivingUpdate`); straight or diagonal (a diagonal is normalised, a straight key is not: 0.98 vs 1.0 of the friction) |
| Sneak (`MovementInputFromOptions`) | x0.3, only if the player may sneak in the tick |
| Item in use (`EntityPlayerSP`: block hit, eating, bow) | x0.2, only while a `C08` use may still be active (as PredictionChecks) |
| Ground friction | movement speed attribute (`ClientSpeed`: walk, sprint, Speed, plugin walk speeds) x 0.16277136 / (0.6 x 0.91)^3; the sprint modifier only with forward held and no sneak/item (sprinting stops without it; a 1.14+ client sprints on with both) |
| Air | 0.02 or 0.026 (`jumpMovementFactor`) |

So a cut of a few percent no longer passes as "half a W": a player facing the attacker who releases the keys (or a
module that releases them) moves exactly the knockback, and 95 % of it fits no key. A jump reset changes nothing:
the jump's 0.42 and sprint boost are exact, sprinting needs forward held, so a cut inside a jump reset is judged the
same way (that case VelocityB already caught in the simulator: forward held leaves no room).

- **Per knockback**: the same ticks, sweeps and clear axes as VelocityB, judged with only these lengths. Only when
  every tick the knockback may have arrived in started in the air or on a plain floor (`MotionView.plainFloor`: not
  ice, packed ice or slime) and the speed attribute is certain. The server's own `S12` values are used, so custom
  knockback (practice servers, KB plugins) needs nothing: the packet is read at MONITOR after every plugin changed it.
- **Over many knockbacks**: one cut fails nothing. Among the last 20 judged knockbacks, 5+ cut ones fail at each cut
  (weight 1 + cut/0.2, threshold 2.5), every exact one takes `decay` (0.1) off. The window counts knockbacks, not
  fights, so it fills across many short FFA/teams fights as well as one duel.
- O(1) per tick; the input lengths are computed into fixed arrays only in ticks a knockback may have arrived in.

**Why a window and not per knockback.** Real traces hold a few ground knockbacks whose move needs an input length no
key gives although the whole knockback was taken (share 1.000, `echoplayer-...-clean` twice 16 ticks apart,
india's backtrack trace once during a block hit). Unexplained so far (no blocks in those traces). Judged per
knockback they would have failed; in the window they never reach 5 of 20.

**Measured** (simulator, `VelocityChecksTest`, the player facing the attacker so the knockback lies along a key):

| Cheat (60 s, ~106 knockbacks) | VelocityB before (failed / confirmed) | VelocityF |
|---|---|---|
| no keys in the knockback tick, 98 % | 2 / 0 | 42 / 40 |
| no keys, 95 % | 51 / 49 | 51 / 49 |
| jump reset (W + sprint jump), 95-98 % | 96 / 94 | 92 / 90 |
| FFA, up to 3 knockbacks per tick, no keys, 95 % | 49 / 47 | 53 / 51 |

What it still misses: a cut that happens to equal an air input (95 % of a 0.392 knockback is 0.0196, an air walk
key) is indistinguishable in one tick, so in the air a 95 % cut is caught only part of the time.

Legit: simulator 0 failures (4 networks x 30 seeds, jump resets and released keys 20 seeds each, FFA bursts 60
seeds); `CorpusTest` 0 on every legit trace; all 169 traces in `/mnt/project-files/traces` (as open air on plain
floors): only the velocity cheat traces, KnockbackDelay cheat traces and two `mc-test-prediction` AutoRespawnA traces
(0 with their recorded blocks). `(LEGITCPS)034_Charli` (VelocityB 11, C 3, F 9 until 2026-12-09) was a replay
artefact: the player stood against a wall at z = -88.7 the trace has no blocks for, so every knockback with a z part
into it looked cut; with the inferred wall z is not judged and x alone fits a walk or sprint key exactly (0 flags).

## VelocityG: hits timed into the knockback tick (attack-reduce, 2026-12-08)

Code: `core/.../check/velocity/VelocityHitChecks`.

A hit on a player in the tick the client applies its knockback multiplies the knockback's x/z by 0.6 (V5), so
VelocityA, B, C and F accept 0.6 per attack in that tick, and so they must: a hand clicking in a fight lands in that
tick now and then. Reduce modules (attack/hit "reduce" velocity modes) send the hit on purpose in exactly that tick:
40 % less knockback, every coordinate vanilla. The jump-reset counterpart (a jump in the same tick) is VelocityE.

What separates the module from a hand is the timing, as for VelocityE. The client applies `S12` at the start of a
frame, and its clicks run in the next `runTick` before the hurt is drawn, so a hand cannot react inside that tick
(reaction 3+ ticks). Whether a hand hits the knockback tick is its own hit rate at that moment, the same as in the
ticks right around it. A module hits it far more often than its own rhythm allows.

- **Placing the knockback**: as VelocityE (the transaction before `S12` not answered before the tick, the one after it
  answered by its end). Only horizontal knockbacks (0.1+), only while fighting (a hit on a player in the 10 ticks
  before), only when the 10 ticks before and 2 after are usable (position known, not riding, no camera, not dead, no
  attack the client could not resolve).
- **Hits**: attacks on players the client shows (`AttackResult` OK/degraded); a hit on a mob never slows on the
  client and does not count.
- **Baseline**: the player's own hit rate in the 2 ticks before and the 2 after each knockback tick, with a prior of
  one hit in two ticks (from 2026-12-21: without it, no hit next to any knockback gave a rate of 0 and one hit in the
  tick an infinite tail). The ticks after
  are too soon for a reaction; ticks further away were dropped because a hand's rhythm locked to the previous hit (the
  opponent hits every 10+ ticks) made them differ from the knockback tick in the simulator.
- **Judged** at every knockback once 20 are recorded, over the last 40, and from 2026-12-22 (#248) also over the
  last 120 and the last 300 once that many are recorded: the binomial tail P(hits in the knockback tick >= observed)
  under the baseline raised by two standard errors (half of the baseline ticks counted as independent). The least
  likely window counts. A hit in the knockback tick fails when the tail is below 10^-`margin` (6), weight 1; a
  knockback tick without a hit takes `decay` (0.25) off. Threshold 2.5. Alerts only, ban-vl 0. O(1) per tick, fixed
  arrays (one ring of 300 knockbacks, a sum per window); once per knockback the tails sum at most 40 + 120 + 300
  terms (binomial coefficients from a table of ln i!), and a long window at or below its expected count is skipped:
  0.2 µs per knockback for the 40 window alone, 1.1-1.8 µs when all three are judged.

**Measured** on all 169 traces in `/mnt/project-files/traces` (`VelocityHitDumpTest`, 1233 knockbacks in fights):
humans hit the knockback tick in 49.5 % of them against 50.4 % of the ticks around (no reaction spike, the model
holds). Worst trace 10^-1.0 (Vape Chance 50 test 6: 66 of 106 against 50 %); 0 failures. `CorpusTest`: 0 on every
trace.

Simulation (`VelocityHitChecksTest`, opponent hitting every 10-14 ticks, 2400 ticks): 

| Module hits the knockback tick (when the hand would not) | 6 cps | 9 cps | 12 cps | 15 cps |
|---|---|---|---|---|
| 100 % | 178 / 177 | 172 / 171 | 144 / 143 | 0 (10^-5.3) |
| 80 % | 114 / 113 | 96 / 95 | 13 / 12 | 0 |
| 60 % | 17 / 15 | 19 / 18 | 0 | 0 |

Hands (200 sessions, 5-17 cps, click jitter, burst or pause 3-9 ticks after each hit): 0 failures, worst 10^-3.2.

**Longer windows (#248, 2026-12-22).** The red team of modern anti-knockback modes found the reduce module the one
that still held: every coordinate is vanilla, so PredictionA and VelocityA-F accept it, and with 40 knockbacks a
module that adds its hit to part of the knockback ticks, or over a fast hand, moves the rate too little. Fights caught
out of 10 (`VelocityHitChecksTest` hand, module share of the knockback ticks the hand would miss):

| cps, module share | 40 only, 2 min | 40/120/300, 2 min | 40 only, 5 min | 40/120/300, 5 min |
|---|---|---|---|---|
| 6, 30 % | 0 | 3 | 0 | 10 |
| 9, 40 % | 1 | 6 | 1 | 10 |
| 12, 50 % | 0 | 1 | 0 | 10 |
| 12, 60 % | 0 | 6 | 0 | 10 |
| 15, 60 % | 0 | 3 | 0 | 10 |
| 15, 80 % | 0 | 10 | 0 | 10 |

Hands over long fights (300 sessions of 10 min, about 1000 knockbacks each, 5-17 cps): 0 failures, worst 10^-3.55,
the same as with 40 alone. `CorpusTest`, `SimulatorTest` and the packet fuzzer unchanged (see the PR). The traces in
the repository hold few long fights (2 with 200+ placed knockbacks, worst 10^-1.0); the 169-trace set above is the
one to rerun (`VelocityHitDumpTest -Dvgdump=<dirs>`) when it is at hand. Each window is the same test at the same
margin, so three windows at most triple the chance of a false flag per knockback (10^-6 each).

**Not caught**: a module over a clicker hitting 75 %+ of all ticks (the knockback tick is then hit anyway; the gain
is small), and a module on a small share of the knockbacks, which needs a long fight to show.

**Known risks**: none seen. A hand whose hits are locked to the opponent's hits within one tick (not possible within
50 ms) would fail. No attack-reduce trace and no live test yet. Wanted: `velocity-reduce-<client>` (an attack-reduce
or "hit" velocity mode in a 2-minute duel) and a legit high-CPS duel.

## VelocityH: knockback shaved in the air ticks after (2026-12-19)

VelocityC accepts, in every air tick after a knockback, a residual of **any** length up to 0.026 in **any**
direction (the strongest air input). An anti-knockback that takes the first tick in full and then shaves a little
off the motion every tick (LiquidBounce `AACPush`: motion / 1.014 per air tick; "smooth" reduce modes; small turns of
the motion) stays inside that bound when the player does not hold a key along it, and VelocityF only judges the first
tick. In the air a 1.8.9 tick is exact: `move = zeroSmall(previous move x 0.91 x 0.6^sprint hits) + one key input`,
and the key input has only the air lengths of VelocityF's table (0.02 / 0.026 x0.98, sneak x0.3, item x0.2, straight
or diagonal) along one of the 8 key directions turned by the tick's yaw (`Entity.moveFlying`).

- **Per tick** (the same ticks as VelocityC: this move and the two before started in the air, 10 ticks after a
  knockback, the box clear of blocks and of boats/minecarts): with all three positions sent, the residual must be
  0 or one exact key input, within 1e-4 blocks. The client's own float error is under 1e-6; an OptiFine Fast Math sine
  table (truncated 4096-entry table, 1.5e-3 rad) moves an air input at most 4e-5. Measured legit maximum: 3.74e-5
  (Charli, echoplayer: Fast Math).
- **Per knockback**: a knockback counts once, cut at its first tick off every key input. Among the last 20 judged,
  5+ cut ones fail at each cut (weight 1 + off/0.2, threshold 2.5), every exact one takes `decay` (0.1) off. Margin 0
  (blocks beyond the 1e-4 slack). Alerts only, ban-vl 0, no mitigation.
- O(1) per tick: one pass over 8 directions x the input lengths in the ticks VelocityC already follows; no allocation
  beyond the queued judgement VelocityC already makes.

**Measured** on all 170 traces in `/mnt/project-files/traces` (open air plus the walls the traces show): 1417
knockbacks followed in the air, cut only on the two tick-delay cheat traces (Drip H 0 Delay 3: 63 of 101 cut, 59
failures / 58 flags; Vape H 0 Ticks 3 `(test5)028`: 8 of 9, 4 / 3). 0 cut knockbacks on every legit trace, including
high ping, Clumsy and Fast Math clients. Simulator (`VelocityChecksTest.airShavingIsConfirmed`, 60 s, ~90 knockbacks,
first tick in full, then the motion kept per air tick):

| Kept per air tick | VelocityC confirmed (random keys / jump reset / no keys) | VelocityH cut knockbacks, confirmed |
|---|---|---|
| 0.995 | 0 / 10 / 1 | all judged cut, 80 / 74 / 78 |
| 1 / 1.014 (AACPush) | 28 / 74 / 17 | all, 80 / 74 / 78 |
| 0.98 | 43 / 92 / 32 | all, 80 / 74 / 78 |
| 0.95 | 167 / 179 / 150 | all, 80 / 74 / 78 |

Legit in the simulator (4 networks x 30 seeds, jump resets, released keys, FFA bursts): 0 failures, 0 cut knockbacks.

**Not caught**: a shave that happens to equal an air key input in that tick's key direction (the cheat would have to
press the opposite key for the client: then it is that key and vanilla), shaving only while VelocityC already cannot
judge (walls, water), and ticks with an omitted position. Requires more testing with an AntiKB "smooth"/AACPush mode.

From 2026-12-21 VelocityH also judges the first air tick after a knockback that found the player on the ground (see
VelocityJ): the move before it started on the floor, so its motion carries the floor's friction (0.546) instead of
0.91, and the floor must be plain (not ice, packed ice or slime) where that move began.

## VelocityI: a jump in the knockback tick far more often than in the tick before (2026-12-20)

VelocityE is silenced by one early jump in its 50-knockback window, so a jump-reset module that also jumps at random in
fights passes it at any reset rate (red team `velocity-jumpreset`: every knockback reset, 9.6 % random jumps, no
flag). A hand jumps in the knockback tick only by anticipating the hit, and anticipation that hits the tick misses it
by one about as often; a module adds a spike in exactly the tick the client applies `S12`.

- **Observed** per knockback VelocityE places (same window, usable ticks, the height known: positions sent, or left out
  while the player stands on the floor of the last one; before 2026-12-23 a player hit while it stood still did not
  count, and `JumpTimingTest`'s module was never seen once its client left positions out as vanilla does): a jump in the knockback
  tick when the player was standing (on the ground after both moves before it), and a jump in the tick before when
  it was standing before that. A held jump key leaves the ground the tick after landing, so bunny hops count in
  neither (with them the share before reached 15-30 % in `MovementSimulation` and hid a module resetting every
  knockback). The last 100 placed knockbacks are kept in two byte rings.
- **Judged** at each exact reset with 20+ ground observations in the knockback tick and 10+ in the tick before: the
  share before, `p = (k+1)/(n+2)`, plus two standard errors, times 4 (`I_PEAK`: a very good resetter with 60 % in the
  tick, 20 % early and 20 % late has 3.75), is the most the knockback tick may have. A binomial tail below
  `10^-margin` (6) fails, weight 1, threshold 2.5; each knockback tick standing without a jump takes `decay` (0.25)
  off. Alerts only, ban-vl 0.
- O(1) per knockback plus one pass over the 100 entries at a reset; no allocation.

**Measured** (`JumpTimingTest`: 300 knockbacks 14-25 ticks apart on flat ground, 20 seeds per row; the module resets
every knockback it gets on the ground and jumps at random in the ticks between):

| Random jumps per fight tick | Knockbacks reset | VelocityI confirmed | VelocityE confirmed |
|---|---|---|---|
| 0 | 100 % | 20/20 | 20/20 |
| 0.02 | 86 % | 20/20 | 12/20 |
| 0.05 | 68 % | 20/20 | 0/20 |
| 0.08 | 56 % | 20/20 | 0/20 |
| 0.12 | 42 % | 18/20 | 0/20 |
| 0.20 | 28 % | 1/20 | 0/20 |

Hands: a near-perfect resetter (60 % / 20 % / 20 %) and one aiming with -3..+3 ticks of error (300 seeds each), bunny
hops with the key held 10 / 33 / 70 % of the time and a resetter who also hops (100 seeds each): 0 failures, lowest
tail 10^0 (the test fails below 10^-2). Red team (`velocity-jumpreset`, `MovementSimulation` duel with its random
walker, inventory and bunny hops): see "Red team" below. Traces (175, `ScoreboardTest`): 0 on every legit trace;
Drip Lite Legit (`velocity-driplite-legit-c76-zombie`, a jump-reset module, VelocityE 11 / 9) and Drip Legit
(`velocity-drip-legit-alfa`) 0 (VelocityE's). Up to 2026-12-23 the first had 2 unconfirmed failures: a knockback the player
took standing still counted only when it jumped, so its 28 resets of 61 (46 %) looked like 28 of 47 (60 %).

**Known risks:** a module that resets under about 40 % of its knockbacks behind 12 %+ random jumps passes, as does one
that jumps in the tick before as often as in the knockback tick (which gives up the reset on those knockbacks). Wanted:
a legit trace from a player who jump-resets on purpose.

## VelocityJ: knockback cut a tick later where VelocityC does not look (2026-12-21)

The velocity red team of 2026-12-21 swept every partial setting through the `MovementSimulation` duel with PredictionA
switched off (as for clients PredictionA does not run on) and found two shapes no Velocity check saw, both cuts that
leave the knockback tick itself alone:

- **The height after the first tick.** VelocityA judges only the knockback tick's height and VelocityC follows x/z
  only, so a module that took the lift in full and cut it one or more ticks later (Vape "Ticks", Drip "Delay" on the
  vertical) passed. FlyA did not catch it either: a rise cut short passes there as a possible ceiling.
- **The first air tick after a ground hit.** VelocityC needs this move and the one before it to have started in the
  air. After a knockback that finds the player standing, the knockback tick's move started on the floor (friction
  0.546, `moveEntityWithHeading` picks it from onGround before the move), so the tick after it was never followed, and
  every tick after that follows from it: a horizontal cut in exactly that tick (a one-tick delay on ground hits)
  passed.

PredictionA and VelocityD caught both when they run. VelocityJ closes them for the rest:

- **Height** (every tick VelocityC follows, plus the first air tick after a ground start; 10 ticks after a knockback;
  all three positions sent): the move must be `(previous move - 0.08) x 0.98`, zeroed under 0.005, within 1e-6. A tick
  that landed may stop higher than that (a floor), never lower. For 200 ticks after a join, teleport or respawn the
  0.098 sink of an unloaded chunk is also accepted.
- **From a launch.** A move up from the ground is followed when it is a launch: in the knockback tick what VelocityA
  lets pass up to the velocity (a move shaved inside A's 0.002 slack does not take the next ticks out of the check),
  or a jump (0.42 + 0.1 per jump boost level). Any other rise up to 0.6 may be a step up onto a slab or stair, which
  zeroes `motionY` (`Entity.moveEntity`), and a walk up a stair keeps onGround: such a rise is followed only where the
  blocks prove there was nothing to step onto (the box clear and the floor under it full cubes; a trace without blocks
  proves nothing). In the air the knockback tick is followed unless it stopped short of what VelocityA allows (a
  ceiling, A's to judge). A packet that claims the ground on a launch tick is followed as air: onGround needs a move
  that asked to go down.
- **First air tick after the ground** (x/z): the previous move x 0.546 (x 0.6 per sprint hit) plus at most one air
  input (0.026), as VelocityC; VelocityH judges the same tick exact against the key lengths. The floor where that move
  began must be plain (not ice, packed ice or slime; with that position left out, every block within 0.03 of the last
  one sent), and a sneaking start needs a full floor under the whole box (a sneak edge clamps x/z but keeps the
  motion).
- **Per knockback**: one failure for the first cut tick, or one pass for a knockback judged clean, so a few hundred
  clean vertical ticks cannot dilute a cut. Weight `1 + min(1, off / 0.2)`, threshold 2.5, decay 0.05, margin 0. The
  box must be clear of blocks and of boats/minecarts. Alerts only, ban-vl 0, no mitigation.
- O(1) per tick, in the ticks VelocityC already follows, with no allocation beyond the queued judgement (0.5 B per
  knockback in `VelocityAllocationTest`, unchanged).

**Measured.** Legit in `VelocityChecksTest` (10 seeds x 3 key modes, hits every tick and every 30 ticks): 52,931
ticks followed in height and 1,152 first air ticks after the ground, 0 failures. Delayed cuts
(`delayedCutsAreConfirmed`, 120 s, a hit every 30+ ticks; confirmed per key mode random / jump reset / none):

| Delayed cut | VelocityC | VelocityH | VelocityJ |
|---|---|---|---|
| 1 tick, 0 % horizontal kept, ground hits | 0 / 0 / 0 | 16 / 6 / 6 | 23 / 11 / 19 |
| 1 tick, 80 % horizontal kept, ground hits | 0 / 0 / 0 | 16 / 4 / 3 | 17 / 10 / 15 |
| 1 tick, 50 % vertical kept | 0 / 0 / 0 | 0 / 0 / 0 | 50 / 48 / 48 |
| 1 tick, 0 % vertical kept | 0 / 0 / 0 | 0 / 0 / 0 | 44 / 45 / 49 |
| 2 ticks, 50 % vertical kept | 0 / 0 / 0 | 0 / 0 / 0 | 52 / 52 / 52 |
| 3 ticks, 80 % vertical kept | 0 / 0 / 0 | 0 / 0 / 0 | 58 / 58 / 58 |
| 1 tick, 50 % / 50 %, ground hits | 0 / 0 / 0 | 9 / 5 / 13 | 20 / 24 / 19 |

Small one-tick cuts on ground hits with no keys (240 s): 90 % kept J 31 and H 45 confirmed, 95 % J 11 / H 44,
98 % J 0 / H 45 (VelocityH carries the smallest ones).

Duel sweep without PredictionA (`MovementSimulation`, a hit every 14-25 ticks, 5 seeds, kept 0 / 25 / 50 / 75 / 90 /
95 / 98 %), flags over the vanilla setting (which raises none) at 98 % kept: one-tick horizontal cut on ground hits
H 285 / J 3; one-tick vertical cut J 637; two ticks J 746; three ticks J 733; the same behind a jump reset J 670
(plus VelocityI). Before VelocityJ both shapes passed in the same sweep. Red team: `velocity-delay`, `velocity-delay-vertical` (with PredictionA) and
`velocity-delay-ground-open`, `velocity-delay-vertical-open` (without): 0 % removed at the first step (0.4 %).

Traces: 0 flags on the corpus and the 282 simulator traces. The first version flagged once on a legit archive trace
(`velocity-test1_Charli`: a knockback stepped the player onto a stair, 0.5 up with `motionY` zeroed, then the next
stair); since then a move up from the ground is followed only from a launch or over a proven floor
(`VelocityStepUpTest`, which fails 6 times on the old rule, and checks that a launch shaved inside VelocityA's slack, a
shaved jump reset and a rise above the velocity over a proven floor still show the cut after them). The red team duel
found one more: a position left out right at the edge of a slime patch read the stone next to it (fixed, tested). The
replay's `plainFloor` now also reads recorded ice, packed ice and slime, as `BukkitMotionView` does (a slippery floor
gave 2 false flags on the vanilla duel before).

**Not judged:** ticks VelocityC cannot judge either (walls, ceilings, water, boats, a position left out); there
PredictionA and VelocityD judge. Requires more testing with a delayed AntiKB (Vape "Ticks",
Drip "Delay") on both a vertical and a horizontal setting.

## Red team (2026-12-20)

Attacks built from these checks (`docs/REDTEAM.md`, `MovementSimulation` duel, PredictionA and VelocityD judging
too), and what passes now:

| Attack | Before | Now | Caught by |
|---|---|---|---|
| Cut on part of the hits (Chance) | 0 (caught by PredictionA/B/D) | 0 % | PredictionA, VelocityB/D |
| Cut only when hit on the ground | 0 | 0 % | PredictionA, VelocityB/D |
| Cut behind a sneak tap in the knockback tick | without PredictionA: no flag from A/B/C/F | 0 % | PredictionA, VelocityD; B/F on a full floor |
| Jump reset with random jumps | every knockback reset | 20 % of knockbacks reset | VelocityI |
| Knockback Delay, rare long holds | 1 s on 4 % (39 ms per knockback) | 1 s on 0.8 % (7.7 ms) | KnockbackDelayC |
| Timer slow after the hit | 97 ms stretched | 9.7 ms (7.8 ms before #239; 93 ms before KnockbackDelayD) | KnockbackDelayD, TimerA |
| Sprint jump's 0.2 without a jump on high knockbacks | 7.3 % of the horizontal knockback (PredictionA caught it, B did not) | 0 % | PredictionA, VelocityB/F/D |
| Cut on HCF knockback, burning, self-punch | - | 0 % | PredictionA, VelocityB/D/F |
| Cut one or more ticks after the knockback tick, horizontal (2026-12-21) | without PredictionA: passed on ground hits (VelocityC skips the first air tick after the ground) | 0 % | PredictionA, VelocityD; VelocityH/J/C without it |
| Same, vertical (2026-12-21) | without PredictionA: passed (nothing followed the height) | 0 % | PredictionA; VelocityJ without it |

## Knockback the server really sends (2026-12-20)

Every check judges the `S12` the server sent, never a vanilla knockback. The only fixed numbers are the 0.1 below which
an axis is not judged, the jump motions (a knockback whose vertical equals one within 0.01 is left out of VelocityE/I,
now for every jump boost level the client may have, not only 0-2) and a sprint jump's 0.2. In the 175 traces of
`/mnt/project-files/traces` the test server's knockback plugin sends 0.435 up on the ground (263 of 1708 ground
knockbacks), 0.35 and 0.385 in other cases; vanilla's 0.36 shows 146 times.

- Fire, lava, cactus, falls: `attackEntityFrom` marks the velocity changed for every damage but drowning, so the
  tracker sends the server's own motion of the player, no knockback: (0, -0.0784, 0) on the ground (89 in the
  traces), after an arrow the server's decayed motion (`EntityPlayerMP` runs `moveEntityWithHeading` without input).
  The client takes it like any other: an axis under 0.1 is not judged, VelocityE/G/I count only knockbacks with 0.1
  horizontal, KnockbackDelay 0.1 either way, PredictionA/VelocityD set the motion exactly. Nothing is exempt while
  burning; during the hurt resistance a fire tick starts, a hit sends only its sprint part (0.5 along the attacker's
  look, 0.1 up), judged as sent. In lava B/F do not judge (a liquid in the sweep), VelocityD does.
- A Punch bow shot at oneself: shooter = target gives the knockback a random direction, Punch adds 0.6 per level along
  the arrow and 0.1 up, and the server keeps that motion (a melee hit's is taken back after its `S12`). One `S12` like
  any other.
- Legit, `KnockbackProfilesTest` (red team attacks at their vanilla setting, 5 seeds, every movement, velocity and
  knockback-delay check, no floor): a duel with sprint hits from the front, and an HCF fight (0.35 away / 0.435 up,
  half sprint hits, burning the whole time, a Punch II arrow at itself every 6 s): 0 flags. The simulator's world now
  records its stone border too; before, a large knockback into it looked cut (VelocityB/C/F/H at vanilla), and one
  VelocityB flag of that kind was half of `velocity-timer`'s catch at 94 ms before KnockbackDelayD.

## External review (2026-12-20)

A file-only review of `VelocityChecks`, checked against the code:

| Finding | Verdict |
|---|---|
| E/G never placed with one answer per tick | False: the `S12` is bracketed by a transaction right before it (same flush) and one right after; both answers come in one frame, so the knockback's tick is placed (`JumpTimingTest`, real traces). |
| A candidate with both axes blocked makes B unknown | By design: that tick may be the real one (a wall stopped it). With the brackets the window is one tick; VelocityD judges at walls. |
| An explosion blinds a whole round trip | False: only while the acknowledged transaction is the explosion's; VelocityD judges explosions. |
| Passes pay back a low-rate module's failures | Real in the code, no measured effect: a window is only significant at rates where failures outweigh the decay (`lowRateJumpResetModulesAreConfirmed`, same before and after). E/G/I now give no pass while the window fails. |
| Negative vertical knockback | False: VelocityA is one-sided (too little up); VelocityD judges falls. Since 2026-12-21 VelocityA judges falls too (next section). |
| Candidate eviction by the miss on both axes | Real, small: now by the lower single-axis miss, since a blocked axis leaves the other judged alone. |
| Replaced velocities, 16 in flight, jump + step, item end, death | False or by design (documented above). |
| False positives from jitter, loss, low FPS, 1.7, Fast Math | False: the window is between two answers, TCP keeps order, packets run before ticks, ViaRewind sends 1.8 positions, VelocityH's 1e-4 is above Fast Math's 3.7e-5. |
| Root per direction and magnitude, six calls per tick | Real: one pass gives both axes and each alone, the key directions once per tick, squared distances with one root per result (bit-identical). |
| VelocityE rescans its 50 outcomes | Real: counted as they enter and leave. |
| `cuts()` when VelocityF is off | False: it also finds the clear axes and sneak floors VelocityB needs. |
| Unused `sweep()`, ignored `returned.offer` | Removed; the ring is never full (the network thread empties it before every verdict). |

## External review (2026-12-21)

Five findings, each checked in the code before the fix:

| Finding | Verdict and change |
|---|---|
| (a) An `S12` with a vertical under 0.1, any velocity down included, is judged by neither A nor B | Real for falls (B only judges x/z). VelocityA now judges 0.1 and more either way. Down, a fall that is not the velocity fails both ways: no jump, step or gravity adds to the first tick's fall in open air. Proof: the column below as deep as the fall (`column`), no boat or minecart (`alone`), and every tick of the window in the air before and after (a floor stops the fall at once, and the landing tick may be the one that applied it). A velocity down that a later one may have replaced is judged only if it matched exactly, since a later one up looks like a fall cut short. VelocityB keeps its old proof. |
| (b) `VelocityHitChecks.baseline()` has no prior: rate 0 gives a tail of 10^-infinity and an infinite magnitude | Real: one hit in the knockback tick after none next to any knockback failed at once ("1 in 10^Infinity"). Prior of one hit in two ticks, as VelocityI's. Over a full window it moves the allowance by at most 0.6 percentage points (up at low hit rates, slightly down above 50 %). |
| (c) VelocityE/I set a magnitude the drain never used | Real, dead code: removed. They fail with weight 1, as documented. |
| (d) E/I verdicts carry acked 0 | Real, no effect today (they need no blocks): they now carry the tick's acked sequence like every other verdict. |
| (e) `KnockbackDelayChecks.smooth()` mixes clocks | Commented: it compares a write time with read times, which only adds gaps. Checking it showed the window ended at the newest flying, while a 1.8.9 client's answer comes before the flyings of the frame that ends a freeze. Fixed (knockback-delay.md). |

**Measured (a):** `VelocityDownwardTest` (12 cases, 1.8.9 client in open air over a floor):

| Case | main | now |
|---|---|---|
| Fall taken (0.4 down), 6 times | 0 failures | 0 failures, no flag of any Velocity check |
| Fall ignored (hovering or rising), faster fall (0.9 for 0.3), part of it (0.4 for 0.5), 4 each | 0 | 4 of 4 each |
| Standing, a floor within the fall, landing in the tick that applied it, a boat below, the server's own 0.0784 | 0 | 0 |
| Replaced in the same frame by a velocity up | 0 | 0 |

**Measured (b):** `VelocityHitChecksTest`'s fight, 10 seeds per cell, failures / violations, `main` then now:

| Module hits the knockback tick | 6 cps | 9 cps | 12 cps | 15 cps |
|---|---|---|---|---|
| 100 % | 1793/1783, same | 1736/1726, same | 1330/1320, now 1411/1401 | 27/25, now 38/35 |
| 80 % | 1116/1106, now 1114/1104 | 721/710, same | 28/22, now 29/23 | 0 |
| 60 % | 256/244, now 247/235 | 49/42, same | 0 | 0 |

Hands (200 sessions): 0 failures on both, worst 10^-3.25 before and 10^-3.26 now.

The landing case failed 4 of 4 in a first version that only checked the column (an air tick of the window, 0.36 down
over a clear column, was closer than the landing one): hence the rule that every tick of the window is in the air.

Corpus (242 traces) and simulator (305): no VelocityA change; the one fall judged on an archived cheat trace in the
first version was a player standing on a block in a trace without blocks (the replay counts unrecorded cells as air),
which the air rule now leaves out, as the plugin's world would. Red team, Grim benchmark and the packet fuzzer: see the
PR.

## Own attacks in the knockback tick (2026-12-20, review)

An own attack slows the client by 0.6 (sprinting) only when `attackEntityFrom` on its side returns true: for an
`EntityOtherPlayerMP`, not for a mob (false on the client) and not for an id it never spawned. Every `C02` used to
count (up to 4), so a swing and `C02` on an unknown id four times in the tick excused keeping 13 % of the horizontal
knockback (0.6^4). Now only attacks on tracked players count (boats and minecarts would count on the client but are
not tracked: no cut is allowed for them). `attacksOnUnknownIdsExcuseNoCut`.

## Many attackers (FFA, teams, 2026-11-30)

Several `S12` in one tick (attackers, rods, arrows) are kept in order; the client applies all of them in one frame and
the last one moves it, which VelocityA/B/F already judge (an earlier one that did not match is dropped). Up to
2026-11-30 only 8 velocities in flight were kept: with 3+ attackers on a high ping the oldest was dropped although
the client still applied it, and VelocityC then followed a knockback it did not know (simulator: `moved 0.906 in the
air where 0.147 follows`). Now 16 are kept, and a dropped one makes the ticks it may arrive in unjudged, like an
explosion. `severalAttackersInOneTickNeverFail`: up to 3 (8 at 150 ms + 250 ms jitter) knockbacks per server tick,
60 seeds x 3 key modes x 3 networks, 0 failures.

## Buffer

Per judged velocity: a failure adds `1 + min(1, missing blocks / 0.2)`, a pass removes `decay`. Defaults: threshold
2.5, decay 0.05, margin 0.0 (blocks of missing movement still accepted).

## Measured (synthetic, provisional)

`VelocityChecksTest`: a simulated 1.8.9 client on flat open ground (random keys, sprint jumps, sneaking, hits back in
the knockback tick, combos, one frame per tick) through 4 network profiles up to 150 ms + 250 ms jitter, 30 seeds x 120 s
each: **0 failures**. Clients keeping part of the knockback (60 s, 100 hits, 40 ms + 30 ms jitter):

| Horizontal / vertical kept | VelocityA failed / confirmed | VelocityB failed / confirmed |
|----------------------------|------------------------------|------------------------------|
| 0% / 0%                    | 92 / 91                      | 75 / 74                      |
| 50% / 100%                 | 0 / 0                        | 93 / 92                      |
| 80% / 100%                 | 0 / 0                        | 92 / 91                      |
| 100% / 50%                 | 95 / 94                      | 0 / 0                        |
| 90% / 90%                  | 97 / 95                      | 86 / 84                      |

The simulator is written from the same facts, so this proves consistency, not real-world accuracy. Traces without
blocks replay as open air, except for the walls the trace itself shows (2026-12-09, `replay/.../TraceHints`): a
position exactly 0.3 from a whole x or z means the box stopped on a block face there, and a box that reaches through
that face beside a cell the player touched it at is not clear, as the plugin's `BukkitMotionView` would see it.

## Real traces (2026-11-23)

The velocity tests of 2026-10-22 (settings requested, not confirmed afterwards) are now in the corpus as cheat traces,
replayed as open air (they hold no blocks): Drip Horizontal 0 (`velocity-drip-h0-alfa`, VelocityB 166 / 165, confirmed
after 1.8 s), Drip Horizontal 0 Delay 3 (`velocity-drip-h0-delay3-alfa`, VelocityC 82 / 81 after 1.8 s), Vape Kite
(`velocity-vape-kite-charli`, A 8 / 7, B 88 / 87, C 14 / 9), Vape H 0 V 100 Ticks 3 (`velocity-vape-h0-ticks3-charli`,
VelocityC 8 / 7 after 7 s) and Drip Legit (`velocity-drip-legit-alfa`, VelocityE). Vape H 0 V 0 (`(test3)022_Charli`,
VelocityB 170 / 169 after 8.5 s) and Vape Chance 50 H 60 (`(Test6)033_Charli`, B 83 / 82) are caught as well and
stay in `/mnt/project-files/traces/velocity/`. The legit velocity traces of the same day (`vel-legit*`, `LEGITCPS`)
flag VelocityB/C a few times offline because their walls and slopes are not recorded, so they are not in the corpus.

### Inferred walls (2026-12-09)

With the walls the traces show, several old "detections" turned out to be wall hits the plugin never judges: a
player knocked into a corner (`knockbackdelay-vape-25-75`, x = -22.7 and z = -25.7, moved 0 of 0.35) or stopped by a
wall in the air (`velocity-vape-kite-charli` VelocityC at x = -13.7, -14.7, -15.7). Baseline after: Vape Kite A 8,
B 75, F 74 (C 14 -> 0); Drip H0 B 89, F 102; Drip H0 Delay 3 C 63; `(test3)022` B 86, F 84; `(Test6)033` B 68, F 64;
the KnockbackDelay, Backtrack and Blink traces keep their own checks but lose the Velocity flags (all at walls). No
check was loosened; only the replay's view of the world changed.

## 1.9+ clients (ViaVersion, from 2026-12-21)

Judged by the same checks with each release's own rules as version branches (Grim-style), never switched off; only
flags (`CheckService.viaFlagOnly`). Facts and sources: `docs/CLIENT-1.9.md`.

- Motion cutoff 0.003 from 1.9 (0.005 for 1.8), by horizontal length from 1.21.5; the expected knockback and the
  sweep use it (`cut`, `cutH`).
- 1.14+ moves y, then the larger of x and z first: the box sweep widens the z range by the observed move.
- A sprint jump beside the edge of a ceiling may be lost: the step gets farther than the jump, so the client stays on
  the floor (before 1.14, 1.8 too), under the ceiling (1.14-1.20) or at the lowest height that gets it farther (1.21+),
  off the ground and with the jump's 0.2 along the yaw. An axis a block may have stopped is judged with that push too,
  except at the knockback's own height, where there was no jump
  (`ModernVelocityTest.jumpsLostBesideACeilingFailNothing`: one VelocityB failure in 10 to 40 fights with jumps before).
- 1.16.2+ holds a sneaking player at edges in the air too: an air tick with sneak is judged only vertically, and the
  sneak edge exemption in the knockback tick applies in the air.
- Skipped ticks (1.9-1.21.1): `TickGaps` per check. The knockback tick allows one move threshold more when the tick
  before is not proven adjacent, and an axis the idle drift explains (2 thresholds after drag and the sprint-jump
  boost) is not judged on its own. VelocityC, H and J follow only ticks `adjacentInOpenAir()` proves; unreported drift
  is added to their slack. VelocityG drops hits merged with an unproven gap.
- The first tick after soul sand under the feet (1.15+, up to half a block below them) is not followed: its motion was
  slowed x0.4. After idle ticks VelocityJ's floor must be plain everywhere the drift may have moved the start to (a
  client 0.013 over the edge onto ice kept 0.89 instead of 0.55).
- VelocityA (2026-12-22, a real 1.12.2 client in `docs/CLIENT-1.9.md`'s harness): knocked out of a cobweb the client rose
  0.018 of 0.36 and stood still after; the tick after, its position left out, was the closer one by its slack and lay
  outside the web. A miss needs the space of every tick the velocity may have arrived in to be clear.
- VelocityD (from #212): runs inside PredictionA, which predicts 1.9+ with the release's movement code
  (`docs/CLIENT-1.9.md`, "PredictionA and VelocityD"), never with a velocity put
  into a skipped idle tick (a knockback always moves the client past the threshold). `ModernMovementTest`: 0 legit
  VelocityD failures over 13 releases; a refused or 40 % knockback is traced to its share on every release tested.

Measured: `modernClientsAreJudgedOnTheirOwnRules` (1.12.2, 1.18.2, 1.21.5; 0/0, 80/40, 150/80, 300/200 ms; 10 seeds;
legit clients let go of the keys a third of the time and hold the yaw half of it): 0 legit failures. 1.12.2 skipped
35-46 of 2,400 ticks per run, 1.18.2/1.21.5 1-3. Confirmed at 1.12.2: 0/0 A 99 B 79, horizontal 50 % B 96, 80 % B 96,
vertical 50 % A 104; at 1.18.2/1.21.5 B confirms less often (36-50 per run), not explained yet.
The 1.8 baseline (`reducedKnockbackIsConfirmed`) is unchanged. The real 1.21.9+ trace (`ViaTraceTest`): 0 failures over
1,442 judgements; read as a 1.8 client it failed VelocityH 2 and VelocityJ 1, and a simulated legit 1.12.2 client read
as 1.8 failed B/C/J 10 times in one seed.

**1.21.9+ knockback (2026-12-22).** The client reads an entity velocity as an `LpVec3`: 15 bits of a scale shared by the
vector, so 0.385 arrives as 0.38497 (up to 6E-5 off for a normal knockback, `docs/CLIENT-1.9.md`). VelocityA-J, PredictionA and
VelocityD judge the rounded value (`LowPrecisionVelocity`; explosions stay exact). On the real 1.21.9+ trace VelocityD
judged one knockback and failed it before, and now judges 9 with 0 failures.

**A knockback under a ceiling's edge (2026-12-22, every version).** Two false failures in 2,397 simulated 1.9+ runs, both
also possible on 1.8.9:

- VelocityA judged the tick of the window closest to the velocity and only that tick's space. The tick that took the
  knockback may be another one, stopped by a ceiling. The space of every tick that may be it (each that did not go down)
  has to be clear now.
- VelocityB: a sprint jump in the knockback tick reached a ceiling with its 0.2 push, and the step ducked under it (0.2 up
  instead of 0.42), so neither the jump nor the ceiling was seen. A ground tick whose height is neither the jump's nor the
  knockback's own is swept with the jump's push.

`ModernMovementChecksTest.rareLegitKnockbacksFailNothing` (757 seed 82, 774 seed 153, 754 seed 142).

**Every push a 1.8.8 server sends, per release (2026-12-22, #384).** On a 1.8.8 server a 1.9+ client is only ever
pushed by an `S12` (hits, plugins, its own arrows; Via writes it as the release's packet, `LpVec3` from 1.21.9) or an
`S27` (Via writes the release's explosion packet, whose push the client adds to its motion on every release). Wind
charges, the mace's smash, shield knockback and knockback resistance are server mechanics of 1.9+ servers: here they
can only arrive as one of the two (item 4 of #384 covers Cryon on a modern server). `ModernVelocityTest` plays a 1.9+
client of 12 releases (with and without the 1.21.2+ tick end) through the checks the plugin registers for one
(`ModernMovementRig`, also KnockbackDelay from now): explosions every few seconds, two pushes in one server tick (a
second attacker's knockback or an explosion, which the client may take in different ticks), fights with a knockback
about every second, each `S12` between the plugin's transactions: 0 flags. Refused, partial, explosion-only, delayed
(Delay 1) and held knockbacks are flagged on every release. Red team per release (1.12.2, 1.21.1, 1.21.11):
`via-velocity-*` in `docs/REDTEAM.md`.

## Still needed

- A live test of the 1.9+ branches once the 1.9+ block view is fixed on live servers (blocks are blind for 1.9+
  clients through ViaVersion there, a lead thread fixes it; VelocityD and PredictionA need them).
- A live test of VelocityD with an AntiKB at a wall and in water.
- A live check of VelocityB/C next to walls (traces carry no blocks: offline every wall hit is a failure).
- Live check that the open-air test exempts enough on the HCF map (slabs and stairs under the feet are treated as
  unclear).
