# BadPacketsA

Code: `core/.../check/badpackets/BadPacketsChecks` (`PlayerContext.TransactionListener`), from the anomalies
`LatencyTracker` already counted. Native 1.8.x clients only. New check: alerts and `violations.log` only, nothing is
punished.

| Check | Fails | Targets |
|---|---|---|
| BadPacketsA | an answer to an own transaction that skips older pending ones, or answers one that is not pending (never sent, or answered before) | Cheats that drop or cancel transaction answers (disablers, "transaction" Velocity/Backtrack modes that only cancel the confirmations, broken packet-cancel modules) |

## Model

The 1.8.9 client answers every `S32` for window 0 that is not accepted (`NetHandlerPlayClient.handleConfirmTransaction`),
in a game frame, in the order it read them; the anti-cheat writes one every server tick. So the answers come back one
by one, oldest first. Every check that reads transactions (Reach's entity model, Velocity, KnockbackDelay, the lag
checks, Timer's clock) relies on that. A cheat that drops some answers (so the server thinks it has not seen a
velocity or an entity move yet) or makes one up breaks the order; a cheat that holds the whole stream does not (that
is the lag checks' job).

No timing: lag, jitter and loss delay answers, TCP keeps their order. Not judged after more than 1024 transactions
went unanswered (the oldest are dropped and their late answers would look unknown), nor before the first matched
answer (a trace started mid-session receives answers to transactions written before it began).

Several big anticheats have a transaction-order check; this is our own
implementation on top of `LatencyTracker`, no code copied.

## Buffer and cost

A failure adds 2, each answer in order removes `decay` (0.05, so 20 answers or one second). Threshold 2.5: the second
failure within a few seconds is confirmed. `margin` is unused. Cost: O(1) per answer, no memory beyond the existing
pending ring, nothing allocated unless a failure is reported.

## Measured (2026-10-29)

All 224 traces in `/mnt/project-files/traces` and the corpus (legit, Clumsy lag 75-340 ms and drop, the 25-minute
200 ms trace, Backtrack, FakeLag, LagRange, Blink, Knockback Delay, Velocity, timer cheats): **578,465 transaction
answers, 0 failures**. `CorpusTest` asserts 0 failures on every corpus trace.

Synthetic (`BadPacketsChecksTest`): skipped answers, a repeated answer and a made-up id fail; the second failure is
confirmed.

## Known false positives and gaps

- None measured. In theory: a proxy that reorders one connection, or a client mod that answers transactions off the
  game thread out of order (none known).
- No cheat trace that drops transaction answers yet; Vape/Drip/Slinky Velocity or Disabler modes in a "transaction"
  mode are wanted.
