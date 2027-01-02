# TimerA, TimerB

Both checks run once per client tick (`PlayerContext.TickListener`). In `core/.../check/timer/`: `TimerChecks` is the
wiring, `FastTicks` TimerA, `SlowTicks` with `TimerDip` (what a vanilla timer loses after a freeze, by
`core/latency/FreezeDip`) TimerB, `FrameLengths` the client's frames, `ExtraTicks` packets that tick the player without
being a tick. A 1.8.9 client on foot or riding sends exactly one flying packet per tick (client reference M1); the
immediate `C06` answer to a server teleport is not a tick (M4) and never reaches the checks, because `PlayerContext`
does not raise a tick for it. 1.9+ clients skip idle ticks; they have their own sections below.

| Check | Fails a tick when | Magnitude |
|---|---|---|
| TimerA | the client has run more ticks than 20 per second of its own clock allow, by more than `margin` ms | ms ahead beyond `margin` |
| TimerB | the client has run fewer ticks than 20 per second while it kept processing packets, by more than `margin` ms | ms behind beyond `margin` |

Movement speed (water, ice, potions, sprinting) does not matter here: the tick rate is 20 per second in every case.

TimerC, which watched the drift of the arrival times, was removed on 2026-12-23: TimerA fails every timer it did, a 1 %
one at 200 ms ping after 33 instead of 20 s (`docs/checks/removed.md`).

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
A client at 20 fps or less takes the lowest RTT of the last minute instead (see "Lag and low frame rates").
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
without sending them (M1), so only that tick is proven (2026-12-21). The same for the first tick after a respawn or a
world change (`S07`, 2026-12-26): a dead client sends nothing until its new player. The balance starts at, and never goes below,
−150 ms, deeper by what may be waiting on the line. The check judges the lowest balance over the last 150 ms of arrival time: when the clock jumps
and the ticks the client ran meanwhile arrive in the same moment, the spike is gone before it counts, while a slow
client stays up.

After a tick gap over 800 ms (a possible client freeze over 1 s) the vanilla timer may run slow for some seconds and
lose up to 1 s in total (client reference M6): each clock sync across a freeze moves `timeSyncAdjustment` at most a
fifth of the way to zero, and it recovers a fifth of the way back per second. Each such gap grants 1 s for 30 s (what
earlier ones left counts for at most twice what their dip can still lose) that absorbs positive balance, but only on
ticks less than 500 ms apart (a client ticking every half second or slower is a slow timer, not a dip), and per tick at
most twice what a client slowed by that modelled dip loses (up to 20% after one freeze, fading by a fifth per second).
So a slow timer switched on right after a freeze is no longer hidden by the whole second. Found on a real trace (a
Backtrack trace, 5.5 s freeze, then 6 TimerB failures); the simulator models it.

The margin applies in full only while a freeze allowance is alive (30 s after a freeze). Otherwise a tenth of it
(30 ms by default, a third until 2026-12-04) is used: without a recent freeze, legitimate balances stay far below that (largest on the
corpus: −10 ms; 0 failures on all 295 traces down to 30 ms; simulator: 0 failures down to 15 ms). Slow timer is low weight (design §5.E); it is also what a badly lagging
client looks like.

**External review (2026-12-20).** Twelve findings on `TimerChecks`, each checked against the code, the simulator and
the red team:
- 30 s of full TimerB margin after join (§2): needed. The 1.8.9 timer runs slow after the loading frame
  (`timeSyncAdjustment`); with the full margin for 10 or 20 s instead, or the calm margin at once, legit simulator
  clients fail TimerB (150 ± 80 ms, 30 fps with freezes, ideal). Cost: a slow timer switched on at join is caught
  after 12 s at −10 % (3 s after a calm minute).
- Dip escalation by repeated gaps (§3): a gap counts only over 800 ms, and a hold that long is caught by BlinkB. New attack `timer-slow-blink` (a slow timer behind
  holds of any length and period): the same as without holds. A pause in which the frames stop loses its ticks
  in vanilla as well, so it is credited at most 150 ms whatever the dip.
- No reset on death, respawn or teleport (§6): the checks model the client's clock, which none of those touch (a
  teleport answer is not a tick), and a catch-up grant already ends with its frame. A reset would let a cheater clear
  TimerB evidence by respawning. Since 2026-12-26 only the silence before the first tick after an `S07` proves nothing:
  the balance stays (`respawnsDoNotHideASlowTimer`).
- One `grantClock` for 32 grants (§7): a grant is only made when the frame changes, after all older ones are settled,
  so at most one is live (since 2026-12-24 `FastTicks` keeps only that one). `takeExcessTick` (§12): single writer, read right after its flying packet on the network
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

Known false-positive risks (none seen): a client whose system clock is stepped forward (NTP) by δ < 1 s makes
`Minecraft.Timer` run up to δ fast over ~5 s (timeSyncAdjustment); an uplink that gets faster while the downlink gets
slower by the same amount (round trip unchanged).

## Alerts, buffer and confirmation

As for the combat checks: every failed tick is reported (staff alert and `violations.log`), and a per-player buffer
decides whether it is confirmed. A failed tick adds `1 + min(1, magnitude / 50 ms)`, a passed tick removes `decay`, and
a failed tick that leaves the buffer at or above `threshold` is confirmed. Decay is per tick (20 per second), hence
the small default.

| Setting | TimerA | TimerB |
|---|---|---|
| threshold | 2.5 | 2.5 |
| decay (per passed tick) | 0.002 | 0.002 |
| margin (ms) | 50, minus half the lowest recent RTT | 300 (30 without a freeze in the last 30 s; for a 1.12.2+ client that skips idle ticks 0, and a third of what the setting has above 300) |

## Measured on recordings

**Real corpus** (8 traces, 2 legit and 6 cheat traces without timer, ~10,200 ticks, 8–16 ms ping): **0 failed ticks**
for TimerA and TimerB on every trace. Largest TimerA lead over arrival time +0.2 ms (legit A; the margin is 50 ms), largest TimerB balance
47 ms. The NPC trace recorded before the spawn fix (not in the corpus) also gives 0 / 0.

**Real traces sped up** (`replay/.../TimerTraceTest`): after 10 s, one extra tick is inserted for every
`1 / (speed − 1)` real ones. Seconds from the start of the speed-up to the first alert / first confirmed:

| Trace | 1% | 2% | 3% | 5% | 10% |
|---|---|---|---|---|---|
| legit PvP, player A | 15.0 / 39.0 | 7.4 / 10.0 | 5.0 / 6.6 | 3.0 / 4.0 | 1.4 / 2.0 |
| legit PvP, player B | 20.2 / 69.6 | 7.5 / 10.0 | 3.5 / 6.7 | 3.0 / 4.0 | 1.5 / 2.0 |
| reach-cheat-01 | 25.8 / 31.0 | 9.0 / 23.4 | 5.2 / 16.4 | 2.8 / 6.4 | 1.7 / 2.2 |
| KillAura | 15.0 / 20.0 | 10.0 / 12.5 | 6.7 / 8.4 | 4.0 / 5.0 | 6.5 / 7.0 |

**Real timer clients** (in the corpus as `timer-*.actrace`). Each tick
above 20 per second of the client's clock failed TimerA once, so the alert rate follows the timer setting (a 2x timer
gives about 20 alerts per second). In 2-second windows:

| Setting seen in the trace | Ping | TimerA |
|---|---|---|
| 1.5x - 10x | 15 / 190 ms | every extra tick fails and is confirmed |
| ~1.04 - 1.1 | 15 / 190 ms | 1-3 confirmed alerts per 2 s |
| ~1.01 - 1.02 for ~15 s (`timer-cheat-03`) | 15 ms | 2 alerts, not confirmed until the setting rose to ~1.04 |
| ~1.01 for ~8 s (`timer-cheat-04`) | 15 ms | no alert yet (a 1% timer gains one extra tick per ~6 s) |
| 0.95 | 15 ms | TimerB: 1-2 alerts per 2 s |
| 0.3 - 0.9 | 15 / 190 ms | TimerB confirmed |
| ~0.1 (`timer-cheat-05`) | 190 ms | TimerB confirmed |

No alert fired while a timer was off. A 25-minute recording at ~200 ms ping that was meant to contain a timer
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

Real traces: a timer going from ~1.0 to ~0.9 (`timer-cheat-01`) is now flagged about 3 s after the slow-down
instead of 12 s; the step-down to ~0.9 at 200 ms (`timer-cheat-02`) after ~3 s instead of ~5 s.

The simulator is written from the same reading of the client as the check, so it proves internal consistency and
robustness to the network effects it models, not real-world accuracy.

**Sharpened 2026-10-21** (drift 0.2% to 0.1%, margin minus half the lowest RTT). Same legit results: 0 failed ticks on
the corpus and all simulator profiles. A constant 1.01 and ~190 ms ping (73 s): 10 alerts / 8 confirmed,
first alert after 18 s (before: 6 / 4, first after 32 s). 1.1x for 1 s every 15 s injected into real traces: legit PvP
A at 15 ms 5 of 7 bursts alerted and confirmed (before 3, none confirmed); 25 minutes at ~200 ms 99 of 101 bursts
(before 94). The tables above were measured before this change.

**Fixed 2026-11-28 (join on a slow server).** On a test server (10 TPS) the first transaction RTTs after join were 2-3.7 s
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
outlives the old 1 s settlement. Real traces sped up (`TimerTraceTest`): killaura-cheat-01 at 10% 6.5 -> 1.5 s, 1% 15.0 ->
10.0 s; legit PvP A at 1% 15.0 -> 10.0 s. Real timer traces: unchanged within one tick (timer-cheat-06 first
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
4 s window went on 2026-12-24: ticks of one frame that far apart are never ahead of their arrival.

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
5.0/6.6 -> 2.2/5.1, 10% 1.4/2.0 -> 0.4/1.5; legit PvP B 1% confirmed 39.9 -> 20.2 s; Reach 3% confirmed 14.3 ->
9.0 s; killaura-cheat-01 5% 3.0/4.0 -> 2.0/3.0. Real timer traces: 2-8 more failed ticks each (timer-cheat-06: 9 ->
11). Legit: 0 failures in the simulator (all profiles, ±0.05% clocks) and on all 298 corpus and project traces at the
default margin. Headroom shrank: at margin 30 two lag-cheat traces (fakelag-cheat-04, KnockbackDelay 200-250) fail
once, at margin 5 two legit traces fail (`legit-drop4-delta002` 14, oracle micro-lag 2); the default stays 50.
Regression: `catchUpEndsWithItsFrame` (a freeze, one tick, the next transaction answered, then 10 ticks: 0 failures
before, at least 7 now).

**Audit 2026-12-21 (lag spikes, server lag, alt-tab, 1.8.9 flying rules).** Both checks against the
simulator (`TimerSimulation`, 3-5 seeds of 3-10 min, client clocks 1.0 and ±0.05 %) and the red team. Clean without a
change:
- Very low frame rates, 1-12 fps steady and uneven, at 1, 20 and 150 ms: 0 failures
  (`veryLowFpsIsNotATimer`, 1-7 fps).
- Server pauses (a stop-the-world GC: nothing written or read for 0.1-3 s, every 2-10 s) at 20 and 150 ms: 0
  failures (`serverPausesAreNotATimer`, 0.3-3 s). Server lag spikes, uplink and downlink stalls, long freezes,
  tabbing out and back, steady low fps with hitches: the existing tests, unchanged.
- The 1.8.9 flying rules (one flying packet per tick M1, the teleport answer is no tick M4, at most 10 catch-up ticks
  per frame and the timer dip after a freeze M6) were already modelled, except the camera (fix 1).

Fixed:
Spectator camera (TimerB). With the camera on another entity (`S43`) the client runs its ticks but sends no
   flying packet (M1), and it keeps answering transactions. TimerB credited the clock's whole progress across the
   silent time (up to 150 ms a tick) and then missed the ticks: the camera away for 100 ms every 6 s at 40 ms failed
   192 legit ticks in 5 x 5 min, every 1.5 s about 1,640. The tick after such time now gains at most one tick: 0
   failures for 100-1500 ms every 1.5-6 s, and a 5 % slow timer between windows of 100-500 ms still fails TimerB
   after 6.4-7.6 s (`cameraOnAnotherEntityIsNotASlowTimer`). A window over 800 ms is a tick gap like a freeze and
   grants the freeze allowance.
Margins re-measured (#66): TimerA's 50 ms is the floor of a 10 fps client on a LAN (the live test's tabbed-out bot
failed 0.04 ms beyond it before the 1 ms timing tolerance); TimerB's calm 30 ms is what is left of the full margin outside freezes (the
external review measured the full one as needed for 30 s after a freeze). None can be tightened on today's evidence.

Adaptive strictness (`adaptive.md`) tightens TimerA's margin to 15 ms for a player other checks flag, a value measured on
traces of high frame rates. A tick waits for the client's next frame, so that fails honest slow clients on a short line.
Since 2026-12-22 the margin never goes under the client's own frame (`FrameLengths.floor`: the highest frame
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
  since the tick before it, so answers held for longer than that still come back in full; from 2026-12-28 two gaps over
  150 ms in a row add up (`Standstill`).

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
within 10 s; since 2026-12-26 a world change adds nothing to the balance (see "Lag and low frame rates").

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
- Corpus: unchanged, TimerA has 0 legit failures, so no legit packet is ever dropped.
- `/ac info <player>` shows the number of dropped packets.

## 1.21.2+ clients through ViaVersion (from 2026-12-20)

Judged by the same model where the client's `CLIENT_TICK_END` is read (from 2026-12-28: any ViaVersion on this server, or a
1.21.2+ server): a tick without movement gets a status-only flying packet, so a flying packet ends every tick as for 1.8
(`docs/CLIENT-1.9.md`). ViaVersion on the proxy and 1.9-1.21.1 skip idle ticks; from 2026-12-21 they are judged as in the
next section. Where only ViaVersion 5.13's own flying packet comes, a teleport answer counts as its tick's
movement, so after a teleport to the last sent position (a freeze plugin teleporting every tick) that tick has no
flying packet of its own; each teleport answer of such a client gives TimerB one tick back
(`TimerTickEndTest`: an answer every 2nd tick, 0 failures with it, over 100 without). ViaVersion's rotation packet
before a 1.21+ use-item packet is not a tick (`clientUseRotation`, `docs/CLIENT-1.9.md`); when it has the rotation last
sent it may be the only flying packet of an idle tick, and TimerB gets that tick back (`stillUseRotations`; a use every
4th tick while standing still: 0 failures), unless the span's movement shows that every tick sent a packet of its own
(`movedEveryTick`): else ten right clicks a second hid a 0.8x timer. The position-and-look packet a 1.17-1.20.6 client
sends itself before each use-item packet is not a tick either and never stands for one (`UseRotationsTest`: walking with
a use every 4th tick, 0 failures; as flying packets, before 2026-12-22, they were extra ticks). Their extra ticks
are dropped as those of 1.8.9 (`timer-drop`, from 2026-12-26).

**Put back again and again (2027-01-02).** The first tick after a teleport ends in the same place, and with the next
teleport there under way its packet passes for that one's answer, so the tick gets a packet from its own end. The last of
the answers then finds no teleport left, and it counted as one more tick: Mojang's 1.21.11 client, whose boat broke under
it in the ground of a 1.8.8 server, was put back about 8 times a second for 200 s and failed TimerA 9 times (TimerDrop
took the packet, 7 were confirmed). Where the tick ends are read, a packet that may be such an answer is no tick for
TimerA, and TimerB gets one back. It is known by the last teleport's look, too, when that differs from the first one's in
the same server tick (`TimerPutBackTest`; the recording has no failure after).

## 1.9+ clients that skip idle ticks (from 2026-12-21)

1.9-1.21.1 send nothing in a tick without movement, rotation or an onGround
change, apart from a position every 20 ticks; ViaVersion on a proxy fills such ticks with a status-only packet on its
own 50 ms clock. They are now judged instead of skipped:

- A status-only packet with unchanged onGround is not a tick (`PlayerContext.tickStatusOnly`): TimerA/C count only
  ticks the client really sent, which a fast timer still speeds up.
- TimerB judges only ticks proven to have come right after the previous one: `TickGaps.adjacentInFreeFall()` (the fall
  between them is larger than a skipped tick could hide), from 2026-12-22 `TickSpans.movedEveryTick()` (the player moved
  farther than a tick after a skipped one can: walking, sprinting, jumping), or from 2026-12-26 `TickGaps.exactFall()`
  (the move is exactly the next one of a free flight, which also proves the rise of a jump). An unproven tick keeps the
  balance and moves its clock up to the present, so the slowness of a sprint adds up across the stops in between (Grim's
  NegativeTimer starts over). From 2026-12-22 (#302) the fall must be a free one: the move into the previous packet is the air step `(dy - 0.08) * 0.98` from the move
  before it. Without the world the fall alone also "proved" a hover in flight (dy 0) and a 1.13+ player sinking in
  water (0.025 a tick, under the threshold), which skip ticks: 2 of 300 fuzzer version seeds (1.14.4 and 1.9, both
  hovering) failed TimerB.

- **A version named late (2026-12-26, #469).** A proxy names the version up to 2 s after the join. Until then the
  translator's packets for skipped ticks counted as a 1.8 client's own ticks, so a client that froze while it loaded the
  world stood far ahead with a full buffer, and its first late packet after that was a confirmed TimerA flag (`proxied`
  seeds 7015073, 7030351). Once the version is named, both rules start again as at a join and every rule empties the
  buffer it filled under the wrong release (`SubCheck.forget`). Prediction and GroundSpoof judge the ticks later, on the
  main thread, and do so where the first tick after the naming comes in their queue (`TickQueue.NAMED`).
- **Held by a teleport per tick (2026-12-26, #469).** The first tick after a teleport ends in the same place, in the air
  as it has no motion yet, and its packet passes for the answer to the next teleport there. The tick after it finds the
  ground again, so its status-only packet looked like one that changes nothing, sent before the translator could have
  (`teleports` seed 7000681 on a slow PC). One such packet per answer is the client's own (`ExtraTicks.ownGround`).

Measured (`TimerSkippedTicksTest`, 1.12.2 client at 60 fps, idle/walk/jump/fall, ping/jitter 20/0, 80/40, 150/80,
300/200 ms, with and without ViaVersion's filler, 3 seeds x 300 s): 0 failures. Timer 1.05 while moving: TimerA 111
with or without the filler. Timer 0.6 while falling: TimerB 104 (112 before the free-fall proof, which
starts one packet later in each fall). Hovering or sinking in water at 80 ± 40 ms, 3 seeds x 300 s: 0 failures (543
TimerB failures in one hover seed before). Packet fuzzer, 300 version seeds: TimerB 0 (2 before). The
real 1.21.9+ trace (`ViaTraceTest`, 2,821 ticks): 0 failures (139 TimerB failures when read as a 1.8 client).

## 1.9+ clients: slow timers, held ticks and hidden player ticks (from 2026-12-22)

`ModernTimerSimulation` is a 1.9-1.21 client behind ViaVersion (its timer and frames, movement threshold, position
reminder, tick end, idle filler, use rotations, teleports; freezes, stalls on either side of ViaVersion) with cheats;
`TimerModernClientTest` runs it. What it showed, and the rules since:

- **Margins of TimerB.** From 1.12.2 (protocol 340) the client's timer is plain elapsed time, without the 1.8.9 clock
  sync that dips after a freeze, so there is no freeze allowance and never the whole margin: 100 ms within 30 s of a
  freeze, else 30. Up to 1.12.1 the allowance and the whole margin (300 ms) stay for those 30 s. A client that skips idle
  ticks pays for its frames in each stretch instead (next section) and from 1.12.2 has no margin on top; up to
  2026-12-26 it always had 100 ms, or 300 up to 1.12.1. A setting above the standard 300 still counts for it: a third of
  the difference, so 600 gives it 100 ms (`TimerModernClientTest.anOwnersWiderMarginCounts`).
- **Standing still is no freeze (2026-12-26).** A client that skips idle ticks sends nothing for up to a second. Up to
  1.12.1 that passed for a freeze, so a player who stood still now and then always had the whole margin and a new second
  of allowance. A frozen client answers nothing either, so the gap between the answers must be as long.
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
  TimerA before).
- **onGround after a teleport.** A 1.9+ client answers a teleport with onGround false but keeps its own state, so the
  packets after it are compared with the ground of the last real tick (`SelfState.tickGround`), not with the answer's.

Measured (40 ± 10 ms, 60 fps, 20 runs of 110 s, mean time to the first flag of the runs that caught it; an arrow is the
change of 2026-12-26). Before 2026-12-22 a client that skips idle ticks was not judged at all:

| Cheat | 1.9-1.12.1 | 1.12.2-1.21.1 | 1.21.2+ tick end |
|---|---|---|---|
| 0.9x sprinting | 9 s | 4 → 3 s | 4 s |
| 0.8x sprint jumping | 12 → 4 s | 6 → 2 s | 2 s |
| 0.8x, all kinds of movement | 19 → 10 s | 9 → 4-6 s | 2 s |
| 0.9x, all kinds of movement | 15 of 20 → 18 s | 14-20 → 6-8 s | 4 s |
| 0.95x, all kinds of movement | 2 of 20 → 33 s | 15 of 20 → 19-27 s | 9 s |
| 0.9x with 5 right clicks a second | 12 of 20 → 19 s | 14-17 → 7-10 s | 8 s |
| TimerRange (3 ticks 0.45x, 5 ticks 1.5x, every 43) | 1 of 20 → 34 s | 14-18 of 20 → 20-26 s | 11 s |
| 10 ticks held while idle, run at the first step | 7 s | 7-8 s | 7 s |
| 5 ticks held | 19 s | 19-20 s | 10 s |
| 1 status-only packet more a tick | 0.1 s | 0.1 s | 1 s |
| 3 use rotations a tick (1.17+) | | 5 s | 5 s |
| 6 ticks 0.67x, 10 ticks 1.43x | 7 s | 6-7 s | 5 s |
| 1.05x | 7 s | 7-8 s | 5 s |

Legit: 53,760 runs of 200 s (ping 2-300 ms, jitter 0-200 ms, 5-240 fps, freezes, stalls on both sides of ViaVersion,
teleports, right clicks): no TimerA or TimerB failure, no flag. Corpus and simulator baseline unchanged.

## Lag and low frame rates (2026-12-26, #34)

A tick that fails TimerA is dropped (`mitigation.timer-drop`), a confirmed TimerA sets back and a confirmed TimerB
weakens the player's hits. So no tick of a legitimate client may fail either, however slow its PC or bad its line:

- `TimerLagTest`: 1.7.10, 1.8.9, 1.21.11 through ViaVersion and on a modern server, and six releases that skip idle
  ticks (with and without ViaVersion's filler), at 144, 60, 30, 20, 13, 10, 7 and 5 fps on seven lines (steady, jitter,
  more jitter than ping, lost segments, hitches, stalls, everything), and jumps at exact frame rates.
- `PacketFuzzTest.timerOnSlowPcs`: Timer alone on the packet fuzzer's clients at 5 to 20 fps with eight times as many
  frames that hang and segments that are lost, 300 seeds in CI (`docs/FUZZ.md`).

What they found, all false flags but the last:

- **Several ticks a frame (TimerB, clients that skip idle ticks).** Below 20 fps the first tick of a frame got the whole
  frame's time, and a later one that nothing proved did not take its 50 ms, although a tick that sends a packet was run.
- **Jumps in step with the frames (TimerB, the same clients).** Such a client is judged in stretches of proven ticks. A
  stretch may begin with a tick that ran at once and end with one that waited for its frame, and at an exact frame rate
  (vertical sync, a frame limit) every jump does so alike: 12 ticks are 18 frames at 30 fps. The balance rose with each
  one, until a player who only jumped was confirmed. A frame (`FrameLengths.floor`) is taken off each stretch's gain
  now, and at 20 fps or less the stretch's last frame does not count at all: the client may have landed in the frame's
  first tick and stood still in the others, which send nothing.
- **Death and world changes (TimerB).** A dead client's body ticks 20 times more and then sends nothing until the `S07`
  (M1). A hitch over its last packet and the silence each gave up to 100 ms.
- **A slow PC on a line with more jitter than ping (TimerA, all clients).** At 20 fps or less a tick can run a whole tick
  late, which is the 50 ms margin, so half of the RTT taken off it must be certain. The lowest one rises 2 ms a second,
  and on such a line short round trips are far apart. At these frame rates it is the lowest of the last minute now. A 1 %
  timer there is confirmed up to a second later (16.9 s instead of 15.9); above 20 fps nothing changes.
- **Standing still passed for a freeze (TimerB, 1.9-1.12.1)**: no false flag, but it hid slow timers (section before).

| Legit sessions with a failure | Before | Now |
|---|---|---|
| TimerB, fuzzer seeds as above, clients that skip idle ticks | 83 of 3,000 (47 confirmed) | 0 of 6,000 |
| TimerB, 5 minutes at 4-20 fps, any line, 1.12.2-1.21.1 | 265 of 12,000 | 0 of 12,000 |
| The same, 1.9-1.12.1 | 31 of 12,000 | 0 of 12,000 |
| 1.9-1.12.1, 4-60 fps, frames that hang up to 3 s | 5 of 12,000 | 2 of 12,000 |
| TimerB, 2 minutes at 4-80 fps, 127 rates that divide a screen's, nine kinds of movement | 3,317 of 82,296 (2,677 confirmed) | 0 of 82,296 |
| TimerB, 2 minutes at 117 such rates of 5-31 fps, a jump every 13 to 32 ticks | 1,176 of 46,800 (1,004 confirmed) | 0 of 46,800 |
| TimerA, 1.8.9, 4-20 fps, ping under 12 ms, jitter 15-80 ms | 110 of 4,000 | 0 of 4,000 |

The two sessions left are 1.9 and 1.12 clients whose frames hang for 1.3 to 3.5 s seven to eleven times in half a
minute: their timer then runs at half speed for real, beyond the allowance. The largest legitimate balance of a 1.12.2-1.21.1 client was
193 ms before and is −35 ms now.

| Slow timer confirmed within 80 s, of 3,456 sessions each (six releases, 12-240 fps, six lines) | 0.95x | 0.9x | 0.8x | 0.6x |
|---|---|---|---|---|
| Before | 1,926 | 3,272 | 3,452 | 3,456 |
| Now | 3,336 | 3,456 | 3,456 | 3,456 |

No verdict on the 192 real traces changed, and the red team's timer and tickbase rows are the same. For clients that
skip idle ticks this rests on the two simulations.

## Busy clients: chunks and long ticks (2026-12-28)

A client handles packets and runs ticks on one thread, and what its answers prove depends on when it handles them:

- **1.8-1.13** at the start of a frame; what arrives meanwhile waits for the next one (the lock on `scheduledTasks`).
- **1.14+** until nothing is left, also what arrives meanwhile (`BlockableEventLoop.runAllTasks`), after the frame has
  counted its ticks. A frame that works on chunks for 200 ms answers a transaction sent after its ticks were due, and
  the next frame catches up from there.
- **1.7** in every tick (`NetworkManager.processReceivedPackets`), so an answer does not end the frame.

**TimerA.** The catch-up of a frame counted from the clock its answers prove, which is too late for 1.14+ and 1.7
(`Protocols.handlesPacketsAsTheyCome`). On 1.14+ the frame's ticks may also catch up what the frame before worked on its
packets, at most ten ticks, and only if a chunk, a new world or a window was written since the last tick's answer
(`PlayerContext.hadToLoad`): the real 1.21.11 client (`LiveGameTest`) needed 100 ms and more for the screen of its first
chest. In the first ten seconds after its first answer anything can take long, since the game's code runs for the first time.
Measured inside the real 1.21.11 client on a computer with too much to do, from the clock its frame read to its last
packet (19 joins, 2026-12-31): the first frame took 0.6 to 2.5 s, and 19 more in the next seven seconds 41 to 165 ms.
Ticks and pictures are as slow there, and the answers do not show which of them it was. Allowing the work on packets
alone still failed the real client in the daily runs, so TimerA starts ten seconds after the first answer of a
1.14+ client (`LatencyTracker.warmsUp`, `TimerBusyClientTest.aGameThatWarmsUpIsNotAFastTimer`, 2026-12-31). A timer that
is on by then fails as fast as before. BlinkB and TickBase take any packet for long work in that time
(`warmUpSequence`). For the whole game that cost detection (`MaceKillTest`, `IdlePacketTest`), and an hour of real
clients never needed it later. Nothing changes on 1.8-1.13.
On modern servers the core hears of chunks (`traceChunk`, by `BlockFeed`) from 2026-12-30.

On **1.7** all that a tick does can take that time, so no answer counts for the frame it came in (`TurnedFrames`). The
timer read its clock before the first of the frame's ticks, so it had come at least as far as the tick before that one
proved. Which tick was the first shows in the view: the mouse turns it once a frame, after its ticks (1.7.10's
`Entity.setAngles` has one caller, `EntityRenderer.updateCameraAndRender`). Only a teleport, a new world and mounting a
horse (`EntityHorse.mount`) turn it within a tick; those are no turn here. A view that turned since the last tick proves
that the frame of that one is over; it began after the turn before, and at most ten ticks ago. Without a turn the frame
may be any with the last tick in it, and may still have ticks to run: up to 450 ms less is proven. So a fast timer is
caught as fast as on 1.8.9 but for one tick more, and one whose player never moves the mouse after about 0.5 s of extra
ticks. The first way (a frame lasts for as long as its ticks come faster than the timer lets them after a pause of 75
ms) did not know a tick of 40-60 ms, which makes no pause.

**TimerB.** Ticks that take over 50 ms make a frame of ten ticks last over 0.5 s, and vanilla loses what else was due
(up to 1.12.1 everything after a frame of over 1 s, and the timer dips). The first tick of the next frame showed the
whole frame's time and the ticks that make up for it came slowly, so the balance stayed up for longer than the 150 ms
window. `BusyFrames` waits for the end of a frame that may be one: ten ticks at most without a new answer. An eleventh tick
proves that it was none, and so does a view that turns inside it, since a client reads its mouse once a frame, after its
ticks (M5); what was waited for is judged then. Three more rules from later the same day:

- **There is no limit to it.** At first only 5 s of such frames were waited for while the player walked without a turn,
  so a slow computer failed after 15 s straight ahead. The limit was not needed: a slow timer answers in the frame of
  almost every tick, so it never has ten ticks between two answers and is caught as fast without a turn as with one.
- **Ten ticks that come at once** (within 100 ms, but for one wait on the line) are a frame that catches up, and the
  eleventh is the next frame's, which on a fast computer comes before the next answer. It ended the wait too early.
- **1.7** answers in every tick, so only a turn shows a frame. Its clock stands still until the view turns, and then
  shows all the time at once, as a 1.8 client's does. Where more than ten ticks came without a turn, they were several
  frames, and any of them may have lost time: what they are behind is not judged.

Simulated (`TimerSimulation`, 1,440 sessions of 150 s per version at 5-100 ms: up to 20 chunks of 10 ms once a second,
ticks of 0-40 ms, freezes; "long ticks": 1,728 sessions, of which 864 with stretches of up to 3 s with ticks of 60-120 ms),
failures / confirmed sessions:

| Legit | Before | Now |
|---|---|---|
| TimerA, 1.7 | 68,529 / 1,226 | 0 / 0 since `TurnedFrames` |
| TimerA, 1.8.9 | 0 / 0 | 0 / 0 |
| TimerA, 1.21.11 | 25,243 / 697 | 15 / 0 |
| TimerA, 1.14-1.21.1 (skips idle ticks, 504 sessions) | 2,497 / 180 | 15 / 0 |

TimerB after the three rules above, sessions of 2 min with a confirmed flag (`TimerBusyClientTest` keeps a cut):

| Legit, the view turns in 0-100 % of the frames | Before | Now |
|---|---|---|
| Ticks of 30-150 ms all the time, 1.7 / 1.8.9 / 1.21.11 | 649 / 143 / 195 of 960 | 0 / 0 / 0 |
| Stretches of up to 3 s with ticks of 60-120 ms, 1.7 / 1.8.9 / 1.21.11 | 1,431 / 0 / 108 of 1,536 | 0 / 0 / 0 |
| The same with 10-50 ms of jitter and 1 % loss, 20-144 fps | 1,498 / 2 / 290 of 1,536 | 7 / 0 / 5 |
| 1.12.2, all three | 0 | 0 |

TimerA on 1.7, 24 sessions of 2 min each at 20-80 ms, whether the view turns in 0, 5, 30, 60 or 100 % of the frames
(`TimerBusyClientTest` keeps a cut), sessions with a confirmed flag, or the median time to the first one:

| | Before `TurnedFrames` | Now |
|---|---|---|
| Legit, ticks of 40 / 45 / 50 / 55 / 60 ms all the time | 11 / 24 / 24 / 23 / 5-11 of 24 | 0 |
| Legit, stretches of up to 3 s with ticks of 60 / 90 / 120 ms | 20-22 / 17-22 / 7 of 24 | 0 |
| The same with 10-50 ms of jitter and 1 % loss, 20-144 fps | 24 / 21-23 / 10-11 of 24 | 0 |
| Timer 1.01x / 1.02x / 1.05x / 1.1x / 1.5x, the view turns now and then | 22.8 / 10.9 / 4.3 / 2.2 / 0.4 s | 28.4 / 13.5 / 5.3 / 2.7 / 0.5 s |
| The same, the view never turns | 22.8 / 10.9 / 4.3 / 2.2 / 0.5 s | 78.5 / 37.3 / 14.5 / 7.2 / 1.5 s |

Slow timers of 0.97x to 0.5x are confirmed after 13, 6.7, 3.1, 1.6 and 0.8 s on 1.8.9 and 1.21.11, as before, whether the
player turns or not.

`TimerBusyClientTest` also has slow timers whose answers come in batches.

## Modern servers (from 2026-12-22)

On a modern server (`docs/design/multi-server-version.md`) a 1.21.2+ client's `CLIENT_TICK_END` reaches the
bridge itself. A tick without a movement packet becomes a status-only flying packet, so every tick is counted once:

- Nothing is given back to TimerB for teleport answers: ViaVersion counts one as its tick's movement, the client's own
  tick end does not.
- The client's timer is the one of every 1.12.2+ client (`Protocols.steadyTimer`, above): no dip, no freeze allowance.
- The server ticks no player for a packet, so a status-only packet or a use rotation is no extra tick for TimerA.
- A move that proves "no tick skipped" (`movedEveryTick`) counts from 2026-12-30: `ModernMoveProof` knows what else moves
  a player there (`docs/CLIENT-1.9.md`, "When a span is proven one tick"). It matters to 1.20-1.21.1 clients only;
  `TimerModernClientTest` plays them on a server of their own version.
- A relative teleport under way does not change where the client last reported to be: until 2026-12-28 it was forgotten, and
  a 1.17-1.20.6 client's use packet sent before the answer counted as a tick (1 of 400 simulated fights, never confirmed).
- `/tick rate`, `freeze` and `step` (`ClientboundTickingStatePacket`, `TickingStepPacket`): the client ticks every
  `max(50 ms, 1 s / rate)`, and every 50 ms while frozen (`Minecraft.getTickTargetMillis`). `latency/TickRate` keeps the
  shortest and longest length the client may run until the change is proven applied: a transaction written after it is
  answered, the frame that handled it is over, and one more tick, which began at the old length. TimerA
  counts the shortest, TimerB the longest; the tick-sized constants and TimerA's margin scale with it. A change starts
  both again as a join does.
Measured (`TimerTickRateTest`, all legit profiles x 200 seeds x 5 min, with and without a script of 16 rate, freeze and
step changes, rates 1 to 60): 0 failures. A 5 % faster and a 10 % slower client are caught at rates 20, 10
and 5.
On a real Paper 1.21.11 (`LiveModernServerTest`): 0 flags for legit clients through rates 7 to 40 and a freeze, also
joining at rate 10; 1.1x gives TimerA, 0.8x TimerB.

**A freeze behind a lost packet (2026-12-28, TimerB, #751).** A legit bot on a 400 ms line was confirmed in the live test
(`rough`) after a freeze of just over a second. A packet had been lost right before it, so the last tick before the freeze
came late, and the server saw 730 ms without a tick: no freeze, no allowance for the slow timer after it. How late a tick
was shows when the next answers come, but the client had frozen in the middle of a tick: it sent that tick before it
answered. `Standstill` now keeps such a gap open for a second, adds what later answers prove the tick before it was late
(two lost packets in a row add up), and takes off the ticks that came faster than the client runs them: it ran those
before the gap ended, so it did not stand still. The dip after a freeze follows its length, and one freeze is counted once.

| Simulator, two minutes, 40-400 ms, 0-2 % loss, 12-144 fps, freezes of 0.7-2.5 s | Before | Now |
|---|---|---|
| Legit: failed / confirmed | 147 / 106 of 14,400 | 2 / 0 |
| Slow timer, 7 % / 15 %, with freezes: failed ticks | 1,102 / 3,418 | 1,326 / 3,909 |
| The same with 1 % loss | 1,005 / 2,785 | 1,132 / 3,285 |
| Slow timer, 7 % / 15 %, no freezes, 400 ms, 1 % loss | 1,246 / 3,624 | 1,182 / 3,343 (20 of 20 sessions confirmed, as before) |

`TimerFreezeTest`.

## Limitations

- Detection time is roughly `(ping / 2 + margin) / (speed-up − 0.1%)`: a 1% timer needs 15–70 s, more at high ping or low
  frame rate. Each freeze or death screen also hands out up
  to 550 ms of catch-up allowance, which slows detection on clients that freeze often.
- A client that withholds transaction answers keeps `clock` old and can bank that much time; withheld answers show up
  as transaction RTT spikes and are BacktrackB / FakeLag evidence (Phases 4 and 10), not handled here.

- Event-loop saturation on the server delays reading inbound packets; this looks like uplink clumping and is handled by
  the clock lower bound, but it has not been measured on a loaded server.
- TimerB judges clients below ~7 fps leniently and does not detect a client that stops ticking entirely.
- Each freeze also hands TimerB up to 1 s of allowance (spent no faster than the vanilla dip could use it) and
  restores the full margin for 30 s, so a slow timer right after a freeze is detected later. The same holds after
  the camera was on another entity for over 800 ms.
- Freezes together with extreme uplink jitter: a client freezing for 1.0-1.4 s every 20 s behind uniform uplink jitter
  of 300-400 ms (150 ms ping) fails TimerB 3
  times in 15 x 10 min at 400 ms. No real trace shows it.
- 1.7: a player who never moves the mouse gets about 0.5 s of extra ticks before TimerA fails one.
- Movement gained by the extra ticks is not undone by the drop alone: the next accepted packet carries the whole
  position, so the server applies it. A confirmed TimerA sets back (`mitigation.setback`).
