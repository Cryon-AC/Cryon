# Criticals: CriticalsC, CriticalsD

Code: `core/.../check/criticals/CriticalsChecks` (tick, attack and transaction listener, CriticalsD), `FallTimer`
(CriticalsC) and `FallFrames` (the client's frame rate).
[1.7 clients via ViaRewind](../CLIENT-1.7.md) use the same position send rule as 1.8.9.
New checks only send alerts and write to `violations.log`.

A 1.8.9 server gives a critical hit when the attacker is not on the ground and has a fall distance above 0, both taken
from the attacker's own movement packets. Criticals cheats fake that state.

| Check | Fails | Targets |
|---|---|---|
| CriticalsC | while fighting, the median of the last 10 falls (way down after a jump) runs `margin` slower than real time and than the ground | Timer mode (Slinky slows the game on the way down after a jump, optional boost on the ground) |
| CriticalsD | on the way down, next to an attack: an attack and its tick's movement arrive apart, or the client answered without ticking, far more often than in the other ticks of the same half minute (4.5 deviations) | Packets mode as Slinky documents it: "entirely lag based", holds the packets while falling so hits count as criticals |

Packet criticals (0.0625, NCP 0.11, 1E-5 offsets) send a second position in one tick, or one a client keeps to itself:
BadPacketsL (which drops the hit) and TimerA. A mini jump, LowHop or packet hop is PredictionA's, and a changed ground
flag GroundSpoofB's. CriticalsA, B and E judged them again next to a hit until 2026-12-24 ([removed.md](removed.md)).

## Attack window

D keeps its evidence for up to 8 ticks, inclusive. A burst is dated by its last report. The next
attack in that window takes priority. If none follows, the report may still count for the preceding attack within
8 ticks. D can fail only once per attack tick, even with multiple clicks or reports on both sides of the attack.
Each failure adds 2, so the second critical confirms (threshold 2.5). An attack without evidence removes
`decay` (0.05). Evidence outside combat is not judged.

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
stretches, and twice the line's own noise ("The line's noise" below). Medians keep a lag spike from failing it, and the
slow-down of vanilla's own timer after a freeze counts as real time ("After a freeze" below).
Weight 1-2, a passed fall removes `decay` (0.25).

**After a freeze (2026-12-25).** A frame of more than 1 s makes vanilla's own timer up to 20 % slow; it recovers by a
fifth per second (client reference M6). The ground is as slow as the falls, but its stretches are often from before the
freeze, and a player who jumps through a fight adds no new ones. A real client that froze for 4.4 s and fought from 2 s
after it failed with a median of 4 % over ten falls (first 15 %, then 11, 6, 5, 5, 2 %) on a 15 ms line; its ticks
follow the vanilla timer within 1 ms. So after a tick gap over 800 ms a fall and a ground stretch count as real time up
to the longest tick vanilla can have there (`FreezeDip`, which TimerB uses too): `50 / (1 - s)` ms, `s` at most
`0.2*freeze/(freeze+1s)`, whole for 2 s (the first clock sync comes within one, and holds for one) and then a fifth less
per second. A slower fall is measured against that tick. The margin is the same, and without a freeze nothing changes.
Simulated, 60 s of jumping and hitting with a freeze every 17 s, 30 to 240 fps, 1 to 30 ms of jitter, 600 sessions each,
failed / confirmed (0.9x and 0.8x: falls slowed by a timer as well):

| Freeze | Legit before | Legit now | 0.9x now | 0.8x now |
|---|---|---|---|---|
| none | 1 / 0 | 1 / 0 | 600 / 599 | 600 / 600 |
| 1.05 s | 380 / 304 | 0 / 0 | 600 / 599 | 600 / 600 |
| 2 s | 450 / 380 | 1 / 1 | 596 / 595 | 600 / 600 |
| 4.4 s | 474 / 425 | 0 / 0 | 599 / 591 | 600 / 600 |
| 30 s | 453 / 397 | 1 / 0 | 592 / 580 | 600 / 600 |

The three legit sessions that still fail have 30 ms of jitter.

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

**Below 10 fps (2026-12-30).** A computer that draws 5-9 frames a second runs two to four ticks in every frame, so a legit
fall comes a whole frame of 110-200 ms late and takes 7-40 % longer. Frames that long were taken for packets a lag cheat
holds. What tells them apart is how even they are: the intervals of drawn frames deviate by less than a tenth of a frame (2-7 ms
measured), the releases of FakeLag and LagRange in the real traces by 22 ms or more. So frames up to 210 ms (5 fps) that even explain
a fall as shorter ones do. Kit fights in the packet fuzzer (`kits`): 7 of 3,800 flagged before, 0 of 4,000 after. Falls at 0.6x are
confirmed at every rate from 5 fps, 0.8x at most of them; the traces of lag cheats and `sim-criticals-timer-0.8` keep every
flag.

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

**Reported from the second time on (2026-12-30).** One such excess is what chance makes: a legit client at 62 fps with
some jitter had a median of ten falls at 4 % (packet fuzzer, `/tick` seed 8000231), and a report costs rating points. From an
empty buffer the first one now counts without a report, and the next is reported with both in the buffer. What confirms,
and when, is the same as before. The corpus loses one report: the single unconfirmed one on a Drip FakeLag trace whose
holds move a fall by 15 % and more either way, which is no timer (below).

**What stays open.** On bad lines a slow timer is confirmed less often within one fight than before #490: 1,797 of 1,963
at 0.8x (before 1,963), and 1,328 with a fast fourth fall (before 1,816). These are simulated lines; real traces of
fights over bad lines decide whether the rule stays or both changes (#490, #495) are reverted.

Drip FakeLag Static 200 with Flush has no CriticalsC flag instead of 4, and Drip LagRange 302 has 4 instead of 8: their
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
ticks too, at any time; a lag critical only on the way down, the only part of a jump the server gives a critical in. So
`HeldTicks` compares the two: of the last 600 judged ticks (half a minute), how many more of those on the way down were
held than chance gives them of all held ones. The way up counts with the ground. A held tick on the way down next to an
attack (8 ticks) fails from 4.5 deviations and 6 held ticks on. Not judged around teleports or riding, nor a tick that
arrives right behind the one before it. Attack evidence weight 2, threshold 2.5; an attack without evidence removes
`decay` (0.05).

**Like with like (2026-12-26).** On a line with jitter or loss a tick without an attack shows a hold much more often than
one with an attack. Until then only ticks with an attack or a late answer counted, all in one share, the last 40 on the
way down against the last 120 others. A legit player who mostly hits from the ground compared ground ticks with attacks
to falls without any, which are held several times as often on any bad line: two legit bots of the live test were
confirmed that way (1.20.1 and 1.8.9, 300 ms with jitter and 3 % loss), "64 % of 14 ticks in the air, 9 % on the ground".
Now every tick counts, those with an attack and those without are each compared with their own kind (the
Cochran-Mantel-Haenszel statistic), and all are of the same time, because a line changes.

Measured, before and after:

| | Before | After |
|---|---|---|
| Legit, 9,000 simulated fights of 2 minutes on lines with jitter and loss, confirmed | 80 | 1 |
| Legit, as many on lines that turn bad and good again, confirmed | 2 | 4 |
| 93 legit bots of the live test, most on such lines, and the corpus's legit traces, failed | 0 | 0, highest 4.0 deviations |
| Movement held on every fall, 1.8.9 to 1.21.4, confirmed | all | all |

Vape's FakeLag Dynamic trace held as much on the ground as in its falls and no longer fails here; the lag checks and
CriticalsC name it as before. Requires more testing against a real lag criticals client.

Idea: the frame-order argument is the same one BlinkA uses (an answer's place between flying packets dates it).

## 1.9+ clients (from 2026-12-22)

The critical is still the 1.8 server's: in the air with a fall above 0, both from the client's movement packets. The
1.9+ client's own rule (charge above 0.9, not sprinting) only draws particles, so the attack charge plays no part. What
changes is what a vanilla client of the release sends (`docs/CLIENT-1.9.md`).

- **C** (from 2026-12-26): as for 1.8.9 where every tick ends with a packet. A client that skips idle ticks (up to
  1.21.1, or without ViaVersion's tick end) can leave out only the top of a jump: after a tick that fell 0.07 or more the
  next one falls at least as far or lands, so its packet is always sent. When the tick before the first one down may be
  missing, the fall is measured from that first one instead, a tick shorter. Ground stretches, ways up and the frame rate
  come only from ticks proven adjacent, and ViaVersion's idle filler is no tick. The margin is the same.
- **D**: the same frame order (answers at the start of a frame, clicks before the tick's movement). An attack's
  movement packet may belong to a later tick after a skipped one, and an answer may be followed by skipped ticks: a tick
  on the way down is judged only where it is proven adjacent to the one before (`TickGaps`, a fall), and ViaVersion's idle
  filler is no tick. The ticks it is compared with need no proof: the way up, and the ground while the player slides on
  from its last sent move (`TickSpans.slidOn`). One that was skipped after all only raises their share.

Measured: `ModernCriticalsTest` (1.9, 1.12.2, 1.18.1, 1.18.2, 1.20.4, 1.21.1 and 1.21.4, with and without ViaVersion's
idle packets, 1.21.4 also with the tick end): legit fights with idle spells at 0 and 3 % loss, 10 seeds: 0 failures of
D; movement held for 100-300 ms while falling is confirmed by it on every release. Real trace (`ViaTraceTest`, a 1.21.9+
reach client): 0 failures.

## Modern servers

C and D judge 1.16.2+ clients on servers from 1.20 on by the version branches above. A critical needs the same there: in
the air, on the way down. `/tick rate` below 20 makes the client itself tick slower, and neither rule can tell that from a
module, so they wait while the rate is not surely 20 for the client or the server's ticks are not 50 ms
(`TickRate.normal`).

Measured: the runs above with 1.20.6, 1.21.1, 1.21.11 and 26.4 servers (`SimClient.modern`): the same results. The
packet fuzzer with `/tick rate`, `freeze` and `sprint`, 600 seeds: 0 failures. A real Paper: `LiveModernDuelTest` in
[LIVE-TEST.md](../LIVE-TEST.md).

C there: falls slowed to 0.95x, 0.8x and 0.5x are confirmed on every release. Legit fights of 1.9, 1.18.2 and 1.21.4 with
the tick end, the last judged as 1.8.9 is, 400 of each a line, failed / confirmed:

| Loss | 1.9 | 1.18.2 | 1.21.4, tick end |
|---|---|---|---|
| 0.5 % | 0 / 0 | 0 / 0 | 0 / 0 |
| 1 % | 4 / 2 | 4 / 3 | 3 / 2 |
| 3 % | 97 / 35 | 99 / 32 | 106 / 37 |

So a line that loses packets costs a skipping client no more than one that sends every tick. C only alerts.

## TimerA / TimerB overlap

- **Timer mode:** TimerB only sees the net balance, which the boost brings back towards 0, and TimerA allows up to
  550 ms of catch-up after a client fell behind, which is what the boost looks like. So Timer mode criticals mostly
  pass TimerA/TimerB and are judged by CriticalsC. Without boost TimerB also fails (correctly: the client is slow).
- **Packets mode:** each extra flying packet is an extra tick for TimerA and a second position in the tick for
  BadPacketsL.

## Measured (2026-10-24)

- **Strict default (2026-10-25):** margin 0.04. Largest judged excess on legit traces: 0.029 (legit-highping-200ms,
  25 min at ~200 ms), then 0.017 (Clumsy Lag 150). Other cheat traces without criticals: Vape KeepSprint 0.032 (no
  failure); the lag cheats Vape FakeLag Dynamic 300, Drip LagRange 302 and Drip FakeLag Static 200 with Flush also
  stretch falls and fail CriticalsC a few times (8, 7 and 2 flags; 7, 3 and 0 since the line's noise counts).
- **Packet criticals added to real legit traces** (`CriticalsTraceTest`, before a ground attack, at most every 50 or
  300 ms): BadPacketsL or TimerA confirms every mode on every trace (2026-12-24, 14 traces, 13 modes: 364 of 364).
- **Simulated timer criticals** (`CriticalsChecksTest`, slow only on the way down): 0.95x and slower are caught with
  and without boost. A vanilla timer with jitter never fails (largest fall median 1.011).

Needs traces: Slinky Packets (delay 50 and 300, to confirm CriticalsD) and Timer (0.5x, 0.8x, 0.9x; boost 0 and 250), and legit fights with a
lot of jumping, on slabs/stairs, in water and with setbacks.
