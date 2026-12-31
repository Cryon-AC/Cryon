# Velocity (anti-knockback): VelocityE, VelocityG, VelocityI

A client that takes less of its knockback than the server sent, or takes it late, moves where vanilla physics cannot
lead: that is PredictionA's (`prediction.md`), which knows every block shape, liquid, ladder and web, judges every release
by its own rules, and names the share of the knockback that was taken. VelocityA, B, C, D, F, H and J judged the same
ticks with a model of open air and were removed ([removed.md](removed.md); how they worked is in the git history).

The checks here judge what the position alone does not show: jumps and hits timed by the knockback packet.

Code: `core/.../check/velocity/JumpResetChecks` (E, I; I's evidence in `JumpTiming`) and `VelocityHitChecks` (G), on the
network thread. Client facts:
`docs/reference/client-1.8.9.md` V1-V8. The tick a knockback came in is known because the plugin writes a transaction
right before and right after every `S12` for the player.

A module that slows a client's own hits less than vanilla (KeepSprint) is PredictionA's too (`input-rules.md`).

## VelocityE: jump reset modules (2026-11-23)

"Legit" velocity modes (Velocity Legit, Raven/LiquidBounce JumpReset) do not cut the knockback: they jump in the
tick the client applies it. `EntityLivingBase.jump` sets `motionY` to 0.42 and, sprinting, adds 0.2 along the yaw, so
the knockback's lift is replaced and the player lands sooner. Every coordinate is vanilla, so PredictionA accepts it.

What separates the module from a hand is the timing. The client applies `S12` at the start of a frame and runs the
tick right after; a module reads the packet and presses jump for that tick. A human cannot react inside 50 ms
(the hurt animation comes in the same frame as the knockback), so a hand hits the tick only by anticipating the
opponent's hit, and anticipation misses on both sides: some jumps come 1-3 ticks early (the knockback then lands in
the air), others too late (no jump at all).

- **Placing the knockback**: the plugin writes a transaction right before and right after every `S12`, so a knockback is placed in a
  tick only when the transaction before it was not answered before that tick and the one after it was answered by the
  end of it. Knockbacks whose window spans more than one tick, ticks that are not usable (teleport, riding, creative,
  death) and knockbacks whose vertical motion equals a jump's (0.42 + 0.1 per jump boost level) are left out. Also when the server gives
  that Jump Boost right after the knockback (`JumpBoostLaunchTest`).
- **Outcome** per knockback: *reset* when the player was on the ground before the tick and the tick's move rose by
  exactly a jump (both positions sent, not omitted); *early* when it jumped 1-3 ticks before; *none* when it stood on
  the ground and did not jump. Knockbacks in the air without an early jump say nothing and are not recorded, and one in
  the tick after a landing only counts for a player who does not jump at landings (from 2026-12-28, "Hands that press
  late" below).
- **Judged** at each reset over the last 50 recorded knockbacks: 18+ resets with at most `margin` (0) early jumps per
  reset fail. Weight 1, threshold 2.5, every other recorded knockback takes `decay` (0.1). Alerts only, ban-vl 0.
  O(1) per tick, fixed arrays; the 50-entry count runs once per knockback.

**Measured** (all 169 traces in `/mnt/project-files/traces`):

| Trace | Ground knockbacks | Resets | Early | VelocityE |
|---|---|---|---|---|
| `velocity-cheat-01` | 83 | 44-46 | 1 | 17 failed / 15 confirmed, confirmed at 100 s |
| Two Velocity tests (some hand jumps) | 48 / 67 | 7 / 4 | 7 / 2 | 0 |
| every other trace (legit, Backtrack, KB delay, ...) | up to 180 | 0-3 | 0-3 | 0 |

Simulation (`JumpResetTest`, 100 knockbacks per run on flat ground): a module jumping in half of the knockback ticks
fails; a human aiming at the tick with an error of -3..+3 ticks (300 seeds), and a near-perfect one hitting 60 % of
the ticks with 20 % one tick early and 20 % late (300 seeds), are never confirmed. With `margin` 0.05 the near-perfect
human was confirmed once in 300 runs, so the default is 0.

**Known risks:** a human who jump-resets at 40+ % and never jumps early in 50 knockbacks ("Hands that press late" below);
nothing in the traces comes close (most resets by hand: 7 of 48, with 7 early). No legit trace from a player who
practices jump resetting exists yet. A module that sometimes jumps 1-3 ticks early on purpose, or resets fewer than 18 of 50, passes. Wanted:
`velocity-legit-jumpreset` (a good PvP player jump-resetting on purpose for 2 minutes) and Raven's
JumpReset modules. A module that also jumps at random in fights is VelocityI's (2026-12-20).

## VelocityG: hits timed into the knockback tick (attack-reduce, 2026-12-08)

Code: `core/.../check/velocity/VelocityHitChecks`.

A hit on a player in the tick the client applies its knockback multiplies the knockback's x/z by 0.6 (V5), so
PredictionA accepts 0.6 per attack in that tick, and so it must: a hand clicking in a fight lands in that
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
- **Time to click**: a knockback whose frame gave the hand more than 100 ms is left out, and the baseline is raised by as
  much more time as the hand had in the knockback ticks than in the ticks around them ("Slow frames" below, 2026-12-28).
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

**Measured** on all 169 traces in `/mnt/project-files/traces` (1233 knockbacks in fights):
humans hit the knockback tick in 49.5 % of them against 50.4 % of the ticks around (no reaction spike, the model
holds). Worst trace 10^-1.0 (a Velocity test: 66 of 106 against 50 %); 0 failures. `CorpusTest`: 0 on every
trace.

Simulation (`VelocityHitChecksTest`, opponent hitting every 10-14 ticks, 2400 ticks):

| Module hits the knockback tick (when the hand would not) | 6 cps | 9 cps | 12 cps | 15 cps |
|---|---|---|---|---|
| 100 % | 178 / 177 | 172 / 171 | 144 / 143 | 0 (10^-5.3) |
| 80 % | 114 / 113 | 96 / 95 | 13 / 12 | 0 |
| 60 % | 17 / 15 | 19 / 18 | 0 | 0 |

Hands (200 sessions, 5-17 cps, click jitter, burst or pause 3-9 ticks after each hit): 0 failures, worst 10^-3.2.

**Longer windows (#248, 2026-12-22).** The red team of modern anti-knockback modes found the reduce module the one
that still held: every coordinate is vanilla, so PredictionA accepts it, and with 40 knockbacks a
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
one to rerun when it is at hand. Each window is the same test at the same
margin, so three windows at most triple the chance of a false flag per knockback (10^-6 each).

**Known risks**: none seen. A hand whose hits are locked to the opponent's hits within one tick (not possible within
50 ms) would fail. No attack-reduce trace and no live test yet. Wanted: `velocity-reduce-<client>` (an attack-reduce
or "hit" velocity mode in a 2-minute duel) and a legit high-CPS duel.

## VelocityI: a jump in the knockback tick far more often than in the tick before (2026-12-20)

Catches a jump-reset module that also jumps at random in fights, which VelocityE does not judge. A hand
jumps in the knockback tick only by anticipating the hit, and anticipation that hits the tick misses it by one about
as often; a module adds a spike in exactly the tick the client applies `S12`.

- **Observed** per knockback VelocityE places (same window, usable ticks, the height known: positions sent, or left out
  while the player stands on the floor of the last one; before 2026-12-23 a player hit while it stood still did not
  count, and `JumpTimingTest`'s module was never seen once its client left positions out as vanilla does): a jump in the knockback
  tick when the player was standing (on the ground after both moves before it), and a jump in the tick before when
  it was standing before that. A held jump key leaves the ground the tick after landing, so bunny hops count in
  neither (with them the share before reached 15-30 % in `MovementSimulation` and hid a module resetting every
  knockback). The last 100 placed knockbacks are kept in two byte rings.
- **Judged** at each exact reset with 20+ ground observations in the knockback tick and 10+ in the tick before: the
  share before, `p = (k+1)/(n+2)`, plus two standard errors, times 4 (`JumpTiming.PEAK`: a very good resetter with 60 % in the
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
walker, inventory and bunny hops). Traces (175): 0 on every legit trace;
A jump reset module (`velocity-cheat-08`, VelocityE 11 / 9) and another
(`velocity-cheat-01`) 0 (VelocityE's). Up to 2026-12-23 the first had 2 unconfirmed failures: a knockback the player
took standing still counted only when it jumped, so its 28 resets of 61 (46 %) looked like 28 of 47 (60 %).

**Known risks:** a module that resets under about 40 % of its knockbacks behind 12 %+ random jumps passes, as does one
that jumps in the tick before as often as in the knockback tick (which gives up the reset on those knockbacks). Wanted:
a legit trace from a player who jump-resets on purpose.

### By the client's own keys (1.21.2+, 2026-12-28)

A 1.21.2+ client sends its keys (`docs/CLIENT-1.9.md`; ViaVersion on this server), and the keys of a tick come before its
movement packet (decompiled 1.21.3 to 26.4). So the server sees the press itself, whatever the knockback did to the
position, and also a press that came too late to jump. A hand that misses the tick is late about as often as early; by
positions a late press looks like a player who did nothing, so only half of the misses count.

- **VelocityI** (`JumpTiming`) compares the presses in the knockback tick with those in the tick before **and the tick
  after** it (100 ms is too soon for a reaction, so a press there is anticipation that came late). A tick counts where the
  key was up before it and, for the knockback tick, the player stood on the ground. The limit is 3 times the share beside
  it plus two standard errors (4 times by positions).
- **VelocityE** counts a press up to 3 ticks after the knockback as a miss, like a jump that came early.
- A jump without the key is JumpB's ([jump.md](jump.md)); VelocityI counts it as a press.
- Every other client, and a 1.21.2+ one whose keys do not reach this server, is judged by positions as before.

**Hands, simulated on their own** (`JumpKeyDuel`, `JumpKeyTimingTest`: 300 knockbacks a fight, 200 fights a row; the hand
aims at every hit with a spread of 35, 50 or 80 ms around the tick's middle and a habit of 40 ms early to 40 ms late; or
it taps jump at every landing, or reacts 200 ms after the hit): 0 fights with a confirmed VelocityI or VelocityE. This
hand knows every next hit, also after a pause, which no player does. A spread of 30 ms has no VelocityI
failure either (3,600 fights, lowest chance 10^-5.4). At 25 ms the limit is reached: up to 3 of the 200 fights of a row
are confirmed, by either rule.

**Modules** (40 fights a row, hits every 10-12, 12-18 and 14-25 ticks): one that presses the key for all or half of its
knockbacks and jumps at random in at most one tick in 50 is confirmed by VelocityI in 40 of 40 at every rhythm, after 22
knockbacks (median) when it resets all of them in a loose fight and 90 at the slowest. Legit fights between walls, slabs,
ladders and explosions on the releases from 1.21.2 to 26.4 (360 runs, 38,856 jumps): 0 flags. On a real 1.8.8 server with
ViaVersion (`docs/LIVE-TEST.md`) a 1.21.4 bot with the module is confirmed at its 22nd knockback, and the legit 1.21.4
bots have no velocity flag. Requires more testing with a real 1.21.x client.

Players judged by positions: see "Hands that press late" below.

### Hands that press late, by positions (1.8.9 and every client without keys, 2026-12-28)

Simulated players who press a little late were flagged by both rules. Two causes, one in the rule and one in the
simulation (`JumpHandTimingTest`, hits at the times of recorded fights: about half come exactly 10 ticks after the last
one, as soon as the hurt time allows, the others after a pause of any length):

- **VelocityE took landings for timing.** A knockback of 0.36 lasts about as long as the hurt time, so in a long combo the
  player comes down in the tick right before the next hit. No jump is possible sooner, and a jump key that is held, or was
  pressed up to 100 ms early, jumps in exactly the knockback tick: a perfect reset, never an early one. A player who only
  held the jump key was confirmed in every simulated combo. Such a knockback now counts only once the player has come
  down 20 times in a row after a hit, without another hit in that tick, and did not jump at once (`QUIET_LANDINGS`): then
  it neither holds nor buffers the key. By the keys it counts where the key was up before the tick.
- **The simulated hand knew every next hit**, also after a pause of random length. A hand that keeps the beat of the combo
  and sees the other hits coming to within 50 ms is not flagged.

Fights with a confirmed flag, by positions (300 knockbacks each; the hand keeps the beat with a spread of 25 or 35 ms, sees
the other hits coming with the spread in the table, and is 25 ms early to 40 ms late):

| Player | VelocityE before | VelocityE | VelocityI |
|---|---|---|---|
| holds jump, a hit every 10 ticks | 100 of 100 | 0 of 100 | 0 of 100 |
| hand, a hit every 10 ticks | 1,733 of 2,000 | 0 of 2,000 | 0 of 2,000 |
| recorded hits, 50 ms after a pause | 3 of 2,000 | 0 of 2,000 | 0 of 2,000 |
| recorded hits, 35 ms after a pause | 13 of 2,000 | 2 of 2,000 | 2 of 2,000 |
| recorded hits, 25 ms after a pause | 53 of 2,000 | 15 of 2,000 | 111 of 2,000 |

Modules that reset all, 70 % or half of the knockbacks they can, recorded hits: both rules confirm 100 of 100. The recorded
module traces: `velocity-cheat-01` 17 failures instead of 21, confirmed after 100 s instead of 90;
`velocity-cheat-08` 11 as before. Every legit trace has 0.

**What a trace must decide:** how well a good player sees a hit coming after a pause. That is a guess in the table, and
the traces hold only one player who jumps at hits by hand (7 jumps in the knockback tick, 7 one tick early, 2 two ticks
early), who would never be flagged. Wanted: `velocity-legit-jumpreset` on 1.8.9 and on 1.21.x, a good player who
jump-resets on purpose in a real fight for 2 minutes. Count its jumps by ticks before the hit, for hits 10-12 ticks after
the last one and for the others. About as many early as exact ones: the rules stay. Fewer than one early jump per ten exact
ones after a pause: `MIN_RESETS` and `JumpTiming.PEAK` are too low for clients without keys.

### Slow frames, and several knockbacks at once (2026-12-28)

A 1.8.9 client handles all packets at the start of a frame and then runs the ticks that are due; the **first** of them
reads every click and key since the last frame, the others none. So the tick of a knockback is always a first tick. Under
20 fps, or after a frame that hangs, it holds the clicks of a whole long frame while the ticks beside it in the same frame
have no time for any, and a long frame also receives more knockbacks than a short one. An honest hand then hit and jumped
in the knockback tick far more often than beside it. `InputTime` now measures the time each tick had (from the last tick's
packet to its own):

- **VelocityG** raises the hit rate beside the knockbacks by the mean time of the knockback ticks over the mean time of the
  ticks beside them. A knockback tick with more than 100 ms is left out.
- **VelocityI** compares a knockback tick only with a tick beside it that had at least three eighths of its time, and
  multiplies its limit by how much more easily a hand finds the longer ticks. First by their time over the time of the ticks
  beside them. Then, where both are longer than 50 ms, by `x * sqrt(x)` for `x` = their mean over 50 ms: a hand whose error
  is 35-50 ms finds a tick of 67 ms 1.4-1.6 times more often than its neighbour, one of 77 ms 1.7-2.0 times
  (`JumpTiming.ease`).
- **VelocityE** counts a reset in such a long tick as that much less than one: at 13 fps 18 resets take about 34. It does
  not depend on jumps beside the hit, which a hand that is always 40 ms late does not make.
- Both do not judge a knockback tick with more than 85 ms for the keys: a hand finds it too easily.
- **Two ticks in one frame** count once for VelocityI, as the first, which read the keys. A client that skips idle ticks shows
  the second one only after a jump; leaving out just those frames hid the jumps beside the hit, so an honest hand looked
  like a module (1.12.2 at 12-13 fps: up to 94 of 200 fights confirmed).
- **A client that skips idle ticks** (1.9 to 1.21.1) sends nothing for them, which looks like a long frame. It answers a
  transaction in every frame that got one, so the last answer before the tick's own frame shows how long that frame was at
  most. VelocityG also left out every knockback with a skipped tick's hit beside it, so the hits beside the others were too
  few; now such a hit counts.

Three more, found in the same review:

- **Two knockbacks in one tick** (two attackers, or a plugin that sends its own velocity after the server's) were two
  resets for one jump. Now they are one.
- **A velocity that lifts exactly as a jump** (0.42) was left out, but in the tick of another knockback it still looked like
  a perfect reset, though the player never jumped. Its ticks are now left out as an explosion's are.
- **Hit again 1-3 ticks after a reset**, the reset counted as a jump that came too early for the second knockback, and one
  such miss clears VelocityE: a module hit in pairs was confirmed in 0 of 100 fights, now in 100 of 100.

Fights with a confirmed flag (`FrameDuel`: a client frame by frame, 300 knockbacks a fight):

| Honest player | Rule | Before | Now |
|---|---|---|---|
| 13 clicks a second, 30 / 27 / 15 / 12 fps | VelocityG | 18 / 22 / 39 / 40 of 40 | 0 of 40 |
| 13 clicks a second, 60 fps, 3 % of the frames 100-250 ms | VelocityG | 26 of 40 | 0 of 40 |
| the rhythm of seven recorded players, 60 fps, 3 % of the frames 100-250 ms | VelocityG | 62 of 140 | 0 of 210 |
| the same, 27 / 15 / 12 fps | VelocityG | 5 / 17 / 130 of 140 | 0 of 210 |
| jumps at the hits 30 ms late, 15 / 13 / 12 fps | VelocityI | 10 / 26 / 39 of 60 | 0 of 200 |
| the same on 1.12.2, 15 / 14 / 13 / 12 fps | VelocityI | 16 / 34 / 53 / 74 of 200 \* | 0 of 200 |
| jumps at the hits 40 ms late, 15 / 14 / 13 / 12 fps | VelocityI | 5 / 7 / 17 / 18 of 200 \* | 1 / 0 / 2 / 0 of 200 |
| the same | VelocityE | 25 / 28 / 39 / 27 of 200 \* | 0 of 200 |
| jumps at the hits 40 ms late, three knockbacks a tick | VelocityE | 65 of 100 | 0 of 100 |

\* With the 85 ms limit already in place, but not `ease` nor one tick a frame.

A module that hits in 80 % of the knockback ticks beside 9 clicks a second, or jumps in 60 % of them, is confirmed in every
fight at 60, 30, 25 and 20 fps and with 3 % hanging frames, as before (jumps also at 15 and 12 fps), also on a 1.12.2 client that stands still in 40 % of
the ticks (`SlowFramesTest`).

**Known risk:** a hand that clicks 4 or 6 times a second as evenly as a metronome (15 ms) while it is hit exactly every 10
ticks stays in step with the hits, and VelocityG confirms it in a fifth to a third of such fights, before and now. No
recorded hand is that even: with the rhythm of the recorded players 0 of 2,940 fights are confirmed.

## The knockback share in PredictionA's detail (was VelocityD, removed 2026-12-22)

PredictionA fails the same ticks; its detail names the share of the knockback that explains them. The section below
was written for VelocityD.

The older checks judged only in open air. VelocityD uses PredictionA's 1.8.9 movement engine (`MovementPredictor`), which
knows every block shape, water, lava, ladders, cobweb and the ground, so it judges where they had to stay silent:
knocked into a wall, along a wall, under a ceiling, in water, on stairs. 1.9+ clients from 2026-12-21 with their
release's movement code (see "1.9+ clients" below).

- **When** (also while flight is allowed or the client flies, since 2026-12-19): a tick PredictionA fails with the
  state fully known (three exact positions in a row, tolerance 1e-5), in
  which an `S12` for the player may have arrived (or certainly had), or up to 10 ticks after one the client took in
  full. Explosions (`S27`) count too since 2026-12-05 (see below).
- **How**: the tick is run again with every key, jump and sprint-hit count, but with only a share of the knockback:
  `motion = share x velocity`, the horizontal share h and the vertical share v apart ("horizontal 0 %,
  vertical 100 %" and the like), or, once the velocity was certainly applied, the packet dropped altogether (the
  motion the client had before). In the ticks after, the start's horizontal motion is scaled instead (a cut a few
  ticks late). Until a block clips it, a position is linear in the share: h is solved from shares 0 and 1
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
off; threshold 2.5, decay 0.05, margin 0.0 (missing share accepted). Alerts only.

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

## Modern servers (2026-12-31)

VelocityE, G and I judge 1.17+ clients on servers from 1.20 on as above: the knockback is placed in a tick by the
transactions `ModernOwnPlayer` writes around it, and 1.21.2+ clients send their keys to the server itself. E and I count
placed knockbacks, so with an attack charge between the hits they need longer fights than on 1.8.8.

Measured: `ModernServerKnockbackTest`, ten pairs of a server and a client from 1.18.2 to 26.4: honest fights 0 flags, a jump in
every knockback tick confirmed on each release that sends its keys. A real Paper: `LiveModernDuelTest` in
[LIVE-TEST.md](../LIVE-TEST.md).

## The probe (`velocity-probe`, default off, 2026-11-19)

`VelocityProbe` (platform): every `interval-seconds` (60, randomised ±50 %) a player standing on the ground in open
air (air in the two blocks above the head at all four box corners; no liquid, ladder, vine or web at the feet), out
of combat for 5 s (no damage dealt or taken), not sneaking, flying, allowed to fly, riding or dead, in survival or
adventure, gets `setVelocity(0, vertical, 0)` (0.15, a hop of about 0.2 blocks). It is an ordinary own S12, so the
transaction after it and PredictionA's whole model apply unchanged; nothing in the check knows it is a probe. An
anti-knockback that drops or scales every own velocity packet fails PredictionA outside fights, where no wall, combo or
hit back blurs it. Toggle in
`/ac menu` > Indstillinger. Native 1.8 clients only, never players with `cryon.bypass`. Requires more testing with
an AntiKB at vertical 0 and with legit players.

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
  horizontal, KnockbackDelay 0.1 either way, PredictionA sets the motion exactly. Nothing is exempt while
  burning; during the hurt resistance a fire tick starts, a hit sends only its sprint part (0.5 along the attacker's
  look, 0.1 up), judged as sent. PredictionA judges it in lava too.
- A Punch bow shot at oneself: shooter = target gives the knockback a random direction, Punch adds 0.6 per level along
  the arrow and 0.1 up, and the server keeps that motion (a melee hit's is taken back after its `S12`). One `S12` like
  any other.
- Legit, `KnockbackProfilesTest` (red team attacks at their vanilla setting, 5 seeds, every movement, velocity and
  knockback-delay check, no floor): a duel with sprint hits from the front, and an HCF fight (0.35 away / 0.435 up,
  half sprint hits, burning the whole time, a Punch II arrow at itself every 6 s): 0 flags.

## Without the seven rules

Measured on the red team's attacks and the recorded cheats before the seven were removed (2026-12-23): no attack is lost.
A trace without blocks gives PredictionA nothing to judge, so the old anti-knockback traces are
`pending` in the corpus.
