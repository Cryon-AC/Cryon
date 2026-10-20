# BacktrackA, FakeLagA

Both checks live in `core/.../check/lag/LagChecks.java` and judge *hold episodes*, not single packets. They read every
answer to an own transaction (`PlayerContext.TransactionListener`, with its round trip), every client tick and every
attack. Only native 1.8.x clients are checked.

| Check | Cheats it targets | Fails when |
|---|---|---|
| BacktrackA | Backtrack (client sits on the server's packets, so it sees and hits the target at an old position) | the 3rd *inbound* combat hold within 20 s |
| FakeLagA | FakeLag, LagRange, Blink (client sits on its own packets and releases them in a burst) | the 3rd *outbound* combat hold within 20 s |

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
few milliseconds. A check therefore fails only at the 3rd combat hold within 20 s; every further one fails too. Each
failure adds `1 + min(1, excess / 200 ms)` to the buffer, each client tick removes `decay` (0.002, so 0.04 per second),
and a failure that leaves the buffer at or above `threshold` (2.5) is confirmed. Every failure is reported.

The design (§5.B) planned BacktrackA as a reordering test (transactions answered before held entity moves). None of
the real Backtrack traces reorder: replaying them with the strict transaction brackets gives 100% legitimate hits
for every cheat, because Vape and Drip hold the transactions together with the entity moves. That is why the checks
judge timing, and why Reach cannot see these cheats (the client really had only the old position).

Idea sources: Grim's transaction-based latency handling and the "combat-correlated latency" signal from design §5.B.
Grim is GPL; ideas only, no code copied.

## Measured on the real corpus (2026-10-20)

`combat holds / failed / confirmed`; "first failure" is seconds from the start of the trace.

| Trace | Floor | BacktrackA | FakeLagA | First failure |
|---|---|---|---|---|
| legit PvP, player A | ~6 ms | 1 / 0 / 0 | 0 / 0 / 0 | none |
| legit PvP, player B | ~6 ms | 0 / 0 / 0 | 0 / 0 / 0 | none |
| legit vs player, 18 ms label (Clumsy ~320 ms) | ~315 ms | not judged | not judged | none |
| legit vs player, Clumsy ~340 ms | ~175 ms | not judged | not judged | none |
| legit, Clumsy ~200 ms, 25 min | ~166 ms | not judged | not judged | none |
| Vape Backtrack, Latency 1-100 | ~6 ms | 105 / 103 / 102 | 0 | 163 s |
| Drip Backtrack, Delay 100 | ~10 ms | 21 / 17 / 16 | 0 | 18 s |
| Drip Backtrack, Delay 250 | ~10 ms | 58 / 56 / 55 | 0 | 5 s |
| Drip LagRange, Delay 300 | ~15 ms | 1 / 0 / 0 | 43 / 41 / 40 | 6 s |
| Drip FakeLag, Static 200, Legit mode + Flush on hit | ~9 ms | 1 / 0 / 0 | 57 / 55 / 54 | 8 s |
| Vape FakeLag, Dynamic 300 | ~8 ms | 10 / 7 / 6 | 7 / 2 / 1 | 9 s (BacktrackA) |
| Vape FakeLag, Latency 300 | ~307 ms | not judged | not judged | not detected |
| Drip FakeLag, Static 200 | ~208 ms | not judged | not judged | not detected |

All other corpus traces (reach, KillAura, Hitbox, timer): 0 failures in both checks.

Synthetic (`LagChecksTest`): inbound and outbound holds while fighting are caught at the 3rd hold; frame hitches,
holds without attacks, slow connections and constant latency never count as combat holds.

## Limitations

- **Constant delay is ping.** A cheat that adds the same delay from login on (Vape FakeLag Latency, Drip FakeLag
  Static) is indistinguishable from a player who really has that ping: the server cannot measure one-way delay. Reach
  still judges every hit against what the client had been sent, so the gain is limited to what real ping gives.
- **Slow connections are not judged.** Above an 80 ms floor, real jitter (and Clumsy) produces holds of hundreds of
  milliseconds in every fight, so a hold cannot be told apart from it. A cheater with a real 100 ms ping escapes.
- **Low-ping packet loss is untested.** The legit corpus has no trace of a fast connection with packet loss (wifi). TCP
  retransmissions there could look like outbound holds; they are not tied to attacking, but a long fight with heavy
  loss could reach 3 holds in 20 s. A Clumsy trace with Drop only (no Lag) is needed before these checks count
  towards punishment.
- Vape Backtrack is only caught from 163 s on in its trace; before that its holds were shorter or overlapped the
  5.5 s freeze.
