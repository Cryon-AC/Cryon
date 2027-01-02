# TickBaseA, TickBaseB

`core/.../check/tickbase/TickBaseChecks.java`. 1.8.x, 1.7 through ViaRewind, 1.9+ as flags. Alerts, no ban
(`ban-vl: 0`), no mitigation.

| Check | Cheat it targets | Fails when |
|---|---|---|
| TickBaseA | TickBase / "tick shift": the client skips ticks while it keeps rendering, then makes them up faster than 20 per second to close in and hit first | a frame provably skipped a due tick (below), at least one skipped tick was made up (at once or within 400 ms), and the client attacked before that or at most 150 ms after it. `lead` ≥ 100 ms + `margin`: the server wrote the last answered transaction that long after the pause's first answer arrived |
| TickBaseB | the same with a shorter proof: a pause of 2 ticks, or longer ones at a high ping | the same, with a shorter `lead`. `margin` = ms added to every allowance of the proof |

A failure weighs 1.4-2, threshold 3, decay 0.0005 per tick (0.6 a minute): two or three uses within a few minutes
confirm.

## Why TimerA/TimerB do not see it

TimerA clamps the tick clock to the transaction clock: after a pause, the clamp hands back the paused time and the
burst spends it, exactly like a vanilla catch-up after a freeze (≤ 10 ticks per frame). TimerB caps a tick's clock
progress at 150 ms and only judges on ticks, so a pause that loses ticks is invisible to it. The other variant (burst
first, pause afterwards) runs ahead of the transaction clock and is TimerA's.

## The proof: a frame skipped a due tick (rewritten 2026-12-22)

Vanilla (client reference P1, M6) handles packets at the start of a frame, then runs every tick that is due; a tick is
due at most 50 ms after the one before it. With `floor` the line's fastest round trip of the last 30 s, two answers
after the last flying packet prove that a frame ran without its due tick:

1. an answer to a transaction written at `s1`, with `s1 + floor` at least 50 ms after the last flying packet arrived:
   the frame that answered it had the next tick due;
2. an answer to one written at `s2`, with `s2 + floor` after the first answer arrived: another, later frame.

Vanilla runs the tick in the first of those frames, and TCP puts it before the second answer. Delays (hitches, jitter,
lost segments, a busy server) only make an answer later than `s + floor`, so they never give the proof; only a `floor`
above what the line can do does. Both steps therefore need an allowance: 5 ms + the floor's own spread (how far the
fastest round trip of each second lies above it, `LatencyTracker.floorSpreadNanos`: under 3 ms on a steady line, 10-20 ms
with strong jitter or at 20 fps) + TickBaseB's `margin`. Without any allowance the two answers count only when every
answer in the pause came at most 20 ms over the floor, the transactions were written at most 55 ms apart and `lead +
floor` is 75 ms or more (TickBaseB's rule of 2026-12-15; the pause of 2 ticks on a steady line needs it). A faster answer
that lowers the floor takes a proof back. The first 200 frames that answer in a session (10 s; 25 s at 8 fps) set the
floor and prove nothing. Until 2027-01-02 it was the first 200 answers. At 8 fps and two transactions a tick those come
from 40 frames, and the answers of one frame all waited for it, so the floor was still over 10 ms too high. 12,000
simulated vanilla minutes at 5-10 fps with an attack in every tick and packets of a frame up to 24 ms apart: 52 single
failures before, 4 after, none confirmed before or after.

**Chunks (2026-12-28).** 1.14+ and 1.7 also handle what arrives while a frame (1.7: a tick) works on packets, after its
ticks were counted. A frame that works on a row of chunks answers one transaction after the other without having skipped
a tick, and the ticks it was late for follow at once: a false proof. So on these versions the proof begins again at the
first answer that may come after a chunk (`PlayerContext.lastChunkSeq`): the frame of the next answer has the tick due.
Simulated with an attack in every tick and chunks up to once a second (1,440 sessions of 150 s per version), failures /
confirmed sessions: 1.7 6,902 / 634 before, 1.21.11 6,658 / 606, both 0 / 0 now; 1.8.9 0 / 0 before and now. A TickBase
of 2-6 ticks is caught exactly as before without chunks; when new chunks come every 3 s, about one use in ten proves
nothing and every session is still confirmed. Known: a 1.8.9 client that has more to do than time for minutes on end
(30-45 ms of chunks in every tick) can still fail in the simulation, as before.

**After a freeze.** A frame of over 1 s gets no ticks at all in vanilla, and its next clock sync slows the timer by up to
a fifth (62.5 ms a tick) until later syncs take a fifth of that back (M6). After a silence of over 0.5 s (no tick, no
answer; joining is one) the first answer or tick is the new start, proves nothing itself, and the longest vanilla tick
is 62.5 ms for 2.5 s, then heals by a fifth every 1.25 s; more silences add up (at most 10x slow).

**Made-up ticks.** A dead, respawning or teleported player, an unloaded chunk or another camera have frames without ticks
too, but no ticks to make up. So the pause counts only when a tick was made up: two ticks at most 10 ms apart, or more
ticks in 400 ms than real time gives. With a respawn, a teleport or another camera inside the pause it takes 80 % of the
paused ticks (the hitch while a world loads can bring a few at once).

**What it replaced.** Until 2026-12-22 TickBaseA needed two answers 100 ms apart by `lead` alone, with the later one more
than 10 ms before the burst, and a burst with 80 % of the paused ticks. That missed cheats at a distance (the `lead` of a
3-tick pause at 150 ms ping is negative) and cheats that lose ticks, and it failed vanilla: a frame answers without a
tick, the next one hitches for 300 ms, answers what was written meanwhile, and a lost segment between those answers and
the frame's ticks pushes the ticks 200 ms further back.

## Measured (2026-12-22)

**Cheats** (`NetworkSimulation`, 3 seeds of 3 min per cell; flags of TickBase and Timer together). `lost` ticks are
skipped and never made up (LiquidBounce `PauseAfterTick`), `3x` makes the ticks up over several frames.

| TickBase Past | Ping | Before | After |
|---|---|---|---|
| 2 / 3 / 4 / 6 ticks at once | 20-80 ms | caught | caught |
| 2 / 3 ticks at once | 150 ms | **nothing** | TickBaseB |
| 3 / 4 / 6 ticks, 4 lost | 80-150 ms | **nothing** | TickBaseA |
| 2 ticks, 2 lost, 3x | 80-150 ms | **nothing** | TickBaseA/B |
| 2 / 3 ticks, 3x | 150 ms | **nothing** | TickBaseB |
| 1 tick (50 ms) | any | nothing | nothing; FakeLagD, when it comes at every approach |

2,500 random settings (2-8 ticks, 0-8 lost, made up at once or at 1.2x-6x, 10-250 ms ping, jitter up to 20 ms, a use every
0.3-10 s; 3 seeds of 3 min): every setting that skips and makes up 3 ticks or more is flagged in every seed; 31 with
exactly 2 ticks pass at least one seed, with strong jitter or rare use.

**Vanilla.** `TimerSimulation` with an attack in every tick, 10-300 ms ping, 20-300 fps, jitter up to 18 ms, 1-4 hitches a
second and lost segments:

| Vanilla lines | Before: failed / confirmed | After: failed / confirmed |
|---|---|---|
| hitches of 30-300 ms | 1,605 / 351 in 1,000 h | 6 / **0** in 4,000 h |
| and freezes of up to 7 s | 1,370 / 213 in 1,000 h | 1 / **0** in 4,000 h |

`TickBaseChecksTest.vanillaTimersNeverConfirm` keeps a 10-hour cut of it (fails on the rule before).

**Real traces** (corpus and archive, 75 legit, 111 cheat): the legit ones hold 7 proven pauses, all deaths, respawns or
teleports, none made up; 0 failures. The cheat ones hold 18 (slow timers), none made up. Fuzzer (`docs/FUZZ.md`): 0 on vanilla.

## Tick bank (red team 2026-12-22)

A variant that keeps ticking: the client attacks on its fresh view, holds that tick's flying packet and the next ticks'
while it keeps answering, and sends the hit and the held ticks at once before its next tick (red team `tickbank-20ms`,
`tickbank-80ms`; `VanillaCombatSimulation.Config.flyingHoldTicks` with `flyingHoldBank`). The answers give the same
proof as a TickBase pause. Hold 2 ticks: TickBaseB; 3+: TickBaseA confirmed. Measurements in `docs/checks/reach-hitbox.md`.

## Related ideas checked (2026-11-19), not built because they are covered

- **Latency that rises in combat** (FakeLag/Backtrack only near an opponent): BacktrackI (round trips in the fights
  vs. the calm play around them), BacktrackA/B (holds tied to combat). Network simulator, Backtrack 100/200 at
  80-300 ms RTT with 10/40 ms jitter: BacktrackD (now BacktrackI) confirmed in every seed, 0 on the legit lines. Holds tied to distance
  were measured and rejected on 2026-11-16 (`backtrack-fakelag.md`).
- **Knockback acknowledged but the movement delayed**: KnockbackDelayB (all 6 KB-delay traces confirmed).
- **FakeLag released in fixed bundles**: BlinkD (same-length holds).

## 1.9+ clients (2026-12-22)

TickBaseA and B judge 1.9+ clients as a version branch. A 1.9-1.21.1 client sends nothing for a tick in which
nothing changed, so the due tick of the proof may have run there. No later tick makes up for one that ran: such a pause counts
when every tick of it was made up, or as on 1.8.9 when the first move after it is too far for a tick after an idle one
(`TickSpans.tickGap` 0). A TickBase that loses ticks is missed there while it does not run. Simulated
matrix (charge, past, future, past by 2 ticks in aimed fights, 1.12.2-1.21.4 with and without the idle packet):
caught as on 1.8.9, 0 legit confirmations. `docs/CLIENT-1.9.md`, "Lag families".

On a modern server `/tick rate` below 20 slows the client's timer too (`latency/TickRate`): a tick is due after the
longest one it may run, and made up at the shortest (2026-12-29). Before, a return from rate 2 to 20 counted as a skipped
tick (`PacketFuzzTest.modernServerTickCommands`). When the rate changes after the pause, each made-up tick is measured with
the length it had at the time, not all with the newest one (2027-01-02).
