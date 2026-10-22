# BacktrackA, FakeLagA, FakeLagB, BlinkA

Both checks live in `core/.../check/lag/LagChecks.java` and judge *hold episodes*, not single packets. They read every
answer to an own transaction (`PlayerContext.TransactionListener`, with its round trip), every client tick and every
attack. Only native 1.8.x clients are checked.

| Check | Cheats it targets | Fails when |
|---|---|---|
| BacktrackA | Backtrack (client sits on the server's packets, so it sees and hits the target at an old position) | the 3rd *inbound* combat hold within 20 s, at 4x the player's calm hold rate |
| FakeLagA | FakeLag, LagRange, Blink (client sits on its own packets and releases them in a burst) | the 3rd *outbound* combat hold within 20 s, at 3x the player's calm hold rate |

## Model

**Floor.** The fastest transaction round trip answered in the last 30 s. It is what the connection can do when
nothing holds packets back. Both checks abstain while the floor is above 80 ms (see Limitations).

**Inbound hold (BacktrackA).** A run of answers more than 50 ms (+ `margin`) above the floor, during which the
client's flying packets kept arriving with no gap over 110 ms, and where the hold exceeds the longest tick gap since it
began by more than one tick plus 50 ms. The uplink was undisturbed, so the delay was on the way *in*: the client held
the server's packets (transactions travel in the same stream as entity moves, so they are held with them). The tick-gap
rule removes client frame hitches: a client that stalls for H ms delays both its answers and its next flying packet by
H ms, so its "hold" never exceeds its tick gap. This rule was added after a Vape Hitboxes trace showed ~60 ms hitches
with 105-110 ms tick gaps.

**Outbound hold (FakeLagA).** A gap of 150 ms to 2 s between two flying packets that ends in a burst whose
transaction answers (arriving up to 20 ms after the gap ends) are more than 150 ms (+ `margin`) above the floor. Gaps
over 2 s are freezes and belong to the timer checks (TimerB's freeze allowance).

**Combat hold.** A hold counts only if the player attacked within 1 s before it began or while it lasted.

**Why a pattern and not one hold.** A single late answer proves nothing; real connections spike. What a network does
not do is hold packets again and again, exactly while the player attacks, on a connection that otherwise answers in a
few milliseconds. A check therefore needs the 3rd combat hold within 20 s.

**Baseline: holds must be tied to fighting.** A low-ping player on bad wifi spikes all the time, fighting or not (a
legit trace from delta002: 10 ms floor, answers jumping 60-300 ms about once a second, 149 false failures in the first
version). So every hold is also counted against the player's own calm rate. Time with an attack in the last second is
combat time, the rest is calm time; holds that start out of combat are calm holds. Both counts and both times decay
with τ = 120 s. A combat hold is judged only when the player has at least 5 s of calm time and
`combat holds / combat time >= ratio x (calm holds + 1) / (calm time + 10 s)`. The prior (one hold per 10 s) keeps a
short calm without holds from making every combat hold suspicious, so the baseline is usable after 5 s instead of 10 s
(Vape Backtrack 0-100 in a 56 s trace with 6 s of calm was never judged with 10 s). Ratio: 4 for BacktrackA (3 fails
delta002 twice with the shorter calm), 3 for FakeLagA (4 loses Drip FakeLag Flush, LagRange and Vape FakeLag
Dynamic). Legit Clumsy Drop 4% (alfa, 21 Oct) holds as often in combat as out of it (ratio 1.0): 0 failures, 83
without the baseline.

**Steady holds (BacktrackA).** A cheat holds for its configured delay every time; a bad connection holds for whatever
the loss costs. When the last 6 combat holds each lasted 3+ answers and their excess differs by at most 15 ms, the
ratio is 1.5 instead of 4. Drip Backtrack also holds while the target is in range without an attack (calm holds), which
kept its ratio at 2-3 (alfa, 22 Oct: holds of 76-90 ms on a 15 ms floor). Legit bad-connection traces never show 6
steady holds in a row (their excess ranges 50-500 ms).

Every judged combat hold fails. Each failure adds `1 + min(1, excess / 200 ms)` to the buffer, each client tick
removes `decay` (0.002, so 0.04 per second), and a failure that leaves the buffer at or above `threshold` (2.5) is
confirmed. Every failure is reported.

The design (§5.B) planned BacktrackA as a reordering test (transactions answered before held entity moves). None of
the real Backtrack traces reorder: replaying them with the strict transaction brackets gives 100% legitimate hits
for every cheat, because Vape and Drip hold the transactions together with the entity moves. That is why the checks
judge timing, and why Reach cannot see these cheats (the client really had only the old position).

Idea sources: Grim's transaction-based latency handling and the "combat-correlated latency" signal from design §5.B.
Grim is GPL; ideas only, no code copied.

## Measured on the real corpus (2026-10-21, with baseline)

`failed / confirmed`; "first failure" is seconds from the start of the trace.

| Trace | Floor | BacktrackA | FakeLagA | First failure |
|---|---|---|---|---|
| legit PvP, players A and B | ~6 ms | 0 / 0 | 0 / 0 | none |
| legit, delta002 on bad wifi (spikes 60-300 ms) | ~10 ms | 0 / 0 | 0 / 0 | none |
| legit, alfa 11 min no lag; alfa hitting AFK players | low | 0 / 0 | 0 / 0 | none |
| legit, Clumsy 190-330 ms (5 traces) | 75-315 ms | not judged | not judged | none |
| Vape Backtrack, Latency 1-100 | ~6 ms | 103 / 102 | 0 | 163 s |
| Drip Backtrack, Delay 100 | ~10 ms | 17 / 16 | 0 | 18 s |
| Drip Backtrack, Delay 250 | ~10 ms | 19 / 18 | 0 | 51 s |
| Drip Backtrack, Delay 100, alfa (22 Oct, 143 s) | ~15 ms | 40 / 39 (5 / 4 before steady holds) | 0 | 25 s |
| Drip Backtrack, Delay 100, vanilla-like KB, alfa (59 s) | ~14 ms | 7 / 6 (0 before) | 0 | 30 s |
| Drip LagRange, Delay 300 | ~15 ms | 0 | 5 / 4 | 63 s |
| Drip FakeLag, Static 200, Legit mode + Flush on hit | ~9 ms | 0 | 8 / 7 | 29 s |
| Vape FakeLag, Dynamic 300 | ~8 ms | 5 / 4 | 2 / 1 | 27 s (BacktrackA) |
| Vape FakeLag, Latency 300 | ~307 ms | not judged | not judged | not detected |
| Drip FakeLag, Static 200 | ~208 ms | not judged | not judged | not detected |

The baseline costs speed: a cheater is caught after enough calm time has been seen and the combat rate stands out,
typically 20-60 s into fighting instead of 5-10 s. All other corpus traces: 0 failures in both checks.

Synthetic (`LagChecksTest`): inbound and outbound holds while fighting are caught; holds before any calm time, a bad
connection that spikes in and out of combat alike, frame hitches, holds without attacks, slow connections and constant
latency are never judged. `LagTraceTest` replays the delta002 trace (over 100 combat holds, 0 failures).

## FakeLagB

Drip LagRange holds the client's own packets for its Delay and flushes them, again and again, whenever a player is
within ~9 blocks, fighting or not. At Delay 100 the stalls (80-190 ms) and the excess (~100 ms) are below FakeLagA's
150 ms bounds. FakeLagB looks at all answers of the last 5 s on a connection with a floor of at most 80 ms: it is
"pulsing" when at least 60% of them are more than 60 ms above the floor while at least 5% still arrive within 10 ms
of it. The transactions sent just before a flush are answered at once, so a cheat keeps hitting the floor; a
connection whose ping really rose answers none at the old floor, and a bad connection is held far less than 60% of
the time (delta002 bad wifi: at most 48%). It fails once the pattern has lasted 8 s, then at most every 5 s; each
failure adds 1.5, so the second is confirmed. Not tied to combat.

| Trace | FakeLagB |
|---|---|
| Drip LagRange, Delay 100 (alfa, 22 Oct, 200 s) | 23 / 22 |
| Drip LagRange, Delay 300 / 302 | 9 / 8, 2 / 1 |
| Vape FakeLag Dynamic 300 | 2 / 0 |
| every legit trace, incl. bad wifi, Clumsy lag and drop | 0 |

## BlinkA

Blink holds the client's own packets for seconds while the game keeps running, then sends them at once: the player
"teleports" for everyone else. BlinkA reads the burst that ends a stall of 1 s or more without flying packets. The
client answers a transaction while it processes packets at the start of a frame, before that frame's ticks, so the
place of each answer between the burst's flying packets tells when the client handled it. When at least 8
transactions sent during the stall were answered and 90% of them sit at the tick they belong to (within the floor
round trip + 100 ms), the client received and handled everything on time and only its uplink was held: a failure.
A frozen client answers everything in its first frame after the freeze; an outage both ways delivers the transactions
late, after the queued ticks; neither fails. TCP retransmissions after packet loss stall the uplink too, but for a
few hundred milliseconds, hence the 1 s minimum.

Not tied to combat and no baseline: a failure adds `1 + min(1, stall / 2 s)`, so the second blink (or one of 2 s and a
shorter one) is confirmed.

| Trace | BlinkA | Notes |
|---|---|---|
| Vape Blink, Outgoing only, 9 blinks of 1.1-7.5 s (alfa, 22 Oct) | 9 / 8 | every answer on time (22-126 per blink) |
| Vape Blink, Bi-Directional, 10 blinks of 1.1-9.4 s (alfa, 22 Oct) | 10 / 9 | Vape still handles transactions on time |
| every other trace (legit, Clumsy lag and drop, cheat, the 5.5 s Vape freeze) | 0 | |

Vape's Bi-Directional mode still handles the server's transactions on time, so it is caught the same way. A blink that
really held inbound packets too would look like an outage both ways and would not be.

## Limitations

- **Constant delay is ping.** A cheat that adds the same delay from login on (Vape FakeLag Latency, Drip FakeLag
  Static) is indistinguishable from a player who really has that ping: the server cannot measure one-way delay. Reach
  still judges every hit against what the client had been sent, so the gain is limited to what real ping gives.
- **Slow connections are not judged.** Above an 80 ms floor, real jitter (and Clumsy) produces holds of hundreds of
  milliseconds in every fight, so a hold cannot be told apart from it. A cheater with a real 100 ms ping escapes.
- **Low-ping packet loss.** One real bad-wifi trace (delta002) is covered by the baseline. A Clumsy trace with Drop only
  (no Lag) is still wanted before these checks count towards punishment.
- **A cheat that is always on, in and out of combat,** raises the calm rate with the combat rate and is not caught
  by the baseline; at a low floor it still shows as jitter only, giving no reach advantage outside the hold.
- Vape Backtrack is only caught from 163 s on in its trace; before that its holds were shorter or overlapped the
  5.5 s freeze.
