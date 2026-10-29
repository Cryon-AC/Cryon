# PingSpoofA, PingSpoofB

Code: `core/.../check/pingspoof/PingSpoofChecks` (`PlayerContext.KeepAliveListener`). Native 1.8.x clients only. New
checks: alerts and `violations.log` only, nothing is punished.

| Check | Fails | Targets |
|---|---|---|
| PingSpoofA | a keep-alive answered after a transaction the server wrote after that keep-alive | Ping spoof (keep-alive answers held back, so the server and tab list show a higher ping), and any cheat that holds keep-alives apart from the rest of the stream |
| PingSpoofB | a keep-alive answer whose id the server never sent, or already got an answer for | Made-up or repeated keep-alive answers (ping spoof that answers ahead, broken packet-cancel modules) |

## Model

Keep-alives and the anti-cheat's transactions (one per server tick) travel in the same TCP stream, so the client reads
them in the order they were written. The 1.8.9 client answers a keep-alive on its network thread the moment it reads
it (`NetHandlerPlayClient.handleKeepAlive` sends `C00` directly), while a transaction is queued to the game thread and
answered in a later frame. A client that handles both in its game thread still handles them in the order they came.
So no transaction written after a keep-alive can be answered before it. `LatencyTracker` records, for every pending
keep-alive, the last transaction written before it; when the keep-alive is answered, any later transaction already
answered is a failure. There is no timing in the rule, so jitter, packet loss and high ping cannot fail it: they delay
both answers alike and TCP keeps the order.

A ping-spoof module that holds keep-alive answers for more than about one server tick (the gap to the next
transaction) fails on every keep-alive. A module that holds the whole stream (FakeLag, Blink) keeps the order and does
not fail here; that is the lag checks' job.

PingSpoofB only judges once one keep-alive was matched (earlier ones may have been written before tracking began, e.g.
a trace started mid-session) and while no pending keep-alive was ever dropped (64 unanswered).

Several big anticheats list ping-spoof checks built on keep-alives versus transactions; this is our own implementation
of the order rule, no code copied.

## Buffer and cost

A PingSpoofA failure adds `1 + min(1, ahead / 20)` (`ahead` = later transactions answered first), a PingSpoofB failure
adds 2, an answer in order removes `decay`. Defaults: threshold 2.5, decay 0.05, margin unused. So the second failure is
confirmed.

Cost: one array slot per pending keep-alive (64 longs more per player) and O(1) work per keep-alive answer (one every
few seconds); nothing is allocated unless a failure is reported.

## Measured (2026-10-29)

All 224 traces in `/mnt/project-files/traces` and the corpus (legit, Clumsy lag 75-340 ms and drop, the 25-minute
200 ms trace, Backtrack, FakeLag, LagRange, Blink, Knockback Delay, timer cheats): **9,659 keep-alive answers, 0
failures** in PingSpoofA and PingSpoofB. `CorpusTest` asserts 0 failures on every corpus trace.

Synthetic (`PingSpoofChecksTest`): a keep-alive held 200 ms behind two later transactions fails every time and is
confirmed from the second; made-up and repeated ids fail PingSpoofB.

## Known false positives and gaps

- None measured. In theory: a modified client that answers keep-alives later than transactions on purpose, or a proxy
  that reorders one connection (no known one does).
- No ping-spoof cheat trace yet. Wanted: Vape/Drip/Slinky "Ping Spoof" (or similar) at a few delays.
- A spoof that holds keep-alives for less than one server tick is not seen (and changes the shown ping by < 50 ms).
