# BacktrackA, BacktrackB, BacktrackC, BacktrackE, BacktrackF, BacktrackH, BacktrackI, BacktrackJ, FakeLagA, FakeLagC, FakeLagD, FakeLagE, BlinkB, BlinkD, BlinkE, BlinkF, BlinkG, BlinkH

Some checks named in the measurements below are gone since 2026-12-22: [removed.md](removed.md).

BacktrackA-C, FakeLagA, FakeLagC and Blink live behind `core/.../check/lag/LagChecks.java`, one class per kind of hold (`InboundHolds`,
`OutboundStalls`, `BlinkStalls`, ...; `LagLine` is what they read, `FightHolds` the holds in combat against the calm ones,
`SteadyHolds` BacktrackA's equal ones), and judge *hold episodes*, not single packets. They read every
answer to an own transaction (`PlayerContext.TransactionListener`, with its round trip), every client tick and every
attack. Only native 1.8.x clients are checked.

| Check | Cheats it targets | Fails when |
|---|---|---|
| BacktrackA | Backtrack (client sits on the server's packets, so it sees and hits the target at an old position) | the 3rd *inbound* combat hold within 20 s, beyond what 3x the player's calm hold rate gives by chance (2x, more carefully, where every lost packet is a hold) |
| BacktrackF | Smart Backtrack; Backtrack or an ack-only hold that delays only what comes after the other players' moves | the answers wait for the target's next move: later when it goes away than when it comes closer (t 3.5, 12 ms+); or the answer to the transaction written right after a tick's moves comes 28 ms+ later than the one written right before them, on more than two thirds of the ticks of a fight |
| BacktrackH | Backtrack on lines where the others cannot judge: at a high ping, with lost packets, jitter or a full line | in fights, ticks run without packets that the client's machine had acknowledged (the kernel's TCP data), in more seconds than 3x the player's calm rate gives by chance |
| BacktrackI | Backtrack of any kind that is on in fights or around own hits, from about 10 ms up | keep-alives or answers come later in the fights than in the calm play around them, right after own hits than between them, or among hits than in the breaks, by more than an honest player's computer adds (4, 2 and 4 ms), with a chance of one in a billion over all fights |
| FakeLagE | FakeLag of any kind that is on in fights or lets go for own hits, from about 10 ms up | the same where the player's own ticks come later too, or right before own hits |
| FakeLagA | FakeLag, LagRange, Blink (client sits on its own packets and releases them in a burst) | the 3rd *outbound* combat hold within 20 s, longer than the line's own calm lateness and beyond what 2.5x the player's calm hold rate gives by chance |
| FakeLagD | FakeLag/Blink that flushes on an own attack (LiquidBounce, LagRange, HitFlick + Blink); LagRange, holding packets or putting the client to sleep; an aura in a client that froze | stall after stall ends in a burst whose only attack is in its last tick, far more often than the player's own clicking explains (binomial tail ≤ 1e-5 over the last 16 or 32 stalls); or the target comes into reach during the stalls or just before them (LagRange, TickBase of one tick), far more often than around as many ticks of the fight at any other time (chance ≤ 1e-4 over the last 64); or an attack is proven to be behind the first tick of its frame |

## Model

**Floor.** The fastest transaction round trip answered in the last 30 s. It is what the connection can do when
nothing holds packets back. Both checks abstain while the floor is above 80 ms (see Limitations). Behind a proxy that ends
TCP (TCPShield, HAProxy) the player's own part of it counts for that, for what a lost packet costs, and for the lengths of
BlinkD and BlinkF: the floor less the way to the proxy (`latency/ProxyLeg`, from 2026-12-26; measurements in
[`../NETWORK.md`](../NETWORK.md), "The detour").

**Inbound hold (BacktrackA).** A run of answers more than 50 ms (+ `margin`) above the floor, during which the
client's flying packets kept arriving with no gap over 110 ms, and where the hold exceeds the longest tick gap since it
began by more than one tick plus 50 ms. The uplink was undisturbed, so the delay was on the way *in*: the client held
the server's packets (transactions travel in the same stream as entity moves, so they are held with them). The tick-gap
rule removes client frame hitches: a client that stalls for H ms delays both its answers and its next flying packet by
H ms, so its "hold" exceeds its tick gap only by the line's jitter. This rule was added after a Hitboxes trace
showed ~60 ms hitches with 105-110 ms tick gaps. From 2026-12-22 a combat hold must also outlast what the client's own
frames explain, see "BacktrackA and slow frames".

**Outbound hold (FakeLagA).** A gap of 150 ms to 2 s between two flying packets that ends in a burst whose transaction
answers (arriving up to 20 ms after the gap ends) are more than 150 ms (+ `margin`) above the floor, or more than this
line's answers are late in calm play if that is longer (from 2026-12-28). Gaps over 2 s are freezes and belong to the
timer checks (TimerB's freeze allowance). From 2026-12-23 the late answers must also come between the ticks: all of them
in one row is a game that froze, see "FakeLagA, frame hitches and lost packets".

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
(backtrack-cheat-04 in a 56 s trace with 6 s of calm was never judged with 10 s). Ratio: 4 for BacktrackA (3 fails
delta002 twice with the shorter calm), 3 for FakeLagA (4 loses fakelag-cheat-04, LagRange and FakeLag
Dynamic). Legit Clumsy Drop 4% (alfa, 21 Oct) holds as often in combat as out of it (ratio 1.0): 0 failures, 83
without the baseline.

**Steady holds (BacktrackA).** A cheat holds for its configured delay every time; a bad connection holds for whatever
the loss costs. When the last 6 combat holds each lasted 3+ answers and their excess differs by at most 15 ms, the
ratio is 1.5 instead of 4. Backtrack also holds while the target is in range without an attack (calm holds), which
kept its ratio at 2-3 (alfa, 22 Oct: holds of 76-90 ms on a 15 ms floor). Legit bad-connection traces never show 6
steady holds in a row (their excess ranges 50-500 ms), but a line that only loses packets or whose ping jumps far can,
see "BacktrackA, heavy ticks, lost packets and jitter".

Steady holds also skip the 5 s of calm time (2026-10-29): the prior (one hold per 10 s) stands in for the calm rate, so
a player who fights from the first second with a fixed delay is judged at the 6th steady hold. backtrack-cheat-02
with vanilla-like KB (alfa, 59 s) is now confirmed after 12 s instead of 30 s (27 / 26 failures instead of 7 / 6);
lagrange-cheat-02 also fails BacktrackA (40 / 39, a cheat trace). Every legit trace: still 0.

**Long holds and shared lines (BacktrackA, 2026-12-24).** The line remembers 128 attacks (before 16): a hold longer
than 16 attacks could not find the attack it began with, counted as calm and raised the player's calm rate. And with 10 s
or more of calm time a row of equal holds is now also judged by chance, against 1.5 times the calm rate, as other holds
are against 3 times theirs. A video stream or an upload on the same router fills the queue to the same depth chunk after
chunk, so its holds are equal, but it comes in calm play as often as in fights.

| Simulated, 4 seeds a setting | Before | Now |
|---|---|---|
| Legit, a stream on the same line, 20 and 100 ms, fights with calm play between: settings with a flag | 1 of 32 | 0 |
| Backtrack that opens for 70-230 ms every 3 s, fights of 3 minutes, 20 ms: runs with a BacktrackA flag | 0 of 16 | 16 |

**A fight without a pause (BacktrackA, 2026-12-26, #604).** Calm time is forgotten with τ = 120 s, so after a few minutes
of fighting, or with a pause of a few seconds now and then, less than 10 s of it was left. Equal holds were then judged by
the prior alone, which a stream passes at once. `SteadyHolds` now keeps its own count:

- **Rest** is time more than 5 s after an own attack and more than 2 s before the next fight's first one: a cheat goes on
  for a moment after the last hit, and starts as soon as a target is near. The last 120 s of rest count, however long
  ago, until new rest replaces them.
- Only holds **as long as the row's** (within 15 ms) are compared, in fights and at rest. Other holds say nothing about
  one of a fixed length.
- How often they come at rest is known from a few holds only, so the number in a fight is judged as **negative binomial**
  (chance under 0.5 % at 1.5 times the rate at rest). Little rest proves little.
- With less than 10 s of rest and no such hold in it, the prior stands in as before (backtrack-cheat-02 above), but the
  row's length must be that of more than a third of the fight's holds: among very many of any length, six in a row are
  alike by chance. Holds as long as a lost packet's need more: see "Lost packets without a rest".

And a hold only counts when it lies more than 40 ms above the fastest answer since a second before it. A route that gets
40-50 ms longer lifts every answer to the limit, and its jitter then looked like hold after hold.

| Simulated: sessions with a BacktrackA failure | Before | Now |
|---|---|---|
| Legit, a stream on the line at 20 and 60 ms, 15 / 40 / 100 s of rest, then one fight to the 10th minute | 64 of 64 each | 0 of 320 each |
| Legit, a route that drifts by 45-50 ms, 32-52 ms, seven fights (4 lines) | 51 of 800 | 0 |
| Legit, mixed bad lines (loss 0-2 %, drift, bursts, 30-145 fps), fights with short pauses, seeds not used to choose the numbers: failed / confirmed | 31 / 13 of 8,000 | 7 / 2 |
| Backtrack that opens for 70-230 ms every 1.5 s, fights of 3 minutes: confirmed, median time | 192 of 192, 16-40 s | 192, 16-35 s |
| The same every 3 s, 5 s / 20 s before the first fight | 192 of 192, 26-47 s / 95-104 s | 191, 26-47 s / 242-260 s |

Every judged combat hold fails. Each failure adds `1 + min(1, excess / 200 ms)` to the buffer, each client tick
removes `decay` (0.002, so 0.04 per second), and a failure that leaves the buffer at or above `threshold` (2.5) is
confirmed. Every failure is reported.

The design (§5.B) planned BacktrackA as a reordering test (transactions answered before held entity moves). None of
the real Backtrack traces reorder: replaying them with the strict transaction brackets gives 100% legitimate hits
for every cheat, because the recorded cheats hold the transactions together with the entity moves. That is why the checks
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
| backtrack-cheat-01 | ~6 ms | 103 / 102 | 0 | 163 s |
| backtrack-cheat-02 | ~10 ms | 17 / 16 | 0 | 18 s |
| backtrack-cheat-03 | ~10 ms | 19 / 18 | 0 | 51 s |
| backtrack-cheat-05 (143 s) | ~15 ms | 40 / 39 (5 / 4 before steady holds) | 0 | 25 s |
| backtrack-cheat-06 (59 s) | ~14 ms | 7 / 6 (0 before) | 0 | 30 s |
| lagrange-cheat-01 | ~15 ms | 0 | 5 / 4 | 63 s |
| fakelag-cheat-04 | ~9 ms | 0 | 8 / 7 | 29 s |
| fakelag-cheat-02 | ~8 ms | 5 / 4 | 2 / 1 | 27 s (BacktrackA) |

The baseline costs speed: a cheater is caught after enough calm time has been seen and the combat rate stands out,
typically 20-60 s into fighting instead of 5-10 s. All other corpus traces: 0 failures in both checks.

Synthetic (`LagChecksTest`): inbound and outbound holds while fighting are caught; holds before any calm time, a bad
connection that spikes in and out of combat alike, frame hitches, holds without attacks, slow connections and constant
latency are never judged. `LagTraceTest` replays the delta002 trace (over 100 combat holds, 0 failures).

## BacktrackA and slow frames (2026-12-22, #131)

**Finding.** A legit player whose game drops to 10-25 fps in fights, or stutters there, failed BacktrackA (packet
fuzzer: 8 of 1,300 vanilla connections; more than half of the simulated runs below). A 1.8.9 client answers at the start
of a frame and then runs the ticks that are due (`Minecraft.runGameLoop`), so an answer waits for its frame: up to 50 ms
at 20 fps, up to 100 ms at 10 fps, while one or two flying packets still come per frame. The wait is never longer than
the tick gap, but the rule only asked for "longer than the gap", and jitter adds to the one and takes from the other.
Calm time runs at the normal frame rate, so the calm rate did not help.

**Rule.** A combat hold counts when one of these shows that no frame explains it. `line` is the player's own calm
answers' jitter (`CalmJitter`, as in BacktrackE), 25-50 ms, and 50 ms while it is not known.

1. *A frame ran without answering.* Answers come before the ticks of their frame, so a flying packet that arrives after
   the answer was due (sent + floor) is from a frame that did not answer: a hold when it comes later than due by more
   than `line`. This needs no guess about the frame rate and holds for every client. A client that skips idle ticks
   (1.9-1.21.1) shows an earlier frame by its last tick or by an answer over 50 ms before this one: closer answers may be
   one frame's, split by the line (#376).
2. *The client's frames are short.* A Smart Backtrack of 35-50 ms can end so close to a tick that rule 1 never sees it.
   A client with frames shorter than a tick also answers in frames without a tick, well before the next flying packet
   (`AnswerFrames`: at least 2 of the last 8 answered ticks, by more than half of `line`). For such a client a hold also
   counts when it is longer than the tick gap by `line` - 25 ms, unless a tick gap over 50 ms + `line` in the last second
   shows a stutter.

A hold that a frame explains still counts for the calm rate and breaks a row of steady holds, as before, so the rule can
only fail less than the old one. O(1) per packet, a few long operations; no allocation.

| Legit simulation (4 seeds each, 15-55 ms round trip, jitter 5-20) | Runs that failed, before | Now |
|---|---|---|
| Fights at 25 / 20 / 16 / 12 / 10 fps, 60 fps between them (120 s) | 16 / 32 / 35 / 34 / 26 of 36 | 0 |
| Fights with 1 / 3 / 6 / 10 frames of 45-100 ms a second (300 s, seven fights) | 10 / 46 / 65 / 71 of 96 | 0 |
| The whole session at a steady 25 / 20 / 15 / 12 / 10 fps, jitter 5-30 (300 s) | 29 / 36 / 60 / 60 / 40 of 96 | 0 |
| Fights at 10-25 fps on a line with a jitter of 30-40 ms | 51 of 120 | 0 |
| Packet fuzzer, vanilla seeds 1-1,300 | 8 | 0 |

| Smart Backtrack, always the same hold (4 seeds, 4 lines) | Runs caught, before | Now |
|---|---|---|
| 32 / 35 ms, jitter 5 | 14 / 16 of 16 | 13 / 16 |
| 32 / 35 ms, jitter 12 | 16 / 16 of 16 | 10 / 13 |
| 40, 50, 60, 80, 150 ms, jitter 5 and 12 | all 160 | all 160 |
| 100 and 150 ms by a client that fights at 20 / 16 / 12 fps | all 192 | all 192 |

Corpus and archive: every cheat trace keeps its failures except lagrange-cheat-02 (3 → 2): 4 of its 48 holds lasted only
as long as the tick gap beside them (54-112 ms at gaps of 54-102 ms), which a 10-20 fps client shows too. What the rule
gives up is the band where a hold and a slow frame look the same, below about one tick. In the worst case measured (40
runs per length) 20 / 30 / 40 / 50 ms are caught in 17 / 28 / 33 / 38 runs, 36 / 40 / 40 / 40 before, and 55 ms and more
in all. BacktrackE, F and G judge those holds as before, and the red team finds no larger hole than on the old rule.

Tests: `AnswerFramesTest`, `LagNetworkSimulationTest.backtrackATellsSlowFramesFromHeldPackets` and
`.backtrackACatchesShortHoldsAndSlowClients` (the first fails with the old rule, the second without `AnswerFrames`),
simulator `sim-legit-net-fights-12fps`, `-stutter` and `sim-bypass-smart-backtrack-16fps`, red team
`slowframes-fights` and `slowframes-stutter`.

## BacktrackA, heavy ticks, lost packets and jitter (2026-12-22)

**Heavy ticks.** The rule above dated a frame by its flying packet, but that packet leaves only when its tick has done
the work before it. On a PC that needs 20 ms per tick the second tick of a frame looked like a frame that ran without
answering, and the first like a frame without a tick: legit fights at 10-16 fps failed. Now flying packets up to 30 ms
apart (plus half of what `line` is above 25 ms) with no answer between them are one frame, which began at the first of
them; all answers of a frame come before its first tick, so an answer between two flying packets is a new frame. And a
client that ran two ticks in a frame in the last 5 s only shows a frame without a tick by an answer more than 20 ms
before its flying packet (rule 2; half of `line` otherwise, as before).

**Lost packets.** Steady holds were taken for a cheat's fixed delay because a bad line "holds for whatever the loss
costs". A lost packet costs the same every time: TCP sends it again a round trip after a later one was written, and that
one follows at once, or in the next tick if the lost one was the last of its tick, as every packet is behind a proxy that
sends each tick as one. So a row of 6 holds is no longer steady when the mean of their excess lies between the floor and
the floor + 50 ms + twice the player's usual excess (+ 3 ms), and more than half of them let go at once (all answers
within 25 ms, as everything behind a resent packet does). Such holds are judged like uneven ones again (3x the
calm rate beyond chance, 10 s of calm time). 4,447 rows of steady holds from legit lossy lines: the longest is 2.5 ms over
the bound without the 3 ms.

**Lost packets without a rest (2027-01-01).** The bound above covers a row only when most of its holds let go at once. On a
line that loses many packets one loss runs into the next, so such rows also came about without it. With 10 s of rest the
rate at rest explains them, but a player who fights from the first second has none, and neither has one whose ping is so
close to 80 ms that the rest is hardly judged. The prior stood in, and honest players were confirmed. Now, with less than
10 s of rest, a row whose mean is as long as a lost packet can hold, or a tick more, only counts if none of its six holds
let go at once, and at least 75 % of at least 12 combat holds are as long. If it is that tick longer, 90 % of 12 are
enough, however they let go: one loss running into the next gives other lengths as well, a fixed delay only its own. A
lost packet also holds for the sender's timeout (200 ms on Linux, and up to the floor + 50 ms + twice the usual excess
more) when too little follows it; a row that mostly lets go at once is its as well, whatever the rest.

With the 90 %, `backtrack-cheat-05` and `-06` (80 ms on a 7 ms line, fighting from the first second, recorded without the
kernel's word) are caught again, after 30 and 17 s, and a simulated delay of 150 ms at 40 ms ping after 10 s instead of
36. 9,500 simulated legit sessions on lossy lines without the kernel's word: 167 failures before, 168 with it, 7 sessions
confirmed either way.

**What the player's machine says (2027-01-02).** A fixed delay can be as long as a lost packet's hold, so the length alone
cannot tell them apart. The kernel can (`SocketAcks`, where the player's own machine acknowledges): a lost packet reaches
that machine only when the game answers it, and what a cheat holds has been there since. Two facts, both per hold:

- *The game kept it.* A tick was due later than the machine had one of the packets, by more than the margin
  (`UnreadTicks.ranWithout`, the evidence BacktrackH counts). With two such holds among the last six, the row is judged as
  before, however long its holds are and however little rest came before it. Honest sessions had 43 such holds in 550,000,
  on computers that need just over 50 ms for a frame, and no failure from them.
- *The line kept it.* The packet that waited longest was not acknowledged 20 ms before its answer (at a low frame rate: the
  longest gap between two ticks less the kernel's delay of 40 ms). Then the game held it for no longer than a frame explains,
  so the hold never fails; it still counts for the calm rate and breaks a row of equal holds.

| Legit, simulated, 1,500 sessions of 3 minutes each: failures / sessions confirmed | Length alone | With the kernel's word |
|---|---|---|
| 2-8 % loss, jitter 1-4 ms, 20-200 fps, 1-4 transactions a tick, one packet a tick, a sender without RACK, drawn for each session | 4 / 1 | 0 / 0 |
| The same with jitter up to 30 ms | 0 / 0 | 0 / 0 |
| The same on weak PCs: 12-64 fps, ticks of up to 35 ms, hits that cost a frame, a stop of 60-300 ms every few seconds | 101 / 3 | 58 / 1 |
| The same with another machine ending the connection 1-15 ms from the server, and all the loss behind it | 0 / 0 | 5 / 1 |

The last one is a machine so near to the player that the kernel's times do not show it (`SocketAcks.direct`).

Backtrack that holds for 100-200 ms from a hit, in a fight from the first second, on lines of 7-75 ms: 240 of 240 sessions
confirmed, after 7-37 s; 80 ms at 20 and 40 ms: 40 of 40, after 9 and 10 s.

Before 2027, 290 of 5,000 simulated legit sessions on ten lines of 20-83 ms with 2-8 % loss failed and 91 were confirmed.
Now none fails, with or without the kernel's word.

Tests: `LossWithoutRestTest`. Until then the simulated machine acknowledged a lost packet as soon as an earlier one of the
same millisecond arrived (`NetworkSimulation`).

**Jitter alone.** When a line's ping jumps far enough, that alone brings answers more than 50 ms above the floor. The
longest of many round trips all lie near the top of the jitter, so six such holds in a row are often within 15 ms of each
other, and most of them do not let go at once. The player's other answers show such a line: jitter that begins at the
floor only reaches 50 ms above it when its middle lies more than 25 ms above it. So a row of 6 holds is not steady either
while the mean excess of the last 512 answers that were not held (9 s at three per tick) is above 25 ms.

| Legit simulation | Runs that failed, before | Now |
|---|---|---|
| Fights at 10-16 fps with ticks of 20 ms, jitter 8 and 12 | 39 of 72 | 0 |
| Fights at 10-20 fps with ticks of 10 ms, at 20 fps with 20 ms | 0 of 120 | 0 |
| 0.5 / 1 / 2 % loss behind a proxy that sends each tick as one packet, 10-60 ms round trip | 6 / 10 / 12 of 24 | 0 |
| The same with every packet on its own | 0 / 0 / 1 of 24 | 0 |
| 0.5-4 % loss, 12-144 fps, 10-75 ms round trip, up to seven fights in 300 s | not measured | 0 of 408 |
| Ping that jumps by up to 70-140 ms, one way or both, no loss, two minutes of fighting at 30-240 fps | 140 of 180 | 0 |
| The live test's four lines (0.5-3 % loss, a lost packet comes again only after three later ones), the same fight | 11 of 216 | 0 |

Ticks of 25 ms are tolerated too as long as the flying packet leaves in the first third of the tick (the player is the
first entity the client updates). For slower ones see "Ticks that fill the frames" below. Not modelled: a sender that only
resends after three later packets and gets one per tick from such a proxy, which holds for up to two ticks more. Linux is no such
sender (measured on 6.18, `docs/LIVE-TEST.md`); the live test's line was one until 2026-12-23. 576 more runs at 200 to
350 ms round trip, where Linux waits a quarter round trip instead of a tick: 0 failures.

Cheats: of 504 simulated Smart Backtracks of 40-150 ms 492 are caught (496 before; every one of 50 ms and up as before),
and no hole of the red team's lag attacks moves. Real traces, failures / confirmed:

| Trace | As recorded, before | Now | After 40 s of walking, before | Now |
|---|---|---|---|---|
| backtrack-cheat-02 | 8 / 6 | 0 / 0 | 15 / 14 | 14 / 13 |
| backtrack-cheat-05 | 39 / 38 | 33 / 32 | 55 / 54 | 48 / 47 |
| backtrack-cheat-06 | 27 / 26 | 27 / 26 | 30 / 29 | 30 / 29 |
| fakelag-cheat-02 (FakeLagC catches it) | 2 / 1 | 0 / 0 | 5 / 4 | 5 / 4 |
| backtrack-cheat-01, lagrange-cheat-02, all others | | unchanged | | unchanged |

The first one starts in its fight and holds for just as long as a lost packet would on its line, so it needs the calm
time that every player on a server has had before a fight (`LagWarmup`, which `CorpusTest` replays every trace with).

Tests: `LagNetworkSimulationTest.backtrackATellsLostPacketsFromHeldPackets` (13 of 48 runs fail with the old rule),
`.backtrackATellsJitterFromHeldPackets` (17 of 18 without the jitter rule) and the heavy ticks in
`.backtrackATellsSlowFramesFromHeldPackets` (9 of 18), `LagChecksTest.holdsOfOneRoundTripAreNotSteady` and
`.holdsOfOneRoundTripAreJudgedByTheirRate`, simulator `sim-legit-net-fights-heavy-ticks`, `sim-legit-net-tcp-loss` and
`-proxy`, red team `slowframes-heavy-ticks`, `lossy-line` and `lossy-line-proxy`.

**Ticks that fill the frames (BacktrackA and B, 2026-12-28, rebuilt 2026-12-30).** A computer that needs 25 ms or more for
each tick in a fight runs several ticks in a frame, and an answer waits for all of them. BacktrackA and B took that for held
packets. Two things tell them apart (`AnswerFrames`):

- **The frame it draws.** The ticks of one frame come right behind each other, as far apart as one takes to run. Between the
  last tick of one frame and the first of the next the computer also draws, and only there does it answer. So the gap between
  two ticks is longer where a held answer lies in it. On a quick computer each tick runs when it is due, whatever is held.
  In the last 8 frames that a held answer waited for, at least 3 and within 10 s of each other, that gap is 5 ms or more
  longer on average, or the ticks of one frame are closer than 47 ms on average.
- **The view.** A client reads its mouse once a frame. If the view turned between two ticks, a frame began between them, and
  a frame that begins without an answer holds it back.

A hold with several ticks in its last frame on such a computer does not fail, unless a keep-alive was held as well: the
client answers those on its network thread, whatever its game is doing. It still counts for what is usual. Until three such
frames are known, or while the newest one looks slow and the older ones do not, the holds wait: they count when the frames
turn out quick and are forgotten when they turn out full (`FightHolds.settle`).

The first rule went by the time a tick takes and by a view that stood still. Ticks of 47-53 ms come as far apart as on a
quick computer, so a slow one whose view was at rest failed. Human fights of 2-5 minutes, 10-75 ms ping, 7-50 ms to draw,
view at rest, resting now and then, or following a target that strafes:

| Confirmed, BacktrackA / BacktrackB | First rule | Now |
|---|---|---|
| Legit 1.8.9, 10-110 ms a tick | 201 / 112 of 1,620 | 7 / 0 |
| Legit 1.12.2, 10-110 ms a tick | 49 / 0 of 432 | 6 / 0 |
| Legit 1.8.9, quick or 10-30 ms a tick, 0.2-2 % loss, 8-150 fps | 3 / 0 of 1,440 | 3 / 0 |
| Backtrack of three kinds, 80-250 ms, 20-144 fps, half of it lets keep-alives through | 240 / 132 of 432 | 274 / 135 |
| Backtrack once every 1.5-6 s | 52 / 0 of 480 | 53 / 0 |

Tests: `InboundHoldsTest.ticksThatFillTheFramesAreNoBacktrack`, `.ticksThatNeedMoreTimeThanTheyHaveAreNoBacktrack`,
`.ticksThatNeedAllTheTimeTheyHaveAreNoBacktrack` (failed before), `.aStillViewAndQuickKeepAlivesDoNotHideBacktrack` (failed
before), `AnswerFramesTest`, `LagNetworkSimulationTest.backtrackACatchesShortHoldsAndSlowClients`.

## FakeLagA and frame hitches (2026-12-23, #456)

A legit player whose PC hitches for 110-300 ms only while fighting (more players, particles and sounds) failed FakeLagA:
the stalls stand out from calm play exactly as a module's do. So did the live test's legit bots on a 30 fps client with
hitches. No margin moved.

**A freeze answers in one row.** The client answers whatever waits at the start of a frame, before that frame's ticks.
After a freeze every answer it delayed therefore comes in one row, with no flying packet in between. An outage both ways
brings the held ticks first and the late answers after them, also in one row. Packets held on the way out arrive in the
order they were written: answer, tick, answer, tick. A stall counts only if its late answers come in at least 2 rows with
a flying packet between them. An answer is late if it was due (sent + floor) more than 25 ms, and twice what this
player's answers usually take above the floor, before the stall ended. What a later slow frame delays was not due then
and does not count, so the answers can be read for 250 ms after the stall: LagRange lets its queue go in parts
about 50 ms apart. A freeze in calm play no longer raises the calm rate either.

| Legit, five-minute sessions with seven fights | Before: failed / confirmed | Now |
|---|---|---|
| Hitches of 110-500 ms, 48 lines (20-60 ms, jitter 3-20, 30-144 fps, heavy ticks, 1 % loss, 1.16.5) | 886 / 832 of 1,920 | 0 of 1,920 |
| 80 harder ones (100-600 ms, jitter 35, 2 % loss, 10-240 fps, 1.8.9 and 1.16.5) | 5,370 / 5,179 of 8,000 | 3 / 0 of 8,000 |
| 64 lossy lines without hitches (0.5-4 %, 1.8.9 and 1.16.5) | 23 / 10 of 6,400 | 16 / 8 of 6,400 |
| Legit corpus and archive over eleven worse lines | 3 / 3 of 5,368 | 3 / 2 of 5,368 |

Every real cheat trace has the same FakeLagA failures as before. Simulated FakeLag, Blink and LagRange are caught as often
on clean lines and more often on lossy ones, where a freeze in calm play no longer hides them.

**A line that stalls by itself (2026-12-28, #751).** An honest bot on a line with 35 ms of jitter and 2 % loss was
confirmed in the live test (`docs/LIVE-TEST.md`, `rough`): such a line stalls for over 150 ms every few seconds, and a
short calm may show hardly any of it. A line counts as bad when its everyday answers come more than 20 ms above the floor
on average (23-34 ms for the bots on such lines, about 10 ms for every recorded FakeLag and LagRange) and the k-th slowest
calm second is over 150 ms late (as for BacktrackE's window). On a bad line:

- it is taken to stall once in 10 s at least, seen or not;
- a stall in calm play counts also when its answers came in one row, which elsewhere is a freeze;
- the calm rate is only known from a few stalls, so the chance is negative binomial, as for BacktrackB.

On any other line nothing changed: a FakeLag that also holds in calm play makes calm seconds late too, but its answers
between the holds are on time (`fakelag-cheat-04`: 22 failures, 21 confirmed, as before).

| Five minutes, confirmed sessions | Before | Now |
|---|---|---|
| Legit, 70 ms of jitter each way, 1-2 % loss | 2 of 2,400 | 0 |
| Legit, 2-4.5 % loss or bursts, up to 70 ms of jitter | 3 of 2,880 | 0 of 2,880 |
| Recordings of honest bots on bad lines (live test) | 2 of 932 | 0 |
| FakeLag 200 and 300 ms, 35 ms of jitter, 2 % loss | 96 of 96 | 96 |
| Blink 600 there (BlinkB confirms all) | 11 of 32 | 1 |
| Backtrack 150 and 250 there (BacktrackH confirms all) | 55 of 64 | 18 |

Each of 28 simulated lag cheats is caught by some rule in as many sessions as before. `BadLineStallsTest`,
`LagChecksTest.aFakeLagThatAlsoHoldsInCalmPlayFails`.

**A line that dies (2026-12-29, #798).** Wi-Fi with little jitter that is silent for 60-300 ms now and then was no bad line
by the rule above: its everyday answers are on time. An honest bot on such a line was confirmed in the live test. The
server's kernel tells a dead line from a client that holds its packets: behind the client the player's machine goes on
acknowledging (`SocketAcks.silent`; Linux and the player's own connection only). A line is dead if nothing was acknowledged
until 40 ms before something came again, and a machine on a line that lives would have. For two minutes after it:

- the chance is negative binomial here too, with a ratio of 1.25 instead of 2.5 and no least number of stalls: a lag switch
  used in fights only is as silent as the line, and only its calm tells them apart;
- a line that dies on the way down in calm play, while the ticks go on, counts as a calm stall.

| Stalls | Dead by the kernel |
|---|---|
| Wi-Fi bots of the live test (real TCP) | 541 of 965 |
| FakeLag 170, 200 and 300 ms at 40 and 80 ms ping (simulated) | 0 of 26,612 |

| Two to five minutes, line silent every 4-20 s, confirmed sessions | Before | Now |
|---|---|---|
| Legit, each way for itself | 79 of 25,000 | 7 |
| Legit, both ways at once | 4 of 5,000 | 0 |
| Legit, only on the way up | 9 of 5,000 | 2 |
| FakeLag 200 and 300 ms, also on such Wi-Fi | 1,000 of 1,000 | 1,000 |
| Line cut in fights only, every 1-2 s | 1,190 of 1,200 | 1,179 |

## The chance of a few holds (2026-12-23, #469)

A line that loses 1-4 % of its packets stalls the uplink a few times early in a fight by chance, and FakeLagA failed. The
combat holds had to beat `ratio x calm rate` by 3 standard deviations, which says little where less than one hold is
expected: three where 0.6 are usual passed, and chance gives those one time in 43. BacktrackA and FakeLagA now take the
Poisson chance itself: fail when a connection that holds `ratio` times as often as in calm play would hold this many
times in the same time with a chance under 0.5 %. The test is stricter for few holds and looser for many, so the ratios
came down (BacktrackA 4 to 3, FakeLagA 3 to 2.5), and the prior for the calm rate counts as 5 s instead of 10. The rule
for steady holds stays (1.5x, 10 s): a Wi-Fi scan pauses a line for the same time again and again, in and out of combat
alike, and at 1x half of its fights would fail.

Five-minute sessions with seven fights, seeds not used to choose the numbers, failed / confirmed:

| FakeLagA | Before | Now |
|---|---|---|
| Legit, 64 lossy lines (0.5-4 %, 1.8.9 and 1.16.5) | 51 / 31 of 17,280 | 28 / 20 |
| Legit, jitter 5-60 ms, 0-3 % loss, 20-240 fps | 29 / 8 of 13,500 | 10 / 4 |
| Legit, hitches of 100-600 ms | 7 / 1 of 19,200 | 3 / 0 |
| FakeLag, Blink, LagRange and Backtrack, 0-2 % loss: confirmed | 4,906 | 4,925 |

| BacktrackA | Before | Now |
|---|---|---|
| The same legit lines | 4 / 0 of 16,920 | 0 |
| Backtrack on hit and in pulses, 0-2 % loss: confirmed | 581 | 597 |
| Legit, equal pauses of 160-300 ms every 1-8 s | 66 / 37 of 1,296 | the same |

Every real cheat trace is still caught. Left: 1 of 600 legit sessions on lossy lines still fails FakeLagA.

**A calm that shows too little (BacktrackA, 2026-12-29, #813).** From about 35 ms of round trip every lost packet holds the
answers for more than 50 ms, whichever packet it is: the server sends it again a round trip and a quarter after it
(`LagLine.resendHolds`). A line that loses 0.5 % so holds once in four or five seconds, and has none in the ten or twenty
seconds before a fight often enough. The Poisson chance above took that for its true rate: an honest bot of the live test
was confirmed. On such a line, as `HoldChance` does for BacktrackB:

- the count in a fight is negative binomial: a short calm proves less than a long one;
- the rate is per packet, not per second: a server that sends more in a fight also loses more there;
- the ratio is 2 instead of 3, as those two were part of what it was for.

On a shorter line only the last packet of a tick holds the answers, and the rule stays as it was.

**The first seconds of a fight on a slow computer.** Its ticks fill its frames, and that is known after a few of them (see
"Ticks that fill the frames" above, whose rebuilt rule also makes the last two legit rows better). Until then such a hold does
not fail.

| Simulated sessions of 2-5 minutes, BacktrackA failed / confirmed | Before | Now |
|---|---|---|
| Legit, 0.2-2 % loss, 10-100 ms, eight kinds of line and fight | 18 / 6 of 32,000 | 8 / 2 |
| Legit, a server that sends almost four times as much in fights, 60 ms, 0.5 % loss | 35 / 22 of 4,000 | 0 |
| Legit, 20-46 ms a tick in fights | 85 / 49 of 2,240 | 19 / 10 |
| Legit, 46-100 ms a tick in fights | 118 / 116 of 2,240 | 99 / 95 |
| Backtrack of four kinds, 60-250 ms, 0-2 % loss: confirmed | 1,110 of 2,400 | 1,110 |

Every real cheat trace is confirmed as before, three of them with one failure less.

Tests: `FightHoldsTest`, `InboundHoldsTest.aLineThatLostNothingBeforeTheFightIsNoBacktrack` (confirmed before) and
`.ticksThatFillTheFramesAreNoBacktrack`.

## BacktrackB

BacktrackA needs fighting and a calm baseline, so it is slow (Backtrack: 165 s) and blind to a client that holds
incoming packets while it is not attacking (Blink "In", no attacks: 0 failures). BacktrackB judges the share of
time, not the link to combat. It uses BacktrackA's inbound holds (answers 50 ms+ above the floor, ticks smooth, the
hold longer than any tick gap in it, floor at most 80 ms) and adds up those of 150 ms or more that began in the last
10 s of a fight. It fails at the end of a hold when they are 3 or more, add up to 750 ms (+ `margin`), and the player's
own line would hold that much by itself less than once in 1,000 times. A failure adds `1 + min(1, hold / 200 ms)`;
buffer, decay and threshold as BacktrackA, so the second failure is confirmed.

**What the line does by itself (`HoldChance`, 2026-12-23).** A real downlink loses a segment now and then and holds as
much while the player walks alone; a cheat holds for its delay, again and again, when a target is near. So the time out
of combat (at least 20 s, no hit or knockback in 10 s) tells how often this line holds and for how long. Held time is
divided by the hold that gives the same mean and variance, `sum(x^2) / sum(x)` over the calm holds and the fight's, and
that count is compared with the negative binomial for the calm rate: Poisson, with the rate itself only known from the
holds seen. Until 2026-12-23 it was a fixed limit, 1250 ms and 3 times the calm share. An estimate from two or three
calm holds is often a third of the truth, so lines with jitter and loss failed (a 1.21.4 bot of the live test with 80 ms
ping, unsteady, 2 % loss: 1526 ms in 8 holds, #469).

**Packets, not seconds (2026-12-28, #751).** A line loses packets, so it holds the more often the more the server sends,
and in a fight that is more: other players' moves and our own transactions. An honest bot with 35 ms of jitter and 2 %
loss was confirmed in the live test (`rough`, 70 bots on such lines): 0.33 holds a second in fights and 0.19 out of
them, but 0.36 and 0.39 for every 100 packets sent. So a calm second now counts for as much of a fight as the packets
sent in it (moves of other entities and transactions; at most 4 times fewer). On 932 recordings of honest bots on bad
lines 8 failed before and 4 were confirmed; now, with the change below, 1 and 0.
`HoldChanceTest.aLineThatLosesPacketsHoldsMoreInAFight` (88 of 500 fights before).

**A hold counts in one failure (2026-12-28, #751).** The window slides, so one rare moment of a bad line failed at each
of its next holds, and the second failure confirmed. Now the holds of a failure are used up, and the next failure needs
3 new ones: two rare moments within about a minute. Computed for the line above, 40,000 honest fights of 2.5 minutes:
confirmed in 0.04-0.08 % of them (1 % before); on a line that holds twice as often in 0.3-0.6 % (5 % before). A window
held for more than half its time counts as two failures: a lossy line holds for a tenth of it, and a Blink of 2 s has
only four holds in one (`blink-cheat-04`: confirmed at the fourth, as before).

The price, for a simulated Backtrack 150 that holds on every hit (32 fights a line): 31 confirmed as before on two good
lines, 5 s later; on one with 35 ms of jitter and 2 % loss 25 instead of 30, 27 s later (BacktrackH confirms all 32). Every
recording in the corpus that needs BacktrackB is still confirmed. Two that other rules confirm no longer are by BacktrackB:
`lagrange-cheat-02` and `knockbackdelay-cheat-04`.

| Simulated, 5 minutes | Fixed limit | Chance |
|---|---|---|
| Legit fights on 8 lines with jitter and 2-6 % loss: sessions with a failure | 242 of 1,680 | 4 |
| ... confirmed | 139 | 1 |
| backtrack-cheat-01 (real trace) | 53 / 52 | 65 / 64 (15 / 14 since a hold counts once) |

The Backtrack rules together catch the same cheats as before in the corpus and the simulator.

| Trace | Held in worst 10 s | BacktrackB | First confirmed | BacktrackA first |
|---|---|---|---|---|
| blink-cheat-03 (no attacks) | 5262 ms | 0 since 2026-11-17 (was 18 / 17) | | never |
| blink-cheat-04 | 9543 ms | 9 / 8 | 10 s | never |
| backtrack-cheat-01 | 2033 ms | 55 / 53 | 56 s | 165 s |
| backtrack-cheat-04 | 2434 ms | 29 / 28 | 10 s | 55 s |
| backtrack-cheat-03 | 1852 ms | 28 / 27 | 22 s | 23 s |
| lagrange-cheat-02 | 1897 ms | 9 / 8 | 13 s | 14 s |
| knockbackdelay-cheat-01 / -02 | 2301 / 5092 ms | 6 / 5, 23 / 22 | 33 s, 6 s | |
| knockbackdelay-cheat-04 | 2203 ms | 8 / 7 | 7 s | |
| backtrack-cheat-02 (holds 66-110 ms) | 0 | 0 | | BacktrackA catches it |
| every legit trace (corpus, velocity, autoclicker, fastbreak, noslow) | at most 1036 ms | 0 | | |

The table is from the fixed limit. Known false-positive risk: a line that gets worse just as the fight starts. Raise
`margin` (ms) if bad-wifi players flag. Short Backtrack delays (100 ms or less) stay with BacktrackA.

**Combat only (2026-11-17).** A hold is only counted when the player attacked or got knockback (`S12`) at most 10 s
before it began, or during it. Live false positives the same day: Charli walking alone (~20 ms ping, 150-400 ms
downlink holds about once a second for 4 s, 1.9 s held in 10 s: confirmed BacktrackB) and alfa standing with the
downlink held 0.8-4.8 s. Bad wifi looks exactly like Blink In, and out of combat a held downlink gains nothing.
Cost: blink-cheat-03 while only walking is no longer caught (0 / 0); blink-cheat-04 still is (3 / 2, the trace
has hits); every Backtrack, LagRange and Knockback Delay trace is unchanged (backtrack-cheat-01: 53 / 52 instead of
55 / 53). Both live traces are in the corpus as legit (`legit-charli-walking-downlink-holds`,
`legit-alfa-standing-downlink-lag`).

## BacktrackC

Added 2026-11-09 for `backtrack-cheat-07`. That Backtrack holds rarely and briefly: 17 holds in 63 s, each
one batch of transactions answered 40-105 ms above an 8 ms floor. BacktrackB needs holds of 150 ms+; Reach sees nothing
(transactions are held with the entity moves, longest hit 2.98). What gives it away is *when* it holds:

- every hold starts with a batch the server sent 3-96 ms after an attack arrived (the cheat starts holding on its hit),
  while 0 of the 227 batches sent at other times in combat were held;
- the held answers arrive 1-6 ms after the flying packet of a tick with an attack (it lets go when it hits again):
  9 of 14 held batches, against 15% of all answers in combat.

**Hit-triggered hold.** The first late answer after one in time: more than 40 ms (+ `margin`) above the floor, due (sent
plus the floor) at most 100 ms after an attack, arriving at most 10 ms after the flying packet of a tick that carried an
attack, with the ticks since it was sent at most 110 ms apart and the hold more than 20 ms longer than the longest tick
gap minus one tick (a frame hitch delays answers and ticks alike). Later answers of the same hold count for nothing.

**Its chance.** A bad line holds packets as long, and a fast clicker has a hit near both ends of most holds. So every hold
in a row of hits is also laid over the player's own clicks of the last 5 s, one tick earlier at a time: the share of the
places where hits begin and end it too is the chance that this one did by itself (2026-12-25, #604). A lost packet that
TCP sends again takes a round trip, at once or one server tick later: such a hold ends a fixed time after the server's
tick, so it may end right behind the client's tick every time. Any other hold ends anywhere in the tick, and the 10 ms
after it count as a quarter of one.

**Fails when** chance gives so many hit-triggered holds of the last 32 holds at most 10^-5 of the time (a binomial tail at
their average chance), from the 3rd on. Holds more than 120 s apart start over. Each failure adds 1.5 (threshold 2.5), so
the second within ~25 s confirms. No calm baseline is needed. At most 100 shifts over two rings per hold; no allocation.

| Trace | BacktrackC | First failure | First confirmed |
|---|---|---|---|
| backtrack-cheat-07 (63 s, 289 hits) | 3 / 2 | 40.6 s | 46.0 s |
| every other recording (all legit incl. bad wifi, Clumsy lag/drop, high ping; all cheats) | 0 | | |

**Before.** Until 2026-12-25 it failed at the 3rd hit-triggered hold in 30 s when those were 25% of all held batches. That
said nothing about how often this player hits: at 36 ms ping a packet sent again comes a little more than 40 ms late.

| Simulated legit sessions with a failure (fights of 20-100 s, 40-145 fps) | Before | Now |
|---|---|---|
| 25-70 ms, 0.3-1% of the packets lost, 720 sessions | 6 | 0 |
| 20-44 ms, 0-1% lost, a route that drifts by 40-64 ms, 2,400 sessions | 2 | 0 |

`HitHoldsTest` keeps the seeds that failed.

## BacktrackE (server-side Backtrack window, 2026-12-05)

BacktrackA-D judge *timing* and need a pattern; a single hit on an old position always got through, and Reach cannot
see it (the client really had only the old position). BacktrackE limits the advantage instead: every hit is checked
against the positions the target had inside the attacker's own ping window, and a hit that connects only on positions
the target had already left before that window is refused by `mitigation.validate-hits` (held until the tick ends,
dropped before the server sees it: no damage, no knockback, no sprint reset). Same engine as Reach/Hitbox (#229) and
walls (#233), extended to time.

**Window.** When the attack arrives, the server knows how far the client's view is held back (its oldest unanswered
own transaction against the floor round trip). The *fresh view* (`TrackedPlayer.freshView`) is every position a client
with `floor + window` latency could show: the targets written before `now - floor - window`, back 100 ms for the 1.8.9
interpolation (3 increments, the tracker moves players every 2 ticks), joined by samples at a quarter and three quarters whose radius covers the whole
segments. `window` is the player's own:

- at least 30 ms (downlink jitter);
- the player's **calm jitter** (`CalmJitter`): of the slowest round trip of each calm second (no own attack for
  3 s) in the last 60 s, the k-th slowest with k one per 10 calm seconds (at least 2), minus the floor, capped at 1 s.
  A downlink that spikes on its own (bad wifi, loss) spikes while walking too, so its window follows it; a Backtrack
  that holds only in fights does not widen it. One outage does not open it, and (since 2026-12-06, external review) a
  client that holds the server's packets while calm on purpose must do it in a tenth of its calm seconds instead of
  twice a minute;
- 200 ms while fewer than 10 calm seconds are known (fighting right after joining): benefit of the doubt for a lossy
  line (legit Clumsy Drop 4 %, delta002: one 185 ms retransmission hold in a fight). Only attacks on something the
  client was sent (a spawned player or mob) make a second a fighting one (2026-12-20): a C02 on an id the server never
  spawned is ignored by the server and no longer keeps the baseline unknown.
  Not while every answer is late (2026-12-23, #536, `LatencyTracker.stepped`): when in 3 of the last 6 s even the
  fastest answer came 60 ms or more after the floor, after a step and not a slow climb, no lost segment explains it, and
  the window is the one of a line without jitter. On a floor above 80 ms only seconds whose answers were about equally
  late count (heavy loss delays the fastest answer too, but not equally). Measured on about 800 simulated legit lines
  (loss, wifi bursts, low frame rates, a ping that drifts), every recording and the packet fuzzer: no legit hit more
  refused than before. A real step in the ping (a new route) counts as the answers it gives until the floor follows,
  at most 30 s, as it does with a known calm jitter.

**Fails when** the hit connects on the client's view (ray within reach) but on every position of the fresh view the
look misses or enters beyond reach (+ `margin`, blocks). On a floor above 80 ms (slow line, see below) only with the
stricter window. The check itself is log only (`alerts: false`, no
ban) while new; the hit is refused either way. A hit that is not held back beyond the window is never judged.
O(1) per answer, O(60) + the fresh view (at most 24 points) per attack, no allocation. A view that needs more points
(many queued updates behind a long hold) is coarsened instead of skipped (2026-12-20): first the branches become one
ball, then each segment one sample, at last everything one ball. Coarser only means more positions, so no hit is
refused for it; until then such a view returned -1 and the hit was not judged at all.

**Measured.**

| Simulator (`BacktrackWindowSimulationTest`, target strafing at 0.28 b/tick, 3 seeds) | Hits refused |
|---|---|
| Backtrack 100 / 150 / 250 / 400 ms | 0 / 411 of 1261 / 961 of 1299 / 974 of 1289 |
| FakeLag 200 / 300 ms, Blink 1.5 / 3 s | 359, 536, 89, 409 of ~1250 (320, 530, 84, 406 before 2026-12-06) |
| Backtrack 200 ms on bad wifi (window opened by calm spikes) | 30 of 1297 (23 before 2026-12-06) |
| legit: good line, bad wifi both ways, Charli downlink holds, uplink holds, 3 % loss, jitter, high ping, low fps, tab-out, freezes, wifi power save, everything | 0 |
| legit: bad wifi fighting from the first second | 36 of 2429 |
| legit: downlink frozen 0.8-4.8 s every 8 s (beyond the 1 s cap) | 77 of 1201 (69 before the stalled-answers rule) |
| legit: 5 % loss both ways | 1 of 1199 |
| legit: bad wifi both ways at a steady 20 fps (tabbed out, fighting) | 1 of 1281; over 30 seeds 14 of 12,669, at 60 fps 26 of 12,629 (seeds 1-3 lose none at 60 fps) |
| legit, same as a cheat: bad wifi / downlink holds only while fighting | 274 / 79 of ~1300 |

| Real traces | Hits refused |
|---|---|
| backtrack-cheat-01 | 12 of 684 (7 before the k-th slowest calm second) |
| lagrange-cheat-01 / -02 | 24 of 253 / 5 of 280 |
| fakelag-cheat-02 | 10 of 309 |
| every legit trace (corpus + 175 project traces, incl. bad wifi, Clumsy drop and lag) | 0 (`CorpusTest` asserts it) |

Most real Backtrack traces were recorded against players standing still or walking straight at the attacker, where
an old position is hardly anywhere else: the cheat gains nothing there and nothing is refused.

Known false positives (hits lost, never a ban): a legit player whose downlink stalls only in fights; behind a proxy that
ends TCP also one who fights from the first second on a bad line and stalls more than 200 ms, whose upload fills in a
fight, or whose downlink freezes for more than a second (elsewhere the kernel tells, see 2026-12-28 below); in each case
the target was not where they hit any more. Raise `margin` (blocks; 0.28 is one tick of sprinting) or disable
BacktrackE to give them the hit.

**Behind a proxy (2026-12-26).** The floor in the next section is the player's own part of it behind TCPShield, HAProxy and
other proxies that end TCP (`latency/ProxyLeg`): a lost segment is sent again over that part only, so a detour does not
widen the window, nor the silence the uplink clock dates (below). Measured in `../NETWORK.md`.

**Slow lines (floor above 80 ms, 2026-12-06, review B4).** Until now BacktrackE did not judge them: Clumsy lag on a
160-340 ms floor holds 250-650 ms in fights, and lifting the gate alone refused 88 legit hits in 4 traces
(legit-player-lag75-drop3 55, legit-player-lag-340ms 29, legit-player-02 3, legit-lag75-delta002-02 1), all but one
with the 200 ms benefit-of-the-doubt window (no calm baseline). On a slow line the window now needs:

- while the player's calm jitter is unknown (fewer than 10 calm seconds), **200 ms + 8.5 × (floor - 80 ms)**, at most
  1 s (`PlayerContext.highFloorUnknownWindowPerFloor`): continuous with the 200 ms of a normal line, so a constant
  delay just over 80 ms gains nothing. Until 2026-12-20 there was no fresh view and no verdict at all before that, so
  a cheat on a line above 80 ms (or one that held its answers 81 ms+ to fake one, while fighting from the start) was
  never judged (review). 2 × and 5 × the floor refused legit hits on Clumsy traces (legit-player-lag-340ms 2,
  legit-player-lag75-drop3 19 / 1: a retransmission held 871 ms against a 809 ms window, floor 163 ms); 8.5 per ms
  (905 ms there) refuses none;
- at least **half the floor** (`PlayerContext.highFloorWindowPerFloor`): TCP resends a lost segment after a round
  trip plus its variance, so legit holds grow with the floor. 0.25 refuses one delta002 hit (Clumsy lag 75, floor
  160 ms, calm jitter 48 ms, held 98 ms); 0.5 refuses none.

| Simulator (3 seeds, ~1250 hits each) | Hits refused (window ≥ 0.5 × floor) | Before (80 ms gate) |
|---|---|---|
| Backtrack 150 / 250 / 400 / 600 ms on a 160 ms line | 0 / 761 / 980 / 946 | 0 |
| Backtrack 300 / 600 ms on a 300 ms line | 778 / 931 | 0 |
| legit: 160 ms line with jitter 0-150 ms; 200 ms with jitter 80 | 0 | 0 |
| legit: 160 ms line, 3 % loss / bad wifi bursts; 300 ms line, 2 % loss | 5 / 3 / 10 | 7 / 0 / 4 (stalled answers) |
| legit: 160 ms line, 3 % loss, fighting from the first second | 4 (stalled answers) | 4 |

A lost segment on a slow line holds everything behind it for a round trip plus the retransmission timeout (360 ms+ at
160 ms), beyond any window that still catches a Backtrack; the gate lost such hits too, as stalled answers.

| Real traces, floor above 80 ms | Hits refused |
|---|---|
| every legit trace (Clumsy lag 75 / 150 / 340, drop 3 %, 200 ms for 25 min, delta002 and alfa on lag 75) | 0 (`CorpusTest`) |
| the same after 40 s of calm walking on a clean line first, so Clumsy starts with the first fight (the "bad line only in fights" case) | legit-player-lag-340ms 30, legit-player-lag75-drop3 5, legit-player-lag75-190ms 2 |
| cheat traces on a slow line (Reach/Hitbox/KillAura on Clumsy lag 75) | 0: none of them holds the target back |

**Stalled answers (2026-12-06, external review).** A client that stops answering transactions keeps every teleport
pending, so its attacks have no known attacker state and Reach/Hitbox/BacktrackE could not judge them until
BadPacketsB (10 s). Now hit validation (`mitigation.validate-hits`, with BacktrackE enabled) refuses every attack that
arrives while the oldest own transaction has waited more than 1 s beyond the floor (`PlayerContext.answersStalled`,
verdict `STALLED`), but only when nothing else can judge it: no attacker state (a teleport it never acknowledged)
or no BacktrackE window (no floor left). A judged attack keeps its own verdict, so a legit frozen downlink loses no
more than before except during teleports. The same hit loss as a legit
downlink frozen over a second (already listed below). `CorpusTest` asserts 0 such hits on legit traces; 0 on all
project traces too.

**Held answers, mobs, filler attacks (2026-12-20, external review).** An attacker-side review listed ways around the
window; each was built as a red-team attack (`docs/REDTEAM.md`) and tried against main first:

| Finding | On main | Now |
|---|---|---|
| Holding the transaction after a target's spawn (`NOT_ON_CLIENT`) or the `C06` after a teleport (`NO_ATTACKER_STATE`): every hit meanwhile unjudged | real (status counts: 86 / 63 unjudged attacks per run) | `HELD` when even a client answering within the window had answered it: judged on the fresh view (or the branches, with none), refused by hit validation; a teleport that waits less is judged from the reported position (the client answers it before any later attack) |
| A fresh view over 24 points returned -1: not judged | real (long holds with many queued moves) | coarsened to fit (branches as one ball, one sample per segment, at last one ball) |
| Mobs had no fresh view | real (Backtrack on a zombie ≥ 500 ms) | same model with the mob's box: 294 ms (20 ms line) |
| Attacks on a never-spawned id keep every second "fighting", so the calm jitter stays unknown (200 ms window) | real (294 ms at 80 ms) | only attacks on spawned targets count: 60 ms |
| A floor just over 80 ms with unknown calm jitter had no fresh view | real (≥ 500 ms) | 200 ms + 8.5 × (floor - 80 ms): 302 ms at 80 ms |
| Ack-only hold (Design 1: only the answers held, view fresh) | real, ping spoofing | unchanged: 0.69 blocks on the longest hit at hold 173 ms; above it BacktrackE. PingSpoofC/D (kernel round trip) and PingSpoofG are the defence |
| Fighting without any calm second | real | inherent: the 200 ms benefit of the doubt (294 ms with interpolation); a hold kept up 30 s becomes the floor (ping) |
| `VEHICLE`: withheld unmount answer | real, niche | unchanged (no vehicle model), `STALLED` after 1 s over the floor |

`BacktrackA-D`, `F` and `G` (timing only) now also see attacks on mobs, and none of the lag checks counts an attack on
an id the server never spawned. Corpus: 0 legit hits refused (238 traces); `SimulatorTest` baseline unchanged;
`BacktrackWindowSimulationTest`: Backtrack 400 ms on a zombie and with filler attacks refused on most hits, legit 0.

**Eye (2026-12-20, review).** The fresh ray and point distances measured from the last flying packet's position
(`self.x/y/z`) while the rest of the hit uses the client's `lastReportedPos` (`SelfState.baseX/Y/Z`: a teleport answer
does not move it). After a small setback the two differ; both now use the base.

**TCP stalls at high ping (2026-12-21, #132).** A lost segment holds everything behind it until the retransmission
(200-400 ms at a 300 ms line). On the uplink, the attack then arrives late in a burst with the ticks before it, and
its arrival put the fresh cutoff (`arrival - floor - window`) past positions the client had seen when it really sent
the hit: legit hits read as held. Two changes:

- *Uplink bursts are dated by the client's tick clock* (`C/latency/UplinkClock`, used by `HeldAnswers`). After 100 ms+
  of silence, packets less than 10 ms apart are a burst; a tick in it is dated 50 ms after the previous tick's date,
  bounded below by every burst answer's write time + floor (it cannot have been sent before the transaction reached
  the client) and by the last arrival before the silence, and never later than its arrival. Calm packets and a frame
  hitch (a late tick followed by calm ones) keep their arrival. Only a silence a TCP retransmission explains is
  dated: at most twice (floor + 200 ms, Linux's minimum retransmission timeout), a lost segment and its lost
  retransmission, and at most 1 s. A longer silence (a Blink, a freeze) keeps its arrival, as before: at a 20 ms floor
  that is 440 ms. Clients that
  skip ticks (`skipsTicks`) are never dated. The date sets the
  fresh cutoff, `HELD` and `STALLED`; floor and calm jitter stay on arrival. The date only counts while the client's
  answers vouch for it: one that still holds an answer beyond its window at the date is judged at arrival (a client
  holding its answers and leaving out ticks would otherwise earn the credit; `HeldAnswersTest`).
- *A downlink stall counts once.* A stalled downlink holds the client's view as a cheat's would; it cannot be told
  apart, so the hit is still refused by hit validation, but further failures on the same held view (same acked
  sequence at arrival) do not add to the buffer, so one stall never confirms alone.

| `BacktrackWindowSimulationTest` (3 seeds, ~1250 hits each) | Refused before | Now |
|---|---|---|
| Backtrack 100 / 150 / 250 / 400 ms; on a 160 ms line 250 / 400 / 600 ms; on a 300 ms line 300 / 600 ms | 0 / 384 / 943 / 971; 761 / 980 / 946; 778 / 931 | the same |
| Backtrack 200 ms on bad wifi | 28 | 12 |
| FakeLag 200 / 300 ms | 340 / 522 | 0 (the hits were sent on a fresh view; FakeLagA-D and BlinkD judge the hold) |
| Blink 1.5 s all held / keep-alives pass / on a 160 ms line, Blink 3 s (beyond a retransmission) | 78 / 99 / 98, 384 | the same |
| legit: bad wifi only while fighting / duels / 300 ms line, 2 % loss | 268 / 34 / 9 | 192 / 23 / 4 |
| legit: 160 ms line 3 % loss / bad wifi / fighting from the first second | 5 / 3 / 4 | 3 / 0 / 3 |
| legit: 5 % loss, 20 fps with bad wifi | 1 / 1 | 0 / 0 |
| legit: every other line | 0 | 0 |

Packet fuzzer (#63, 300 vanilla seeds): 20 failures on 11 seeds (7 confirmed, 9 on uplink stalls) → 10 on 5 seeds
(5 confirmed): 2 downlink stalls (unconfirmed) and 3 uplink stalls of 598-740 ms at 88-182 ms floors, beyond two
retransmission timeouts (the fuzzer draws 200-800 ms at any floor); `PacketFuzzTest.KNOWN` allows 5 seeds (was 11).
After main's CriticalsC/D changes (#82), `fakelag-cheat-02` also loses 4 of its 22 CriticalsD flags with E's
3 fewer (adaptive strictness); it stays caught by FakeLagB/C. Live lag test (`LiveLagTest`, 300 ms ± 30, 2 % of reads held 200-400 ms, 5 min):
`LagTwinHitter6` failed 3 times (1 confirmed); its trace is in the archive
(`live-lag-LagTwinHitter6`) and now fails once, unconfirmed (a downlink stall: the hit came
before 15 answers in the same burst). Simulator: backtrack-cheat-01 11 → 8 failures, lagrange-cheat-01/-02 24/5 →
17/4, fakelag-cheat-02 11 → 8, `sim-backtrack-on-hit-300` 185 → 151, `sim-blink-2000` 73 → 69,
`sim-blink-600-every-8s` 10 → 9, `sim-fakelag-300` 176 → 0 (still caught by FakeLagA and BlinkD);
legit `sim-legit-net-300ms-loss` 5 → 1. Corpus 0 legit refused.

**Exact fresh view, hits right after catching up, lost segments (2026-12-22, #336, #132).** A red team round built
Backtracks that know this check (`flush-*`, `split-*` and `pulse-backtrack-*` in `docs/REDTEAM.md`). What changed:

- *The fresh view is the client's own model.* Until now it was the target's positions within the window, joined by
  balls. Now a second copy of the target (`TrackedPlayer.fresh`) steps through the same queue as the client's, but with
  the transactions a client answering within its window had answered by each tick: same interpolation, same branches,
  same version rules (`docs/checks/reach-hitbox.md`). It starts when an answer is first held beyond the window and ends
  when both show the same again, so a line that answers on time costs one comparison per tick. The views the copy does
  not follow (a 26.3 viewer's step queue, a hit while the answer to a spawn is held) keep the points.
- *A hit right after the client caught up is judged.* A client that answers everything just before its hit had no
  answer outstanding, so its view counted as fresh, while the target it aimed at was still on its way from the old
  position. The copy is not: it has been moving for as long as the window allows. A lost segment that has just come in
  leaves the same view, so hit validation refuses such a hit only from a client that holds more often than its line.
- *One hold tells nothing, holds in hit after hit do.* A failure is reported only when the buffer reaches the
  threshold. The first failure on a hold counts a fifth (`STALL_WEIGHT`), the same hold again after 400 ms counts fully.
  A hit on a view that is not held back passes. Before, such a hit was not judged at all, so on a good line the buffer
  never fell and the second stall of a session confirmed, however long after the first.
- *Holds that come with the fights count fully* (`C/latency/HoldRate`, `AttackResult.heldOften`). A lost segment or a
  Wi-Fi pause holds the answers as a Backtrack does; what differs is when: a line's pauses come at the same rate while
  the player walks around. Calm time gives the line's rate `r` (holds that begin beyond the window, one per 400 ms; 2
  holds in 20 s on top of what was seen, at least 0.02/s; the last 5 s before a fight are left out, as LagRange holds from
  when an opponent is near). Each hold that begins in a fight, `t` seconds of fighting
  after the one before, adds `-ln(1 - e^(-r t)) - 2`. That is -1 on average for the line itself and grows with every hold
  that comes too soon, so the sum (never below 0, a CUSUM) stays near 0 on any line, however bad, and reaches the limit
  of 10 after some 8-15 holds of a client that holds in its fights only. From there a failure counts fully, gives back
  what the failures of the last minute were discounted by, and the hits in between pass nothing. Its hits are then also
  judged on the points the target passed within the window at the hit's arrival, not only on the copy: a lag switch holds
  the client's own packets as well, so the tick the copy steps with is itself late.

| Sessions BacktrackE confirms (network simulator, 3 min with 90 s of fighting; legit 300-600 seeds, cheats 100) | A fixed limit of 12 holds a minute | `HoldRate` |
|---|---|---|
| legit, 20-80 ms lines that pause for 100-400 ms every 5-10 s | 4-12 % (30-45 % before this change) | 0 |
| legit, loss up to 4 %, 20-300 ms lines | 0 | 0 |
| Smart Backtrack 500 ms after 8 % of the hits, 20 / 80 / 150 ms line | | 96 / 73 / 72 % |
| the same after 12 % | | 100 / 99 / 100 % |
| the same after 17 % and more | | 100 % |

- *An uplink silence of up to three retransmission timeouts* (at most 1 s; the first retransmission lost as well) is
  dated by the tick clock, twice in 30 s (`UplinkClock.LONG_EVERY_SECONDS`; once until 2026-12-29). A Blink of that
  length repeats and keeps its arrival.

| Sessions BacktrackE confirms (network simulator, 60 seeds each; 3 min, long 30 min) | Before | Now |
|---|---|---|
| legit, 30 kinds of lines: 20-300 ms, jitter 5-40 ms, loss 0.2-4 % | 0-27 % | 0 |
| legit, long sessions on clean 20 / 40 / 80 / 160 ms lines, loss 0.03-0.1 % | 2 / 47 / 35-82 / 72-100 % | 0 |
| Backtrack, smart, from hit to hit, split or pulsed, 200 / 300 ms on 20 / 80 / 160 ms lines | 100 %, after 0-2 s of fight | 100 %, after 1-4 s |
| Backtrack / smart / split / pulsed 100 ms on a 20 ms line | 0 | 100 %, after 1-6 s |
| from hit to hit, 100 ms on a 20 ms line | 0 | 73 % |
| Backtrack that catches up right before its hits, 100 / 200 / 300 ms on a 20 ms line | 0 | 100 %, after 3-11 s |
| the same, 200 / 300 ms on 80 and 160 ms lines | 0 | 100 %, after 5-7 s |
| 100 ms on an 80 ms line, smart / pulsed / split (BacktrackA, F and G judge it too) | 0 | 30 / 60 / 6 % |
| 100 ms on a 160 ms line (inside the window) | 0 | 0 |

The price is a hold by chance in a short session. Smart Backtrack 500 ms after 12 / 17 / 25 % of the hits for 60 s of
fighting is confirmed in 87 / 99 / 100 % of the sessions on a 20 ms line, 23 / 83 / 100 % at 80 ms and 17 / 65 / 99 % at
150 ms (90 s of fighting: the table above). Before, 91-98 % at 12 %, by the rule that also confirmed up to a quarter of the lossy legit sessions and every
long one. A lag switch (the line held both ways every 1.5 s for up to the setting) is confirmed in 35 / 88 / 100 % of the
sessions at 150 / 173 / 200 ms on a 20 ms line, 33 / 85 / 100 % at 220 / 250 / 300 ms on a 150 ms line.

Packet fuzzer: 0 failures of BacktrackE on 4,800 legit connections (3,000 of 1.8.x, 1,800 of every other version; 31 of
1,300 before). Simulator: each cheat loses the first, now quiet, failures
(`backtrack-cheat-01` 29 → 28, `lagrange-cheat-01` 11 → 9); `lagrange-cheat-02`,
`sim-blink-600-every-8s` and `sim-blink-both-150ms` lose E's 2-4 failures and stay caught by FakeLagA, BlinkD and
BlinkF; `sim-legit-net-300ms-loss` 1 → 0. Hit validation refuses a hit on a held
view whatever its weight here, except the ones right after catching up (above).

**Clients that skip idle ticks (2026-12-26, #469).** `STALL_WEIGHT` and `HoldRate` only ran in the ticks of a client that
sends every one. For 1.9-1.21.1 every hold therefore passed for the same one: the second lost segment of a session
counted fully, and a client that holds in its fights only was never told from its line. Such a client has no clock of
its ticks, but the age of its oldest unanswered transaction is known whenever a packet comes: a flying packet, an attack
or, while calm, an answer (a player who stands still sends nothing else). In a fight answers alone count for nothing: a
game that froze answers first and ticks then, so its late answers are over when its next tick comes, as on 1.8.9. 1.8.9
and 1.21.2+ (tick end) are unchanged.

| Sessions BacktrackE confirms (network simulator, 3 min with 90 s of fighting, 20 seeds a line) | 1.8.9 | 1.12.2 / 1.21.1 before | Now |
|---|---|---|---|
| legit, 34 lines: 20-300 ms, jitter 5-40 ms, loss 0.2-4 %, pauses of 100-400 ms every 5-10 s | 0 of 680 | 45 / 50 of 680 | 0 / 0 |
| legit, 30 min on clean 20-160 ms lines, loss 0.03-0.1 % (12 seeds) | 0 of 72 | 16 / 17 of 72 | 0 / 0 |

No Backtrack or lag switch is confirmed in fewer sessions than before, and some in more (36 settings, 720 sessions a
release: 14 / 13 more). The ones that hold now and then take as long as on 1.8.9: a lag switch of 200 ms on a 20 ms line
12 → 34 s, 1.8.9 30 s. With 400 seeds on the worst lines (300 ms, loss 0.2-4 %) 9 of 2,400 sessions of 1.12.2 are
confirmed, 2 of 1.8.9. `HeldViewTest`.

**The kernel's word: full uploads, lost packets, freezes (2026-12-28, #751).** Honest bots on real TCP lines with loss,
Wi-Fi pauses and uploads, on slow computers that freeze (`docs/LIVE-TEST.md`, `rough`), lost 41 of 28,779 hits, and
BacktrackE was confirmed on one of them in two runs of seven. Three causes:

- *The line, not the client.* An upload that starts in a fight keeps the client's hits waiting as long as its answers, but
  only silences were dated (`UplinkClock`), not a queue that fills. A lost packet on the way down holds the view for
  several round trips. The kernel knows better (`SocketAcks.acknowledgedBy`): what the player's machine had not acknowledged
  `window` before the hit, the client did not hold. Its acknowledgements wait in the same upload as its hits, and it sends
  none for what was lost. The window is 40 ms shorter for that (at least 50 ms, or the window): an honest answer takes
  the acknowledgement along, only a client that holds its answers leaves it to wait. No such credit where the kernel only
  sees a machine in between, or once the holds come much more often in fights than while calm (`HoldRate.doubtful`): a
  switch on the line looks the same.
- *A loss that took more than three timeouts.* With a loss the kernel counted during it, a long silence may last 1.5 s. A
  second lost segment gives a second silence right after the burst: what follows is
  dated on from that burst, not from its arrival, also when the burst itself pauses for the round trip that the second
  retransmission takes. An answer the client's machine had nothing for (a loss both ways) does not undo that date.
- *A freeze in the middle of a tick.* The client then writes the rest of that tick, with its hit, before it answers a second of
  transactions. The hit was refused as `STALLED`, although it could be judged: the fresh view had nothing else to show. Now
  `STALLED` is only for hits without an attacker state or without a floor, as it was meant.

The samples may be up to 50 ms apart: a loaded server reads them less often. Ticks that come less than 100 ms late are no
full upload, so an answer held for 40 ms gains nothing.

Behind a proxy that ends TCP the kernel cannot tell. The hits on a full upload are still refused there, but BacktrackE
reports nothing when the client's ticks come as late as its answers, one after the other (`TickDue.steadyLateNanos`). A
client that leaves out ticks to look like that gains nothing: its hits are refused.

| Hits refused (network simulator, 3 seeds) | Before | Now |
|---|---|---|
| the 28,779 hits of the honest bots, replayed | 41 | 0 |
| legit: an upload of 200 / 400 ms in the fights only | 106-134 / 155-166 of 650 | 0 / 0 |
| the same behind a proxy: refused; BacktrackE failures | 106-166; 27-45 | the same; 0 |
| legit: downlink frozen 0.8-4.8 s every 8 s | 72 of 1,201 | 0 |
| legit: bad wifi, fighting from the first second | 6 of 2,429 | 0 |
| legit: 160 ms line, 3 % loss / the same from the first second | 5 / 3 | 2 / 0 (silences beyond 1 s) |
| legit, same as a cheat: bad wifi / downlink holds only while fighting | 301 / 115 of ~1,300 | 286 / 111 |
| Backtrack 150 / 250 / 400 ms | 302 / 973 / 999 of ~1,280 | 300 / 964 / 996 |
| Backtrack 250 / 400 / 600 ms on a 160 ms line | 793 / 1,003 / 971 | 792 / 1,003 / 971 |
| Backtrack 300 / 600 ms on a 300 ms line | 769 / 985 | 759 / 979 |
| Blink 1.5 / 3 s | 117 / 472 of 1,250 | 101 / 458 (the first hit of a burst) |

**One loss, one pause (2026-12-29).** The same bots on the two cores of a CI runner lost a hit in 5 runs of 12, some
60,000 hits. Every refused hit was replayed from its trace:

- *A busy server asked its kernel too seldom.* `SocketSampler` rests for 25 times what a read of the TCP table cost, by the
  wall clock. A read that had to wait for a free core counted as an expensive one, so the next came up to a quarter of a
  second later, and what the machine had not received looked held. The cost is processor time now (`WorkTime`).
- *Segments lost together are one loss.* The silence before the second one was dated from the first one's burst, though what
  it kept back was sent before that burst arrived. Silences that follow one another, with nothing on its own between them,
  count as one of at most three timeouts (`UplinkClock`), as does what comes a segment a round trip after a loss. The limits
  hold for all of it together, so silences without end are no loss.
- *A line that varies waits longer.* The retransmission timeout is the kernel's round trip plus 200 ms, not the floor plus
  200 ms: 28 against 60-120 ms on a line with jitter. The lowest one of the last 10 s counts, so a line that is made to
  stand still for a moment does not raise it.
- *A dead line is a loss.* `SocketAcks.silent`: the player's machine acknowledged nothing of what was on its way. A game that
  holds its packets, or that froze, still has a kernel that acknowledges. A silence that is not dated no longer counts
  against the next one either.
- *One upload is one pause.* The queue of an upload rises and falls, so the answers crossed the window again and again, and
  `HoldRate` counted one upload of 5 s as up to nine holds that came with the fight. While the ticks and the kernel's
  acknowledgements come as late as the answers, what follows within a second is the same pause. Two ticks at once are part
  of an upload, three are not unless the line stays full (`TickDue.steadyLateNanos`).

**A full upload behind a proxy (2026-12-29).** The live test's bots with uploads behind a VPN were confirmed now and then,
and in the simulator every one whose uploads went on through long fights. Nothing but the ticks tells there, and they were
not believed in five cases that a full line brings about by itself:

- *A frame that ran several ticks after a hitch* sends them together. Three at once count as held packets let go only if one
  of the last 400 ms came less than 100 ms late: a queue that never emptied let nothing go.
- *The answers came just before the hit.* The view it shows is that of the ticks before, and so is the line.
- *The next tick has not come yet.* At a hit, that one is at least as late as it is overdue.
- *Ticks look later than the answers*: the last answer came up to a tick ago, and a tick waits for its frame. They may be 150
  ms later now, not 50.
- *One upload is one pause* also where the kernel cannot tell, or another machine acknowledges for the player's. Not after
  everything that waited came at once (`TickDue.emptiedNanos`): what follows is the next pause, as with LagRange.

| BacktrackE failures behind a proxy (network simulator, 5 s of upload every 9 s, 4 seeds, ~2,200 hits) | Before | Now |
|---|---|---|
| legit | 42 | 0 |
| legit, a hitch of 100-220 ms every second | 45 | 0 |
| legit, 14 fps | 37 | 1 |
| Backtrack 100 / 200 / 300 ms | 107 / 81 / 220 | 70 / 34 / 212 |

Four live runs of `rough` with uploads (200 fighting bots, 20,701 hits), replayed: 24 hits counted as a failure before, 6 now,
and none of the bots has two. The hits are refused as before.

What stays refused: a hit after more than 1.5 s without a packet (a retransmission lost three times), or the third long
silence in 30 s. To the server that is a Blink, and the hit was aimed at where the target stood then. `/ac info <player>
verbose` counts the hits aimed at a world over a second old apart ("of backtrack over a second late", `HitValidator.STALLED`).

| Hits refused (network simulator) | Before | Now |
|---|---|---|
| the 21 hits the bots lost on the CI machines, replayed | 21 | 2, after 2.2 s without a packet |
| legit: 5 s of upload every 9 s, through the fights (6 seeds, ~3,300 hits) | 215 | 0 |
| the same with Backtrack 200 ms | 185 | 164 |
| legit, same as a cheat: bad wifi only while fighting | 283 of 1,277 | 253 |
| every other line, Backtrack and Blink of the table above | | the same |

**When the server itself stands still (2027-01-01).** In a garbage collection, on a busy machine or while the host takes the
CPU away, the server reads nothing. Afterwards it reads all at once, and the hits in it looked as late as after a long silence
of the client. `UplinkClock` now takes the server's own pauses (`LatencyTracker.serverPausedNanos`, as BlinkF does) off a
silence, and the burst goes on for 200 ms after one: the server reads what waited in several parts. A client that is silent
beyond the server's pause is judged by the rest.

| Hits refused | Before | Now |
|---|---|---|
| live: a server that stood still 24 times in 150 s, for 0.4 to 1.4 s (70 bots on bad lines, 6,435 hits, replayed) | 10 | 0 |
| two more live runs, 13 and 14 times (12,749 hits) | | 0 |
| 58,523 recorded hits, with pauses of 0.3-0.9 s put in every 3 s | 28 | 7 |
| the same, 0.5-1.5 s | 140 | 7 |
| the same, 1-3 s | 268 | 3 |
| the same without pauses | 7 | 7 |

The live test `rough` now stops its server now and then (`LIVE-TEST.md`).

## FakeLagC

Added 2026-11-16. fakelag-cheat-02 sends its ticks at ~12 per second for up to 15 s while its backlog grows
(transactions answered up to 7.4 s late), with no gap over 230 ms. FakeLagA needs a stall of 150 ms+ ending in a burst,
FakeLagB a floor the answers keep touching, BadPacketsB 10 s; it was only confirmed after 33 s (BacktrackA). What gives
it (and Blink) away: the server's keep-alives are answered within ~8 ms the whole time. It lets keep-alives
through its queue so the player is not kicked.

**Why that is impossible for a vanilla client.** The server writes keep-alives and transactions in one TCP stream, so
the client reads a transaction written before a keep-alive first. It answers the keep-alive at once on its network
thread, the transaction in its next frame, before that frame's ticks. Upstream, its packets arrive in the order it
wrote them, whatever the network does. A frame, and each tick in it, may take as long as it likes, but the next one
starts by answering all that waits. So when a keep-alive has overtaken a transaction, no frame can answer an older
transaction, run a tick and leave this one out. A lost uplink segment holds the keep-alive answer with everything else;
a frozen game answers the transaction before its catch-up ticks; an inbound hold delays the keep-alive as much as the
transaction.

**Fails when** a keep-alive is answered while an own transaction the server wrote before it is unanswered, and before that
answer at least 2 (+ `margin`) frames come that answered an older transaction and then ran a tick. One proves nothing: the
game may have been reading its queue as both packets came in. A 1.7.10 client reads at most 1,000 packets in a tick, so
there it takes 3. While nothing but keep-alive answers comes, the newest keep-alive counts. Pure ordering, no floor or
timing baseline, so it works at any ping and behind any proxy. A failure adds `1 + min(1, ticks / 20)` (threshold 2.5), so
the second confirms. State: two longs, two ints and a flag; O(1) per packet, no allocation. Included in
`cancel-lagged-hits`. Alerts and hit cancelling like FakeLagA, no ban (`ban-vl: 0`) until it has run live.

**Slow computers (2026-12-28).** Until then 3 ticks spread over 150 ms, or more than 10, failed. But a frame catches up
to 10 ticks, and on a computer that needs 50 ms for each they take half a second. `OvertakenAnswerTest` and 53 hours of
simulated fights of legit players (ticks of 30 to 130 ms, freezes, loss, Wi-Fi, full uplinks): 31,682 failures before, 0
now, also on 1.7.10, 1.12 and 1.20.4. The blinks in that test, which let keep-alives through, are now confirmed at every
ping and frame rate tried (20 to 150 ms, 15 and 60 fps), and so are held transaction answers.

| Trace | FakeLagC | First confirmed | Before |
|---|---|---|---|
| fakelag-cheat-02 | 33 / 32 | 3.6 s | BacktrackA 33 s, FakeLagA 100 s |
| blink-cheat-01 | 7 / 6 | 12.8 s | BlinkB 12.8 s |
| blink-cheat-02 | 9 / 8 | 11.6 s | BlinkB 11.6 s |
| every other trace (155 distinct: corpus + project traces, legit incl. high ping 200-340 ms, Clumsy lag and drop, bad wifi; all other cheats) | 0 | | |

Measured on all traces: in every legit trace at most 1 flying packet ever arrives between a keep-alive answer and the
answer to a transaction written before it. The other recorded clients hold keep-alives
with everything else, so FakeLagC does not see them.

Offline the traces only have the server's keep-alives (every 2 s). Live, the plugin also writes its own keep-alive at
least every 250 ms while FakeLagC is enabled (since 2026-11-16; answers are dropped before the server sees them, ~4
small packets a second per player), plus BlinkB's probes every 100 ms during a silence. So a hold that lets
keep-alives through is judged ~8 times as often as in the traces: fakelag-cheat-02 should confirm within a second
or two of its first hold, and a Backtrack/Blink hold of 150 ms+ is seen whenever it happens instead of only when a
2 s keep-alive falls inside it.

Known false-positive risks: none measured. In theory a client mod that answers keep-alives at once but queues its game
packets for several frames (no known 1.8.9 client does).

## FakeLagD: held until an own attack (2026-12-19)

`core/.../check/lag/FlushChecks.java`, its first two signs in `AttackStalls` and `ReachStalls`. The red team's FakeLag (random holds of up to 0.9 s, released by the player's
own hit, pause after it) needs its own check: its holds are too
rare and too varied for FakeLagA's rate and BlinkD's equal lengths, and they hold the keep-alives too (no FakeLagC or
BlinkB proof).

**Signal.** A FakeLag that flushes on attack holds every own packet and sends the held ticks the moment the player
attacks, so the burst that ends its stall has one attack, in its last tick. The network does not know what a packet
holds: a lost uplink segment, a Wi-Fi stall or a late read end on a timer of their own, so the last tick of a legit
burst is a random tick of the player's own click stream. A frozen client handles the clicks made during the freeze in
the first tick it catches up, not the last (LWJGL fills the mouse buffer once per frame).

**Null hypothesis.** Only the player's clicking, no model of the line: `q(N)` is the share of fighting ticks (an own
attack within 60 ticks) that have an attack and none in the `N - 1` ticks before, counted per player over all play,
with a prior of 200 ticks at the bound `1 / N` and capped there (halved every ~20 min of fighting, so it follows the
player).

**Fails when** a stall of 100 ms or more ends in a burst (flying packets at most 20 ms apart) of 3+ ticks whose last
tick is a fighting tick and which brought at least 4 client packets before that tick, and its only attack is in its
last tick (a *hit*); the hit and `q(N)` go into a ring of the last 32 such stalls, and those or the last 16 hold 4+
hits (+ `margin`) with a binomial tail of at most 1e-5 at their average `q(N)` (since 2026-12-24; before a Poisson tail
over the last 16, which asks for about three hits more). Weight `1 + min(1, gap / 500 ms)`,
threshold 2.5. Pure order and counting, so it works at any floor, also above 80 ms.

- The 4 packets rule out TCP's own release: a lost segment is resent after three duplicate ACKs or when a later
  segment is SACKed (RACK), so an attack can release a stall only if few packets went out behind the lost one.
  `aStallTheAttackItselfReleasedIsNotJudged`: without them nothing is judged.
- Stalls that end in a burst with an attack earlier than the last tick, or none, are judged as misses; a cheat that
  sometimes flushes on its own timer only lowers its hit share.

| Traces / simulation | Judged stalls | Hits | FakeLagD |
|---|---|---|---|
| hitflick-cheat-03 | 54 | 49 | 40 / 39 |
| lagrange-cheat-03 / -02 | 72 / 38 | 5 / 5 | 0 (mostly 1-2 tick bursts; FakeLagB, BlinkD) |
| blink-cheat-08 | 12 | 2 | 0 (BlinkD, FakeLagA) |
| Legit corpus and archive (285 stalls; most: Clumsy lag 75 + drop 3 %: 4 of 168, lag 340 ms: 2 of 86) | 285 | 6 | 0 |
| Null calibration: 576 simulations, loss 3/5/8 %, pings 10-150 ms, random and fixed 3-10 CPS clickers | 45,118 | 1,798 | 0 (smallest tail 0.012) |
| `FlushChecksTest`: legit (clean, 3/8 % loss, Wi-Fi bursts, uplink holds 150-600 ms, freezes, 4/15 fps, fixed 3-10 CPS) | | | 0 |
| `FlushChecksTest`: FakeLag 300-600 ms released by the hit, 20/80/150 ms lines, 4 seeds | | | fails every run |

Known false-positive risks: none measured. In
theory a client that writes its attack only after a stall (no known 1.8.9 client). State: two rings of 32, 21 counts;
O(1) per tick, O(20) per attack, no allocation. New: alerts only, no ban or mitigation.

### LagRange: the target comes into reach during the stall (2026-12-22, #241)

A LagRange does not wait for a click. It holds the own packets, or puts the whole client to sleep, while a target walks
up, and lets go in the tick that shows the target in reach: on the opponent's screen the player stands still out of
reach and then hits. With a player's own clicks the attack comes a few ticks later, so the first sign misses it.

**Second sign** (`ReachStalls`). Loss, Wi-Fi and frame hitches come at any moment of a fight; a LagRange's stalls all
end as the target comes into reach, and a TickBase's all begin just after it did. The null hypothesis is the fight itself:
a stall whose burst brought `N` ticks holds that moment with the chance `q(N)`, the share of the fight's ticks with an
approach (out of reach, then in it) among it, the 4 before and the `N` after. It needs no model of the line and no floor.

- The target is the player attacked last, for 100 ticks after an attack and within 8 blocks. In reach is 2.9 blocks
  from the eye to the nearest point of its box as the client shows it at that tick (the branch model, so a held or late
  answer does not move it).
- Judged: stalls of 70 ms or more that end with 1-20 ticks at once (since 2026-12-24; before 100 ms, 2-20 ticks and
  only approaches during the stall), the last 64 of them, and the last 64 of 100 ms or more alone, so a long hold is not
  lost among a bad line's short stalls. Fails when so many of them held the moment that chance gives it at most 1 time
  in 10,000 (+ `margin`, in powers of ten); then both windows start over, so a flag (threshold 2.5) takes two failures
  from separate stalls.
- A stall within 5 ticks of the last judged one is left out: a line that hangs for a second right after one approach
  would count that approach again and again.
- **A slow computer hitches over its own hits** (particles, sounds), and the first hits follow an approach. So a stall
  after an approach is not judged when the approach can be its cause (since 2026-12-24, after a false flag in
  simulation). It is judged when the approach was in the very last tick and that one had no attack, or when it was no
  hitch: the client answered a transaction 55 ms or more after its last tick and 15 ms or more before the next, so its
  frames ran without the tick that was due; or the last tick before it came 20 ms or more ahead of the 20 a second of
  the 10 before it (TickBase Future runs its extra tick first), and a hitch only delays.
- `q(N)` follows the fight (halved every 3,000 ticks), starts from a prior of 200 ticks at 0.05 per tick, and is raised
  by a quarter for fights that run in and out more just while the line is bad. The tail is a binomial at the average
  chance, which is an upper bound when the chances differ.
- Only clients that send a packet every tick. One that skips idle ticks (1.9+) has gaps while the player stands still and
  waits for the target.

**Third sign.** Vanilla 1.8.9 handles the packets at the start of a frame, runs every tick that is due and reads the
mouse once per frame, so every click of a frame is in its *first* tick. An answer to a transaction written at `s` comes
from a frame that began after `s` + floor; counted from when the last flying packet before the answer arrived, that
proves how many ticks were due, and the flying packets after the answer are all that frame's. An attack behind the first
of them is no click: an aura or a triggerbot in a client that froze, or ticks from a queue that lets the answers pass.
Delays only shorten the proven time (as in TickBaseA/B). It needs 5 ms + the floor's own spread more than the ticks take,
200 answered transactions, and not 10 s after a silence of 500 ms+ (the vanilla timer can run slow then, client
reference M6). Only 1.8 clients: 1.7 answers inside its ticks, and 1.9+ is not verified.

| Traces / simulation | Stalls | Result |
|---|---|---|
| The corpus's and archive's legit and pending traces: does the moment come more often than by chance? | 2,171 (385 more not judged) | held it in 169, expected 428; the least likely trace 10^-0.2 (fails at 10^-4) |
| The same traces: do stalls begin within 4 ticks after an own hit? | 4,380 | 1,671, expected 1,655 |
| Hitches of 160 and 250 ms over own hits, at once or when the answer shows, 60 and 144 fps, 60-150 ms | 108 h of fights | 0 failures (before, hitches of 80 and 130 ms: 22 of 32 runs of 5 minutes flagged) |
| Random stalls laid over 66 recorded fights (76 h a setting), 0.5-40 % of the ticks, short and long bursts, also in clusters | 10 million | 0 failures, the least likely 10^-2.8 |
| TickBase of one tick, Future, 10-150 ms, at most once a second | 5 minutes with 3-4 of fighting | flagged in every run |
| LagRange of 72 ms (asleep) and 64-68 ms (holding), 20 and 80 ms | flag within 150 s of fighting | every run |
| Late attack, closest attack in those 75 (1,624 bursts, 350 attacks behind a burst's first tick) | | 62 ms short of the proof |
| Same, simulated legit clients (5,445 bursts, 166 attacks) | | 48 ms short |
| LagRange laid over 30 real fights (stalls of 100 ms+ only, 2026-12-22): 100 / 150 / 200 / 300 / 400 ms | flag after 12 / 13 / 14 / 15 / 20 | 26 / 25 / 26 / 23 / 19 of 30 fights, after 38 / 47 / 54 / 70 / 75 s of fighting |
| hitflick-cheat-03; all other real cheat traces | | 40 / 39 as before; unchanged |

Holds that do not wait for the target are FakeLagA's and the Blink checks'. Known false-positive risks: a client whose
frame rate drops just as an opponent it already fights comes back into reach, again and again (traces: 169 of 2,171
against 428 by chance). Cost:
about 30 ns and 0.1 B a tick more on the corpus's legit traces; O(1) per tick, O(64) per stall that held the moment.

## Constant FakeLag (research, 2026-11-16)

fakelag-cheat-03 and fakelag-cheat-01 delay every outgoing packet, keep-alives included, by a constant
amount from the first second of the trace. On the wire that is the same as a player with 200-300 ms ping: one-way delays
cannot be measured without a shared clock, and the round trip is all the server has. The one physical difference is
that the delay is only upstream and is added in the client, not on the network, so the operating system's TCP round
trip (`TCP_INFO`) stays low while the game's round trip is high. That cannot be used here: the server sits behind
BungeeCord (`bungeecord: true`), so the backend's TCP peer is the proxy, and Spigot 1.8.8's Netty 4.0.23 has no
`EpollTcpInfo`. It could only work as a plugin on the proxy. A constant delay switched on mid-fight (floor jumping from
~10 to ~210 ms in one step and back) would be visible, but no trace shows it.

## Ideas tried and rejected (2026-11-16)

Measured on all traces; none of them separates cheats from legit traces well enough to become a check.

- **Holds tied to the target's distance** (some modules only hold inside a range band). One
  Backtrack holds 7-30% of answers while the nearest player is 3-6 blocks away and ~0% under 3 blocks; Backtrack
  holds at every distance (22-43%). But legit Clumsy Drop 4% holds more the closer the fight (alfa 22% under 3 blocks,
  12% beyond 12), and BacktrackA already catches it in 12-25 s.
- **Holds of a quantized length** (backtrack-cheat-01 holds for +100 or +200 ms: 44% of its held answers sit
  100-110 ms above the floor). Legit bad wifi (delta002) has its own peak at 100-120 ms (17%), most likely Wi-Fi power
  save buffering on the access point's ~102 ms beacon. Not safe.
- **Inbound holds measured against keep-alives** (keep-alive answered at once, transaction after an inbound hold).
  The recorded Backtracks hold keep-alives together with everything else; only 1 of 206 keep-alives in the
  Backtrack trace was overtaken. FakeLagC already judges the cases where they are not.
- **Where answers sit between ticks** (a FakeLag that releases its queue on the client tick glues answers to flying
  packets). Clumsy (legit lag) batches packets the same way: 27-62% of answers glued in legit high-ping traces.

Public sources read: Grim issue #1080 (Backtrack: maintainers have no Backtrack check, a commenter suggests "transaction
stale while positions continue", which is BacktrackA/B), LiquidBounce issues #5168 and #8115 (their Backtrack broke
transaction order on target switches; Grim flags that with its order checks, BadPacketsA here), Backtrack
docs (holds all incoming packets inside a target range, optionally only while the target's hurt time is low; "Disable
on hit" for knockback), AntiFakeLag (Modrinth: burst and keep-alive timing variance, no source).

## Bad connections (2026-11-09)

The owner saw Blink flag legit players with bad internet live, although no recorded trace (all Clumsy on a good line)
shows it. Grim, the open-source reference, never flags a delayed or held stream as such: it kicks only after a
transaction stays unanswered for 60 s, flags answers out of order, and its NegativeTimer (experimental) needs the
movement clock to fall 1200 ms behind the clock the client proved with transaction answers. We kept our checks but
moved them to the same ground (ideas only, no Grim code):

- **BlinkA is log only** (`alerts: false`, `mitigate: false`, `ban-vl: 0`, old values migrated). With no proof, a 1 s+
  uplink stall with every tick and answer in the burst is exactly what TCP retransmission on a lossy uplink gives
  (Windows' retransmission timeout starts at 300 ms and doubles: two losses of the same segment stall ~1 s). Every cheat
  it caught is still caught by BlinkB or BlinkC.
- **BlinkB needs the proof 1 s or more into the silence** (was 150 ms + one round trip with the probes). A vanilla game
  that freezes catches up at most 10 ticks in its next frame, so after 1 s it can never bring the full burst; shorter
  silences can be a hitch on a bad PC or a burst of loss.
- **BlinkC needs the stalls back to back** (at most 3 s of play between them). Retransmission timeouts can repeat a
  length; they come with loss bursts, not right after each other the way a fixed-duration blink restarts.

Result on all 230 traces: legit 0 as before; blink-cheat-01 BlinkB 7 (was 8, its 0.79 s blink proven 169 ms in is
no longer judged), blink-cheat-02 9; blink-cheat-06 BlinkC 6; blink-cheat-05 BlinkC 4. Lost: blinks under
~1 s (they move the player less than a second's walk) and blink-cheat-06 now has BlinkC only.

**2026-11-16: BlinkB's 1 s minimum is back to 150 ms.** Looking again, the 1 s minimum protected against nothing
BlinkB's other rules do not already rule out, and it cost every blink under a second:

- A lost uplink segment cannot give a proof at any length: the keep-alive answer queues behind it with the ticks
  (TCP order), so it arrives in the burst, not during the silence (`lostPacketsAndOutagesAreNotBlinkB`).
- A frame hitch (bad PC) gives a proof, but the game handles every transaction queued during the freeze at the start
  of its next frame, before all of that frame's catch-up ticks. BlinkB needs at least 2 answers to transactions sent
  before the proof sitting *between* the burst's ticks, on time; a hitch has none (`hitchesAreNotBlinkB`,
  `aHitchFollowedByLostPacketsIsNotBlinkB`, with probes at 8, 60 and 150 ms ping).
- What flagged legit players on 2026-11-09 was most likely BlinkA (it had alerts and no proof at all); it stays log
  only.

All 151 traces: legit 0 (as before). blink-cheat-01 BlinkB 8 (the 0.79 s blink is judged again). Live, the probes
give a proof ~100-200 ms into every blink, so blinks that let keep-alives pass from ~0.3 s on are caught.

## BlinkB

BlinkA needs a stall of 1 s, because a lost TCP segment stalls the uplink for a few hundred milliseconds and the
burst after it looks exactly like a blink. BlinkB tells the two apart during the stall itself, from 150 ms on, by
TCP's order: the client's packets arrive in the order it wrote them, lost or not.

**Proof that the connection works.** While no flying packet has come for 100 ms, the plugin writes its own keep-alive
every 100 ms (`S00`, ids from -1 000 000 000 down; the answers are dropped before the server sees them, and stop after
10 s). The 1.8.9 client answers keep-alives on its network thread, not in a game frame. An answer to a keep-alive (or
transaction) the server sent at least 100 ms after the last flying packet arrived, received while still no flying
packet has come, proves that the client wrote no tick in that time: a tick written before the answer would have
arrived before it. So the stall is not the network. It is a frozen game, a dead player, a chunk the client has not
loaded, a slow timer, or a blink.

**Judged at the burst** (since 2026-12-28 by the order of the packets). A game answers everything it has received at the
start of a frame, before that frame's ticks. A freeze in the middle of a tick gives that tick, then all the answers, then the
ticks it owes. So when the ticks come back after 150 ms or more, BlinkB fails if one of these holds:

1. **Answers held with the ticks.** Once the burst has brought an answer, a tick comes while the client still owes one
   to a transaction sent before the proving answer (`BlinkStall.owed`). The client had that transaction in the silence
   (TCP order downstream), so its game would have answered it before any of the burst's ticks.
2. **Only the ticks held (LiquidBounce, Rise).** The answers pass, so nothing is owed. But a frame that answers 100 ms or
   more after the last tick has a tick due and runs it. If the client then also answers a transaction sent after that
   answer had arrived, in a later frame, with still no tick in between, the tick was held back (`RunningGame`). The burst
   must bring 80% of the ticks: a dead player or one in an unloaded chunk writes none. A 1.9+ client that skips idle ticks
   may have stood still and then frozen, so its burst must bring more ticks than were due since that frame. A 1.14+ or 1.7
   client also handles what comes while a frame works, so both answers may be of one frame: within 50 ms of each other,
   for what piled up in the freeze, or at any distance with a chunk, a new world or a window to work on
   or in the first ten seconds of its game (`PlayerContext.hadToLoad`). The real game failed BlinkB both ways on a machine with too much to do (`LiveGameTest`):
   1.21.11 three seconds after its join (2026-12-30), and 26.4.1 after half a second without a frame, when it answered 17
   transactions in 4 ms and the server, on the same machine, wrote the last of them in between (2026-12-31).
3. **More ticks than a game can catch up**, "Proof of an oversized movement release" below.

A second path (two transaction answers from different frames during the stall, for a Blink that lets transactions
through) was removed on 2026-10-29 after the owner saw BlinkB flag legit players walking around. It assumed that only the
game thread answers transactions. A client that answers them off the game thread (not vanilla; possibly Lunar or
Badlion) looks exactly like it while it hitches loading chunks. No cheat trace was caught by that path. It also failed
vanilla: a frame that answers with no tick due yet, a freeze, and the next frame's answers are two frames without a tick
between them. The second proof above asks for a frame with a tick due, and for a client whose answers to keep-alives have
overtaken its answers to transactions 3 times: one that answers both on its network thread keeps their order.

A blink is therefore flagged in the tick its held packets arrive. It cannot be flagged earlier: while the client holds
everything but keep-alives, the server sees the same as with a frozen game (keep-alives answered, nothing else), and a
legit player can freeze for seconds (dragging the window on Windows, a GC pause). Weight and buffer as BlinkA. A
blink that BlinkB fails is not also judged by BlinkA.

**Hit cancelling (no flag).** With `mitigation.cancel-impossible-hits` on, an attack is dropped on arrival when the client
provably held it back, in a silence or in the burst that ends it (`HeldOrder`). From 2026-12-28 the proof is the order of
the packets, as in BlinkB and BlinkH. A vanilla client starts a frame by answering every transaction it has, and its ticks
and attacks come after that. After a freeze it is the same, also after one in the middle of a tick: that tick, all the
answers, the other ticks. Held packets come as they were written: a tick, its answers, a tick, its answers. So an attack
behind an answer is held back if the client still owes one to a transaction it had by then:

- It had what was written before a packet it answered in the silence (keep-alives are answered on the network thread).
- It had what its machine acknowledged to the kernel (`SocketAcks`, 1.8.9 and newer), if the line is direct and in order.
  An acknowledgement may pass the client's own packets on a full uplink, so only what was sent a round trip before the
  answer counts, as long as the slowest one of the last 3 s. Not when a keep-alive was answered in the silence: then that
  is the proof.
- Or its game went on without a tick (`RunningGame`): it answered in one frame, and in a later one again. A frozen game
  cannot, but up to 1.12.1 `Minecraft.Timer` forgets a freeze of over 1 s: the frame after it answers what waited and
  runs no tick. From 2026-12-28 (#751) the ticks are due from that frame on (`LagLine.dueSince`): the first hit after
  such a freeze was refused.

The rule before did not know that a game can freeze in the middle of a tick, and took the end of that tick for held.
Measured on 52 hours of simulated fights of legit players with freezes, slow computers, loss, Wi-Fi and full uplinks
(637,242 attacks): 3 refused, against 45,895 with the rule before. On a real server with legit bots whose game freezes:
0 of 46 hits after a freeze, against 39. `HeldHitSimulationTest`.

**Blink setback (2026-11-17).** With `mitigation.blink-setback` on (default; menu: Indstillinger, "Teleport tilbage
ved Blink"), every BlinkB, D, E or F failure (`mitigate: true`) teleports the player back to where it stood
after the last tick before the held stall, so the blink moves it nowhere. The usual setback cannot do this: the
failure is judged when the burst ends, and by then the held ticks have moved the last safe position to the blink's
end. The network thread remembers the position before every stall of 150 ms or more (O(1) per tick, no allocation);
the main thread teleports on its next tick, not after a server teleport, respawn or world change since the stall
began, never for players with `cryon.bypass`. Every failure, not only confirmed ones: each already needs BlinkB's
proof or repeated stalls, and freezes, tab-outs and lag do not fail them (see BlinkD).

**Lagged hits (no flag).** With `mitigation.cancel-lagged-hits` on (the default from 2026-12-16; an existing `config.yml` is switched on
once), an attack is dropped when the
player's BacktrackA, BacktrackB, FakeLagA or FakeLagB is confirmed (buffer at or above its threshold: a hold failed in
roughly the last minute) and the client is holding packets right now: its oldest unanswered transaction is more than
50 ms older than the floor, or the attack came in the burst that ends a FakeLag stall (`LagChecks.laggedHit`, O(1)).
Several big anticheats mitigate lag cheats (cancel or weaken hits while a hold is running) instead of only flagging;
this is our own version. Legit players never confirm these checks, so a real lag spike alone never costs a hit.

Measured (2026-10-29, all 224 traces): 0 legit hits dropped (`CorpusTest` asserts it). Hits dropped in cheat traces:

| Trace | Attacks | Dropped |
|---|---:|---:|
| backtrack-cheat-01 | 684 | 137 |
| backtrack-cheat-04 | 223 | 60 |
| backtrack-cheat-03 | 393 | 11 |
| backtrack-cheat-05 | 691 | 5 |
| fakelag-cheat-04 | 438 | 95 |
| fakelag-cheat-02 | 309 | 140 |
| lagrange-cheat-03 | 1224 | 385 |
| lagrange-cheat-01 / -02 | 253 / 280 | 122 / 73 |
| hitflick-cheat-03 | 65 | 24 |

Short Backtrack holds (66-110 ms) are rarely running at the moment of a hit, so few of those hits are dropped.

**BlinkA's window.** BlinkA's on-time window is mirrored (`-(floor + 100 ms)` to `+100 ms` where the tick sits one
round trip after the transaction): it only fits round trips under ~100 ms. It is kept as published; BlinkB uses the
right window and covers high ping with the proof instead of the 1 s minimum.

| Trace | BlinkB | BlinkA | Notes |
|---|---|---|---|
| blink-cheat-01 (13 stalls of 0.22-7.5 s) | 7 / 6 | 2 / 1 | the 0.79 s blink proven 169 ms into it is not judged since 2026-11-09; the 0.22, 0.30 and 0.84 s stalls had no keep-alive inside |
| blink-cheat-02 (10 blinks of 1.1-9.4 s) | 9 / 8 | 1 / 0 | the 1.1 s one had no keep-alive inside |
| all other 119 traces: legit (high ping 200-340 ms, Clumsy lag, drop 3-4%, bad wifi), FakeLag, LagRange, Backtrack, Timer, velocity legit | 0 | 0 | no legit stall ever had a proving answer (largest lead 43 ms) |

Offline the traces only have the server's own keep-alives, every 2 s, so short blinks are often without proof. Live,
the probes give proof ~100-150 ms + one round trip into every stall. Also tried: a lead of 0 ms fails the "live" path on
3 legit traces (at high FPS a game runs many frames between ticks), a lead of 50 ms is still clean; 100 ms is kept for
a full tick of margin.

Known false-positive risks: none measured. In theory: a client whose game keeps running but skips ticks and then
replays all of them at once (no vanilla 1.8.9 behaviour); a proxy that does not keep the order of one connection.

### BlinkB and BlinkH: the order of the packets (2026-12-28)

Until then both asked for answers "on time" between the burst's ticks. A game that froze in the middle of a tick puts them
there too, and a blink of four ticks at 70 ms ping had too few. Simulator, failures (confirmed):

| | Before | After |
|---|---:|---:|
| 3,000 random honest players who also freeze in the middle of ticks, 10 minutes each: BlinkB | 289 (8 players) | 0 |
| BlinkF | 128 (11 players) | 2 (0) |
| BlinkH | 39 (0) | 1 (0) |
| Blink 200 ms at 70 ms ping, keep-alives pass (12 sessions of 2 minutes): BlinkB | 0 | 336 (312) |
| Blink 250 / 300 ms at 150 ms ping, keep-alives pass: BlinkB | 0 / 0 | 336 / 336 |
| Blink 200-600 ms that holds only the ticks, 20 and 70 ms ping: every lag rule | 0 | 273-336 |
| The same, 300-600 ms at 150 ms ping | 0 | 336 |
| Blink 250 ms at 70 ms / 300 ms at 150 ms ping, everything held: BlinkH | 13 (0) / 0 | 336 / 336 |

No honest recording fails any of them (573 recordings, 16,264 silences of 150 ms or more; in 2,572 of them the game went on
answering, and none ended in a burst). Tests: `BlinkOrderTest`.

### BlinkB: proof of an oversized movement release (outgoing audit)

When a transaction or keep-alive answer reaches the server during the silence, TCP order proves every flying packet
in the later burst was written after the answer. The response could not have been written before the server sent
its request. Even if a frame was stalled at that point, vanilla can have at most 10 catch-up ticks per frame.
A conservative bound allows two frames in progress, two rounding ticks, and 25 ticks/s over the entire interval
from the request's server send time until the last burst packet's server arrival. A full burst larger than that bound
is another BlinkB proof, excluding server pauses. This is separate from the existing interleaved-transaction proof;
the check still gives at most one BlinkB failure per release. The necessary evidence is outbound only.

Regression: varying long movement holds with replies passing, at 20/200/300 ms modelled round-trip floors, now
confirm BlinkB; ordinary frozen frames and a hitch followed by TCP loss remain clean in the small wire model.
No change to the threshold, decay, mitigation or punishment defaults.

## BlinkD

Added 2026-11-16. Blink holds *everything* (keep-alives too: none of the 56 holds in the cheat traces let one
through), so BlinkB never gets a proof, and its "Maximum duration" of 0.25-0.5 s is under BlinkC's 1 s minimum. What
gives it away is the same as for BlinkC: it restarts right after each flush and every hold lasts its set duration
(blink-cheat-07: 29 holds of 497-514 ms, ~0.3-1 s of play between them).

**Fails when** a stall of 200 ms up to 1 s, whose burst brought at least 90% of the ticks it lasted, lasted the same
within 8 ms as at least 5 other such stalls in the same back-to-back chain (at most 3 s of play between one stall and
the next, all within 30 s; from 500 ms no chain, within 60 s), while the floor is at most 80 ms. Each further matching stall fails again. Weight and
buffer as BlinkA (a 0.5 s blink adds 1.25, so the second failure confirms). Since 2026-12-28 a stall no longer than the floor
+ 240 ms needs 8 equal ones: one lost packet lasts that long, and a line that loses 4-5 % of them on a steady round trip
repeats it (600 honest sessions of 10 minutes that lose 4.5 %: 13 confirmed, now 0). Blinks of 250 ms are still caught, three
blinks later. `hitflick-cheat-03` (blinks of 200 ms) is now confirmed by FakeLagD alone. Own ring of 16 stalls, so short stalls never
bridge or crowd out BlinkC's chain; no allocation.

Why short stalls of one length are not the network: a lost uplink segment on a low-ping connection that keeps ticking
is resent after three later segments (fast retransmit) or after a timeout, so its stall follows the loss and the
round trip, not a timer. The legit low-ping traces show it: `fastbreak-legit-jump` (4 ms floor) has 11 back-to-back
stalls of 158-325 ms, at most 2 of them within 8 ms of another; bad wifi (delta002) and Clumsy Drop 4% (alfa, delta002)
none. Above an 80 ms floor this no longer holds: Clumsy lag 150 ms with drops gives retransmission timeouts of
375-470 ms that repeat to a few ms (`legit-player-lag75-drop3`: 17 matches in a chain), hence the floor limit, as for
the other lag checks.

**Spaced blinks (2026-12-08).** A stall of 500 ms or more needs no back-to-back chain: 5 earlier stalls of the same
length (8 ms) within 60 s are enough. The replay simulator found a blink of 0.6 s every 4 s (keep-alives let through,
standing still) that nothing caught: 3.4 s of play between holds breaks the 3 s chain, BlinkC starts at 1 s, BlinkF at
700 ms, and the held transactions give BlinkB no proof. At an 80 ms floor or less one lost uplink segment stalls for one
retransmission timeout (200 ms Linux, 300 ms Windows) plus the floor and a tick; the longest full-burst short stall in
any legit trace (corpus, simulator and all 174 project traces) is 345 ms. 500 ms+ needs the retransmission lost too,
whose doubled timeout does not repeat to 8 ms five times a minute. Measured: `sim-blink-600` 0 → 23, a 0.6 s blink
every 8 s (`sim-blink-600-every-8s`) 6, every legit trace unchanged (0).

| Trace | BlinkD | Other lag checks |
|---|---|---|
| blink-cheat-07 (29 holds) | 24 / 22 | 0 before |
| blink-cheat-09 (14 holds) | 6 / 4 | 0 before |
| blink-cheat-08 (13 holds, some cut short) | 4 / 2 | FakeLagA 9 / 8 |
| hitflick-cheat-03 | 5 / 3 | FakeLagA 16 / 15 |
| blink-cheat-06, -05, -01, -02 | 0 (over 1 s: BlinkC / BlinkB) | |
| every legit trace (corpus + project traces: high ping, Clumsy lag and drop, bad wifi) | 0 | |

Measured on 151 distinct traces. Legit worst case: 2 matches at 8 ms (3 at 10 ms); BlinkD needs 5. New: alerts and
setback, no ban (`ban-vl: 0`) until it has run live.

**Tabbed out or frozen (2026-11-17).** the owner saw older versions flag Blink on a player who had been out of Minecraft
for a while. A 1.8.9 game that freezes (window dragged on Windows, a heavy program in front, a GC pause) still answers
keep-alives on its network thread, answers the transactions it received at the start of its next frame, before that
frame's ticks, and catches up at most 10 ticks. `tabbingOutOrFreezingIsNotBlink` simulates freezes of 0.3-20 s, 8 times
in a row, at 8, 60 and 150 ms ping: BlinkA-D and FakeLagC 0. The older flag most likely came from BlinkB's transaction
path (removed 2026-10-29) or BlinkA with alerts (log only since 2026-11-09).

One case did flag: a client capped to a few frames per second while unfocused (Lunar/OptiFine "unfocused FPS", 2-4
FPS) stalls 250-500 ms per frame at a steady interval and brings all those ticks in each frame: BlinkD 89 failures in
20 s (`aLowFrameRateWhileUnfocusedIsNotBlink`). BlinkD now skips a stall when an answer the server sent 100 ms+ into it
arrived before the burst (BlinkB's proof): such a client answers the probes and transactions during the silence, while
a blink that holds everything, or a lost uplink segment, never lets one through. All traces unchanged (blinks of 0.25 /
0.5 s still 24 / 6 / 4).

**Above an 80 ms floor (2026-12-22).** Judged too, for stalls of the floor + 480 ms or more: longer than one lost packet
makes them on any legit trace (at most the floor + 407 ms), so what `legit-player-lag75-drop3` repeats does not count.
Always without the chain (5 earlier ones within 8 ms in 60 s), and the equal stalls must be more than random loss
gives among all recent full-burst stalls (BlinkF's table below, at least half of them): a packet lost twice repeats its
length as well when the round trip is steady, on simulated lines from 10 % loss on.

**A lost packet at 20-80 ms (2026-12-23, #455).** The live test confirmed a legit 1.12.2 player (80 ms, ±35 ms, 2 % loss):
seven stalls of 211-223 ms in a row. A sender without RACK sends a lost packet again once three later
ones have arrived, so each loss stalls the client up to a tick, three ticks and a round trip: under 200 ms next to the
server, the same 210-280 ms every time at a floor of 20-80 ms. There a stall must now last the floor + 200 ms
(`EqualStalls.ABOVE_FLOOR_MS`); up to a 20 ms floor nothing changes.

| 30 min per line, 20-90 ms, 3-40 ms jitter, 1-5 % loss | Lines with BlinkD | BlinkD before | Now |
|---|---|---|---|
| Older loss model (#455) | 21 of 42 | 571 | 0 |
| Only three later packets send a lost one again | 21 of 63 | 495 | 0 |
| The same, one packet per tick | 22 of 63 | 972 | 0 |
| Senders with RACK | 0 of 84 | 0 | 0 |

Every Blink in the corpus keeps its flags (HitFlick 5, the others 24 / 6 / 4).

**One stall, one failure (2026-12-28).** A stall that fails BlinkD is not judged by BlinkB, E, F and H as well: before, a
blink of 0.8 s every 2.8 s gave 73 failures for 41 stalls, and both counted in full. A rule that is switched off leaves
its stalls to the others.

Known false-positive risks: a low-ping uplink that loses 4-5 % of its packets at a steady round trip. Of 3,000 random
simulated honest players of 10 minutes 10 failed BlinkD, and 3 of them were confirmed.

## BlinkE

Added 2026-11-18. The owner: a player can blink the whole way from spawn to a cell or a safezone, and can be hit and
knocked back ("boosted") many times while blinking without the attackers following. BlinkB only sees a blink that lets
keep-alives through, BlinkC/D only repeated blinks of one length, and BlinkA (one long blink with the server's packets
handled on time) is log only. BlinkE is BlinkA's signal with a stricter shape, alerts and the blink setback:

- a stall of **2 s or more** without flying packets,
- a burst bringing **90 %** of the stall's ticks (a frozen game catches up 10 per frame, so it cannot),
- **8+ answers** to transactions sent during the stall, **90 %** of them one round trip after they were sent, between
  the ticks they belong to (BlinkB's window: lag in [-100 ms, floor + 100 ms]).

Judged after BlinkB, before BlinkA; a stall BlinkE fails is not also judged by BlinkA. Weight and buffer as BlinkA: one
blink adds up to 2 (unconfirmed, threshold 2.5), the second confirms. Every failure sets the player back to where the
stall began (`mitigation.blink-setback`), so the knockback taken during the blink goes too: the server never saw the
player move while it was held, and the setback skips nothing the server sent later (not after a server teleport).

**Why 2 s and not BlinkA's 1 s.** BlinkA was made log only (2026-11-09) because one lost uplink segment holds every
later tick (TCP order) while the downlink and the ACKs on the other later uplink segments flow, which is the same burst.
That only lasts while the same segment is lost again: fast retransmit (~one round trip), then Windows' 300 ms timeout
doubling (Linux/macOS from 200 ms). Three losses of one segment stall ~1.1 s; reaching 2 s takes four. A real uplink
outage (all packets) gives no ACKs to the server, whose own retransmission timer collapses its window within a few
hundred ms, so the transactions of the rest of the outage reach the client late and fail the 90 % rule
(`anUplinkOutageThatStopsTheDownlinkIsNotBlinkE`).

| Source | BlinkE | Notes |
|---|---|---|
| Simulator Blink 3000 ms (6 seeds) | 174 | confirmed 6/6 (was BlinkA/BlinkC only) |
| Simulator legit, all 17 scenarios x 6 seeds (bad wifi, loss 3-5 %, downlink holds 0.8-4.8 s, freezes 0.3-5 s, tab-out, 200 ms ping with jitter) | 0 | |
| `oneLongBlinkThatHoldsKeepAlivesTooFailsBlinkE` (8/60/150 ms, 2.1/4/9 s) | 1 each | BlinkB 0 (no proof) |
| `tabbingOutOrFreezingIsNotBlink`, `aLowFrameRateWhileUnfocusedIsNotBlink` | 0 | |
| All 162 traces (corpus + project traces) | 0 | the traced blinks over 2 s are all BlinkB already or hold the server's packets too (blink-cheat-05, BlinkC) |

Known false-positive risk: one uplink segment lost four times in a row while the rest of the connection works (at 5 %
random loss roughly once per couple of hours of play; real loss comes in bursts that delay the downlink too). The cost
is a setback to where the player stood 2 s earlier, which a player on such a line already sees as lag. New: alerts and
setback, no ban (`ban-vl: 0`) .

## BlinkF

Added 2026-11-18 from `blink-eat-alfa-03` (8 ms): Blink Both, In and Out with
changing durations. The checks of then caught 3 of its 19 stalls (BlinkE). The rest fell between the checks:

- **7 Both blinks of 1.5-3.9 s**: the server's packets wait too, so every answer comes after the burst (no BlinkA/B/E),
  and no two lengths match within 10 ms (no BlinkC).
- **12 Out blinks of 0.36-3.5 s**: answers on time, but no keep-alive passes (no BlinkB proof), under 2 s (no BlinkE)
  and of changing length (no BlinkD); BlinkA logs the ones of 1 s+.

What every one of them has: a full burst (90 % of the stall's ticks, which a frozen game cannot bring) after a stall
far longer than anything a legit player at a low floor shows. Across all 163 traces, full-burst stalls of 600 ms or
more at a floor of 80 ms or less: **0 in legit traces**. The legit ones (680-850 ms) are all at 160-315 ms floors
(Clumsy lag, 200 ms ping).

BlinkF fails a full-burst stall of **700 ms** or more at a floor of **80 ms** or less when another one began within
**30 s** before it, of any length and whether the server's packets were handled on time or not. A burst that a game frozen
in the middle of a tick brings (at most 10 ticks, one run of answers, at most 10 ticks) does not count (2026-12-28). On a
slow computer those 10 ticks take 50 ms or more, and the frames after them bring what was due since: such ticks belong to
the freeze too, as long as they are at most 2 more than the time since the 10 ticks began. Judged after BlinkB
and BlinkE and after BlinkD (one failure per stall). Weight, buffer, setback and no ban as BlinkE.

Why 700 ms: one lost uplink segment holds the ticks behind it until it gets through. Two losses of it (fast
retransmit, then Windows' 300 ms timeout) stall ~0.45 s; a third (600 ms timeout) ~1.05 s. 700 ms needs the third
loss, twice in 30 s. The simulator's "uplink holds 150-600 ms every second" gave BlinkF 21 failures at a 600 ms minimum
and 0 at 700 ms. A real outage both ways twice in 30 s is a connection that barely plays; the cost is a setback to
where the stall began.

| Source | BlinkF | Notes |
|---|---|---|
| `blink-eat-alfa-03` (Both + Out, changing lengths) | 13 / 12 | BlinkE 3; together 16 of 19 stalls (missed: the first one, and two Out blinks of 361 / 466 ms) |
| blink-cheat-06 | 12 / 11 | was BlinkA (log) + BlinkC 6 |
| blink-cheat-05 | 6 / 5 | was BlinkC 4 |
| blink-cheat-01 / -02 | 3 / 1 | the blinks BlinkB did not take |
| Simulator Blink 1500 ms | 162 | confirmed 6/6; Blink 600 ms is under the minimum |
| All legit traces and simulator scenarios | 0 | incl. freezes 0.3-20 s, tab-out, uplink holds up to 650 ms every second |

**Above an 80 ms floor, and blinks under 700 ms (2026-12-22, #241).** BlinkF abstained above an 80 ms floor, so a Blink
of changing length under BlinkE's 2 s passed there, one a cheat can also buy itself by holding a delay from login on. At
any floor a Blink of 0.5-0.7 s of changing length passed. Both follow from what a lost uplink packet costs at a floor F
(measured on the legit traces with loss, 160-340 ms floors):

| Lost | Stall | Legit traces |
|---|---|---|
| once | F + 150-250 ms (three later segments, then a round trip) or one timeout | at most F + 407 ms |
| twice | ~2 F + 500 ms (one retransmission timeout more) | 750-850 ms at F = 163 ms |
| three times | ~4 F + 1,100 ms (the timeout doubles) | none |

- **The minimum grows with the floor**: 700 ms + 3 ms per ms of floor above 80 (910 ms at 150, 1,360 at 300), which
  stays between two and three losses at every floor.
- **Steady blinks**: a full-burst stall of F + 480 ms or more with 90 % of at least 5 answers on time (the server's
  packets came through and were handled, so the line was not down) is a packet lost at least twice. The 4th in 60 s fails.
- **More than chance**: a line that loses packets mostly loses them once. Of the last 16 full-burst stalls the long ones
  must be at least half, and so many that random loss gives them at most once in 1,000 (each long with a chance of
  15 % for steady blinks, 2 % for the ones over the minimum above an 80 ms floor). A Blink leaves no short stalls.

| Source | Before | Now |
|---|---|---|
| `blink-cheat-07`, `sim-blink-600`, `sim-blink-600-every-8s` | BlinkF 0 / 0 / 0 (BlinkD 24 / 22 / 6) | BlinkF 26 / 25 / 11; 2 / 3 / 5 from 2026-12-28, the rest is BlinkD's |
| `sim-blink-random-150ms` (0.65-0.85 s, drawn) / `sim-blink-both-150ms` (0.95-1.25 s, line held both ways) | 0 / 0 | 25 / 27 |
| Every legit and pending trace among the 353 of the simulator (corpus, archive, synthetic) | 0 | 0 |
| Simulated legit lines, 90-400 ms, 0.2-10 % loss both ways, with and without uplink bursts, 784 hours | 0 | 0 |

The same step was tried for FakeLagA and FakeLagB and taken out again: on two legit Clumsy traces
(`legit-player-lag-340ms`, `legit-player-lag75-drop3`) that start after 40 s of calm FakeLagA failed 62 and 32 times (a
line that starts losing packets when the fight starts looks the same), and FakeLagB failed simulated lines at 120-250 ms
with 3-5 % loss.

**The first pair waits (2026-12-23, #461).** Two uplink stalls of 0.7-0.8 s within 30 s failed BlinkF once on a legit
1.12.2 client in the packet fuzzer (`worlds`, seed 9005404). TCP cannot tell them from a short Blink: a Wi-Fi outage of
half a second takes every retransmission in it, and the next one comes after 0.7-1.1 s. So the first failure of a series
counts in the buffer but is reported with the next one, a third stall within 30 s or another Blink failure. Reported at
once, as before: two stalls of 4 x the floor + 1,100 ms or more (more than three losses), a pair after another Blink
failure, steady blinks, and a failure that confirms. What is confirmed, and when, does not change.

- Fuzzer, 1.8.9, 4,682 seeds (156 hours): one such pair, nothing reported.
- Corpus, archive and simulator: every BlinkF count unchanged, 0 legit.
- A Blink failure sends a 1.8.9 player back to where the stall began, so a legit pair no longer does that either.

**Server pauses (2026-11-28).** A legit player failed BlinkF on a small slow server: "807ms
without ticks, then 17 ticks at once, 0.8s after another such stall (3 of 4 transactions on time)". A frozen game
cannot bring 17 ticks, but only 4 transactions were written in those 0.8 s: one server tick (that server writes ~4 a
tick at ~10 TPS, as its trace from the same session shows). The server itself stood still (GC, swap, CPU steal) and
then read the ticks that had waited in its socket all at once. An uplink loss would have let the server write ~32
transactions meanwhile, all answered in the burst.

The server's own transactions are timestamped on the network thread as they are encoded, one every tick. A gap of
150 ms+ between two of them, minus one tick, is a server pause (`LatencyTracker.serverPausedNanos`, also one still
running). BlinkA, E and F now judge the stall minus the pauses in it; BlinkC and D skip a stall with a pause of a tick
or more (GC pauses can repeat their length); BlinkB is unchanged (its proof is an answer read during the silence, which
a paused server cannot read). Only the server's own standstill is taken off: a 1.5 s blink over a 300 ms pause is
still 1.2 s. The detail says "server paused Xms of it" when a pause was taken off.

- `serverPausesAreNotBlinkF` (pauses of 0.7-1.3 s every 1.7 s at 8 / 35 ms): BlinkF 11 before, now 0 on BlinkA-F.
- `blinksDuringServerPausesStillFailBlinkF`: 4 of 5 (as without the pauses).
- Corpus unchanged.

Known gap: a cheat that blinks while the server's main thread lags (a lag machine) gets the lag taken off. The tick
loop lagging alone does not stop the network thread reading, so it only matters when both happen at once.

## BlinkG (Blink In)

Added 2026-11-18 from a recorded Blink In (8 ms floor, 95 s): 18
holds of 1.2-9.6 s in which every transaction and keep-alive waited while the ticks kept coming every 50 ms (longest
gap 112 ms). Nothing flagged until the attack: the client releases the held packets on an attack, and BacktrackA/B judged
that hold (a Blink In is a Backtrack: the client looks at an older world).

**Why no Blink check saw it.** On the wire it is exactly downlink lag: the server's packets come back late, the
client's ticks are fine. Legit traces have the same (`legit-alfa-standing-downlink-lag`, Charli's walking downlink
holds, the simulator's "downlink holds 0.8-4.8 s every 8 s"), so no length, rhythm or answer pattern tells them apart,
and keep-alives are held too (no TCP-order proof like BlinkB's).

**The proof is one layer down.** When the network holds the server's packets, they have not reached the client's
machine, which acknowledges nothing: the server's kernel keeps them in the socket's send queue. When a Blink holds them,
the client's kernel received and acknowledged them at once; only the game sits on them. The plugin reads from the kernel
which transactions the client's machine has acknowledged ("The socket samples" in `pingspoof.md`; Linux), at any ping
since 2026-12-26 (#241). Until then only an empty send queue counted, which a server that writes in every tick hardly ever
has once a round trip is longer than the pauses between its packets.

**The rule** (`UnreadPackets`). The 1.8.9 client handles every received packet at the start of each frame, before that
frame's ticks, and one frame runs at most ten ticks. BlinkG fails when the client has played for more than **500 ms**
(+ `margin`) since its machine was known to have the oldest unanswered transaction, by the ticks the server has read. Two
things do not count as play, whichever is longer:

- the time the newest tick may have waited on its way: bare acknowledgements overtake what an upload keeps in the
  client's router, so ticks from before the transaction arrive after its acknowledgement. A tick is at most as late as the
  one before it plus the time since less its own 50 ms, and no later than the last answer allows;
- the part over 250 ms of every pause between two ticks: a frozen game handles nothing, and an outage ends with all its
  ticks at once.

Time is one count, the ticks themselves are the other (2026-12-28). The client's packets keep their order, so when its ticks
come at once after a silence, those written before it had the transaction are at most the ones due by then: the time from the
last tick before that to the acknowledgement, plus how late that tick may have been. **More than 11 ticks** beyond them, still
without the answer, fail as well: a frame's ten, and the one a freeze broke off. A Blink in both directions ends like that; an
outage does not, since the machine acknowledges nothing in it, nor does a freeze, which ends with the answers. Each tick in
which the server wrote chunks, up to a second before, allows one tick more: a slow computer's network thread may still be
busy with them.

One failure per hold, of weight 1.5: two within 12 s confirm. By default it only alerts and logs. `mitigate: true` drops
the player's hits while a proven hold lasts (it aims at a world it stopped updating), and a confirmed violation cancels
hits like the combat checks. No setback: Blink In does not move the player.

**Who is judged.** Floors up to 400 ms where the player's own machine acknowledges (`SocketAcks.direct`, "A machine in
between" in `pingspoof.md`). While the kernel's round trip is not known, an empty send queue at a floor of 80 ms or less is
enough, as before.

**Direct connections.** A proxy (BungeeCord, Velocity, TCPShield) acknowledges for the client, so the server's own
queue says nothing about the client there. The platform does not read its own table when `settings.bungeecord` is
on in spigot.yml, or for a socket from a loopback address, whose address differs from the game address (IP
forwarding), or that shares its IP with another online player's socket. Not on Windows servers (no `/proc`).

**Not behind BungeeCord/Velocity:** the proxy owns the client's socket. TCPShield Sentry Tunnel keeps the player's own
socket (`docs/NETWORK.md`).

**Measured (2026-12-26).** Traces from before that day carry no socket samples, so BlinkG is 0 on them by construction.

| | Old rule | Now |
|---|---|---|
| Simulated: 82 kinds of honest line and PC (both directions stop, loss up to 25 %, uploads that keep up to 2 s in the uplink, freezes, 1-7 fps, ticks of 25-90 ms), 8-250 ms, 1.8.9 / 1.12.2 / 1.17 clients, 3 seeds of 2 min | 703 failures, 653 confirmed | 0 |
| The same with every packet acknowledged at once, past all that waits on the way up | 2,552 failures, 2,267 confirmed | 0 |
| Simulated: Blink In of 0.7-3 s, 10-60 fps, 8 ms | 1.00 failures per hold | 1.03 |
| The same at 30-250 ms | 1 of 810 sessions confirmed | 1.02 per hold, every session confirmed |
| Real TCP connections over a virtual network that delays, holds, loses and queues packets, read by the plugin's own classes: 68 honest lines at 8-200 ms, 55 s each | 9 failures, 5 confirmed (two runs) | 0 |
| The same with 340 Blink In holds of 0.7-3 s | 17 of 644 holds (two runs) | 337 of 340 |

On those real connections no transaction counted as received before it was (54,000 samples). The hardest simulated lines
are in `BlinkInSimulationTest`, single cases in `LagChecksTest`, and `LiveBlinkInTest` plays a Blink In and two honest bots
on a real server.

**The ticks of a Blink in both directions (2026-12-28).** Network simulator, one blink every 8 s of a fight, three
clients (1.8.9, 1.12.2, 1.17), 20 and 120 fps, 252 blinks per cell, failed by BlinkG (before: 0 everywhere):

| Length | 8 ms | 60 ms | 160 ms | 250 ms |
|---|---|---|---|---|
| 600 ms | 0 | 0 | 0 | 0 |
| 700 ms | 250 | 107 | 31 | 106 |
| 800 ms, 1.2 s, 2 s | 252 | 252 | 252 | 252 |

A real server and TCP connection (`LiveBlinkInTest`): 11 of 11 holds of 1.2 s, 0 failures on the honest bots. Honest players
drawn at random (3,000 of 10 minutes: line, computer, freezes, client version, server stalls): 0 failures. In 369 real
recordings, whose freezes end with up to 23 ticks at once, only what waited on the way down comes near 11 ticks.
Shorter blinks end within what one frame may run, and are left to the other checks.

Known false-positive risks: a machine that ends the TCP connection within 2 ms of the player (on the same computer or
router), when the way behind it stops; a client whose network thread is stuck for half a second while the game runs (not
seen).

## BacktrackH: ticks without packets the machine had (2026-12-26)

**Gap it closes.** BacktrackA-C judge how late an answer is. A line that loses packets or shares its queue with a stream
makes answers late too, so they must allow for it, and above an 80 ms floor they do not judge.

**The proof.** The kernel says when the client's machine had a transaction, and the client's own 50 ms clock says when each
of its ticks was due ("PingSpoofD" and "The socket samples" in `pingspoof.md`). The game reads everything it has received
before it runs a tick. A tick that was due well after its machine had the transaction, and came before the answer, ran
without it: the client held it. No line can do that, so there is no floor and no allowance for the line.

**Rule** (`UnreadTicks`). Such an answer counts at most once a second. In a fight it is held against how often the player
has them out of combat (`FightHolds`, as BacktrackA), because a program that takes the connection over on the player's side
has them all the time. Only time in which a hold would be seen counts. It alerts and logs only.

**Limits.** Linux and the player's own connection. `margin` (25 ms) is for a computer that needs 50-60 ms for a frame with
a tick: it runs one tick in some frames and two in others, and those alone in theirs, which show its clock, are all late by
up to a tick's work (without it, up to 29 failures in two sessions). A 1.7 client gathers small packets in its socket for a
round trip, which is allowed for. So is the way from a machine in between to the game (`pingspoof.md`).

**Measured.** In the network simulator 0 failures in 3,800 legit sessions of two minutes at 20, 70 and 150 ms ping
(loss, jitter, Wi-Fi, a stream or an upload that fills the line, 10-200 fps, ticks of up to 70 ms, 1.7 and 1.8), and in
4,300 more of slow computers (240 pairs of work per tick and per frame). Caught in every session at each ping: Backtrack
on hits of 100-200 ms, Smart Backtrack of 100-200 ms, pulsed and constant holds in fights. With 3 % loss: Smart
Backtrack of 100-200 ms and holds of 200 ms on hits (`KernelLagSimulationTest`).

## BlinkH: BlinkB for a client that holds every answer (2026-12-26)

**Gap it closes.** BlinkB needs an answer during the silence. Blink modules that hold keep-alives too give none, and
BlinkD-F then need equal lengths, 2 s or two stalls of over half a second. A blink of 250-600 ms failed nothing.

**The proof.** The client's machine still acknowledges what arrives, on the same line and in the same order as the ticks. If
it acknowledged a transaction written in the silence, the line was open, and the ticks that belong before it had not been
sent. A lost packet of the client's own also lets acknowledgements through, so the kernel must also say that no
packet waited behind a lost one from the start of the silence to its burst (`SocketAcks.inOrder`).

**Rule** (`BlinkStall.owedByMachine`). BlinkB's first proof, with the kernel in the place of the keep-alive: once the burst has
brought an answer, a tick comes while the client owes one to a transaction its machine had acknowledged, and:
- the acknowledgement came a round trip or more before the burst: on a full uplink it may pass the client's own packets. The
  round trip is the longest of the floor, the fastest answer in the half second before the silence, and the fastest since;
- a tick after a later answer owes one as well, to a transaction the machine had before the burst. A computer that stops
  altogether (a garbage collection, too much to do) acknowledges meanwhile, and the next frame may begin while the game's
  network thread has read only some of what came; the one after it owes nothing any more. Until 2027-01-02 one such tick was
  enough: four honest bots on one computer failed at the same moment, when it stood still for 247 ms;
- no answer came during the silence (then it is BlinkB's);
- the player's own machine acknowledges (`SocketAcks.direct`, "A machine in between" in `pingspoof.md`): behind another one a
  packet lost on the player's part of the line is a silence like this, and the kernel sees nothing wait. Until 2026-12-27
  the game's round trip could be 40 ms over the kernel's, and honest bots behind a proxy failed (on a live server all 31 in
  a minute, 130 times, now 0);
- not on 1.7: its socket keeps what comes after a lost packet, so the kernel sees nothing wait.

It is judged after BlinkD, B, E and F, one failure per silence. It alerts and logs only; `mitigate: true` sets the player back.

**Limits.** Linux and the player's own connection.

**Measured.** 0 failures in the same simulated legit sessions as BacktrackH, and on a line with bursts, 3 % loss, 60 ms
jitter, freezes and tab-out at once. Blinks of 200 ms are caught at 20 ms ping, 250 ms at 70 and 300 ms at 150
(`KernelLagSimulationTest`, `BlinkOrderTest`).

## Lag audit (2026-11-18)

### Network simulator
`core/src/testFixtures/.../sim/NetworkSimulation.java` replays a 2-minute session (three fights, calm walking in
between) through a millisecond model of the link: base delay, jitter, random loss, TCP head-of-line blocking with fast
retransmit (RTT + 40-160 ms) and RTO (200-300 ms, doubling), loss bursts in each direction, Wi-Fi power save (holds in
~102 ms beacon steps), freezes, tab-out at 4 fps and low FPS (a frame answers transactions first, then runs its
ticks). `LagNetworkSimulationTest.matrix()` runs every scenario with 6 seeds and asserts:

- **Legit, 0 confirmed violations in every lag check:** good line, bad wifi both ways, long downlink holds
  (Charli/alfa style), uplink holds, 3 % and 5 % loss, 200 ms ping with 80 ms jitter, jitter 0-150, tab-out at 4 fps
  while taking hits, 15 fps, freezes, Wi-Fi power save, bad wifi from the first second, everything combined.
- **Cheats, confirmed in every seed:** Backtrack 100/150/250/400, Backtrack on hit, FakeLag 200/300, Blink 1500,
  Backtrack 200 on bad wifi.
- Not asserted (known misses): FakeLag 100, a blink under 1 s that holds the keep-alives too (from 2026-12-19
  "all held"; one that lets them through is asserted caught), and bad wifi that only happens while fighting (it is
  the same signal as a cheat).

Run one scenario with `./gradlew :core:test --tests '*LagNetworkSimulationTest*' -Dsim.debug=<name> -Dsim.seed=<n>`.

### False positives the simulator found and fixed
- **Low FPS in combat (A/B/C):** a hold was measured against the largest gap between client ticks, but the still-open
  gap since the last tick was ignored. At 4-15 fps a hold during a slow frame looked like a hold with ticks flowing.
  `maxGapSince` now includes the open gap.
- **Early-fight noise (A, FakeLagA):** a hold is now combat or calm by when it *started* (same rule as the time
  counting), calm needs 10 s (was 5), and the combat count must beat the expected count by 3 standard deviations
  (since 2026-12-23 the Poisson chance itself) unless the holds are steady.
- **BacktrackB on symmetric bad wifi:** B now has a calm baseline. It needs 20 s of calm (no hit or knockback within
  10 s); since 2026-12-23 it fails by the chance that the line holds this much by itself (see BacktrackB).

### BacktrackD (retired 2026-12-20)
Retired: BacktrackG took over its job, and BacktrackI has it since 2026-12-27. The ID is never reused; an old
`checks.BacktrackD` section in config.yml is removed at startup with a log line (`CheckFileValues.REMOVED_CHECKS`).
What it did: Backtrack with a constant delay adds that delay to every transaction answer while it is on. BacktrackD kept the
fastest round trip of every second, split into fighting and calm seconds. A fight is *stepped* when the fastest round
trip of its last 5 complete seconds is 60 ms+ above the median of the calm seconds' minima (last 60 s, at least 10 s)
for 3 s in a row. The 2nd stepped fight within 5 minutes fails and is confirmed at once. A rise in fastest round trip
is not jitter (jitter raises the slow answers, not the fastest one), so bad wifi does not trip it unless the line is
worse in every second of two fights. Simulator: Backtrack 100-400 caught in every seed, also on bad wifi; 0 on every
legit scenario. Corpus: 0 on every legit trace; fakelag-cheat-03 with the warm-up.

### Advantage: did the held view give the hit?
(Since 2026-12-05 the fresh view uses BacktrackE's window, floor + 30 ms or the player's calm jitter, with 100 ms of
interpolation instead of 60 + 150 ms, and BacktrackE refuses such hits on floors up to 80 ms; see BacktrackE.)
Every attack now also gets a *fresh view*: where a client at its fastest round trip (+60 ms) would have seen the
target (`TrackedPlayer.freshView`, with interpolation samples). `AttackResult.heldAdvantage()` is true when the hit is
within reach on the view the client had but out of reach on the fresh view. Measured on the corpus, this is **not a
gate**: Backtrack cheat traces rarely win a measurable hit this way (backtrack-cheat-01: 12 of 684 hits, backtrack-cheat-03: 3/393,
backtrack-cheat-02: 0), while legit lag traces win more (lag-340: 43, drop3: 95). It is shown in alerts instead:

- BacktrackA-C alerts end with "N of the last 32 held hits only legal on the held view".
- A Reach/Hitbox alert on a hit made while the view was held 50 ms+ beyond the fastest round trip gets
  " + Backtrack: view held X ms, ray Y on the target's fresh position" (or "misses"). This is the "Backtrack + Reach"
  case: reach over the limit *and* a held view.

### Corpus warm-up
Calm time is now required before A, B and FakeLagA judge, and most corpus cheat traces start fighting within seconds.
`CorpusTest` therefore also replays every trace after a 40 s calm simulated prelude (`LagWarmup`), which is what a
real session looks like. Legit traces must give 0 in both runs; a cheat counts as caught in either. With the warm-up
every lag cheat caught before is caught again.

## Limitations

- **Constant delay is ping.** A cheat that adds the same delay from login on (fakelag-cheat-01, FakeLag
  Static) is indistinguishable from a player who really has that ping: the server cannot measure one-way delay.
  PingSpoofC (`pingspoof.md`) compares it with the kernel's TCP round trip on a direct connection. Reach
  still judges every hit against what the client had been sent, so the gain is limited to what real ping gives.
- **Slow connections are not judged by BacktrackA/B and FakeLagA/B.** Above an 80 ms floor (behind a proxy whose distance
  is known: 80 ms of the player's own part), real jitter (and Clumsy)
  produces holds of hundreds of milliseconds in every fight, so a hold cannot be told apart from it. BacktrackE-H,
  FakeLagD and BlinkB-F judge at any floor (BlinkD and BlinkF since 2026-12-22).
- **Low-ping packet loss.** One real bad-wifi trace (delta002) is covered by the baseline.
- backtrack-cheat-01 is first confirmed 164 s into its trace, but its first combat hold is at 157 s: the check
  needs ~7 s (3 holds) once the cheat holds while fighting. backtrack-cheat-04 (random delay, never steady) needs a
  calm baseline and is confirmed after 55 s.
- **Fighting from the join** (no 10 s of calm yet) is no longer judged by A, B or FakeLagA; C, D and the Blink checks
  still run. blink-cheat-04 and fakelag-cheat-02 are caught there only after the warm-up or by other
  checks (FakeLagC, BadPacketsB).
- BlinkD and FakeLagB can flag (unconfirmed) at 5-8 % loss.
- **Bad wifi only while fighting** is the same signal as a lag cheat and cannot be told apart.
- **Uplink credit (BacktrackE, 2026-12-21).** A tick in an uplink burst is dated by the client's tick clock, so a
  client that sends fewer ticks than time passed during a hold gets its hit dated up to the silence (at most twice
  floor + 200 ms, once in 30 s three times or, with a loss the kernel counted, 1 s) too early. A 1.8 client sends a flying packet every tick, and 1.9+ clients (which may skip ticks) are never dated;
  a cheat that drops ticks to earn the credit still has to hold its uplink, which FakeLagA-D and the Blink checks
  judge on their own.

## Selective Backtrack (target moves only, 2026-12-11)

Current open-source clients (OpenMyau/Raven "BackTrack") hold only the target's own `S14`/`S18`/`S19`
packets while it moves away, and let transactions, keep-alives and everything else through. Every timing check
(BacktrackA-E, FakeLag, Blink) sees an honest connection. What stops it is the branch model: a transaction written
after the target's move was answered, so the client must have applied that move, and a hit on the box it left fails
ReachA/HitboxA (and is refused by hit validation).

Simulator (`NetworkSimulation.Cheat.SELECTIVE_BACKTRACK`, target strafing 3 blocks each way, attacks up to the shown
3.0 edge): 250 ms holds HitboxA 75 / ReachA 38 at 20 ms, HitboxA 80 / ReachA 44 at 80 ms; 100 ms (OpenMyau default)
only HitboxB 8. Legit on the same pattern: 0. Below ~100 ms the held box stays within the interpolation and the 0.1
border of the box the server expects, so a single hit cannot prove it; backtrack-cheat-03 in the corpus never gained a hit
that needed the old position (its target walked straight at the player).

## BacktrackF: answers that wait for the target's next move (2026-12-15)

`core/.../check/lag/BacktrackWaitChecks.java` pairs answers with moves, `WaitSides.java` compares them. Smart Backtrack (LiquidBounce nextgen / FDPClient, read as research)
holds every incoming packet after the player's own hits while the target moves away, and lets them all through as soon
as a move arrives that shows the target closer. BacktrackA-C abstain above an 80 ms floor and BacktrackE's window
covers a 100-150 ms hold, so on an 80 ms+ line it was not seen.

**Signal.** The transactions held with the moves are answered late when the target's next move went away and early
when it came closer. The delay of an answer then depends on a packet the server wrote *after* the transaction. TCP
delivers in order and a later packet can neither speed up nor slow down an earlier one, so no connection, at any
ping, jitter or loss, produces that; only a client that decides when to process packets by their content.

**Rule.** Every transaction written while fighting (within 1 s of a hit on the target) is paired with the first move
(`S15-S18`) of the last attacked player written after it, classified as farther or closer than the move before
(horizontal distance to the player, within 6 blocks). The answer's delay over the floor (capped at 500 ms) is compared
between "next farther" and "next closer", separately for the direction of the move before (the target's motion
carries on, so this keeps the current direction, which the 2026-12-08 attempt was confounded by, out of the
comparison). Welch t per stratum, combined (Stouffer), over an exponentially weighted window of ~600 pairs. Fails
from the 400th pair at t ≥ 3.5 (+ `margin`; 4.0 before 2026-12-23) with a mean difference of at least 8 ms. The delay is
the part that the client's ticks prove, and all pairs of 1.5 s are one cause (2026-12-25, below). A failure empties the
window; while the buffer holds it, the next one needs t ≥ 2.75 from 300 new pairs. Buffer threshold 2.5, so the second failure confirms. O(1) per packet, a ring of 128 transactions, no allocation.

| Traces | Largest t / difference | BacktrackF |
|---|---|---|
| Simulator smart Backtrack 20 / 80 / 150 ms line (chance 50 %) | 6.4 / 6.2 (20, 80 ms), 30-36 ms | 5 / 5 / 3 |
| Simulator smart Backtrack, chance 100 % | 17.9, 67 ms | 5 |
| backtrack-cheat-04 / -01 | 7.1 / 6.0, 45 / 29 ms | 7 / 2 |
| lagrange-cheat-03 / -01 | 5.5 / 4.9, 31 / 53 ms | 2 / 2 |
| hitflick-cheat-03 | 6.0, 33 ms | 4 |
| Legit (corpus, archive, simulator incl. bad wifi, Clumsy 75-330 ms, loss) | t up to 6.5, difference at most 12.7 ms | 0 |

Legit play reaches high t with a small difference (`velocity-cheat-01` 6.5 at 10.7 ms, `legit-lag75-delta002-02`
5.7 at 12.7 ms): with thousands of pairs a few ms of systematic difference is significant. The size of the difference
is the rule that separates; an early version without the warm-up failed `legit-lag75-delta002-02` once at 289 pairs.

**Several opponents (2026-12-20, external review).** The move chain (last distance, direction, the transaction before
the last move) was one for the last attacked player and restarted whenever the player hit someone else, so hitting
two opponents in turn lost most pairs: red team Smart Backtrack on a 150 ms line 52 ms, against two opponents hit in
turn (`smart-backtrack-twin-150ms`) 138 ms. Now a chain is kept for each of the last 4 attacked players (every move
of theirs updates it, a pair is made only on the current target's move): 45-52 ms. Corpus 0 legit; on the real
cheat traces F keeps its confirmations (backtrack-cheat-01 2 → 3 failures, others ±1). Known risk: a downlink whose delay really follows the target's movement, e.g. a server that sends far
more for a player moving away; none of the traces shows it.

**High ping and TCP stalls (2026-12-21, #176).** A legit hitter at 300 ms with TCP stalls (`LiveLagTest`
`LagTwinHitter6`, 2 % of reads held 200-400 ms) failed at t 4.0 / 64 ms after 403 pairs. Two causes:

- *Direction from a frozen player.* "Farther" compared the target's distance to where the player was at each move.
  An uplink stall freezes the player's reported position while it chases its target, so the target read as moving
  away exactly while the player's answers were held with the stall. Both distances are now measured from where the
  player is now (the target's chain keeps its last position, not its distance), so the player's own movement cannot
  label a move. A Backtrack's hold follows the target's move, which is unchanged.
- *Answers of one stall are not independent.* A stall delivers its held answers together with one shared delay;
  counted as separate pairs they ran the t up by chance over a long fight. Answers less than
  5 ms apart (`BURST_MS`) now form one cluster, and the variance is cluster-robust (sum of each cluster's
  squared deviation from the stratum mean, per stratum). A Backtrack's answers that wait for different moves are
  separate clusters, so its t is kept.

Over the corpus, archive and two live lag runs (24 bots each, 60 s and 5 min): legit 0 failures (lag hitters at most
t 2.4, before 4.9). Cheat traces: backtrack-cheat-01 2 → 9 failures, -04 7 → 6, the simulator's smart
Backtrack 20/80/150 ms 5/5/3 unchanged. Lost: lagrange-cheat-03/-01 (2/2) and hitflick-cheat-03 (4). Those hold
the *uplink* (their expected checks, FakeLagA/B and BlinkD/KnockbackDisplace, still catch them); F caught them by the
frozen-position artefact that also flagged the legit hitter. O(1) per answer and move, no allocation.

**Slow frames (2026-12-22, #336).** The packet fuzzer failed 5 of 4,800 legit connections (4 vanilla, 1 of another
version) at 10-21 fps with a difference of 20-30 ms. An answer waits for its frame there, and what the player does in a
fight ties its frames to the target's steps for a while. The cause is the one of BacktrackA above, and so is the proof:
answers come before the ticks of their frame, so a client that ran a tick after the answer was due (written + floor) and
before it came sat on the packet. For each answer F now also keeps how long after it was due the client's last tick came,
and the mean of that must differ between the two sides by 6 ms (`MIN_SKIPPED_MS`). Over 3,000 fuzzer seeds, the corpus
and the archive with the limits lowered to 3 ms and t 3.5, the legit cases reach -3.5 to 3.7 ms, and every failure on a
cheat has 10.3 ms or more, so none is lost. With that proof the 20 ms are not needed any more: 12 ms.

**One cause counts once (2026-12-23, #469).** The live test's PvP bots failed on lines of 100-300 ms that lose packets,
about once a run and confirmed in every fifth, with a difference of 30-200 ms. Answers of one burst counted as one cause,
but the other side of a pair did not: a target whose own line loses a packet stands still and then makes one long move,
which is the next move of up to 17 transactions, and all of them took its direction. A few such moves decided the t. Now

- a cause is everything that shares its first pair's burst **or** its first pair's move (`closeCause`),
- each side needs 7 causes of about the same weight (`MIN_CAUSES`, Kish's effective sample size),
- the limit is t 3.5 instead of 4.0, as the t is no longer inflated.

| Traces | Before | Now |
|---|---|---|
| 4,500 simulated minutes at 60, 150 and 300 ms, both lines losing 0.5-5 % | 50 failures, 8 confirmed | 7, none confirmed |
| 278 legit sessions: the live test's bots (clean to 300 ms with 3 % loss), corpus, archive, simulator | 2, 1 confirmed | 2, none confirmed |
| Of these, real players | 0 | 0 |
| backtrack-cheat-01 / -04 | 9 / 6 | 9 / 3 |
| Simulator smart Backtrack 20 / always / 16 fps / 80 / 150 ms | 5 / 5 / 5 / 5 / 3 | 5 / 5 / 4 / 5 / 2 |
| Red team, smart Backtrack 80 / 150 / twin 150 ms line | 33.4 / 54.9 / 31.0 ms | 33.5 / 54.9 / 32.1 ms |

**Each failure its own pairs (2026-12-23).** The live test then confirmed a legit fight at 150 ms with 1 % loss: t 3.5
after 438 pairs and 3.7 after 665. The second failure was the first one again, from a window that still held it. A
failure now empties the window, and the one that confirms it needs t 2.5 from 300 pairs of its own.

| Traces | One sliding window | Now |
|---|---|---|
| 207 legit fights of the live test's bots, 689,000 pairs (9.5 hours of hitting) | 3 fail | 3 fail, none confirmed |
| backtrack-cheat-01 / -04 | 9 / 3 failures | 5 / 2, both confirmed |
| Simulator smart Backtrack 20 / always / 16 fps / 80 / 150 ms | 5 / 5 / 4 / 5 / 2 | 3 / 3 / 3 / 3 / 2, all confirmed |

A t of 2.5 from an empty window comes up in one of 12 legit fights (17 of 207), so alone it proves nothing: it only counts
right after a failure at 3.5, which one in 70 has.

Every cheat is still confirmed. Tried and dropped then: one pair per burst (fewer pairs, but three times the false failures on
the simulated lines), one pair per move (loses the smart Backtrack), blocks of 250-2,000 ms (no better).

**Only what the client's ticks prove, and a loss is one cause (2026-12-25, #604).** The live test confirmed two legit
fights at 150 ms with 1 % loss (#469). To measure how often chance does that, the answers of a recorded fight are paired
with moves 4-80 s away from them: both keep their own rhythm, and no link is left. Two things made chance too likely:

- *A stall on the way up counted as waiting.* The delay is now how long after the answer was due a tick still came in an
  earlier burst (packets more than 5 ms apart). A line that holds the client's packets holds its ticks too, and a slow
  frame sends its ticks with the answers; both give 0. The separate 6 ms of ticks are not needed any more.
- *One lost packet delays answers for about a second*, on the player's line and on the target's, over several bursts and
  moves. A cause is now everything within 1.5 s (`CAUSE_MS`).

| | Before | Now |
|---|---|---|
| Legit bot fights with 1 % loss, 29 million shifted pairs: fail | 21 | 7 |
| Of these, how often a second failure follows within 1,000 pairs | 2.6 % | 0.15 % |
| 900 simulated legit sessions of 5 minutes, 60-300 ms, 0.5-5 % loss: fail | 2 | 0 |
| Simulated smart Backtrack at 20-150 ms, 0-1 % loss, 120 sessions: confirmed | 44 | 48 |
| backtrack-cheat-01 / -04 (failures) | 5 / 2 | 2 / 0 |

The 56 s of backtrack-cheat-04 hold too few causes: its t is 2.9 at the end. That Backtrack holds at random instead of waiting for
the target's next move, which is the other Backtrack checks' job.

### BacktrackF's second rule: only what comes after the moves is held (2026-12-22, #336)

`core/.../check/lag/SplitHold.java`, owned by `BacktrackWaitChecks`, same buffer. The server writes a transaction at the start of its tick and one more
right after the tick's entity moves (`OutboundBridge.schedulePostTransaction`), 0-15 ms later. A client that lets the
first through at once and holds the second (with the moves before it, or only its answer) keeps its ping: the floor,
the calm jitter and BacktrackE's window follow the fast answers.

**Signal.** Both come through the same TCP stream milliseconds apart and are answered in the first frame that has them.
So the second answer comes with the first, or one frame later when a frame began between the two. Jitter, loss and Wi-Fi
delay the first as much: TCP delivers in order.

**Rule.** While fighting (2 s after an own attack), a pair is late when the second answer comes more than 28 ms
(+ `margin`) after the first, loses more to it than the two were written apart, and the first did not come with a
client tick (5 ms) unless another tick came well between them. Late counts +1, on time -2, on time with a tick -1,
never below 0; the rule fails at 15 and starts over, and two failures confirm. Pairs written more than 24 ms apart are not judged. O(1) per move, answer and
tick, no allocation.

**Why these conditions.** A client at 60, 40 or 20 fps runs in step with the server's 20 ticks: its frames can begin
between the two transactions in every tick for minutes. The packet fuzzer found this at exactly 20 fps with the first
version of the rule (25 ms, no tick condition: 1 of 300 seeds). Below 40 fps, a frame of `T` ms begins between packets
`g` ms apart in `g` of `T` ticks and costs `T - g`, so with `T - g > g` at most half of the pairs are late; at 20 fps in
step, the answers come with the client's ticks.

| Measured | Failures | Highest evidence (fails at 15) |
|---|---|---|
| Packet fuzzer, 5,000 seeds (1.8.x and every other version), 2.9 million pairs | 0 | 5 |
| Legit simulator lines, 10-144 fps, 20-300 ms, jitter up to 80 ms, loss up to 4 % | 0 | 7 |
| Legit corpus and archive | 0 | - |
| Only the answers held 25 / 40 ms+ after the moves (`ackhold-split`), 40 and 80 ms lines | caught in 4 / 5 of 5 seeds | |
| Moves and answers held 50-200 ms, transactions before them passed, 20 / 40 ms lines | caught in 5 of 5 seeds | |
| The same on an 80 ms line | caught in 5 of 5 seeds from 52-75 ms | |

**Ticks that are not sent (2026-12-26, #469).** A 1.9-1.21.1 client sends nothing in an idle tick, so a player who stands
still at 20 fps shows late pairs without a tick, just as a hold does (`filled` seed 6001948; at 20 fps in step with the
server up to 27 of 40 simulated sessions of 5 minutes were confirmed). Its frames answer in one go what came since the
last one: the second answer comes with the first one of the next tick, 35-125 ms after its own first. For a client that
skips idle ticks such a pair counts only while the ticks it does send (a position every 20th at least, and its attacks)
show shorter frames: three in a row that did not come with an answer, or one more than 28 ms after the last answer.
Each speaks for five pairs. Otherwise the pair takes one back when the wait is one frame of a tick's length, as a pair with
its tick does, and nothing when it is longer. A tick next to the first answer explains a wait of one tick, no longer one: the
next tick may not have been sent.

| Simulated sessions with a failure | Before | Now |
|---|---|---|
| legit, 1.12.2, 20 fps in step, 5 min, a tenth, half or all of the time standing still, uplink jitter 5-25 ms (960) | 308, 212 confirmed | 5, none confirmed |
| Moves and answers held 50-200 ms, transactions before them passed; 1.12.2 moving, clicking or at a sword's pace while standing still (2,592 sessions of 3 min: confirmed) | 2,499 | 2,500 |

**The server's own socket (2026-12-29, #801).** TCP delivers both transactions in order, but the server's kernel may send
the second one a round trip later. After lost packets it lets only so many segments be on their way at a time (the
congestion window), and the rest of a tick waits until the first of it is acknowledged. With CUBIC, what most servers use,
the window stays that small for seconds, once for 84 s. A daily live test confirmed an honest Wi-Fi bot that way.

`WireBytes` counts the segments it writes, and the socket samples ([pingspoof.md](pingspoof.md)) tell the window and the
round trip. So it knows when each segment leaves: at once, or when the one a window before it is acknowledged. An own
transaction that waits 5 ms longer than the one before it is reported (`serverTransactionWaits`), and its pair does not
count. Nine tenths of the window count, as it may have shrunk since the sample.

Honest bots on a real server, real TCP with CUBIC. Wi-Fi: 20 ms each way, 0.5 % loss, silent for 60-300 ms every 4 s.

| Highest evidence of a bot (fails at 15) | Before | Now | If nobody tells |
|---|---|---|---|
| 70 bots on Wi-Fi, seed 5 | 15 (a failure) | 7 | 8 |
| 70 bots on Wi-Fi, seed 4 | 11 | 6 | 4 |
| 48 bots on the seven lines below | 11 | 7 | 5 |

| Line | Pairs left out | Late among them | Late among the rest |
|---|---|---|---|
| Wi-Fi | 25 % | 33 % | 10 % |
| Near (24 ms, no loss) | 0 % | - | 1 % |
| Far (250 ms, 0.5 % loss) | 14 % | 23 % | 20 % |
| Jitter (80 ms, 2 % loss) | 30 % | 29 % | 15 % |
| Lossy (70 ms, 4.5 % loss) | 29 % | 28 % | 11 % |
| Upload | 26 % | 35 % | 11 % |
| Mobile | 7 % | 19 % | 15 % |

Leaving out every pair written while the window was nearly full would do for Wi-Fi too, but on the far and lossy lines
that is 92-100 % of them.

The player's own window makes no difference: the few packets of a client's tick fit in it.

Behind a proxy or an accelerator the other machine's kernel does the same, and nobody tells. So for two minutes after an
answer to the first transaction was 200 ms late (TCP's shortest timeout, after which the window is one segment), a pair
that is late by one round trip of the player's own line (10 ms less to 20 ms more) counts a third: a hold as long as the
ping still fails, in three times the time. On a line without such a silence it fails as fast as before.

Known false positives: none known; a client whose frames are in step with the server's ticks and whose own ticks fall
between two answers more than 28 ms apart would be one. Registered for every client version. Alerts and log only (no ban, no mitigation).

## BacktrackI and FakeLagE: a little later, fight after fight (2026-12-27)

`core/.../check/lag/lift/`; how it works and why: [lag-evidence.md](../design/lag-evidence.md). They take the place of
BacktrackG (a step of the fastest answers in 3 fights), and see three things it could not: holds that are only there
around own hits, fights without calm play between them, and holds of the player's own packets.

| Class | Job |
|---|---|
| `FightLiftChecks` | reads the packets, says when a fight starts and ends |
| `FightVerdict` | all that the fights have shown so far: judges it, and starts it over once a check has failed |
| `FightLift`, `BandEvidence` | one fight against the calm play before and after it, for the fast packets and for the middle half |
| `HitPhases`, `PhaseEvidence` | 20 s at a time: right after own hits, right before them, among them and in the breaks |
| `LiftEvidence` | adds the fights up: the mean, its error, how sure it is, and from which fight on |
| `FightOdds` | judges each fight by itself, for a hold that is on in some of them |
| `SessionOdds`, `Suspicion` | what the whole session showed, and the player's sessions before it (BacktrackJ) |
| `Moods` | what the line does by itself, from the calm play |
| `OwnClock` | how late the client's ticks are by its own clock |
| `Batches` | whether late ticks are a FakeLag's or only slow frames |
| `Samples` | the middle of some values, and its error |

Both only alert and log. Each has its own `margin`, added to the ms an honest player may have. BacktrackJ goes on from the
player's earlier sessions, for a hold too small or on too seldom for one of them. It only logs.

| Simulator, 1.8.9, 20 minutes, lines of 40 and 120 ms (clean, 15 ms jitter, 1 % loss, Wi-Fi bursts, 45 fps in fights) | Caught | Median time |
|---|---|---|
| Backtrack 10 / 20 / 50 ms in fights | 50 / 50 / 50 of 50 | 3 min |
| Backtrack that waits for the target to move away (smart), 20 / 50 ms | 50 / 50 of 50 | 3 min |
| Backtrack from each hit on, 50 / 100 ms | 50 / 50 of 50 | 2-3 min |
| Constant FakeLag in fights, 20 / 50 ms | 50 / 50 of 50 | 3 min |
| Random FakeLag that lets go for each hit, 25-50 / 50-100 ms | 50 / 50 of 50 | 6 min |
| Backtrack 50 ms in every second fight, 25 minutes, also with streams and 3 % loss | 21 of 21 | 12 min |

The smaller a hold is, the more fights it takes.

A cheat turned on in the middle of a session takes as long as one that is on from the start: a Backtrack of 10 ms after 40
honest minutes, 12 of 12 (median 5 min; before 2026-12-27 honest play first hid it).

| Simulator, legit | Players that failed |
|---|---|
| 60 kinds of line and computer (jitter to 30 ms, loss to 3 %, Wi-Fi, a ping that wanders, streams and uploads of 80-400 ms, 20-60 fps in fights, ticks of 5-40 ms), lines of 40 and 120 ms, two hours each | 0 of 480 |
| The same lines, 20 minutes each | 1 of 1200 |
| FFA without calm play, one hour each | 1 of 120 |
| Fights of 1-8 s on 20 kinds of stream and upload, one hour each | 5 of 480 |
| 1.12.2, 144 fps and 60 in fights, on a line 3.9 ms slower in fights, one hour each | 0 of 32 (7 before unknown ticks stopped counting as ticks on time) |

Whose packets are held (2026-12-28): FakeLags of 15-165 ms, held in fights or let go for hits, 60 sessions of 10 minutes
each at 10-140 ms. Flags that called them BacktrackI, before and now:

| Frames in fights | 1.8.9 | 1.12.2 | 1.20.1 |
|---|---|---|---|
| 60-240 fps | 18 of 89, 0 of 81 | 63 of 63, 3 of 80 | 63 of 63, 3 of 80 |
| 30 fps | 51 of 70, 2 of 64 | 61 of 61, 3 of 64 | 61 of 61, 3 of 64 |
| 15 fps | 67 of 68, 12 of 61 | 63 of 63, 14 of 62 | 63 of 63, 14 of 63 |

No Backtrack was called FakeLagE (0 of 971 flags). The lag checks together now catch a FakeLag of 50 to 200 ms that lets
go for each hit in 52-66 of 100 sessions of 10 minutes on 1.12.2 (0-38 before), and in 56-73 on 1.8.9 (58-77 before the
keep-alives counted evenly). A Backtrack of 10 ms on 1.12.2 on a line whose ping wanders: 87 of 100 (65 before).

| Simulator, legit, 12 minutes of fights with everything drawn at random (2026-12-28) | Failed before | Now |
|---|---|---|
| 1.12.2 and 1.20.1, any line and computer | 2 of 6000 | 0 of 6000 |
| 1.8.9, 6-19 fps in fights on a line that uploads | 4 of 2500 | 0 of 2500 |
| 1.12.2 and 1.20.1, the same | 3 of 2500 | 0 of 2500 |

Known false positives: a line with a big upload of its own that is slower for as long as a fight each time may by chance
be slow in the fights and only there. So may a shared screen that fills the upload more when the picture moves, which it
does in fights.

## Outgoing coverage audit (#81)

Positive examples from a 120-second `NetworkSimulation` sweep, six deterministic seeds per combination, base RTT
as listed (each link half of the stated RTT, default jitter). Confirmed in all six seeds at each listed combination, except the separately noted FakeLagC wire regression.
These are measured examples, not guarantees of detection on a real network or all possible settings. BlinkG is
incoming and intentionally outside this audit.

| Check | Hold pattern with confirmed evidence | Example hold length | Model RTT (ms) |
|---|---|---|---|
| FakeLagA | periodic in combat | 200, 300, 600 ms | 20 |
| FakeLagB | periodic outgoing | 3000 ms | 20 |
| FakeLagC | keep-alive answers pass; wire-order regression (3 tested floors) | 1600 ms | 16, 120, 300 |
| FakeLagD | random combat holds, released on own hit | 300–600 ms | 20, 80, 150, 300 |
| FakeLagD | LagRange: held or asleep until the target is in reach (2026-12-22, `sim-bypass-lagrange-*`) | 72–300 ms | 20, 80, 150 |
| FakeLagD | TickBase of one tick at the approach, Future (2026-12-24) | 50 ms | 10-150 |
| BlinkA | periodic all outgoing; internal confirmations (log only) | 1500 ms | 80 |
| BlinkB | periodic with keep-alive passing | 600, 1500, 3000 ms | 20, 80, 150, 300 |
| BlinkC | repeating all outgoing / keep-alive passing | 1500, 3000 ms | 20, 80, 150, 300 |
| BlinkD | periodic all outgoing | 600 ms | 20 |
| BlinkE | periodic all outgoing | 3000 ms | 20, 80, 150, 300 |
| BlinkF | periodic all outgoing | 1500 ms | 20 (150 since 2026-12-22, `sim-blink-both-150ms`) |

The `LagNetworkSimulationTest.matrix` includes jitter up to 150 ms, loss, Wi-Fi bursts, frame stalls and high RTT.
All asserted network profiles remained free of new confirmed flags in the run; raw failures on unchanged checks
and the deliberately indistinguishable connection profiles are not zero by design. Actual client traces and the
server network path remain important controls. No incoming Backtrack or Timer changes in this audit.

## Tabbed out between fights (2026-12-26)

Many clients cap a window in the background at 5 to 30 fps. A player who leaves the window whenever nothing happens is
slow exactly in the calm time that the lag checks compare the fights with, and on a poor line that looked like lag in the
fights only. Three rules now know it:

- **BacktrackA and B, at 5 to 10 fps:** every answer waits for a frame longer than the holds they count, so calm time
  went by without holds that the line did have. Time in frames of two ticks or more (`LagLine.slowFrames`) counts neither
  as fighting nor as calm.
- **BacktrackA's equal holds, at 20 to 30 fps:** a calm hold is only seen to the nearest frame, so it did not look like
  the equal ones of the fight. One from slower frames may now be a tick longer or shorter, and one from frames that all
  ran a tick counts whatever its length.
- **BlinkD, at 5 fps:** equal gaps of 200 ms with four ticks at once. Such a frame writes all its answers before its
  ticks; a client that holds everything lets go in order. Without an answer among the ticks it is no hold.

Simulated: ten kinds of line, 20 and 60 ms, 1.8.9 and 1.12.2, tabbed out in all calm time, half of it, or 4 s before or
after each fight, 1,680 sessions of 12 min. Sessions with a confirmed flag, before and after: BacktrackA 134 and 9 (all
on one line, an upload that fills it in even waves), BacktrackB 18 and 2, BlinkD 27 and 0. Holds of 60
to 120 ms, constant, on hits, smart or outgoing: BacktrackA caught 361 of 1,008 sessions before and 369 now. Corpus and
simulator are unchanged. `TabbedOutTest`.

## Modern servers (2026-12-29)

On a modern server (`docs/design/multi-server-version.md`) every rule here, TickBase, PingSpoof and BacktrackE judge a 1.20+
client by the same version branches (`CheckSet.modernFights`), and only flag. The facts are the same: one ping a tick,
answered on the main thread at the start of a frame, and keep-alives answered on the network thread (`handlePing`,
`handleKeepAlive`; 1.20.6 to 26.4.1). The probes of BlinkB and FakeLagC and the kernel's TCP data work there too; the
answers to the probes are dropped before the server sees them. A 1.21.2+ client ends every tick with a packet, so
it is followed as exactly as 1.8.9.

- `ViaLagSimulationTest`: 1.20.6, 1.21.1, 1.21.11 and 26.4 clients on such servers with every line and every module of
  the 1.8.9 matrix: no confirmed flag on a legit player (but on the two lines that hold packets
  only while it fights, as on 1.8.9), and each module caught as often.
- `PacketFuzzTest.modernServer`, also under `/tick rate`, `freeze`, `step` and `sprint`: nothing on the legit clients.
- Paper 1.20.6, 1.21.11 and 26.4.1, the last with 1.21.11 clients through ViaVersion (`LiveModernLineTest`,
  `docs/LIVE-TEST.md`): each module caught, nothing on the legit players.

## 1.9+ clients (2026-12-22)

Every check here but BacktrackE (judged with the hits, `docs/checks/reach-hitbox.md`) judges 1.9+ clients as a
version branch. A 1.9-1.21.1 client sends no flying packet in an idle tick and ViaVersion may fill them
with its own idle packet: that packet is no tick for any of these checks or the silence probes, a FakeLagA stall
needs a burst of at least two ticks, BacktrackA counts fight and calm time only over spans without a gap above
110 ms, and for BacktrackA-C and G an answer shows as well as a tick that the client runs. Rules, facts and the simulated
matrix (0 legit confirmations on 1.12.2-1.21.4, every cheat of the 1.8.9 matrix caught as often): `docs/CLIENT-1.9.md`,
"Lag families".
