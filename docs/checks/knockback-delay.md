# KnockbackDelay: KnockbackDelayB, KnockbackDelayC, KnockbackDelayD, KnockbackDelayE

Code: `core/.../check/knockbackdelay/KnockbackDelayChecks` (`KnockbackShare`: the knockbacks against the line's own
rate, `LateTicks`: D); judged on the network thread from
`PlayerContext.MotionListener` (own `S12`), `TransactionListener` and `TickListener`.

## Idea

Knockback Delay (up to about a second; often only in the air, looking at a player,
mouse pressed, holding a weapon) keeps the player's old motion for a while after it is hit, so it can keep comboing.
A client that holds only the `S12` lets the transactions around it through and fails PredictionA (the velocity was
certainly applied once the next transaction was answered, and the move does not show it). To pass those it has to hold
**every** inbound packet from the `S12` on, transactions too. That is what the checks here
measure. KnockbackDelayA, which judged holds above 21 ms, was removed on 2026-12-23: B judges the same knockbacks from
8 ms on and C the rare long ones (`docs/checks/removed.md`). The tables below that name A were measured before.

The platform writes a transaction right before and right after every `S12` for the player itself (`OutboundBridge`):
v goes out in the same flush as the velocity, ahead of it, and v+1 right after, so nothing but the velocity sits
between them:

| | v answered | v+1 answered | onset = rtt(v+1) - rtt(v) |
|---|---|---|---|
| vanilla | same frame or the next | same frame or the next | a frame plus jitter (p99 under 50 ms) |
| Knockback Delay | on time (before the `S12`) | when the hold ends | the delay |
| frame hitch | late | late | small, and the ticks stop too |

A knockback counts only while the flying packets kept coming (no gap above 110 ms since v+1 was sent, and the onset
longer than the longest gap by the onset limit beyond one tick). The gaps run up to
the answer itself, not only to the newest flying (2026-12-21, below).

**A frame between the two (2027-01-02).** When v and v+1 are written more than 1 ms apart, a frame can begin between
them, and v+1 then waits for the next one. A PC at 20 fps runs one tick a frame, in step with the server's ticks, so this
happened at every knockback and looked like a hold of 46 ms with smooth ticks (packet fuzzer, kits: B confirmed on a
vanilla player, E failed on another). Such a knockback is not judged when one frame as long as the longest tick gap
explains the onset. On a real server with 14 fighting bots and 848 knockbacks the two are 0.04 ms apart, 99 % of them
under 0.5 ms, so nearly every knockback is judged as before; the simulated cheats fail as often.

## Baseline

The same onset is measured on every other pair of neighbouring answers (about 25 per second), which gives the
connection's own rate of such holds (decayed over ~3,000 pairs, prior 1 in 200). B compares
the share of its slowed knockbacks with that rate (below). A bad connection
holds packets at any time; the cheat holds them exactly when it is hit. A Backtrack hold already running when the
`S12` arrives delays v too and is not counted (that is BacktrackA's).

### Too many for chance (2026-12-22, #441)

On a line with jitter 4-6 % of all answer pairs are held. Then 3 of 10 knockbacks are held by chance about once per 100
windows, and 2x the rate is only one of ten: a long fight on such a line confirmed B now and then. So the binomial
tail of the held ones among 10, at the connection's rate, must also be 10^-5 or less (`MOST_CHANCE`, as C and E do over
100 knockbacks). At 2 % it takes 5 of 10, at 5 and 8 % 6 and 7.
The limit was 10^-3 at first. CI's live test then confirmed B on a legit 1.20.1 bot (80 ms, ±35 ms, 2 % loss): 5, 6 and 5
of 10 held on a line that holds 8 %, 10^-3.2 to 10^-4.4. A run has thousands of such windows, and neighbours share nine
knockbacks, so 10^-3 comes up by chance.

Measured on 180 traces of legit bots on lines with jitter: 4.1 % of 4,661 knockback pairs held, 5.9 % of the other pairs,
so the knockback itself does not cause it. On 1,028 traces of legit bots (26,610 knockbacks) A failed 16 times and B 7
before, 0 and 0 now. Simulator and the red
team's KnockbackDelay attacks: unchanged.

## KnockbackDelayB: short holds

A hold of a few ms is inside one knockback's jitter, but not in ten: a vanilla onset has a median of about 0 ms, a
held one the delay every time. A knockback is **slowed** when its onset is above 8 ms + `margin` with smooth ticks (the
onset longer than the longest tick gap by 8 ms beyond one tick). It **fails** when at least 4 of the last 10
knockbacks were slowed, that share is at least 2x the connection's own rate of such onsets and too many for chance.
Buffer and defaults below.

## KnockbackDelayC: rare long holds (2026-12-20)

B needs 4 of the last 10 knockbacks held, so a cheat that holds a second on one knockback in 25 never fails
it (red team `velocity-kbdelay`: `holdMs 1000, chance 0.039`, 39 ms per knockback on average, no flag). A knockback
is **held long** when its onset is above 100 ms with smooth ticks (21 ms beyond the longest tick gap): beyond
the jitter of neighbouring answers, so on a legit line only a stall (a lost segment, Wi-Fi) reaches it. The same
holds are counted on every other answer pair (decayed over ~3,000 pairs, prior 1 in 200); that rate bounds how often
lag can hold a knockback's pair, whose two answers go out milliseconds apart (the other pairs ~40 ms apart).

- **Judged** at each long hold: that many among the last 100 knockbacks has a binomial tail below `10^-margin` (6)
  under the connection's rate. Weight `1 + min(1, onset / 200 ms)`, threshold 2.5, a long hold that is not unlikely
  takes `decay` (0.25) off. Alerts only, ban-vl 0. One pass over 100 entries per long hold, no allocation.
- With a clean connection after a few minutes (rate about 1 in 3,000 pairs) 4 long holds in 100 knockbacks fail; with
  the prior alone (the first ~10 s) about 7.

**Measured:** `KnockbackDelayChecksTest`: 1 s holds on 4 % and 8 % of the knockbacks (5 minutes, 10 seeds each) all
confirmed; a lossy line (200-1,200 ms stalls every 5-40 s, 20 seeds) and the random-hold line of the other tests: 0
failures, lowest tail 10^-3 or higher. Traces (175): knockbackdelay-cheat-01 22 / 21, knockbackdelay-cheat-02 23 / 22,
knockbackdelay-cheat-04 19 / 18, knockbackdelay-cheat-05 1 / 0; 0 on every legit trace.

## KnockbackDelayD: ticks slowed after the knockback (2026-12-20)

A timer that slows its ticks right after its own knockback and catches up later stretches the knockback over more
time without holding a packet (red team `velocity-timer`: speed 0.73 for 5 ticks, catch-up 1.45, 93 ms stretched,
inside TimerA's balance of about 50 ms + RTT/2). TimerA's allowance cannot shrink (a legit 200 ms trace comes within
14 ms of it), so D compares the knockback with the connection's own ticks:

- Each tick's **arrival offset** is its arrival minus 50 ms times its number. A window's **lateness** is the highest
  offset among the 10 ticks after the last tick before the answer, minus that tick's offset: how far the ticks fall
  behind their 50 ms schedule. A knockback's window is **late** beyond 20 ms (15 and 30 tested; 20 has the same 0
  legit flags and a smaller hole).
- **References**: the same window after the connection's other transaction answers, in the same fight only (10 to 60
  ticks after a knockback, never within 10 ticks before the next one), so a frame rate that drops in fights is on both
  sides. Decayed over ~3,000 windows; no judgement before 100 references. Prior: Jeffreys' (half a late window in
  one), counted in independent windows (+5 late in +10 references), see below.
- Not counted: a window with a gap over 500 ms (a stall is BlinkD/F's), a death or respawn in it, or a server pause
  (the server's own transactions 150+ ms apart; test servers paused right after hits).
- **Judged** at each knockback: the late ones among the last 100 knockbacks have a binomial tail below `10^-margin`
  (6) under the reference rate. Weight `1 + min(1, lateness / 100 ms)`, threshold 2.5, decay 0.25. Alerts only, ban-vl
  0. A ring of 32 offsets and 32 pending windows, no allocation.

**Measured:** `KnockbackDelayChecksTest` (duel, `MovementSimulation`): speed 0.73/5 ticks, 0.8/2 and 0.9/2 ticks
caught on 5 of 5 seeds; 20 legit duels 0 failures, lowest tail above 10^-4. 295 traces (corpus and project): 0 legit
failures, lowest legit tail 10^-0.83.

**Prior per independent window (2026-12-22, #239).** The references overlap: one starts at every answer, so
neighbours share 9 of their 10 ticks, and a frame hitch or a stretch at a low frame rate makes a whole run of them
late at once. 240 references are about 24 windows' evidence. The old prior (1 late in 20 references) was weighed
against the raw count, so a fight without such a moment took the rate to 0.4 % within seconds, and three ordinary
hitches that fell in knockback windows failed: the packet fuzzer's vanilla seed 16 (two 300-430 ms hitches and a
short low-fps patch in 3 of 4 judged knockbacks, "chance 10^-6.7"). The prior is now Jeffreys' (Beta(1/2, 1/2)) in
windows of 10 ticks: +5 late in +10 references. Against the old prior the rate can only rise (`(late + 5)/(refs + 10)`
is above `(late + 1)/(refs + 20)` for any counts), so no new failure is possible; the same seed comes out at 10^-4.5,
and no vanilla fuzzer seed of 1,300 flags D. Laplace's rule (+10 in +20) fixes it too, with the same red team result,
but leaves the rate higher than needed. `KnockbackDelayChecksTest.aFewHitchesInKnockbackWindowsDoNotFailKnockbackDelayD`
(10 seeds, 140 ms each way, three 300-450 ms hitches in knockback windows) failed before ("3 of the last 4 knockbacks
this late, 10^-6.5") and now stays above 10^-4.5. Detection: the three timer settings still fail on 5 of 5 seeds, the 20
legit duels stay above 10^-4.

**Freezes (2027-01-02).** A knockback comes at any moment, so it comes in a frozen frame as often as the frame is long, while
only one tick begins a reference there. And the two or three freezes of a fight's references say little about how often a PC
freezes, which the binomial takes as known. Both made D flag honest players who freeze often. So a window in which neither a
tick nor an answer came for 110 ms is now counted apart: its references weigh as much as they are long, and the chance is
beta-binomial, one evidence in 20 references. A timer goes on answering between its slow ticks, so its windows are judged as
before; the limits are the same.

Simulated honest fights of five minutes, flagged (before: 400 fights per row, after: 2,000):

| Freezes | Before | After |
|---|---|---|
| 250 ms, 6 a minute | 4 | 0 |
| 400 ms, 6 a minute | 24 | 0 |
| 250 ms, 21 a minute | 44 | 0 |
| 400 ms, 21 a minute | 201 | 0 |
| 250 ms, 30 a minute | 80 | 0 |

20 settings of a timer after the knockback, 24 duels each: 418 of 480 confirmed before and after. Everything held for 150 ms
after three knockbacks in four: confirmed on 10 of 10. Left: hitches of 80 ms, 21 to 30 a minute, flag up to 1 fight in 180
(alert only).

**The ticks before the knockback (2026-12-30).** A frame rate that drops for ten seconds of a combo is in none of the
references: they are windows without a knockback, so from calmer seconds. That flagged 90 of 4,000 simulated honest kit
fights of two minutes, 64 confirmed (packet fuzzer, `kits`; mostly 5-30 fps). Frames that long make the ticks right before a
knockback late as often as those right after it, a timer only the latter. So each knockback has a second window: the 5-10
ticks up to it, from 6 ticks after the one before (until then a timer is slow), against as many ticks after it. Among the last
100 knockbacks with only one of the two late, chance (a coin each) must put that many after the knockback at most once in
1,000 times, on top of the rule above: ten with none before, or thirteen with one.

- `kits`: 0 of 8,000 fights.
- 24 duels of five minutes for each of eight timers, 0.5x for one tick to 0.9x for five: confirmed as before, but for
  the smallest: 0.9x for two ticks (11 ms) 22 of 24 instead of 23, and at 30 fps 0.8x for two (25 ms) 20 instead of 24.
  Red team `velocity-timer`: unchanged.

**Silences before the knockback (2027-01-02).** Under 10 fps every frame is a silence of over 110 ms, and those windows were
only compared with calmer seconds. Now they too must come mostly after the knockbacks, by the same second window and the
same limit. 3,000 simulated honest kit fights of two minutes, half of them on slow computers and bad lines: 1 flagged before,
0 after. Everything held for 120 to 350 ms after three knockbacks in four, a knockback every 0.5 to 2 s: confirmed on 20 of
20 in each of 16 settings, before and after.

## KnockbackDelayE: holds behind a frozen client (2026-12-20, review)

A hold that also stops the client's flying packets (onset above A's limit, tick gap as long) looked like a frame hitch
and passed A-C, taking `decay` off their buffers: a cheat that freezes its ticks while it holds (or holds through a
real hitch) kept A-C at zero. Such a **frozen hold** now never passes A, B or C (no evidence either way) and has its own
check. The same frozen holds are counted on every other answer pair (decayed over ~3,000 pairs, prior 1 in 200): a
hitching client freezes at any time, a cheat that freezes to hide its hold does it when it is hit.

- **Judged** at each frozen hold as C: that many among the last 100 knockbacks has a binomial tail below `10^-margin`
  (6) under the connection's own rate. Weight `1 + min(1, onset / 200 ms)`, threshold 2.5, decay 0.25. Alerts only,
  ban-vl 0, no mitigation (lag-sensitive in `CheckProfile`). One pass over 100 entries per frozen hold, no allocation.

**Measured:** `KnockbackDelayChecksTest`: holds behind stopped ticks on every knockback confirmed; frozen holds mixed
with smooth ones still fail A/B on the smooth ones; hitches at random times (the lossy line, frozen clients when hit,
the random-hold line) 0 failures.

### The tick window ends at the answer (2026-12-21, review)

A 1.8.9 client runs its packets at the start of a frame and its ticks after them (client reference P1), so the
answer that ends a freeze reaches the server before any flying of that frame. The window of tick gaps used to end at
the newest flying, so the freeze itself was not in it: a hold behind stopped ticks counted as a smooth hold. The
simulation had the opposite order at equal arrival times, which hid it. Now the gap from the newest flying to the
answer counts too, and `KnockbackDelayChecksTest` runs the frozen-hold case in both orders.

- Before: with the client's order, holds behind stopped ticks were never frozen ("0 frozen of 78" at 150 ms), so E
  never judged them and A-C took them as held.
- After: both orders confirm KnockbackDelayE; every other test is unchanged (14 of 14). A smooth hold is unaffected,
  since its client keeps ticking up to the answer.
- Simulator: KnockbackDelayE 31 to 35 on one delay cheat trace; nothing else moved.

The window's start mixes two clocks of the server: `sent` (the answer's read time minus its round trip, the moment
v+1 was written) against flyings' read times. It therefore also holds up to a round trip of flyings the client sent
before it saw the knockback. Those can only add gaps, so the mix errs towards "not smooth" (frozen), never towards
held. The onset and the gaps are durations on the same clock, so they compare directly.

## 1.9+ clients (ViaVersion, 2026-12-22)

Registered for 1.9+ clients too (before: only Velocity judged them, so a held knockback passed on every release), as a
version branch. A-C and E need only the answers around the `S12` and the
times of the client's own packets, which Via forwards in order (1.17+ answers a ping instead of a transaction, on the
same thread and at the same point of the frame). Two branches:

- A packet the translator writes for a tick the client skipped (on its own 50 ms clock) never reaches the check
  (`PlayerContext.clientFlying`): it neither makes a freeze look smooth nor counts for D.
- A client that skips idle ticks (1.9-1.21.1, `PlayerContext.skipsTicks`): a skipped tick moves D's schedule, so a D
  window (reference or knockback) is counted only if every tick in it after the first is one the client's motion
  proves came right after the one before (`TickSpans.movedEveryTick`, or free flight's exact next motion y,
  `TickGaps`), and it is measured from that first tick. Idle gaps make a hold look frozen (E, with
  its own rate on the other answer pairs), never smooth. 1.21.2+ with the tick end sends every tick: D as for 1.8.9.

Measured (`ModernVelocityTest`, a fight: a knockback about every second, explosions, two pushes in a tick, the
plugin's transaction brackets; 6,000 ticks): legit 0 flags on 12 releases with and without the tick end. A 300 ms hold
on every knockback: A, B, C on 1.12.2, 1.16.5, 1.21.1 and 1.21.9+; on one in ten: C (and A). 30 ms on every knockback:
A and B. D judged about 250 knockback windows on 1.21.9+ with the tick end, none on clients that skip ticks in this
simulator (the walker's moves rarely prove every tick). Red team per release: `via-velocity-kbdelay-*`
(`docs/REDTEAM.md`).

## Modern servers (2026-12-31)

B to E judge 1.17+ clients on servers from 1.20 on as above. `ModernOwnPlayer` writes the same transactions right before and
right after the player's own velocity, and the client answers each at its point of the frame. One difference: `/tick rate`
(1.20.3+) slows the client's ticks for a reason of the server's, so D judges no window with a tick that may have run at
another rate than 20 a second (`TickRate.normal`).

Measured: `ModernServerKnockbackTest`, ten pairs of a server and a client from 1.18.2 to 26.4: honest fights, also on a line
that loses packets, 0 flags; 100 ms on every knockback and 300 ms on one in ten confirmed on each. A real Paper:
`LiveModernDuelTest` in [LIVE-TEST.md](../LIVE-TEST.md).

## Buffer

A failure adds `1 + min(1, onset / 200 ms)`, a knockback that was not held removes `decay`. Defaults: threshold 2.5,
decay 0.25, margin 0 ms. Only velocities of 0.1+ blocks/tick (horizontal or vertical) are judged.

## Strict defaults (2026-10-25)

The limits are the strictest that keep 0 failures on the 43 legit traces in the corpus and `/mnt/project-files/traces`
(sweep over 200 traces). Raising them again is for when a legit trace fails.

| Setting | Before | Now | Next step down fails legit |
|---------|--------|-----|---------------------------|
| A: held onset | 50 ms | 21 ms | 20 ms: vel-legit-lag75, 2 failures |
| A: share vs. baseline | 5x | 2x | (no effect on the corpus) |
| B: slowed onset | 15 ms | 8 ms | 6 ms with 4 of 10: vel-legit-lag75 |
| B: slowed of 10 | 8 | 4 | 3 of 10: vel-legit-lag75, 3 failures |
| B: share vs. baseline | 4x | 2x | (no effect on the corpus) |

With these, every knockback-delay trace fails both checks (failures / confirmed):

| Trace | KnockbackDelayA | KnockbackDelayB |
|-------|-----------------|-----------------|
| knockbackdelay-cheat-01 | 22/21 | 21/20 |
| knockbackdelay-cheat-02 | 23/22 | 22/21 |
| knockbackdelay-cheat-03 | 38/36 | 59/57 |
| knockbackdelay-cheat-04 | 17/15 | 15/13 |
| knockbackdelay-cheat-05 | 28/27 | 27/26 |
| knockbackdelay-cheat-06 | 21/19 | 26/24 |

The tables below were measured with the earlier limits.

## Measured

Knockback Delay on every knockback (~18 ms, corpus):

| Trace | Knockbacks | Held 50+ ms (A) | Held 15+ ms (B) | A failed/confirmed | B failed/confirmed |
|-------|-----------|-----------------|-----------------|--------------------|--------------------|
| knockbackdelay-cheat-01 | 27 | 24 (182-207 ms) | 24 | 22/21 | 11/10 |
| knockbackdelay-cheat-02 | 35 | 25 (~500 ms) | 25 | 23/22 | 7/6 |
| knockbackdelay-cheat-03 | 63 | 0 | 60 (6-45 ms, median 25) | 0/0 | 53/51 |

In `-02` the other 10 knockbacks arrived while a hold was still running (onset about -100 ms: v was held
too), so they are not counted either way. The holds are equal to within a few ms.

Every other trace in `/mnt/project-files/traces` and the corpus (2026-10-25): **0 failures** in A and B, 0 held
knockbacks; at most 14 of 137 slowed (Clumsy Lag 75), never 8 of 10. Only traces
recorded since the own-velocity recording have knockbacks (the older legit corpus traces have none).

| Traces | Knockbacks | Held | Onset p99 / max | Failed |
|--------|-----------|------|-----------------|--------|
| 15 velocity traces (legit and velocity tests, 16 ms and Clumsy Lag 75) | 1,766 | 0 | 7-138 / 285 ms | 0 |
| Backtrack/LagRange traces | 321 | 5 | 73 / 82 ms | 0 |

The 285 ms onset (Clumsy Lag 75) was not held: the ticks stalled too. LagRange holds 5 of 181 knockbacks but never 3
of 10.

Synthetic (`KnockbackDelayChecksTest`, wire model with 15-40 ms each way): holds of 100/250/600 ms on every knockback,
and of 150 ms on half of them, are confirmed; a client frozen 250 ms on every knockback, a clean connection and 20
seeds of a bad connection (holds of 60-400 ms every 0.5-3.5 s, 2 min each) never fail.

Knockback Delay with a random delay per knockback (corpus):

| Trace | Knockbacks | Held 15 ms+ | Longest | KnockbackDelayA | KnockbackDelayB |
|-------|-----------:|------------:|--------:|----------------:|----------------:|
| knockbackdelay-cheat-04 | 46 | 21 | 294 ms | 17 / 15 | 2 / 0 |
| knockbackdelay-cheat-05 | 35 | 30 | 121 ms | 28 / 27 | 16 / 15 |
| knockbackdelay-cheat-06 | 34 | 28 | 147 ms | 20 / 18 | 21 / 19 |

(failures / confirmed.) This module draws a new delay per knockback, so `-06` still holds most knockbacks long
enough for both checks.

## Transaction right before the velocity (2026-12-19)

Until 2026-12-19 v was the tick-start transaction (the pinger), while the own `S12` is written later in the tick
(attack handling or the tracker). On a busy server they were milliseconds apart, so a legit 60 FPS client answered v
and v+1 in different frames. Now v goes out in the velocity's own flush. Live test (real Paper 1.8.8 + PacketEvents,
21 bots, 60 s, bot LegitTarget hit by LegitFighter, local, 60 FPS):

| Run | Knockbacks | Slowed (onset > 8 ms) | KnockbackDelayB flags |
|-----|-----------:|----------------------:|----------------------:|
| before (tick-start v) | 35 | 7 | 1 |
| after, run 1 | 24 | 0 | 0 |
| after, run 2 | 26 | 0 | 0 |
| after, run 3 | 30 | 0 | 0 |

## Known false-positive risks

- A connection whose inbound holds happen to line up with knockbacks. The 2x baseline, the 4-of-10 rule and the
  chance limit are the guard; one held knockback alone never fails. Clumsy Lag 75 (vel-legit-lag75) is the closest legit trace: it fails
  one step below the defaults.
- Server lag right after a hit only delays the server's own writes (v+1 is written later and its round trip starts
  later), so it does not create an onset.
- KnockbackDelayD: frame hitches or a low frame rate that happen to fall in several knockback windows early in a
  fight, before the references have seen one. The prior per independent window covers three in a few knockbacks.
- KnockbackDelayD: a client whose frame rate drops on every hit it takes (a hit sound or particle effect that stalls a
  weak PC) while it does not drop on its own hits. The references come from the same fights; no legit trace has it.

## Still needed

Legit fights with knockback at 16 ms and with Clumsy, and a module that only holds some of them. KnockbackDelayD: legit fights on
a weak PC (low FPS in fights), and a real timer-around-knockback cheat.

1.9+ in duels, `KnockbackDelayChecksTest`: 1.12.2/1.20.1 with and without
the idle packet 0 failures (idle spans, bad connections, hitches, 20-minute duels), holds confirmed by A or E, a timer
slowed after the knockback by D in at least 2 of 3 seeds once the fight's jumps gave 100 reference windows.
