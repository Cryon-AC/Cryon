# Criticals: CriticalsA, CriticalsB, CriticalsC, CriticalsD, CriticalsE

Code: `core/.../check/criticals/CriticalsChecks` (tick, attack and transaction listener); CriticalsE in
`core/.../check/criticals/CriticalsHop`, fed by PredictionA's engine (`PredictionChecks.drain`, main thread).
[1.7 clients via ViaRewind](../CLIENT-1.7.md) use the same position send rule as 1.8.9.
New checks only send alerts and write to `violations.log`.

A 1.8.9 server gives a critical hit when the attacker is not on the ground and has a fall distance above 0, both taken
from the attacker's own movement packets. Criticals cheats fake that state.

| Check | Fails | Targets |
|---|---|---|
| CriticalsA | a position packet within 0.03 blocks of the previous one, fewer than 20 ticks after it, next to an attack | Packets mode with tiny offsets (1.1E-5, 1.0E-6, NCP 0.11/0.1100013579/0.0000013579) |
| CriticalsB | a packet with `onGround=false` exactly at the height the player last stood at, coming down, next to an attack | Packets mode that returns to the ground height (0.0625/0, 0.0625/0/1.1E-5/0) |
| CriticalsC | while fighting, the median of the last 10 falls (way down after a jump) runs `margin` slower than real time and than the ground | Timer mode (Slinky slows the game on the way down after a jump, optional boost on the ground) |
| CriticalsE | an attack while the server sees a falling hop, when a packet in the hop's first 12 ticks misses every 1.8.9 input in height (strict prediction) | MiniJump/LowHop/Hop modes (motionY 0.1, 0.2, a jump cut short) and packet hops (0.0625/0.01, NCP 0.11/0.1100013579/0.0000013579) |
| CriticalsD | while falling, next to an attack: an attack and its tick's movement arrive apart, or the client answered without ticking, in at least 20 % of the last 40 such ticks, 1.5x as often as in the rest and 3 deviations above it | Packets mode as Slinky documents it: "entirely lag based", holds the packets while falling so hits count as criticals |

## CriticalsA: positions the client would not send

`onUpdateWalkingPlayer` sends the position only when the squared distance from the last sent position exceeds
`9.0E-4`, or 20 ticks after the last one (client reference M2). The comparison runs on the same doubles the packet
carries, so the rule is exact on the server. A teleport answer does not update the client's last sent position, so the
tracker starts over after a teleport, while one is unanswered, and while possibly riding.

## CriticalsB: back at ground height without landing

A client moving down onto a surface is stopped by it, and `onGround = isCollidedVertically && motionY < 0` is then
true. Coming down to exactly (1E-9) the height the player last stood at, within 1 block of that spot, with
`onGround=false`, needs the surface to be gone and the fall to end on that height by chance.

Exception found on a real trace (Drip, a server setback): a teleport sets the motion to 0, so the first tick after it
stays at the teleport height with `onGround=false`. The tick after a teleport answer is not judged.

A landing that moved less than the send threshold is reported without its position. A player who then sneaks at the foot
of a ladder is held there in the air, and the next position sent is the ground height, below the last one. That step is
the reported landing's, so it is no evidence.

## Attack window

A, B and D each keep their own evidence for up to 8 ticks, inclusive. A burst is dated by its last report. The next
attack in that window takes priority. If none follows, the report may still count for the preceding attack within
8 ticks. A check can fail only once per attack tick, even with multiple clicks or reports on both sides of the attack.
Each failure adds 2, so the second critical confirms (threshold 2.5). An attack without evidence for that check removes
`decay` (0.05). Evidence outside combat is only counted for `/ac info` ("out of combat").

## CriticalsC: slower ticks on the way down while fighting

Slinky slows the client's timer (the whole game, movement included) on the way down after a jump, so the player is
longer in the falling state that gives critical hits. Only the fall is measured: from the top of the jump (the last
tick before the first one going down) to the landing tick, divided by 50 ms per tick (1.0 = real time). The way up is
normal and would dilute it.

Time is the arrival time of the flying packets, capped by the client clock lower bound (write time of the latest
answered transaction) plus one transaction step (50 ms):
- arrival time is exact, but follows uplink holds and clumps (FakeLag, Clumsy);
- the clock runs in real time (the client processes packets every frame whatever its timer) and ignores uplink holds,
  but moves in 50 ms steps and jumps ahead when the server writes an extra transaction after a hit. Legit falls with
  hits showed 1.2 on real lag traces with the clock alone.

A slow timer stretches both; network effects rarely stretch both at once. Ground stretches in combat (at most the
last 40 ticks before a jump) are measured the same way. Once 10 combat falls are measured, each further one is judged:
it fails when `min(fall - 1, fall - ground) >= margin` (0.04), with the medians of the last 10 falls and ground
stretches, and twice the line's own noise ("The line's noise" below). Medians keep a lag spike or the vanilla slow-down
after a freeze (it hits the ground too) from failing it.
Weight 1-2, a passed fall removes `decay` (0.25).

**Frame rate (2026-12-22).** A tick runs in the first frame after it is due, so a fall of 6 ticks at 22 fps takes 6 or 7
frames of 46 ms, 8 % faster or 7 % slower than real time. The mean is right, but the median takes the more common one:
4 % slower, which confirmed a legit 1.7.10 player (packet fuzzer; 1.8.9 the same at 22-36 fps). A tick on time is late by
less than one frame however long the frames are; a slow timer comes later with every tick. So a fall whose ticks came at
most one frame late counts as real time. The frame time is read from the client's last 24 tick intervals: `k` and `k + 1`
frames, two narrow heaps a frame apart, the lower one at a multiple of that distance (the spread of the heaps adds three
deviations for the line's jitter). Without two such heaps (high frame rates, 40 or 60 fps, plain jitter) or with longer ones than
the frame limit's lowest setting gives (10 fps; packets held by a lag cheat) nothing changes.
The margin is the same. Simulated, 60 s of jumping and hitting, 40 sessions a rate, 6 ms of jitter: legit sessions with
a failure at 22 fps 37 before, 0 after; 28 fps 26 and 0; 34 fps 14 and 0; 0 at every rate from 12 to 240. Slowed falls:
0.8x is confirmed at every rate, 0.9x from 23 fps, 0.95x from 60 fps in every session (below that a fall of 0.95x is
within a frame of real time).

**Frame rate on a shaky line (2026-12-22).** Jitter near the frame time runs the two heaps into one, and a legit player at
22-45 fps with 18-25 ms of jitter was judged without the frame rule (packet fuzzer, vanilla seed 5000404, 32 fps). Three
facts are left when the heaps are not: two heaps `f` apart deviate by at most `f / 2`, so the frame is at least twice the
deviation of the 24 intervals; jitter is even to both sides, so a long tail (skewness 0.8 or more) is the odd tick of two
frames where most took one: a frame just under 50 ms; and a short tail (-0.8 or less) is the odd frame with two ticks: a
frame of `50 + deviation^2 / 50`. The fall may then be late by that frame. Below 11 ms of deviation (high frame rates up
to about 25 ms of jitter) and above 110 ms of frame nothing changes, and the margin is the same.
Simulated as above, 40 sessions a rate, sessions with a confirmed flag before and after:

| Jitter | 22 fps | 28 fps | 32 fps | 34 fps | 36 fps | 45 fps | after, every rate |
|---|---|---|---|---|---|---|---|
| 12 ms or less | 0 | 0 | 0 | 0 | 0 | 0 | 0 |
| 18 ms | 1 | 2 | 2 | 0 | 0 | 4 | 0 |
| 25 ms | 9 | 14 | 20 | 3 | 6 | 4 | 0 |

At most 1 of 40 sessions still has a single failure. The cost, share of 60 s fights confirmed before and after (40 a rate;
22, 28, 32, 36 and 45 fps, and 60, 100, 144 and 240 fps; boost 250 ms):

| Line | Legit | 0.95x | 0.9x | 0.8x |
|---|---|---|---|---|
| 22-45 fps, 12-25 ms | 7 % and 0 | 64 and 26 % | 99 and 97 % | 100 % |
| 22-45 fps, 35-50 ms | 50 and 6 % (nearly all at 22 fps) | 100 and 68 % | 100 % | 100 % |
| 60 fps and up, 5-25 ms | 0.2 % and 0 | 100 % | 100 % | 100 % |
| 60 fps and up, 35-50 ms | 25 and 1 % | 99 and 78 % | 100 % | 100 % |

`sim-criticals-timer-0.8` keeps its 56 flags. On such a line 0.95x (16 ms a fall) is mostly within a frame of real time.

**The line's noise (2026-12-23, #489).** A fall of 6 ticks is timed by its first and last packet, so 20-30 ms of jitter
moves it by 7-10 %, and the median of ten passes 4 % by chance. The next fall is judged on nine of the same ten, so it
usually confirmed. Jitter makes as many falls faster than real time as slower, so the falls below real time measure it:
16 % of the last 40 falls lie one deviation or more below it (with fewer than 16 falls the ways up of the last jumps are
read too). An excess of at least twice that deviation, about five deviations of a median of ten, fails with every fall,
as before. One over the margin that the noise could explain fails once per ten new falls, and only an excess under the
margin decays the buffer. The margin is unchanged.

The second rule is there because a timer writes the noise too: one that slows three falls of four and catches up in the
fourth passed for a line with jitter as long as such an excess never failed (review of #490).

Legit corpus fights with at least 12 falls, every client packet later by what a worse uplink adds (jitter of 20, 30 and
60 ms, two Wi-Fi lines, mobile, 0.3-3 % loss), 90 draws a line. The same fights with the falls slowed, and caught up on
the ground or in every fourth fall, on the same lines. Failed / confirmed:

| Replays | Before | #490 | Now |
|---|---|---|---|
| legit, 11,713 | 158 / 58 | 16 / 4 | 158 / 4 |
| 0.95x, 1,963 | 1,362 / 1,171 | 945 / 746 | 1,362 / 761 |
| 0.9x, 1,963 | 1,927 / 1,898 | 1,588 / 1,543 | 1,927 / 1,558 |
| 0.8x, 1,963 | 1,963 / 1,963 | 1,800 / 1,786 | 1,963 / 1,797 |
| 0.7x, 1,963 | 1,963 / 1,963 | 1,659 / 1,643 | 1,963 / 1,807 |
| 0.9x, every fourth fall 1.15x, 1,963 | 1,445 / 1,244 | 731 / 521 | 1,445 / 638 |
| 0.8x, every fourth fall 1.3x, 1,963 | 1,896 / 1,816 | 1,267 / 1,168 | 1,896 / 1,328 |
| 0.7x, every fourth fall 1.6x, 1,963 | 1,963 / 1,961 | 1,314 / 1,291 | 1,963 / 1,480 |

So on bad lines fewer slow timers are confirmed than before; every one that failed still fails. What 0.8x loses is nearly
all in one fight (151 of 166), which was on a very bad line already when it was recorded (Clumsy Lag 75 with 3 % drops):
a fall reads 0.6 to 1.5 there without any timer. On a calm line (1 and 15 ms of jitter) the timers with a fast fourth
fall are confirmed in 240 of 240 simulated fights.

**What stays open.** On bad lines a slow timer is confirmed less often within one fight than before #490: 1,797 of 1,963
at 0.8x (before 1,963), and 1,328 with a fast fourth fall (before 1,816). These are simulated lines; real traces of
fights over bad lines decide whether the rule stays or both changes (#490, #495) are reverted.

Drip FakeLag Static 200 with Flush has 1 CriticalsC flag instead of 4, and Drip LagRange 302 has 4 instead of 8: their
holds make falls shorter as well as longer, which is no timer.

## CriticalsD: attacks let through while the movement is held

Slinky's own documentation (docs.slinky.gg, Criticals) says the Packets mode does not change movement and is "entirely
lag based": it delays the client's packets at the right moment so hits register as criticals; "Maximum delay" is the
longest hold. The server takes the critical state from the last movement packet, so holding the movement while falling
(and after landing) and letting the attacks through makes every hit in the hold a critical.

Two 1.8.9 facts:
1. `clickMouse` runs in `runTick` shortly before the world tick that sends the flying packet. An attack is followed by
   its own tick's flying packet within a millisecond, with nothing in between: transaction answers are sent from the
   scheduled tasks at the start of a frame, before its ticks ("split" when an answer comes between, or the flying
   packet comes 25 ms + `margin` or more after the attack).
2. `runGameLoop` updates the timer, answers the transactions, then runs the due ticks. A client that answers more than
   a tick after its last flying packet ticks right after the answer ("silent" when the next tick's first packet comes
   25 ms + `margin` or more after that answer).

A frozen client answers in the frame that runs its late ticks, and a stalled uplink delivers the answer and the tick
behind it together. Lost packets do not: TCP holds everything after a lost segment until it is resent, which splits
ticks too (legit Clumsy Drop 4 %: 15 failures; delta002 bad wifi: 20 failures with a per-tick rule). So CriticalsD
compares: a tick in the air with a split or silent answer is "held"; the last 40 judged ticks in the air and the last
120 on the ground are kept (the ground starts from 1 in 10). A held tick in the air next to an attack (8 ticks, as A and
B) fails when at least 20 % of the air ticks were held, that is at least 1.5x the ground's share `g`, and the held ticks
are at least `n g + 3.5 n sqrt(g (1 - g) (1/n + 1/m))` of the `n` in the air (`m` on the ground), and, under 45 % held,
4 deviations at the share of all ticks together (below). Packet loss holds in the air and on the ground alike; a
lag critical only in the air. Not judged around teleports or riding. Attack evidence weight 2, threshold 2.5; an
attack without evidence removes `decay` (0.05).

**Falling, not in the air (2026-12-22).** The server only gives a critical on the way down, so a tick counts as "in the
air" above only from the first packet that came down until the landing; the way up is measured with the ground. Simulated
(40 runs of 60 s, held from the first falling packet the server got, confirmed before and after): half the falls held for
100 ms with the answers 2 and 27, a third of the falls 100 ms 10 and 37, 300 ms with the answers 12 and 34. Losses behind
the attack's segment (400 legit runs each), confirmed: 5 % 5 and 1, 8 % 24 and 18, 12 % 76 and 55. FakeLag traces that hold
in the whole jump weigh less here (Dynamic 300: 20 and 9 flags, LagRange 300: 3 and 1); the lag checks name them.

**Packet loss (2026-12-22).** Until then 20 ticks in the air, 25 % and the 1.5x alone. On a line that loses 5-8 % of
its packets 4-5 of 20 ticks in the air are split by chance while the last 40 on the ground hold less, which confirmed a
legit fighter (the live test's human bots; a loss per packet here splits a tick twice as often as Clumsy's). Simulated,
400 sessions of 60 s of jumping and hitting each, 1.12.2 and 1.21.4, confirmed: at 5 % loss 6 before, 3 after; at 8 %
49 before, 12-20 after; at 3 % and less 0. The window doubles and the deviations bound what chance can hold; the lower
share keeps the holds of 100 ms of the simulated cheat. Lag cheats without criticals (below), flags before and after:
Vape FakeLag Dynamic 300 18 and 20, Latency 300 11 and 1, Drip FakeLag Static 200 with Flush 6 and 1, LagRange 300 2
and 3; the other lag checks name them as before (`simulator/baseline.tsv`).

**The ground's share is a sample too (2026-12-22).** The deviations took `g` as the line's exact rate, from at most 40
ticks. On an unsteady line (the live test's PvP bots on `jitter` and `300ms`) it read 6-10 % by chance while the air read
28-35 %. The deviation is now that of the difference of two samples, 3.5 of them, over 120 ground ticks, and at
least 6 held ticks in the air. 297 legit bot traces on those lines, sessions with a failure: 6, none confirmed (before,
on 222 of them: 20, 7 confirmed). Simulated Slinky Packets, 100
fights each: holding everything for 100 ms with 3 % stalls is caught in 88 (before 90); 200 ms, and 100-300 ms by a 1.9
client, in all 100 as before.
With the way up counted as ground (above) a legit bot was confirmed again, twice in 340 traces: the ground read 7-9 %, the
fall 28-30 %. A ground share that is low by chance makes its own deviation too small as well. So a share under 45 % must
also be 4 deviations up at the rate of all ticks together (`LINE_SIGMAS`). The 297 traces: 0 failures, the highest 3.9
at 30 %. From 45 % on the first rule is enough: a 1.9+ client that holds every fall reaches 45-90 % but has hardly any
judged tick on the ground, so the second one missed all of its 100 ms holds. Simulated (400 runs of 60 s), confirmed
before and after: legit with 5, 8 and 12 % losses behind the attack 0.25, 1.5 and 2 %, now 0, 0 and 0.25; half the falls
held for 100 ms with the answers 63 and 58 %, with 3 % stalls 55 and 51 %, a third of the falls 100 ms 80 and 75 %; every
fall held, 1.9-1.21 clients included: as before.

Measured (2026-10-28):
- **Legit traces:** 0 failures. Closest: Clumsy Drop 4 % (alfa) fails at 20 % / 3x, delta002 bad wifi at 20 % / 2x.
- **Lag cheats without criticals** also hold more in the air in fights: Vape FakeLag Dynamic 300 (21 flags), Vape
  FakeLag Latency 300 (10), Drip FakeLag Static 200 with Flush (4), before the deviations of 2026-12-22.
- **Simulated Slinky Packets** (`CriticalsChecksTest.lagFight`, 60 s jump-and-hit, hold from the first falling tick):
  holding only the movement for 50-300 ms fails ~60 times a minute; holding answers too fails from 100 ms on (Max
  delay 50 is mostly invisible when everything is held). Uplink stalls on 8-20 % of ticks: 0 failures.

Idea: the frame-order argument is the same one BlinkA uses (an answer's place between flying packets dates it).

## CriticalsE: the hop before the critical is no 1.8.9 move

A 1.8.9 client leaves the ground only by a jump (0.42, Jump Boost), a step, knockback or a slime bounce, all of which
PredictionA's engine tries. Mini-jump criticals set a small `motionY` on the ground (0.1, 0.2), cut a jump down after a
tick or two (LowHop), or insert small hops as extra packets; all of them buy a fall for the next hit. Rule, per drained
tick:

- A hop starts at the first in-the-air packet after an on-ground one the engine followed (not after a teleport, while
  unknown or while the player may fly). Its fall distance is the server's: the sum of the downward moves since the
  take-off, cleared in water, lava, cobweb and on ladders.
- The hop is illegal when a packet in its first 12 ticks (a full jump lasts 12) misses the prediction strictly (state
  known, tolerance 1E-5, + `margin`) and in height (`|y - predicted y|` above the same limit). Horizontal misses
  (Speed) do not count.
- An attack of a tick whose server state is that hop, in the air with a fall above 0, fails CriticalsE once per hop.
  Weight 2, threshold 2.5: the second confirms. A critical hit after a legit hop removes `decay` (0.05).

Not the same as PredictionA: PredictionA fails the hop itself with or without a hit (its alert says "Fly", "HighJump"
or "LowHop"); CriticalsE names the hit it bought and only fails when a critical followed. Flag-only criticals
(NoGround) are GroundSpoofB; tiny offsets are CriticalsA; back at ground height in the air is CriticalsB.

Measured (2026-12-10):
- **Simulated** (`CriticalsHopTest`, 60 s walking with a hit on every falling tick): legit full jumps, jumps under a
  2-block ceiling and walking: 0 illegal hops, 0 failures (420 and 235 critical hits). Mini jump 0.1: 196 of 196 hops
  fail, 0.2: 147/147, packet hop 0.0625/0.01: 117/117, NCP 0.11: 117/117, LowHop (jump cut to 0 after 2 ticks):
  131/131.
- **Real traces** (`PredictionTraceTest`, the 119 corpus traces plus the 174 collected traces under `traces/`, with
  and without recorded blocks): 0 failures, thousands of critical hits judged (up to 709 in one trace). Only 4 hops in
  all traces had a strict height miss (Blink and KnockbackDelay cheats, a Velocity test), none followed by a hit.

Needs traces: a client's Criticals in MiniJump/LowHop/Jump mode (Vape, Drip, Slinky), and legit fights with jumping on
slabs, stairs and in water with blocks recorded.

## 1.9+ clients (from 2026-12-22)

The critical is still the 1.8 server's: in the air with a fall above 0, both from the client's movement packets. The
1.9+ client's own rule (charge above 0.9, not sprinting) only draws particles, so the attack charge plays no part. What
changes is what a vanilla client of the release sends (`docs/CLIENT-1.9.md`). Only flags (`CheckService.viaFlagOnly`).

- **A**: the release's move threshold (0.03, from 1.18.2 0.0002). A client that skips idle ticks (1.9-1.21.1; 1.21.2+
  before ViaVersion 5.13) still repeats its position after 20 ticks, but the ticks it ran without a packet are not seen.
  A step is therefore judged by time: within 450 ms of the last sent position on the client's clock (the write time of
  the latest transaction it had answered), or 450 ms by arrival with at most 20 packets between. A client that froze
  runs at most 10 ticks at once, so 20 ticks take at least half a second; packet criticals send their steps in one
  burst. With the threshold of 0.0002 an offset of 0.0625 or 0.11 is a real move there, which E judges.
- **B**: unchanged; a landing is the same collision and `onGround` on every release.
- **C**: not judged. A fall of a client that skips ticks has no exact length, and its timer is TimerA-C's.
- **D**: the same frame order (answers at the start of a frame, clicks before the tick's movement). An attack's
  movement packet may belong to a later tick after a skipped one, and an answer may be followed by skipped ticks: a tick
  on the way down is judged only where it is proven adjacent to the one before (`TickGaps`, a fall), and ViaVersion's idle
  filler is no tick. The ticks it is compared with need no proof: the way up, and the ground while the player slides on
  from its last sent move (`PlayerContext.slidOn`). One that was skipped after all only raises their share.
- **E**: PredictionA's movement code of the release (jump, step, cutoffs, climbing) predicts the hop.

Measured: `ModernCriticalsTest` (1.9, 1.12.2, 1.18.1, 1.18.2, 1.20.4, 1.21.1 and 1.21.4, with and without ViaVersion's
idle packets, 1.21.4 also with the tick end): legit fights with idle spells at 0 and 3 % loss, 10 seeds: 0 failures of
A, B and D; standing still between hits: 0 failures of A; packet criticals fail A or B, movement held for 100-300 ms
while falling is confirmed by D, on every release. `ModernCriticalsHopTest`: 13 releases walking, jumping and hitting
over uneven ground, 8 seeds each: 0 failures of E on 173-225 criticals a release; a 0.2 mini jump is confirmed on each.
Real trace (`ViaTraceTest`, a 1.21.9+ reach client): 0 failures of A, B, D and E.

## TimerA / TimerB overlap

- **Timer mode:** TimerB only sees the net balance, which the boost brings back towards 0, and TimerA allows up to
  550 ms of catch-up after a client fell behind, which is what the boost looks like. So Timer mode criticals mostly
  pass TimerA/TimerB and are judged by CriticalsC. Without boost TimerB also fails (correctly: the client is slow).
- **Packets mode:** if the cheat inserts extra flying packets (instead of changing the tick's own packet), each one is
  also an extra tick for TimerA, which then fails as well. That is correct (more packets than ticks), and CriticalsA/B
  name the cause. Real Slinky traces will show which way Slinky sends them; if TimerA alerts get noisy, they can be
  attributed to Criticals later.

## Measured (2026-10-24)

- **Strict default (2026-10-25):** margin 0.04. Largest judged excess on legit traces: 0.029 (legit-highping-200ms,
  25 min at ~200 ms), then 0.017 (Clumsy Lag 150). Other cheat traces without criticals: Vape KeepSprint 0.032 (no
  failure); the lag cheats Vape FakeLag Dynamic 300, Drip LagRange 302 and Drip FakeLag Static 200 with Flush also
  stretch falls and fail CriticalsC a few times (8, 7 and 2 flags; 7, 3 and 0 since the line's noise counts).
- **All traces:** 0 failures for CriticalsA and CriticalsB (exact rules, no margin).
- **Packet criticals added to real legit traces** (`CriticalsTraceTest`, before every ground attack, at most every
  50 or 300 ms): every critical fails A and/or B (0.0625/0/1.1E-5/0: A+B, 0.0625/0: B, NCP 0.11: A, 1.0E-6/0: A+B).
- **Simulated timer criticals** (`CriticalsChecksTest`, slow only on the way down): 0.95x and slower are caught with
  and without boost. A vanilla timer with jitter never fails (largest fall median 1.011).

Needs traces: Slinky Packets (delay 50 and 300, to confirm CriticalsD) and Timer (0.5x, 0.8x, 0.9x; boost 0 and 250), and legit fights with a
lot of jumping, on slabs/stairs, in water and with setbacks.
