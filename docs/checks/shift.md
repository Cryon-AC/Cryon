# ShiftA

Code: `core/.../check/shift/ShiftChecks`. 1.8, 1.7 and, from 2026-12-22, 1.9+ clients. New (2026-12-19): alert and `violations.log`
only, no ban (`ban-vl: 0`).

| Check | Fails | Targets |
|---|---|---|
| ShiftA | 2+ of the player's own measurements shift towards cheating within 60 s, each against the player's own earlier minutes | A cheat switched on mid-session (closet aura, aim assist, FakeLag/Backtrack toggled for a fight), even one that stays under every fixed limit |

## Model

The player is compared with itself minutes before, not with a fixed limit. Four streams, each sampled over
non-overlapping blocks of play (no overlapping windows, so the samples are close to independent):

| Stream | Sample | Cheat direction | Smallest sd |
|---|---|---|---|
| aim error | log of the mean yaw error of 10 hits on a moving player (0.1+ blocks/tick) at 1.5-6 blocks | down | 0.12 |
| accuracy | attacks per left click over 50 fight clicks (40 ticks after a hit on a player) | up | 0.08 |
| cps | clicks per second over 100 fight ticks | up | 0.6 |
| ping floor | fastest of the last 64 transaction round trips, every 10 s | up | 5 ms, or 0.35 of the line's spread at its floor |

Each stream learns the player's level (exponential mean and variance over ~30 samples) and runs a one-sided CUSUM:
`S = max(0, S + z - 0.75)`, `z` = the sample in standard deviations from the level, in the cheat direction. `S` above
`5 + margin` is a shift of that stream. A judged sample is learned only 4 samples later, and never if a shift followed
it (learning only samples with `S` at 0 would learn only those on the far side and drift away from the cheat). A stream
judges after 8 learned samples (minutes of fighting). After 3 shifts in a row without settling back, the stream
relearns: the new level is the player's now.

**The ping's own noise (2026-12-22, #345).** With jitter and packet loss the fastest of 64 round trips moves by tens
of ms by itself, and a stall over a whole block lifts it by 100 ms and more: too rare for the learned deviation,
enough for a shift from one sample. So its deviation is at least 0.35 of how far the fastest quarter of the round
trips reaches above the fastest one (`LatencyTracker.recentFloorSpreadNanos`): the learned spread, or this block's if
it is larger. A FakeLag that delays everything spreads nothing.

One stream alone is a change of style (a new opponent, a tryhard minute, a route change). ShiftA fails when 2+ streams
shifted within 60 s, at most every 10 s, and a shift counts for one failure only (until 2026-12-22 one ping step and a
busy minute failed twice); weight 2, threshold 2.5, so the second failure confirms. A confirmed ShiftA also makes the
player's other checks stricter for a while (`adaptive.shift-boost`, see `adaptive.md`).

FFA: every stream is per player, not per opponent; aim error is measured on the player that was hit.

**Reach is not a stream.** The mean distance of 10 hits follows the range a fight is at (0.8 to 2.1 blocks in one legit
fight), so it shifted with every change of style (legit-player-lag-340ms and the long synthetic fight both failed with
it). ReachA/HitboxA judge every hit beyond 3.0 exactly.

## Measured (2026-12-19)

- 61 legit and pending traces (corpus + archive, incl. 200 ms for 25 min, Clumsy lag 75-340 ms, drop, bad Wi-Fi): 0
  failures. Highest CUSUM of one stream 6.0 (one stream alone), never two streams above 3.5 in one trace.
- Unit test: 20 steady sessions of 5.5 h each (Gaussian noise on all four streams): 0 failures.
- Simulator: `sim-legit-combat-long` (6.7 min of one fight) 0; `sim-shift-closet-aura` (aim noise 2.0 -> 0.4 deg,
  clicks 0.6 -> 0.9 after 4 min) fails 2.
- Lines (100 h simulated each; `jitterAndPacketLossAreNoPingShift` repeats 55 h): false shifts of the ping stream
  before and after its own noise counted: 300 ms RTT with +-40 ms and 3 % loss 53 -> 0, 120 ms with +-20 ms and 5 %
  loss 907 -> 0, 200 ms with +-80 ms and 2 % loss 12 -> 0, 80 ms with +-30 ms and no loss 6 -> 0, calm lines 0 -> 0. A
  cheat that adds 80 ms and an aim assist is still caught within 2 minutes on every line but the one with 5 % loss
  (`lagSwitchedOnWithAnAimAssistFails`). Seen first as a confirmed ShiftA on the 300 ms block-hit bot of the live
  test.
- Cheat traces: `lagrange-drip-delay100-alfa` (aim error 4.1 -> 1.8 deg with ping floor 10 -> 84 ms). Most cheat
  traces have the cheat on from the first second, so there is nothing to compare with: ShiftA is for the switch.

## Known false positives

None on the traces. Risk: a player whose aim and accuracy both jump at once for a legit reason (a new opponent who
stands still: aim error is only measured on a moving target, accuracy is not), or a ping floor rise (route change)
in the same minute as a style change. The traces are a few minutes long; a whole evening of one player has not been
replayed. Tell Claude about any ShiftA alert without another check confirmed, and trace the player.

## 1.9+ clients (from 2026-12-22)

The player is compared with itself, so the streams and limits are the same. Only flags. A client that skips idle ticks
sends fewer packets than it runs ticks, so a player who starts to stand still would seem to click faster: clicks per
second and the target's speed are measured only over spans of one tick (`PlayerContext.likelyGap` 0). Accuracy
does not count ticks. `ModernShiftTest`: a 10 CPS fight that stands still in every other 10 seconds keeps its level within
1 CPS of the one that walks, on 9 releases, with 0 failures. Real traces as in `hitselect.md`: 0 failures.
