# TickBaseA

`core/.../check/tickbase/TickBaseChecks.java`. Native 1.8.x clients only. Alerts, no ban (`ban-vl: 0`), no mitigation.

| Check | Cheat it targets | Fails when |
|---|---|---|
| TickBaseA | TickBase / "tick shift": the client pauses its ticks while it keeps running, then runs the banked ticks at once to close in and hit first | a pause with proof that frames ran (lead ≥ 100 ms + `margin`) ends in a burst with ≥ 80 % of the paused ticks, and an attack arrives in the burst or ≤ 150 ms after it |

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

- **Latency that rises in combat** (FakeLag/Backtrack only near an opponent): BacktrackD (fastest round trip per second
  while fighting vs. the calm median), BacktrackA/B (holds tied to combat). Network simulator, Backtrack 100/200 at
  80-300 ms RTT with 10/40 ms jitter: BacktrackD confirmed in every seed, 0 on the legit lines. Holds tied to distance
  were measured and rejected on 2026-11-16 (`backtrack-fakelag.md`).
- **Knockback acknowledged but the movement delayed**: KnockbackDelayA/B (all 6 KB-delay traces confirmed).
- **FakeLag released in fixed bundles**: BlinkC/BlinkD (same-length holds), FakeLagB (pulsing).
