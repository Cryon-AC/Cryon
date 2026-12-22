# TickBaseA, TickBaseB

`core/.../check/tickbase/TickBaseChecks.java`. Native 1.8.x clients only. Alerts, no ban (`ban-vl: 0`), no mitigation.

| Check | Cheat it targets | Fails when |
|---|---|---|
| TickBaseA | TickBase / "tick shift": the client pauses its ticks while it keeps running, then runs the banked ticks at once to close in and hit first | a pause with proof that frames ran (lead ≥ 100 ms + `margin`) ends in a burst with ≥ 80 % of the paused ticks, and an attack arrives in the burst or ≤ 150 ms after it |
| TickBaseB | TickBase "Past" of 2 ticks (and longer pauses with a short proof) | the same pause, burst and hit, proven by prompt answers: every answer in the pause ≤ 20 ms over the floor, transactions written ≤ 55 ms apart, and the proof's lead + floor ≥ 75 ms (+ `margin`) |

## Why TimerA/TimerB do not see it

TimerA clamps the tick clock to the transaction clock: after a pause, the clamp hands back the paused time and the
burst spends it, exactly like a vanilla catch-up after a freeze (≤ 10 ticks per frame). TimerB caps a tick's clock
progress at 150 ms and only judges on ticks, so a pause without ticks is invisible to it. The other variant (burst
first, pause afterwards) runs ahead of the transaction clock and is TimerA's.

## Proof that frames ran

Two transaction answers arrive after the last flying packet. The later one answers a transaction the server wrote
`lead` ms after the earlier answer had already arrived. TCP keeps the client's order, so the client wrote both answers
with no tick in between, and in real time at least `lead` apart (answer 1 left before it arrived; transaction 2 was
read after it was written), whatever the network did. A frozen game cannot give that proof: it answers everything in
its first frame after the freeze, then runs its catch-up ticks.

**Not the burst's own frame (2026-12-21).** Vanilla answers at the start of a frame and runs that frame's ticks right
after (P1). One frame that hitches 300-500 ms after an answering frame without a tick (none due yet) therefore gives
the same pair: answer 1 from the frame before the hitch, answer 2 to a transaction written during the hitch, from the
frame that then runs the catch-up ticks, with a click queued during the hitch. The packet fuzzer (`docs/FUZZ.md`)
produced exactly that in 16 of 300 vanilla seeds on `main` (20 flags, some confirmed). TickBaseA now counts only leads whose later answer arrived more
than `BURST_GAP` (10 ms, chained over answers that arrive together) before the burst's first flying packet. A real
TickBase pause keeps answering from its running frames, so its proof comes from the frames before the burst; the
burst frame's own answers add at most one server tick of lead, which the red team search did not lose
(`holes.tsv` unchanged). TickBaseB is unchanged (its prompt rule already excludes a hitch). Test:
`TickBaseChecksTest.oneHitchedFrameIsNotProof` (fails without the change); fuzzer 0 of 1,300 vanilla seeds after
(with frame-rate changes, hitches, TCP stalls and server lag).

## Measured (2026-11-19)

All 145 project traces + 113 corpus traces (256 replayed): **0 failures**. Pauses with proof ≥ 100 ms exist in legit
traces too (`legit-player-02`: 286 ms gap, 191 ms lead, 5-tick burst; `velocity/(test10)027_alfa`: 240 / 185 / 4;
`fastbreak-fastmine-1.0-150ms`: 215 / 187 / 4). That is the same thing that made BlinkB's "answers from two frames"
path flag live players on 2026-10-29: some clients probably answer transactions off the game thread while a frame
hitches. None of them had an attack in or right after the burst, which is the gate here. Timer traces (Drip pulses,
Drip 5.0 steps, Vape slow) give 8-15 proven pauses each, but bursts of 1 tick (slow timer, not TickBase).

Unit tests (`TickBaseChecksTest`): TickBase pauses of 4 and 6 ticks before hits fail, the second is confirmed; a
freeze that answers in its first frame, a pause without a hit, a short burst and a 1-tick pause pass.

No TickBase cheat trace yet. Wanted: a TickBase/TickShift module in combat (several settings), and legit fights on a
low-end PC / Lunar / Badlion with frame hitches.

Known false-positive risk: a client that answers transactions off the game thread, hitches for 100+ ms right before a
click and then catches up. A legit catch-up after a hitch shows up with an attack only if the player clicked during the
hitch; it has to happen twice within ~4 minutes (decay 0.002 per tick) to confirm.

## Related ideas checked (2026-11-19), not built because they are covered

- **Latency that rises in combat** (FakeLag/Backtrack only near an opponent): BacktrackG (fastest round trip per second
  while fighting vs. the calm median), BacktrackA/B (holds tied to combat). Network simulator, Backtrack 100/200 at
  80-300 ms RTT with 10/40 ms jitter: BacktrackD (since 2026-12-20 part of G) confirmed in every seed, 0 on the legit lines. Holds tied to distance
  were measured and rejected on 2026-11-16 (`backtrack-fakelag.md`).
- **Knockback acknowledged but the movement delayed**: KnockbackDelayA/B (all 6 KB-delay traces confirmed).
- **FakeLag released in fixed bundles**: BlinkC/BlinkD (same-length holds), FakeLagB (pulsing).

## TickBaseB: the short pause (2026-12-15)

TickBaseA needs a lead of 100 ms because a frame hitch can give large leads (the 185-191 ms legit pauses above). A
pause of 2 ticks gives leads of 60-75 ms at a 20 ms line, under that. TickBaseB proves it another way.

**Why vanilla cannot reach 75 ms.** 1.8.9 handles packets at the start of a frame (`scheduledTasks`), before that
frame's ticks, and runs a tick in the first frame after one is due (every 50 ms of the timer). Two answers with no tick
between them come from a frame after the last tick's frame and at the latest from the next tick's frame, so the frames
are at most 50 ms apart (one tick, the frame the last tick ran in subtracted). The proof gives `f_b - f_a >= lead +
round trip >= lead + floor`, so a vanilla client has `lead + floor <= 50 ms`. A hitch stretches the frame of the next
tick, but every transaction written during the hitch waits for the frame after it; with transactions written at least
every 55 ms and every answer in the pause at most 20 ms over the floor, no hitch longer than that is possible.

| Traces | Largest `lead + floor` (prompt, dense) | TickBaseB |
|---|---|---|
| Corpus + archive (all legit and cheat traces) | 44 ms (`legit-pvp-a-01`) | 0 |
| Simulator legit (clean, 80/150/300 ms, wifi bursts, loss, freeze, combat) | 48 ms | 0 |
| Simulator TickBase Past 2 / Future 2 / Past 4 | 95 / 98 / 195 ms | 25 / (TimerA 51) / (TickBaseA 51) |
| Simulator Timer pulse / TimerRange | 93-96 ms | 0 (no burst with a hit) |

Not caught: Past 1 and Future 1. They move one tick by up to 50 ms, inside what one tick plus a frame allows.
Known risk: a client whose network thread answers transactions while the game thread is stalled would look
prompt during a hitch (the reason TickBaseA keeps 100 ms). None of the traces shows it with the gates above.

**Any ping (2026-12-22).** The bound is on `lead + floor`, not on the lead alone, and the lead is signed: when the round
trip is longer than the pause, transaction 2 was written before answer 1 arrived, the lead is negative, and
`f_b - f_a >= lead + floor` holds all the same. TickBaseB used to ask for a positive lead as well, so its precision
depended on the ping. That condition is gone; the 75 ms span, the prompt rule and the dense-writes rule are unchanged.
Corpus, archive and simulator baseline unchanged, 0 TickBase flags in 300 vanilla and 300 version fuzzer seeds. On lines
with more than about 20 ms of jitter the prompt rule still refuses the proof. Test:
`shortResponsivePauseFailsBWhateverThePing`.

## Tick bank (red team 2026-12-22)

A variant that keeps ticking: the client attacks on its fresh view, holds that tick's flying packet and the next ticks'
while it keeps answering, and sends the hit and the held ticks at once before its next tick (red team `tickbank-20ms`,
`tickbank-80ms`; `VanillaCombatSimulation.Config.flyingHoldTicks` with `flyingHoldBank`). The answers give the same
proof as a TickBase pause. Hold 2 ticks: TickBaseB (confirmed at 20 and 40 ms, flagged at 80 ms); 3+: TickBaseA
confirmed. A 1-tick hold is Past 1's hole (at most 0.11 blocks beyond the target shown at release in the simulator).
Measurements in `docs/checks/reach-hitbox.md`.

