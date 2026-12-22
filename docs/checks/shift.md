# ShiftA

Code: `core/.../check/shift/ShiftChecks`. Native 1.8 and 1.7 clients. New (2026-12-19): alert and `violations.log`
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
| ping floor | fastest of the last 64 transaction round trips, every 10 s | up | 5 ms |

Each stream learns the player's level (exponential mean and variance over ~30 samples) and runs a one-sided CUSUM:
`S = max(0, S + z - 0.75)`, `z` = the sample in standard deviations from the level, in the cheat direction. `S` above
`5 + margin` is a shift of that stream. A judged sample is learned only 4 samples later, and never if a shift followed
it (learning only samples with `S` at 0 would learn only those on the far side and drift away from the cheat). A stream
judges after 8 learned samples (minutes of fighting). After 3 shifts in a row without settling back, the stream
relearns: the new level is the player's now.

One stream alone is a change of style (a new opponent, a tryhard minute, a route change). ShiftA fails when 2+
streams shifted within 60 s, at most every 10 s; weight 2, threshold 2.5, so the second failure confirms. A confirmed
ShiftA also makes the player's other checks stricter for a while (`adaptive.shift-boost`, see `adaptive.md`).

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
- Cheat traces: `lagrange-drip-delay100-alfa` (aim error 4.1 -> 1.8 deg with ping floor 10 -> 84 ms). Most cheat
  traces have the cheat on from the first second, so there is nothing to compare with: ShiftA is for the switch.

## 1.9+ clients (2026-12-22, #261)

Judged like a 1.8.9 client, alerts only. A client that skips idle ticks (1.9-1.21.1) has its clicks per second measured
over 5 s of time instead of 100 flying packets; the simulated level is within 15 % of the 1.8.9 one.

## Known false positives

None on the traces. Risk: a player whose aim and accuracy both jump at once for a legit reason (a new opponent who
stands still: aim error is only measured on a moving target, accuracy is not), or a ping floor rise (route change)
in the same minute as a style change. The traces are a few minutes long; a whole evening of one player has not been
replayed. Tell Claude about any ShiftA alert without another check confirmed, and trace the player.
