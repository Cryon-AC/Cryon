# TimerA, TimerB, TimerC

Both checks run once per client tick (`PlayerContext.TickListener`, `core/.../check/timer/TimerChecks.java`). A 1.8.9
client on foot or riding sends exactly one flying packet per tick (client reference M1); the immediate `C06` answer to
a server teleport is not a tick (M4) and never reaches the checks, because `PlayerContext` does not raise a tick for
it. Only native 1.8.x clients are checked (1.9+ clients through ViaVersion skip idle flying packets).

| Check | Fails a tick when | Magnitude |
|---|---|---|
| TimerA | the client has run more ticks than 20 per second of its own clock allow, by more than `margin` ms | ms ahead beyond `margin` |
| TimerB | the client has run fewer ticks than 20 per second while it kept processing packets, by more than `margin` ms | ms behind beyond `margin` |
| TimerC | the lowest arrival offset against a 20 per second schedule has fallen more than `margin` ms (plus jitter share) since its anchor, beyond what the round-trip floor fell | ms lead beyond the margin |

Movement speed (water, ice, potions, sprinting) does not matter here: the tick rate is 20 per second in every case.

## Model

**Client clock lower bound.** The client answers a transaction no earlier than the server wrote it, and every flying
packet that arrives after that answer on the same TCP stream was produced after it. So
`clock` = the write time of the latest answered own transaction is a lower bound on the client's time at that tick.
It does not depend on how long the uplink delayed or clumped the flying packets, which is what separates network
clumping from real speed-up (design §5.E). Arrival time is an upper bound. Grim's `Timer` check uses the same idea
(its balance is clamped to the "player clock at least" from transactions).

**TimerA.** `tickTime` advances 50 ms per tick (minus a 0.1% allowance for client clock drift) and is clamped to
`clock`: a player cannot bank time by lagging, only as far behind as its transactions prove. A tick fails when
`tickTime` is more than `margin` ahead of the tick's arrival time; the failed tick is then not counted, so every extra
tick fails exactly once (a 2x timer fails 20 times per second, a 1% timer once every ~5 s).

A tick reaches the server at least one uplink delay after the client ran it, so a client that keeps its clock
has that much headroom before it fails. Half of the lowest recent transaction RTT is taken off `margin` to remove
most of it (the lowest RTT may rise by 2 ms per second, so a ping that goes up is followed slowly). This is what makes
a 1% timer or a 1-second burst at high ping visible sooner. The lowest RTT starts at 0 at join and rises the same
2 ms per second: right after join the downlink is full of chunks, so the first round trips can be seconds long while
the uplink is fast, and taking half of them off the margin flagged legit ticks (fixed 2026-11-28, see "Measured").
3 ms are added back for timing noise (1 ms from 2026-12-19, 3 since 2026-12-23): a client at 10 fps on localhost runs its ticks 49.95 ms apart plus a
little scheduling noise, and the live test's tabbed-out 10 fps bot failed TimerA twice by 0.04 and 0.06 ms. In the
simulator the cost is at most 0.5 s on any first alert.
The client reads its clock for the frame, which fixes the frame's ticks, and handles its packets after that. A pause in
between, on a loaded machine, lets a transaction prove a later time than the ticks have: the tabbed-out 20 fps bot failed
once by 0.29 ms over 1 ms (that a pause caused it is inferred). The frame length itself never does: the last tick a
frame runs is less than one tick late. Simulated at 10-20 fps on a 0.6 ms line, 1.01x is confirmed about as fast at 3 ms as
at 1 (at most about 1 s later on average), and the red team's timer and tickbase rows do not move. Pauses up to 15 ms can
still fail a tick now and then (2 in 200 min at 10 fps). This rests on a bot and a simulation; no real trace shows it.

The vanilla timer (`Minecraft.Timer.updateTimer`) never runs more than one tick per 50 ms of its own clock, except that
after a stall it runs up to 10 missed ticks in one frame. That frame first processes the queued packets (and answers
their transactions), so the clamp is raised at the first catch-up tick. The time the clamp gave back, at most 550 ms
(10 ticks plus the fraction the timer carries), may be spent by the catch-up ticks of that same frame when they would
otherwise fail. The frame is over at the next answered transaction or after 10 ticks; what is left of the grant then
lowers the frame's last tick to the clock the frame proved (see "Sharpened 2026-12-05"). Neither ever goes below
`clock`. Lagging on purpose to earn this allowance
costs exactly the time it gives back.

**TimerB.** A balance gains the progress of `clock` between two ticks and loses 50 ms per tick plus a 0.5 ms leak (a
client up to 1% slow is tolerated: clock drift). The time between two ticks counts at most 150 ms, so a gap with no
ticks at all (death screen, world loading, a frozen window) adds at most two ticks' worth; answers that waited on the
line count in full when they come (see "Queues on the line"). A tick that follows time with the
camera on another entity (`S43`, spectator mode) gains at most one tick's worth: the client ran its ticks there
without sending them (M1), so only that tick is proven (2026-12-21). The balance starts at, and never goes below,
−150 ms, deeper by what may be waiting on the line. The check judges the lowest balance over the last 150 ms of arrival time: when the clock jumps
and the ticks the client ran meanwhile arrive in the same moment, the spike is gone before it counts, while a slow
client stays up.

After a tick gap over 800 ms (a possible client freeze over 1 s) the vanilla timer may run slow for some seconds and
lose up to 1 s in total (client reference M6): each clock sync across a freeze moves `timeSyncAdjustment` at most a
fifth of the way to zero, and it recovers a fifth of the way back per second. Each such gap grants 1 s (at most 2 s
banked, for 30 s) that absorbs positive balance, but only on ticks less than 500 ms apart (a client ticking every
half second or slower is a slow timer, not a dip), and per tick at most twice what a client slowed by that modelled
dip loses (20% after one freeze, fading by a fifth per second). So a slow timer switched on right after a freeze is
no longer hidden by the whole second. Found on a real trace (Vape Backtrack test, 5.5 s freeze, then 6 TimerB
failures); the simulator models it.

The margin applies in full only while a freeze allowance is alive (30 s after a freeze). Otherwise a tenth of it
(30 ms by default, a third until 2026-12-04) is used: without a recent freeze, legitimate balances stay far below that (largest on the
corpus: −10 ms; 0 failures on all 295 traces down to 30 ms; simulator: 0 failures down to 15 ms). Slow timer is low weight (design §5.E); it is also what a badly lagging
client looks like.

**TimerC (added 2026-12-09).** TimerA has to wait until the extra ticks are ahead of their *arrival* time: a 1%
timer at 300 ms ping needs about 40 s. TimerC watches the drift instead. `offset` = arrival time minus the tick's
place in a 20 per second schedule (49.95 ms per tick, the same 0.1% drift allowance as TimerA). For a client keeping
real time that is its start time plus the uplink delay plus how late its frame ran the tick: all non-negative
extras, so the lowest offset over a few seconds is flat even at high jitter, and lost ticks only raise it. A timer
client's floor falls by its speed-up (1% = 9 ms per second).

- Epoch: starts at join and after every tick gap over 400 ms (a frame over 500 ms may have lost ticks; the step up is
  then forgiven). The anchor is the lowest offset over the epoch's first 3 s; after that it follows every rise of the
  lowest offset over 8 s (the timer dip after a freeze, drift allowance, a missed lost-tick step are not banked).
- Continuous anchor (2026-12-19): a second anchor that no tick gap resets. It starts when the first epoch anchor is
  complete and follows rises of the 8 s floor only once the latest gap is 3 s old (a gap empties the windows, so the
  floor right after it rests on a few samples). Its lead is reduced by every extra tick it already failed. The lead
  judged is the larger of the two; while an epoch is still anchoring only the continuous one counts.
- Lead = carried + anchor − lowest offset over the last 3 s − how much the lowest round trip fell below its own
  anchor (same rules). A shorter uplink (congestion clearing) lowers both floors, so it is not a lead; a timer lowers
  only the offset. What an epoch proved (never below 0) is carried into the next one.
- The round trip may only be forgiven as far as the offsets fell with it, plus the spread allowance below
  (2026-12-21): a shorter downlink, or answers held and released, lower only the round trip, and the anchor's round
  trip is lowered to match, so that fall is not kept as credit for the rest of the session. The cut is taken with the
  floor including the newest tick, which was sent after the newest answer.
- Pairing (2026-12-21): the lead is judged at a tick with a new answer, from the floor of the ticks before it against
  the round trip of that answer, which was sent after them (TCP keeps the order). A tick without a new answer is not
  judged; it passes with the next judged tick, so the buffer still decays once per tick whatever the answer cadence
  (`timerCBufferDecaysPerTickWhateverTheAnswerCadence`: 300 clean ticks take 0.6 off at 60 and at 4 fps alike). Judged against the answer before it, a tick could be up to a tick ahead of the round trip's fall when a
  congested uplink cleared at once.
- Fails when the lead exceeds `margin` (20 ms) plus 0.3x the uplink spread (average offset above the floor, 10 s), at
  most +60 ms; a client adding jitter on purpose buys at most that. Each failure counts one extra tick (−50 ms), so
  every extra tick fails once. Ticks TimerA already failed are not counted at all: TimerC reports only what TimerA
  has not caught yet, never the same tick twice.
- Frame phase (2026-12-19): each anchor's lead forgives the frame-phase room it may carry beyond the margin (see
  below): 30 ms at 20 fps or less, nothing at 60 fps or more.
- Fixed memory (five 256-entry ring buffers, 32 answer gaps), no allocation per tick.

**Measured 2026-12-09.** Legit: 0 TimerC failures on all 295 corpus and project traces; the largest lead on a legit
trace is 7 ms (`legit-player-02`; `legit-highping-200ms-25min` 2 ms, `legit-delta002-badwifi` 0 ms). Simulator: 0
failures on all 10 profiles x 3 clock rates x 5 seeds x 10 min; largest lead 41 ms at 300 ms ± 200 ms uniform jitter
(margin there 20 + 60 ms), 31 ms at 8 fps (2026-12-19 after the frame-phase allowance: 37 and -19 ms). Uplink congestion of 300 ms rising and clearing without a tick gap (alone or
both ways): 0 failures (`congestionClearingIsNotALead`).

Simulator, TimerA and TimerC together (`slowSpeedUpIsDetectedByTimerC`), timer after 1 min of legit play, worst of 5
seeds, seconds to first alert / first confirmed, TimerA alone confirmed in brackets:

| Profile | 0.5% | 1% | 2% | 3% | 5% |
|---|---|---|---|---|---|
| 20 ms, 60 fps | 10.4 / 52.4 [52.4] | 4.7 / 17.9 [17.9] | 2.4 / 8.5 [8.5] | 1.7 / 5.7 [5.7] | 1.2 / 3.4 [3.4] |
| 150 ms ± 80 | 16.1 / 76.1 [76.1] | 6.9 / 18.2 [29.7] | 4.0 / 8.8 [15.4] | 2.5 / 5.5 [10.4] | 1.4 / 3.7 [6.3] |
| 300 ms ± 200 | 26.5 / 45.9 [105.4] | 13.7 / 24.8 [50.6] | 7.7 / 13.2 [26.5] | 5.6 / 8.3 [18.9] | 3.6 / 5.4 [10.7] |
| 30 fps, freezes | 138.9 / – [–] | 79.1 / 213.3 [213.3] | 49.9 / 86.7 [86.7] | 17.1 / 21.6 [21.6] | 14.0 / 17.3 [17.3] |
| 8 fps, freezes, jitter | 65.8 / 155.7 [155.7] | 38.4 / 49.6 [49.6] | 7.0 / 38.2 [38.2] | 5.3 / 23.9 [23.9] | 4.1 / 6.7 [6.7] |
| long freezes 1-8 s | 109.5 / – [–] | 21.2 / 91.9 [91.9] | 28.9 / 34.9 [34.9] | 11.6 / 15.7 [15.7] | 8.3 / 11.0 [11.0] |
| uplink stalls | 10.4 / 63.3 [63.3] | 5.3 / 22.6 [22.6] | 2.5 / 12.2 [12.2] | 1.9 / 7.5 [7.5] | 1.2 / 4.5 [4.5] |
| downlink stalls | 10.4 / 62.8 [62.8] | 4.4 / 23.4 [23.4] | 2.2 / 11.0 [11.0] | 1.9 / 7.5 [7.5] | 1.0 / 4.5 [4.5] |
| server lag spikes | 13.8 / 54.9 [54.9] | 4.4 / 18.9 [18.9] | 2.4 / 9.2 [9.2] | 1.6 / 6.1 [6.1] | 1.1 / 3.6 [3.6] |
| death screens, everything | 131.6 / – [–] | 39.0 / 225.4 [225.4] | 15.0 / 115.7 [115.7] | 11.4 / 37.1 [37.1] | 9.6 / 16.5 [17.7] |

First alerts come about twice as early everywhere; confirmation is faster at high ping and jitter (1% at 300 ms:
50.7 -> 23.6 s; 2% at 150 ms: 15.4 -> 8.5 s). At low ping TimerA confirms the same ticks first (TimerC skips them). A
1% timer gains one extra tick per 5 s, so confirming 3 of them takes ~15 s whatever the model. Frequent freezes still
slow it down: the vanilla timer dip after a freeze over 1 s raises the floor for several seconds. Table updated
2026-12-19 (continuous anchor): uplink stalls 0.5 % 20.5 -> 9.4 s and 1 % 9.4 -> 5.3 s to the first alert, death
screens 1 % 52.9 -> 39.5 s; death screens 3 %/5 % confirm 2.7 s/0.6 s later (34.4 -> 37.1, 15.9 -> 16.5). Table
measured again 2026-12-19 with the frame-phase allowance and the simulator's shared same-moment delay (see below).

**Short gaps (2026-12-19).** Before the continuous anchor a client with a tick gap over 400 ms every < 3 s (a short
Blink, or a timer that holds its packets now and then) was never judged by TimerC: every gap started a new epoch
whose 3 s anchor phase never ended. `TimerChecksTest.shortGapsDoNotHideATimerFromTimerC` (450 ms hold every 2.5 s):
before: no TimerC failure at all; now 1 % at 20 ms first alert 3.8 s / confirmed 17.3 s, at 150 ms 7.0 / 18.2 s,
2 % 2.1 / 4.5 s (with the frame-phase allowance: 1 % 5.0 / 17.3 s and 8.6 / 20.5 s, 2 % 2.3 / 8.3 s). The same holds without a timer: 0 failures on all legit profiles. Real traces (352: corpus, archive,
project traces): TimerC failures exactly as before (only timer and FakeLag cheat traces), largest legit lead 7 ms.

**Frame phase: alt-tab and FPS caps (2026-12-19).** The live test's tabbed-out bot (10 fps, `Display.sync`) failed
TimerC once ("ticks 40 ms ahead of schedule over 23 s", main build 801 and PR #334); `main`'s TimerC did the same in
the simulator. At a steady frame rate every tick runs the same time late behind its slot (the phase, up to one frame
interval, at most a tick), and the offset floor carries it. A frame slightly late runs one extra tick almost on time
(a dip of the floor by up to the phase), and a frame two intervals late restarts the schedule with a new phase. So the
floor can fall by up to the phase room once, which looked like a timer. The room is `gcd(frame interval, 50 ms)` in
practice: 50 ms at 20, 10 or 5 fps, 25 at 40 fps, 16.7 at 60, 30 or 15 fps, so only 20 fps and below exceed the 20 ms
margin.

The room is measured from the transaction answers: a 1.8.9 client answers at the start of a frame, before that
frame's ticks, so an answer from a frame that ran no tick arrives at least one frame interval before the next tick.
The room is the shortest of the latest 32 such answer-to-tick gaps over 15 ms; after 2 s (and 10 answers) without any,
it is a whole tick: every frame runs a tick (20 fps or less), or the frames are phase-locked to the server's ticks
(unknown, so the safe side). A 1.7 client answers inside the tick, so it always gets a whole tick. Each anchor forgives
the highest room over the time its floor came from (the epoch's first 3 s plus 2 s, or the 8 s before a rise plus
2 s) minus the margin. A timer gains that once on the continuous anchor (it never rises again under a timer); an epoch
carries its lead after the allowance, since a legitimate phase can move again after every gap.

`TimerChecksTest.steadyLowFpsWithHitchesIsNotATimer` (10/20/30 fps steady, 20 ms and 150 ± 40 ms, hitches 0.3/s up to
600 ms, 8 seeds x 5 min): before 1-2 TimerC failures on several seeds (lead up to 47 ms), now 0 (largest lead after the
allowance 10 ms). `tabbingOutAndBackIsNotATimer` (60/144 fps, tabbed out to 10/20 fps for 2-30 s every 45 s, 6 seeds x
10 min): 0 failures (16 ms). On real traces the room is 15-25 ms for most players (high frame rate), 25-45 ms on a few
(lag cheats holding answers, a few slower clients). The simulator now gives packets sent in the same moment (a frame's
answers and ticks) one network delay, as TCP does; with the old per-packet jitter an answer and the tick behind it
could be torn apart by up to the jitter. Cost on the tables above (main's check with the new simulator -> now, first
alert): 20 ms 60 fps 0.5 % 8.3 -> 10.4 s, 1 % 3.9 -> 4.7 s; 300 ± 200 ms 1 % 11.4 / 22.6 -> 13.7 / 24.8 s; long
freezes and death screens 0.5 % 53 -> 110 s and 89 -> 132 s; every other confirmation unchanged. Real traces:
`timer-vape-1.01-200ms` 4 -> 3 TimerC failures (TimerA 11 unchanged), `fakelag-vape-latency300` 1 -> 0,
`sim-bypass-tickbase-charge` 1 -> 0 (TimerA 25 unchanged). Red team (timer, tickbase): holes unchanged.

**External review (2026-12-20).** Twelve findings on `TimerChecks`, each checked against the code, the simulator and
the red team:
- Unset epoch anchor handed to the continuous anchor (§1): cannot happen. An epoch opens at a tick that comes over
  400 ms after the previous one, and a tick more than about 50 ms after the previous one never fails TimerA (`tickTime`
  is at most the previous arrival plus the margin), so that tick sets the anchor. The handover now also waits for a set
  anchor. The same holds for "a tick after a gap that fails TimerA skips the epoch break" (§11).
- 30 s of full TimerB margin after join (§2): needed. The 1.8.9 timer runs slow after the loading frame
  (`timeSyncAdjustment`); with the full margin for 10 or 20 s instead, or the calm margin at once, legit simulator
  clients fail TimerB (150 ± 80 ms, 30 fps with freezes, ideal). Cost: a slow timer switched on at join is caught
  after 12 s at −10 % (3 s after a calm minute). New red team attack `timer-slow` (from join, 120 s): 1.16 % slower is
  the strongest unflagged setting, 1.23 % is caught.
- Dip escalation by repeated gaps (§3): a gap counts only over 800 ms, and a hold that long is caught by BlinkB (red
  team `blink`: 171 ms every 2 s is the largest unflagged hold). New attack `timer-slow-blink` (a slow timer behind
  holds of any length and period): 1.17 %, the same as without holds. A pause in which the frames stop loses its ticks
  in vanilla as well, so it is credited at most 150 ms whatever the dip.
- Spread margin (§4): by design, a margin on the lead (not per tick) of at most 60 ms, bought with that much jitter.
- High frame rates (§5): the room is an upper bound from answer-to-tick gaps. A fast client whose ticks are
  phase-locked to the server's transactions, with the answers under 15 ms before the tick, gets a whole tick: at most
  30 ms of lead, once. On real traces the room is 15-25 ms for most players. Falling back to older gaps (the suggested
  fix) brings back the alt-tab false flag (those gaps are from the frame rate before tabbing out), and the packet
  timing of a 20 fps client and a phase-locked fast one is the same. A 1.7 client answers inside the tick and gets a
  whole tick on purpose.
- No reset on death, respawn or teleport (§6): the checks model the client's clock, which none of those touch (a dead
  player keeps ticking, a teleport answer is not a tick), and a catch-up grant already ends with its frame. A reset
  would let a cheater clear TimerB/C evidence by respawning.
- One `grantClock` for 32 grants (§7): a grant is only made when the frame changes, after all older ones are settled,
  so at most one is live. `takeExcessTick` (§12): single writer, read right after its flying packet on the network
  thread; other readers use `excessTicks` (cumulative).
- 1 % slow band and 0.1 % drift allowance (§8): by design (the vanilla clock sync wobbles); confirmed by `timer-slow`.
- The first tick gap was measured from 0 when the ticks before the first answer were skipped (§9): fixed, harmless
  before (the first tick only starts the checks). `Math.pow` runs only while a freeze allowance absorbs, `String.format`
  only on failed ticks (§10).
Corpus, simulator baseline and the timer/TickBase red team lines unchanged.

**Pulse and balance timers (2026-12-19, review).** Balance banking (lag first, spend later) is closed by the clock
clamp: a tick only counts against the transaction clock it could have seen, and catch-up is granted only in the frame
that answered the transactions. What is left is TimerA's irreducible headroom, about 50 ms + RTT/2 + jitter (about 4
ticks at 150 ± 80 ms), which a pulse timer can spend once per slow phase. `pulseTimersFailEveryFastPhase` (lowest of 5
seeds, extra ticks / TimerA failures / TimerB failures): 2x for 1 s then frozen 1 s: 1,800 / 1,309 / 0; 1.5x 2 s then
0.5x 2 s: 900 / 696 / 632; 1.5x 0.5 s then 0.95x 4.5 s: 180 / 53 / 0; 3x 0.25 s then 0.33x 0.75 s: 1,800 / 841 /
462. Every fast phase beyond the headroom fails TimerA; TimerB catches most slow phases. Tick-skip (pause, then a
burst on a hit) is TickBaseA/B's; held packets are the Blink family's.

Real traces: `timer-vape-1.01-200ms` 4 TimerC failures (beside TimerA's 11), `timer-drip-5.0-steps-200ms` 4,
`timer-vape-slow-to-10` 2. Three FakeLag traces fail once or twice (`fakelag-drip-static200`, `fakelag-vape-latency300`,
`fakelag-vape-dynamic300`): flying packets held at an epoch's start lift its anchor while the transactions are not
held. Not a legit pattern (a congested line delays the transactions too), but it is lag, not timer.

Known false-positive risk on 1.14+ clients (not seen confirmed): they count a frame's due ticks and then handle packets,
also those that arrive meanwhile (`BlockableEventLoop.runAllTasks`; up to 1.13 the lock on `scheduledTasks` keeps them
for the next frame). A frame that handles chunks for 200 ms then answers a transaction sent after its ticks were due, and
the next frame catches up from there. A 1.8.9 bot that did this by mistake confirmed TimerA at its join (2026-12-22).

Known false-positive risks (none seen): a client whose system clock is stepped forward (NTP) by δ < 1 s makes
`Minecraft.Timer` run up to δ fast over ~5 s (timeSyncAdjustment); an uplink that gets faster while the downlink gets
slower by the same amount (round trip unchanged). TimerC is lag-sensitive in the rating and starts as alerts only
(ban-vl 0).

## Alerts, buffer and confirmation

As for the combat checks: every failed tick is reported (staff alert and `violations.log`), and a per-player buffer
decides whether it is confirmed. A failed tick adds `1 + min(1, magnitude / 50 ms)`, a passed tick removes `decay`, and
a failed tick that leaves the buffer at or above `threshold` is confirmed. Decay is per tick (20 per second), hence
the small default.

| Setting | TimerA | TimerB | TimerC |
|---|---|---|---|
| threshold | 2.5 | 2.5 | 2.5 |
| decay (per passed tick) | 0.002 | 0.002 | 0.002 |
| margin (ms) | 50, minus half the lowest recent RTT | 300 (30 without a freeze in the last 30 s) | 20, plus 0.3x uplink spread (at most +60) |

## Measured (2026-10-20)

**Real corpus** (8 traces, 2 legit and 6 cheat traces without timer, ~10,200 ticks, 8–16 ms ping): **0 failed ticks**
for TimerA and TimerB on every trace. Largest TimerA lead over arrival time +0.2 ms (legit A; the margin is 50 ms), largest TimerB balance
47 ms. The NPC trace recorded before the spawn fix (not in the corpus) also gives 0 / 0.

**Real traces sped up** (`replay/.../TimerTraceTest`): after 10 s, one extra tick is inserted for every
`1 / (speed − 1)` real ones. Seconds from the start of the speed-up to the first alert / first confirmed:

| Trace | 1% | 2% | 3% | 5% | 10% |
|---|---|---|---|---|---|
| legit PvP, player A | 15.0 / 39.0 | 7.4 / 10.0 | 5.0 / 6.6 | 3.0 / 4.0 | 1.4 / 2.0 |
| legit PvP, player B | 20.2 / 69.6 | 7.5 / 10.0 | 3.5 / 6.7 | 3.0 / 4.0 | 1.5 / 2.0 |
| Vape Reach 3.25 | 25.8 / 31.0 | 9.0 / 23.4 | 5.2 / 16.4 | 2.8 / 6.4 | 1.7 / 2.2 |
| Vape KillAura | 15.0 / 20.0 | 10.0 / 12.5 | 6.7 / 8.4 | 4.0 / 5.0 | 6.5 / 7.0 |

**Real timer clients** (Vape v4 and Drip Lite, recorded 2026-10-20, in the corpus as `timer-*.actrace`). Each tick
above 20 per second of the client's clock failed TimerA once, so the alert rate follows the timer setting (a 2x timer
gives about 20 alerts per second). In 2-second windows:

| Setting seen in the trace | Ping | TimerA |
|---|---|---|
| 1.5x - 10x (Vape, Drip) | 15 / 190 ms | every extra tick fails and is confirmed |
| ~1.04 - 1.1 | 15 / 190 ms | 1-3 confirmed alerts per 2 s |
| ~1.01 - 1.02 for ~15 s (Drip, `timer-drip-mixed-pulses`) | 15 ms | 2 alerts, not confirmed until the setting rose to ~1.04 |
| ~1.01 for ~8 s (Vape, `timer-vape-slow-to-10`) | 15 ms | no alert yet (a 1% timer gains one extra tick per ~6 s) |
| 0.95 | 15 ms | TimerB: 1-2 alerts per 2 s |
| 0.99 | 15 ms | not detected: TimerB tolerates up to 1% slow by design |
| 0.3 - 0.9 | 15 / 190 ms | TimerB confirmed |
| ~0.1 (Drip, `timer-drip-5.0-steps-200ms`) | 190 ms | TimerB confirmed |

No alert fired while a timer was off. A 25-minute recording at ~200 ms ping that was meant to contain a Drip timer
(not in the corpus) ran at exactly 20.00 ticks per second throughout and produced no timer alerts; the timer was
apparently not active in it. Traces started mid-session at high ping begin with answers to transactions written before
the recording; `CorpusTest` allows that many transaction anomalies.

**Simulation** (`core/.../check/timer/TimerSimulation`, a 1.8.9 `Minecraft.Timer` frame loop against a server
writing one transaction per tick, TCP streams with delay, jitter and stalls). Legit: 9 profiles × 3 client clock
rates (exact, ±0.05%) × 5 seeds × 10 minutes = 22.5 hours of play, **0 failed ticks** in either check. Profiles:
20 ms ideal; 150 ms ± 80 ms jitter; 300 ms ± 200 ms jitter; 30 fps with 0.1–2 s freezes; 8 fps with freezes and
jitter; uplink stalls 0.2–3 s (clumps); downlink stalls 0.2–3 s; server tick overruns up to 300 ms; and a mix of all of
these with death screens / world loading (1–8 s without ticks).

TimerA, timer starts after 1 minute of legit play, worst of 5 seeds, seconds to first alert / first confirmed:

| Profile | 1% | 2% | 3% | 5% | 10% | 50% | 100% |
|---|---|---|---|---|---|---|---|
| 20 ms, 60 fps | 13.8 / 26.5 | 6.7 / 12.0 | 4.2 / 7.7 | 3.5 / 5.6 | 3.5 / 4.5 | 0.7 / 0.9 | 0.4 / 0.4 |
| 150 ms ± 80 | 43.6 / 55.6 | 19.4 / 24.9 | 12.6 / 16.2 | 8.1 / 10.5 | 4.4 / 5.3 | 1.3 / 1.5 | 0.7 / 0.8 |
| 300 ms ± 200 | 67.7 / 78.6 | 31.3 / 37.6 | 20.8 / 21.9 | 12.2 / 13.3 | 5.9 / 6.9 | 1.5 / 1.8 | 0.9 / 1.0 |
| 30 fps, freezes | 34.5 / 97.0 | 11.7 / 17.2 | 7.5 / 20.5 | 5.0 / 7.1 | 3.2 / 4.4 | 5.1 / 5.4 | 1.8 / 1.9 |
| 8 fps, freezes, jitter | 100.8 / 219.2 | 33.2 / 48.3 | 27.4 / 29.4 | 8.2 / 11.2 | 3.9 / 5.0 | 0.9 / 0.9 | 0.5 / 0.5 |
| uplink stalls | 22.8 / 36.1 | 12.2 / 16.0 | 7.2 / 12.2 | 5.1 / 7.4 | 4.5 / 4.5 | 0.8 / 1.0 | 0.5 / 0.5 |
| downlink stalls | 28.3 / 41.3 | 15.8 / 21.0 | 7.1 / 10.7 | 5.2 / 7.4 | 2.6 / 3.8 | 0.8 / 1.0 | 0.4 / 0.5 |
| server lag spikes | 14.7 / 27.5 | 7.0 / 12.7 | 4.4 / 8.2 | 2.8 / 4.7 | 1.4 / 2.4 | 0.3 / 0.5 | 0.2 / 0.3 |
| everything + death screens | 185.7 / – | 49.3 / 66.8 | 26.6 / 39.6 | 19.6 / 21.5 | 8.5 / 9.3 | 8.4 / 8.4 | 4.0 / 4.1 |

TimerB (slow timer), same setup, measured 2026-10-29 before / after the sharpening above (seconds to first alert):

| Profile | −5% | −10% | −20% | −50% | −90% |
|---|---|---|---|---|---|
| 20 ms, 60 fps | 17.1 → 8.2 | 6.6 → 3.7 | 3.0 → 1.9 | 1.1 → 0.8 | 2.7 → 1.7 |
| 150 ms ± 80 | 15.8 → 8.5 | 6.7 → 3.9 | 2.8 → 2.1 | 1.4 → 1.1 | 2.8 → 1.8 |
| 300 ms ± 200 | – → 51.7 | 12.8 → 8.6 | 5.2 → 3.9 | 1.8 → 1.3 | 3.3 → 2.3 |
| 30 fps, freezes 0.1–2 s | 272.1 → 80.8 | 29.3 → 26.3 | 19.9 → 11.3 | 9.1 → 3.7 | 8.0 → 1.9 |
| 8 fps, freezes, jitter | – → – | – → 16.9 | 31.6 → 4.2 | 6.1 → 1.6 | 12.3 → 2.8 |
| long freezes 1–8 s | 40.9 → 27.6 | 18.5 → 6.2 | 19.0 → 2.3 | 3.4 → 0.9 | 8.2 → 2.1 |
| downlink stalls 0.2–3 s | 26.6 → 18.8 | 17.4 → 7.5 | 6.9 → 2.1 | 1.3 → 1.0 | 5.2 → 2.1 |
| everything + death screens | – → 149.3 | 152.7 → 36.2 | 55.0 → 11.7 | 7.5 → 4.0 | 22.1 → 4.5 |

Real traces: Vape going from ~1.0 to ~0.9 (`timer-vape-2.0-to-slow`) is now flagged about 3 s after the slow-down
instead of 12 s; the Drip step-down to ~0.9 at 200 ms (`timer-drip-5.0-to-slow-200ms`) after ~3 s instead of ~5 s.

The simulator is written from the same reading of the client as the check, so it proves internal consistency and
robustness to the network effects it models, not real-world accuracy.

**Sharpened 2026-10-21** (drift 0.2% to 0.1%, margin minus half the lowest RTT). Same legit results: 0 failed ticks on
the corpus and all simulator profiles. Vape at a constant 1.01 and ~190 ms ping (73 s): 10 alerts / 8 confirmed,
first alert after 18 s (before: 6 / 4, first after 32 s). 1.1x for 1 s every 15 s injected into real traces: legit PvP
A at 15 ms 5 of 7 bursts alerted and confirmed (before 3, none confirmed); 25 minutes at ~200 ms 99 of 101 bursts
(before 94). The tables above were measured before this change.

**Fixed 2026-11-28 (join on a slow server).** On mc-test (10 TPS) the first transaction RTTs after join were 2-3.7 s
for several seconds (downlink backlog, the uplink was fast): the lowest RTT was taken from the first sample, the
margin became 50 - 1006 ms, and 8 legit ticks about 920 ms behind real time failed TimerA. The lowest RTT now starts
at 0. Only the RTT credit changed: catch-up allowance and the clock floor are untouched, so held-then-burst ticks
(Blink/FakeLag) still fail exactly as before; at join the margin is at most the plain 50 ms until the credit has built
up. Regression: `TimerTraceTest` replays `traces/legit-join-lag-10tps.actrace` (0 failed ticks, was 8); all corpus cheat
traces and sped-up traces are still detected.

**Sharpened 2026-12-04 (catch-up bank, calm TimerB margin).** Jitter on a good connection makes the client end many
ticks a few ms behind `clock`. Each such shortfall was granted as catch-up allowance, and the allowance only expired
1 s after the *latest* grant, so during normal play it never expired and added up to the full 550 ms: any timer or
tick burst got 11 ticks for free, at any moment. Each grant now has its own window of 4 s (a ring of at most 32
grants, no allocation) and only what was granted in the last 4 s can be spent. The window is 4 s because the 8 fps
simulator profile needs 3 s (2 s gave legit failures). Also TimerB's calm margin went from a third to a tenth of the
setting (100 -> 30 ms).

Simulator, TimerA, worst of 5 seeds, first alert before -> after (`TimerChecksTest.timerCheatsAreDetected`):

| Profile | 1% | 2% | 5% | 10% | 100% |
|---|---|---|---|---|---|
| 20 ms, 60 fps | 11.6 -> 7.2 | 5.8 -> 3.4 | 3.4 -> 1.5 | 6.3 -> 0.7 | 0.6 -> 0.1 |
| 150 ms ± 80 | 24.5 -> 20.9 | 15.2 -> 11.0 | 6.4 -> 4.6 | 3.7 -> 2.4 | 0.9 -> 0.3 |
| uplink stalls | 17.3 -> 12.4 | 8.6 -> 6.6 | 4.5 -> 4.5 | 6.7 -> 1.3 | 0.7 -> 0.2 |
| downlink stalls | 22.1 -> 12.6 | 12.9 -> 6.4 | 4.3 -> 2.7 | 6.7 -> 1.3 | 0.7 -> 0.2 |
| long freezes 1-8 s | 60.1 -> 22.9 | 31.8 -> 29.3 | 9.7 -> 8.5 | 26.3 -> 26.6 | 0.8 -> 0.8 |
| death screens, everything | 117.6 -> 129.6 | 112.3 -> 112.3 | 17.1 -> 54.8 | 6.5 -> 9.8 | 3.7 -> 3.7 |

The last profile (everything at once, death screens) got slower at 5%: its long pauses now grant allowance that
outlives the old 1 s settlement. Real traces sped up (`TimerTraceTest`): KillAura 360 at 10% 6.5 -> 1.5 s, 1% 15.0 ->
10.0 s; legit PvP A at 1% 15.0 -> 10.0 s. Real timer traces: unchanged within one tick (Vape 1.01 at 200 ms first
confirmed 37.8 -> 41.8 s). TimerB on the real slow-timer traces: 1-2 more failures each. Legit: 0 failures in the
simulator (all profiles, ±0.05% clocks) and on all corpus and project traces; no check fires on any trace where it
did not fire before. A TimerA margin below 50 ms was also measured (15 ms gives 0 legit failures on all traces) but
made several simulator profiles slower, so it stays at 50.

**Sharpened 2026-12-05 (catch-up bound to the transaction frame).** In 1.8.9 the client answers every queued `S32`
in `runGameLoop`'s scheduled tasks before `Timer.updateTimer` and the frame's ticks, and one frame runs at most 10
ticks. So time the clock floor gave back can only be caught up by ticks before the next answered transaction, at most
10 of them. Until now each grant could be spent by any tick for 4 s, so a timer had up to 550 ms (11 ticks) to spend
after every lag spike, freeze or 8 fps frame. Now a grant ends with its frame; what is left lowers the frame's last
tick (not the next one) to the clock that frame proved, so the following frames start from the time it covered. The
4 s window stays as an outer limit for a client that answers no transaction at all.

Simulator, TimerA, worst of 5 seeds, first alert before -> after (`TimerChecksTest.timerCheatsAreDetected`):

| Profile | 1% | 2% | 5% | 10% | 50% | 100% |
|---|---|---|---|---|---|---|
| 20 ms, 60 fps | 7.2 -> 6.4 | 3.4 -> 3.1 | 1.5 -> 1.4 | 0.7 -> 0.7 | 0.2 -> 0.2 | 0.1 -> 0.1 |
| 150 ms ± 80 | 20.9 -> 20.1 | 11.0 -> 10.1 | 4.6 -> 4.6 | 2.4 -> 2.4 | 0.6 -> 0.6 | 0.3 -> 0.3 |
| 300 ms ± 200 | 52.6 -> 41.2 | 27.9 -> 20.9 | 11.6 -> 8.9 | 6.1 -> 5.1 | 1.5 -> 1.3 | 0.8 -> 0.8 |
| 30 fps, freezes | 175.0 -> 79.1 | 87.3 -> 49.9 | 16.1 -> 14.0 | 12.3 -> 9.1 | 6.8 -> 0.5 | 0.8 -> 0.2 |
| 8 fps, freezes, jitter | – -> 39.6 | 68.8 -> 15.7 | 29.5 -> 4.1 | 6.4 -> 1.8 | 1.2 -> 0.3 | 0.6 -> 0.2 |
| long freezes 1-8 s | 22.9 -> 22.8 | 29.3 -> 28.9 | 8.5 -> 8.3 | 26.6 -> 4.0 | 1.1 -> 0.3 | 0.8 -> 0.1 |
| uplink stalls | 12.4 -> 12.4 | 6.6 -> 6.0 | 4.5 -> 4.5 | 1.3 -> 1.2 | 0.3 -> 0.3 | 0.2 -> 0.2 |
| downlink stalls | 12.6 -> 11.9 | 6.4 -> 6.3 | 2.7 -> 2.5 | 1.3 -> 1.2 | 0.3 -> 0.3 | 0.2 -> 0.2 |
| server lag spikes | 8.9 -> 8.1 | 4.7 -> 4.0 | 1.7 -> 1.7 | 1.0 -> 0.8 | 0.2 -> 0.2 | 0.1 -> 0.1 |
| death screens, everything | 129.6 -> 73.5 | 112.3 -> 53.3 | 54.8 -> 9.6 | 9.8 -> 5.2 | 4.5 -> 3.4 | 3.7 -> 3.1 |

Real traces sped up (`TimerTraceTest`, first alert / first confirmed): legit PvP A 1% 10.0/15.0 -> 5.1/15.3, 3%
5.0/6.6 -> 2.2/5.1, 10% 1.4/2.0 -> 0.4/1.5; legit PvP B 1% confirmed 39.9 -> 20.2 s; Vape Reach 3% confirmed 14.3 ->
9.0 s; KillAura 360 5% 3.0/4.0 -> 2.0/3.0. Real timer traces: 2-8 more failed ticks each (Vape 1.01 at 200 ms: 9 ->
11). Legit: 0 failures in the simulator (all profiles, ±0.05% clocks) and on all 298 corpus and project traces at the
default margin. Headroom shrank: at margin 30 two lag-cheat traces (Drip FakeLag flush, KnockbackDelay 200-250) fail
once, at margin 5 two legit traces fail (`legit-drop4-delta002` 14, oracle micro-lag 2); the default stays 50.
Regression: `catchUpEndsWithItsFrame` (a freeze, one tick, the next transaction answered, then 10 ticks: 0 failures
before, at least 7 now).

**Audit 2026-12-21 (lag spikes, server lag, alt-tab, 1.8.9 flying rules).** All three checks against the
simulator (`TimerSimulation`, 3-5 seeds of 3-10 min, client clocks 1.0 and ±0.05 %) and the red team. Clean without a
change:
- Very low frame rates, 1-12 fps steady and uneven, at 1, 20 and 150 ms: 0 failures, largest TimerC lead −10 ms
  (`veryLowFpsIsNotATimer`, 1-7 fps).
- Server pauses (a stop-the-world GC: nothing written or read for 0.1-3 s, every 2-10 s) at 20 and 150 ms: 0
  failures (`serverPausesAreNotATimer`, 0.3-3 s). Server lag spikes, uplink and downlink stalls, long freezes,
  tabbing out and back, steady low fps with hitches: the existing tests, unchanged.
- The 1.8.9 flying rules (one flying packet per tick M1, the teleport answer is no tick M4, at most 10 catch-up ticks
  per frame and the timer dip after a freeze M6) were already modelled, except the camera (fix 1).

Fixed:
1. Spectator camera (TimerB). With the camera on another entity (`S43`) the client runs its ticks but sends no
   flying packet (M1), and it keeps answering transactions. TimerB credited the clock's whole progress across the
   silent time (up to 150 ms a tick) and then missed the ticks: the camera away for 100 ms every 6 s at 40 ms failed
   192 legit ticks in 5 x 5 min, every 1.5 s about 1,640. The tick after such time now gains at most one tick: 0
   failures for 100-1500 ms every 1.5-6 s, and a 5 % slow timer between windows of 100-500 ms still fails TimerB
   after 6.4-7.6 s (`cameraOnAnotherEntityIsNotASlowTimer`). A window over 800 ms is a tick gap like a freeze and
   grants the freeze allowance.
2. A round trip that fell alone (TimerC). A downlink that was slower for a while (a download on the same line) and
   recovered lowers only the round trip, and that fall stayed forgiven for the rest of the session: downlink +300 ms
   for 15 s, then a timer from 36 s at 150 ms: no TimerC failure, first alert by TimerA after 41.1 / 21.1 / 10.9 s at
   0.5 / 1 / 2 %. Now the anchor's round trip is cut to what the offsets fell plus the spread allowance: a 1 % timer
   after downlinks +150 to +600 ms at 20 and 150 ms is caught by TimerC after 4.5-7.0 s, and the recovered line alone
   (downlink or uplink) is clean (`recoveredDownlinkDoesNotHideATimerFromTimerC`).
3. Pairing (TimerC). An uplink 150-1000 ms slower for 15 s that then clears at once (the queue drains, the queued
   ticks and answers arrive together) failed 1-5 legit ticks in 5 x 3 min at 150 ms (0 at 20 ms), and with fix 2
   alone up to 21, because the cut then hit a round trip that was ahead of the offsets for a moment. With the pairing
   above (judge against the next answer, cut against the newest tick): 0 failures at 20 and 150 ms, uplink and
   downlink, +150 to +1000 ms.

Effect on the tables above: the largest legit TimerC lead fell (300 ± 200 ms 38.7 -> 33.4 ms, death screens 7.2 ->
5.2 ms, the rest within 1 ms). The first alert of TimerA/C at 0.5-1 % comes up to 1.2 s later on jittered profiles,
since a lead that only showed through a stale round trip no longer counts (150 ± 80 ms 1 % 5.8 -> 6.9 s, downlink
stalls 0.5 % 9.8 -> 12.3 s); confirmations move by at most 0.5 s, except 300 ± 200 ms 0.5 % 57.8 -> 45.8 s. Real traces (corpus, both
presets): legit unchanged at 0; `fakelag-vape-dynamic300` TimerC 2 -> 4 failures, `fakelag-drip-static200` 1 -> 0,
`timer-vape-1.01-200ms` unchanged (TimerA 11, TimerC 3); `TimerTraceTest` unchanged.
Red team: `timer` 0.078 % unchanged, new `timer-150ms` (150 ± 15 ms) 0.078 %; the timer after a recovered downlink
gained 0.156 % before and is caught at every setting now (BacktrackE also flags a downlink change from about 200 ms).
Corpus and simulator baseline unchanged. Cost: no allocation; per tick one more sliding-window read and two compares
(`PerfGuardTest`, JDK 21: `alloc.checks` 240.2 -> 239.1 B per tick, the same within noise; `cpu.ratio` 59.1 ->
59.2; `TimerChecks.onClientTick` about 0.9-1.2 µs per tick before and after).

Margins re-measured (#66): TimerA's 50 ms is the floor of a 10 fps client on a LAN (the live test's tabbed-out bot
failed 0.04 ms beyond it before the 1 ms timing tolerance); TimerC's 20 ms is close to the largest legit lead with a
frame-rate change (tabbing out: 16 ms); TimerB's calm 30 ms is what is left of the full margin outside freezes (the
external review measured the full one as needed for 30 s after a freeze). None can be tightened on today's evidence.

Adaptive strictness (`adaptive.md`) tightens TimerA's margin to 15 ms for a player other checks flag, a value measured on
traces of high frame rates. A tick waits for the client's next frame, so that fails honest slow clients on a short line.
Since 2026-12-22 the margin never goes under the client's own frame (`TimerChecks.frameFloor`: TimerC's highest frame
interval of the last 8 s + 10 ms for frame jitter, at most the 50 ms tick). The configured 50 ms is unaffected.
The live test's legit PvP bots (12-144 fps, `docs/LIVE-TEST.md`), failed / confirmed:

| Margin | 45 bots, 1.8.9 | 84 bots, 1.12.2-1.21.4 |
|---|---|---|
| 15 ms, before | 17 / 9 | 37 / 24 |
| 15 ms with the frame floor | 3 / 0 | 9 / 1 |
| 50 ms (default) | 0 / 0 | 0 / 0 |

Simulator: the one-tick TickBase Future (`sim-bypass-tickbase-future-1`) is no longer flagged under the tightened margin
(37 before). Its gain is one tick, what a frame gives a legit client (`docs/SIMULATOR.md` lists it as not catchable); Grim's
`Timer` passes it too (`docs/GRIM-BENCHMARK.md`), and 0 of 203 live bots (88 at 40 fps or less) flag it;
two ticks and more still fail. A 2 % timer at 144 fps and
30 ms ±10 ms still fails sooner than at 50 ms (4.6 s instead of 5.5 s). On a line without any jitter the answers land at
a constant phase, the frame length is not known and the margin stays near 50 ms.

**Queues on the line (2026-12-22, TimerB, #434).** A legit bot at 300 ms was confirmed for TimerB in the live test, on
some runs only. While answers wait behind a downlink queue, `clock` stands still and the balance falls. It was held at
its floor of −250 ms there, and each tick was credited up to 150 ms of progress. When the queue emptied over several
ticks (steps of 200, 200, 100, 100, 100 ms in a live trace), the balance climbed from the floor and passed the 30 ms
margin, although the client had not lost a tick. Now:

- `lowestLag` is the least a tick ever came behind `clock` on the connection, and `waiting` how much more the last one
  did: the most that can be waiting. The floor is −150 ms − `waiting`, so what waits takes from the balance and gives back
  the same amount, however long the queue takes to empty.
- The 150 ms limit is on the time between two ticks, not on the clock's progress. A client frozen behind a queue
  therefore no longer has its lost ticks counted when the answers come.
- Ticks held up on the uplink come in one read with their answers between them. They get the rest of their gap back;
  before, every retransmission took it from the balance, and a slow timer on a lossy line stayed hidden.
- Behind a queue of more than 150 ms the freeze allowance pays for the loss at once, not when the queue empties.
- A tick held up on the uplink lies closer to the next one here than it did on the client. When the client freezes
  right after it, `late` (the part of `waiting` that came with that tick) belongs to the freeze: the 150 ms limit and
  the 800 ms of a long freeze are taken on both together. Without this the freeze was credited twice (packet fuzzer,
  seed 142: a hitch of 429 ms behind a stall of 743 ms failed once). Simulated, a stall of up to 0.5 s and a freeze of
  up to 0.7 s every second: 54 of 60 legit sessions of 5 minutes failed, now 0; with freezes of up to 1.5 s,
  half-second downlink stalls and 0.5 % loss on top 6 of 60, now 1, as many as before #434. A 10 % slow timer on these
  lines is confirmed sooner than before #434 (29 instead of 37 s, 42 instead of 63 s). `late` is at most the time
  since the tick before it, so answers held for longer than that still come back in full.

A fixed floor of −100 ms was measured too: clients at 5 to 7 fps fail, since one of their frames moves the balance by
150 ms.

Simulated legit clients, 24 profiles (5 to 144 fps, freezes, 1-5 % loss, server lag, tabbing out, death screens) with no
queue and with four kinds of queues (0.1-4 s, emptying at 1.2 to 4 times real time), 16 sessions of 5 minutes each:
before, 91 of the 120 combinations failed; now 2, both a made-up client that sends nothing for 0.3-3 s every 20 s and
runs no ticks to catch up (it failed before as well). Slow timer, first alert / confirmed in seconds, mean of 10:

| Line | −3% before | −3% now | −5% before | −5% now | −10% before | −10% now |
|---|---|---|---|---|---|---|
| 20 ms, 144 fps | 12.0 / 17.0 | 10.3 / 12.3 | 6.2 / 9.2 | 5.2 / 6.4 | 3.2 / 3.7 | 2.2 / 3.6 |
| 300 ± 40 ms, 60 fps | 12.5 / 16.9 | 10.6 / 14.9 | 6.4 / 9.5 | 5.5 / 7.9 | 3.4 / 4.0 | 2.9 / 3.4 |
| 600 ± 50 ms, 60 fps | 12.7 / 17.8 | 10.9 / 15.2 | 6.8 / 9.7 | 5.7 / 8.3 | 3.6 / 4.2 | 3.0 / 3.7 |
| 150 ± 60 ms, 1 % loss | 3 of 10 caught | 19.9 / 30.9 | 15.8 / 19.7 | 8.5 / 10.8 | 3.5 / 5.1 | 3.6 / 4.3 |

On the profiles of `slowTimerIsDetected` (worst of 5 seeds) the first alert comes at the same time or sooner, at most
0.6 s later on long freezes; at 8 fps with freezes one of five sessions at −10% is confirmed after 77 s instead of 18.
Corpus and simulator baseline are unchanged.

A slow timer whose answers also come late all the time first has to lose that delay once more: held 1 s, −3% is confirmed
within 75 s and −10% within 29 s; held every other second, within 25 and 18 s. Taking a wait of 10 s for the line itself
was measured and left out: when a download turns into an upload the lag stays while the ticks come late instead of the
answers, and a legit client was confirmed in every session with queues of 400 ms or more
(`aDownloadThatTurnsIntoAnUploadIsNotASlowTimer`).

**A hitch soon after lost ticks (2026-12-23, TimerB).** Found by the packet fuzzer (`modernServerWorlds`, one failure,
not confirmed). A world change costs a client two or three ticks. That puts the balance 100 ms above its floor, and the
leak needs 10 s to bring it back. If the client hitches before that, the gap adds 100 ms more at the first tick after
it, and the ticks that catch up take them off in the same moment. That is why the check judges the lowest balance of the
last 150 ms, but after a gap longer than that the first tick stood alone in the window: 32.6 ms behind, 30 allowed. The
balance holds until the next tick, so the value from before the gap now counts too (`windowMin`). Simulated legit
sessions of 5 minutes with a failure, of 60 per row:

| Line | World changes, time lost | Hitches | Before | Now |
|---|---|---|---|---|
| 20 ± 2 ms, 144 fps | every 67 s, 100-400 ms | every 5 s, 160-480 ms | 14 | 1 |
| 75 ± 5 ms, 225 fps | every 67 s, 100-400 ms | every 10 s, 160-400 ms | 19 | 1 |
| 60 ± 10 ms, 60 fps | every 100 s, 200-600 ms | every 10 s, 160-480 ms | 6 | 1 |
| 150 ± 20 ms, 60 fps | every 67 s, 100-400 ms | every 5 s, 160-480 ms | 14 | 1 |

One session per row was confirmed before, none is now. The four that are left lost ticks to two or more world changes
within 10 s, so the client really is that far behind.

What it costs: a slow timer on a clean line is confirmed 0.1 s later (5 % slower: 6.24 s instead of 6.19), one at a
fifth of the speed after 1.1 s instead of 0.8. With a hitch every 10 s at 150 ± 40 ms the old rule counted the hitches'
first ticks as well: there a 5 % slower client is confirmed after 8.5 s instead of 7.7 and a 2 % slower one after 113 s
instead of 56 (medians).

## Mitigation: dropping extra ticks (`mitigation.timer-drop`, default on)

Intave-style: every tick that fails TimerA (one tick more than the client's real time allows; the tick TimerA already
does not count) is cancelled in `InboundBridge` before the server handles it (`TimerChecks.takeExcessTick`). In 1.8 the
server runs one player tick per flying packet (`EntityPlayer` update, eating, bow draw, regeneration, fall damage), so
a timer client keeps exactly real-time ticks on the server. It is judged and recorded (trace, auto-replay) first.
Teleport answers are never ticks and never dropped.

- Simulator (`droppingExcessTicksLeavesRealTimeTicks`): 1.02x-3x timer keep real time within the one-off margin and
  join catch-up (at most 20 extra ticks in 60 s); 0 dropped ticks for every legit profile (300 ms ping/200 ms jitter,
  freezes, uplink/downlink stalls, server lag, death screens), because a legit tick never fails TimerA.
- Corpus: unchanged, TimerA has 0 legit failures, so no legit packet is ever dropped. Requires more testing.
- `/ac info <player>` shows the number of dropped packets.

## 1.21.2+ clients through ViaVersion (from 2026-12-20)

Judged by the same model when ViaVersion 5.13+ runs on this server: it turns each tick's `CLIENT_TICK_END` into a
status-only flying packet when the tick sent no movement, so a flying packet ends every tick as for 1.8
(`docs/CLIENT-1.9.md`). Older ViaVersion, ViaVersion on the proxy and 1.9-1.21.1 skip idle ticks; from 2026-12-21 they
are judged as in the next section. Difference: ViaVersion counts a teleport answer as its tick's
movement, so after a teleport to the last sent position (a freeze plugin teleporting every tick) that tick has no
flying packet of its own; each teleport answer of such a client gives TimerB one tick back
(`TimerTickEndTest`: an answer every 2nd tick, 0 failures with it, over 100 without). ViaVersion's rotation packet
before a 1.21+ use-item packet is not a tick (`clientUseRotation`, `docs/CLIENT-1.9.md`); when it has the rotation last
sent it may be the only flying packet of an idle tick, and TimerB gets that tick back (`stillUseRotations`; a use every
4th tick while standing still: 0 failures), unless the span's movement shows that every tick sent a packet of its own
(`movedEveryTick`): else ten right clicks a second hid a 0.8x timer. The position-and-look packet a 1.17-1.20.6 client
sends itself before each use-item packet is not a tick either and never stands for one (`UseRotationsTest`: walking with
a use every 4th tick, 0 failures; as flying packets, before 2026-12-22, they were extra ticks). Only flags: their ticks
are not dropped (`timer-drop`), until a live test with 1.21 clients.

## 1.9+ clients that skip idle ticks (from 2026-12-21)

1.9-1.21.1 (and 1.21.2+ before ViaVersion 5.13) send nothing in a tick without movement, rotation or an onGround
change, apart from a position every 20 ticks; ViaVersion on a proxy fills such ticks with a status-only packet on its
own 50 ms clock. They are now judged (only flags) instead of skipped:

- A status-only packet with unchanged onGround is not a tick (`PlayerContext.tickStatusOnly`): TimerA/C count only
  ticks the client really sent, which a fast timer still speeds up.
- TimerB judges only ticks proven to have come right after the previous one: `TickGaps.adjacentInFreeFall()` (the fall
  between them is larger than a skipped tick could hide) or, from 2026-12-22, `PlayerContext.movedEveryTick()` (the
  player moved farther than a tick after a skipped one can: walking, sprinting, jumping). An unproven tick keeps the
  balance and moves its clock up to the present, so the slowness of a sprint adds up across the stops in between (Grim's
  NegativeTimer starts over). From 2026-12-22 (#302)
  the fall must be a free one: the move into the previous packet is the air step `(dy - 0.08) * 0.98` from the move
  before it. Without the world the fall alone also "proved" a hover in flight (dy 0) and a 1.13+ player sinking in
  water (0.025 a tick, under the threshold), which skip ticks: 2 of 300 fuzzer version seeds (1.14.4 and 1.9, both
  hovering) failed TimerB.

Measured (`TimerSkippedTicksTest`, 1.12.2 client at 60 fps, idle/walk/jump/fall, ping/jitter 20/0, 80/40, 150/80,
300/200 ms, with and without ViaVersion's filler, 3 seeds x 300 s): 0 failures. Timer 1.05 while moving: TimerA 111,
TimerC 2 with or without the filler. Timer 0.6 while falling: TimerB 104 (112 before the free-fall proof, which
starts one packet later in each fall). Hovering or sinking in water at 80 ± 40 ms, 3 seeds x 300 s: 0 failures (543
TimerB failures in one hover seed before). Packet fuzzer, 300 version seeds: TimerB 0 (2 before). The
real 1.21.9+ trace (`ViaTraceTest`, 2,821 ticks): 0 failures (139 TimerB failures when read as a 1.8 client).

## 1.9+ clients: slow timers, held ticks and hidden player ticks (from 2026-12-22)

`ModernTimerSimulation` is a 1.9-1.21 client behind ViaVersion (its timer and frames, movement threshold, position
reminder, tick end, idle filler, use rotations, teleports; freezes, stalls on either side of ViaVersion) with cheats;
`TimerModernClientTest` runs it. What it showed, and the rules since:

- **Margins of TimerB.** From 1.12.2 (protocol 340) the client's timer is plain elapsed time, without the 1.8.9 clock
  sync that dips after a freeze: no freeze allowance, and a third of the margin (100 ms) instead of the whole one within
  30 s of a freeze and for clients that skip ticks. 1.9-1.12.1 keep the whole margin and the allowance. A client that
  reports every tick has the calm share as before. 1.8.9 and 1.7 are unchanged.
- **Catch-up time only for a frame that long.** The answers to the plugin's transactions are written once a frame, so
  their gaps bound the longest frame a 1.9+ client can have had. A catch-up grant (TimerA) is limited to it: ticks held
  back while standing still and released on the first step got the whole grant before, because their silence looks like
  idling. The answers of one frame count as one since 2026-12-23. Counted one by one, a frame of 0.3 s in a fight
  (every knockback has two transactions of its own, 30 in that frame) pushed its own length out of the look-back, and
  its catch-up ticks failed: confirmed on two legit 1.20.1 bots at 20 and 25 fps. On 1,028 traces of legit bots TimerA
  failed 23 times before, 3 after; ticks held back while standing still are caught as before, also with 6
  transactions a tick (`TimerModernClientTest`). 1.8.9 and 1.7 are not affected.
- **Packets that tick the player without being a tick.** Paper 1.8.8 runs a player tick for every flying packet, so
  extra ones speed up eating, bow draw and regeneration. Each counts as an extra tick (a TimerA failure) and in
  `excessTicks()`:
  - a status-only packet that changes nothing (`IdlePacketListener`), when ViaVersion's filler is off or hidden from the
    plugin, or more than ViaVersion's own rule allows (one per 50 ms without a flying packet, counted from the clock
    the client's last answer proved, 1 s and 50 ms of slack. Not the client's own: after a teleport answer
    near its last reported position, and a 1.21.2+ client's when it begins or stops to touch a wall);
  - a use rotation (the position-and-look before a use item) while the client certainly uses the item already, or more
    than 50 a second over a 1 s bank.
- **A use during a teleport.** The packet a 1.17+ client sends with a right click between a teleport and its answer was
  taken as a tick (0 legit TimerA failures now; 504 of 960 simulated runs with right clicks and teleports failed
  TimerA or TimerC before).
- **onGround after a teleport.** A 1.9+ client answers a teleport with onGround false but keeps its own state, so the
  packets after it are compared with the ground of the last real tick (`SelfState.tickGround`), not with the answer's.

Measured (40 ± 10 ms, 60 fps, mean time to the first flag in 4 runs of 110 s; "-": never). Before, a client with
ViaVersion's tick end was judged in every tick already:

| Cheat | 1.9-1.12.1 | 1.12.2+ | 1.21.2+ tick end | Before (skipping / tick end) |
|---|---|---|---|---|
| 0.9x sprinting | 9 s | 4 s | 4 s | - / 8 s |
| 0.8x sprint jumping | 13 s | 7 s | 2 s | - / 4 s |
| 0.8x, all kinds of movement | 25 s | 6 s | 2 s | - / 4 s |
| 0.9x with 5 right clicks a second | 49 s | 22 s | 15 s | - / 26 s |
| TimerRange (3 ticks 0.45x, 5 ticks 1.5x, every 43) | 1 of 4 runs | 40 s | 11 s | - / 17 s |
| 10 ticks held while idle, run at the first step | 6-10 s | 3-10 s | 3-6 s | - / - |
| 5 ticks held | 17 s | 17-23 s | 8 s | - / - |
| 1 status-only packet more a tick | 0.1 s | 0.1 s | 1 s | - / 1 s |
| 3 use rotations a tick (1.17+) | | 5 s | 5 s | - / - |
| 6 ticks 0.67x, 10 ticks 1.43x | 4 s | 4 s | 4 s | the same |
| 1.05x | 6 s | 6-9 s | 4 s | the same |

Legit: 53,760 runs of 200 s (ping 2-300 ms, jitter 0-200 ms, 5-240 fps, freezes, stalls on both sides of ViaVersion,
teleports, right clicks): no TimerA or TimerB failure, no flag; single unconfirmed TimerC failures at 300 ± 200 ms, as
before. The largest TimerB balance from 1.12.2 on is 93 ms of the 100. Corpus and simulator baseline unchanged.

## Modern servers (from 2026-12-22)

On a modern server (`docs/design/multi-server-version.md`; only flags) a 1.21.2+ client's `CLIENT_TICK_END` reaches the
bridge itself. A tick without a movement packet becomes a status-only flying packet, so every tick is counted once:

- Nothing is given back to TimerB for teleport answers: ViaVersion counts one as its tick's movement, the client's own
  tick end does not.
- The client's timer is the one of every 1.12.2+ client (`Protocols.steadyTimer`, above): no dip, no freeze allowance.
- The server ticks no player for a packet, so a status-only packet or a use rotation is no extra tick for TimerA, and a
  move that proves "no tick skipped" (`movedEveryTick`) is not used there: riptide, wind charges and elytra move a player
  in ways that are not followed yet. Both matter to 1.20.5-1.21.1 clients only.
- `/tick rate`, `freeze` and `step` (`ClientboundTickingStatePacket`, `TickingStepPacket`): the client ticks every
  `max(50 ms, 1 s / rate)`, and every 50 ms while frozen (`Minecraft.getTickTargetMillis`). `latency/TickRate` keeps the
  shortest and longest length the client may run until the change is proven applied: a transaction written after it is
  answered, the frame that handled it is over, and one more tick, which began at the old length. TimerA and TimerC
  count the shortest, TimerB the longest; the tick-sized constants and TimerA's margin scale with it. A change starts
  the three again as a join does.
- TimerC's windows are as many ticks long at any rate, and its jitter spread is the plain average from the first tick on:
  without the 1.8 dip after the join, an average that starts at 0 failed 1 tick per about 200 minutes at 300 ms ping and
  200 ms jitter.

Measured (`TimerTickRateTest`, all legit profiles x 200 seeds x 5 min, with and without a script of 16 rate, freeze and
step changes, rates 1 to 60): 0 failures, except 1 single TimerC tick (never confirmed) at 300 ms ping and 200 ms
jitter; the 1.8 path has the same there (1 in 400 seeds). A 5 % faster and a 10 % slower client are caught at rates 20, 10
and 5.
On a real Paper 1.21.11 (`LiveModernServerTest`): 0 flags for legit clients through rates 7 to 40 and a freeze, also
joining at rate 10; 1.1x gives TimerA and TimerC, 0.8x TimerB.

## Limitations

- Detection time is roughly `(ping / 2 + margin) / (speed-up − 0.1%)`: a 1% timer needs 15–70 s, more at high ping or low
  frame rate; below ~0.2% it is never detected (clock drift allowance). Each freeze or death screen also hands out up
  to 550 ms of catch-up allowance, which slows detection on clients that freeze often.
- A client that withholds transaction answers keeps `clock` old and can bank that much time; withheld answers show up
  as transaction RTT spikes and are BacktrackB / FakeLag evidence (Phases 4 and 10), not handled here.
- The legit corpus is short (2 legit traces, ~4 minutes, low ping). No real high-ping, low-fps or packet-loss traces
  yet; the defaults stay provisional until there are.
- Event-loop saturation on the server delays reading inbound packets; this looks like uplink clumping and is handled by
  the clock lower bound, but it has not been measured on a loaded server.
- TimerB judges clients below ~7 fps leniently and does not detect a client that stops ticking entirely.
- Each freeze also hands TimerB up to 1 s of allowance (spent no faster than the vanilla dip could use it) and
  restores the full margin for 30 s, so a slow timer right after a freeze is detected later. The same holds after
  the camera was on another entity for over 800 ms.
- Freezes together with extreme uplink jitter: a client freezing for 1.0-1.4 s every 20 s behind uniform uplink jitter
  of 300-400 ms (150 ms ping) fails TimerC 3-4 times in 15 x 10 min (2-3 before the 2026-12-21 audit) and TimerB 3
  times at 400 ms: the 3 s floors right after a gap are too noisy with jitter that wide. No real trace shows it.
- Movement gained by the extra ticks is not undone by the drop alone: the next accepted packet carries the whole
  position, so the server applies it. A confirmed TimerA sets back (`mitigation.setback`).
