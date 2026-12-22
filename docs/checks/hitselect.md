# HitSelect

## HitSelectA: silent through the whole damage pause, hits exactly when it ends

**The cheat.** A 1.8 server only deals damage and knockback when the target's `hurtResistantTime` is down to 10
(half), so for the 9 ticks after a hit that lands, clicks are wasted. A HitSelect module (Slinky Burst, Raven) cancels
every click in that period (the whole click, no swing) and lets the next one through. Result: the client is completely
silent for 9 ticks after every hit while the target is within reach, and the first click comes in tick 10-12.

**Sample.** A hit lands (the client's own model, like the module's): an attack on a target whose last landed hit from
the player is 10+ client ticks old. It only counts while the target is certainly (all lag branches) within 3 blocks of
the eye in ticks 1-9, so a clicker would have had something to hit. The first click or hit decides it: *early* before
tick 10, *on time* in tick 10-12, otherwise late.

**Fake early clicks (2026-12-20, review).** A module could keep its samples clean with an early click the server never
counts: a `C02` on an id the client was never sent, or a swing without `C02` while looking at the target. Now only
attacks on known entities (a tracked player or mob) count, and a swing without `C02` in ticks 1-9 counts as early only
if the tick's mouse-over may have missed the target: the swing is skipped when every look the tick may have used
(previous, current, the tick's own rotation), from every eye height and lag branch, hits the target's box shrunk by its
branch radius within 3 blocks. `HitSelectChecksTest` `fakeClicksIntoTheSpanDoNotHideTheModule`,
`aSwingThatMayMissIsAnEarlyClick`.

**Verdict.** When the latest 20 samples have not one early and at least `margin` (17; 18 until 2026-12-20) on time, every 5th sample fails
(weight 1, threshold 2.5, decay 0.5 per sample that does not hold): confirmed after about 30 landed hits in a row (~15 s
of combat). Ticks are counted from flying packets, so ping and jitter do not move them.

**Measured (2026-11-23).** 0 failures on 5,188 samples in all project traces and the corpus. Highest legit: 16 of 20
(`keepsprint-vape-retain1.0-resetoff`, the owner deliberately hitting once per knockback to measure sprint). Hands that
click almost always hit the dead time (spam clicking: early in 1-2 ticks); hands that time deliberately hit tick 9 or
13+ now and then. Simulated HitSelect over a 12 CPS clicker and over a hand at 8 CPS: confirmed. No HitSelect trace yet. 2026-12-20 (margin audit, `docs/research/margin-audit-2026-12-20.md`): margin 18 → 17, one above that legit maximum; at 16 that trace fails once, at 17 nothing on any trace fails.

**Not caught.** The module's "Use server attack time" (waits for the server's S19, so the pause becomes 10 + ping
ticks) and Criticals mode (waits until falling) give the first click later than tick 12; both are still silent through
the whole pause. Traces are needed to set a ping-dependent limit without false positives. A fixed band from tick 13
on (tried 2026-12-21, issue #97, dropped before merge): a hand that hit-selects on what it sees, the target's red flash
ending (10 ticks, one way of ping, a reaction of about 200 ms with tens of ms spread), clicks just as regularly that
late, so the first click's timing alone does not tell it from the module; red team row `hitselect-servertime-14` stays
open. Modules that only drop the
hit packet and send the swing cannot be judged exactly yet: the server's aim model gave swings without hits in the
middle of the target (1.5 blocks in) in legit traces.

**Known false positives (theoretical).** A hand that deliberately hits exactly once per knockback and is never early
in 20 hits in a row. Alerts only (ban-vl 0).

## HitSelectB: waits for the first hit, clicks faster than a reaction

**The cheat.** HitSelect "Wait for first hit": no hits until you have been hit yourself; then the module lets the clicks
loose. Under a clicker (or a hand that has been clicking all along) the first click comes 0-1 tick after the client has
processed the knockback. A hand that waits must see the hit first: 150 ms+ = 3+ ticks.

**Engagement.** The player stood 10+ ticks with another player certainly within 3 blocks (all lag branches) without
clicking and without using an item; its own `S12` came and the client processed it (answered the transaction after
it); the first click within 20 ticks decides it: *fast* at most 1 tick.

**Verdict.** 3 of the latest 4 engagements fast: each fast one fails (weight 1, threshold 2.5, decay 1 per slow one):
confirmed at the 3rd fast failure.

**Measured (2026-11-24).** 0 failures; only 10 engagements in all traces meet the requirement (most players are already
clicking before they are within reach). Simulated: waiting + click 0-1 tick is confirmed, reaction 3-6 ticks passes.

**Known false positives (theoretical).** A hand that deliberately waits with the finger ready and happens to click in
the tick after the hit 3 of 4 times. Alerts only (ban-vl 0).

## 1.9+ clients (from 2026-12-22)

The server is 1.8, so its hurt resistance and the module are the same. Only flags. What differs:

- **On time is tick 10-11, not 10-12.** A 1.9 sword is fully charged after 20 / 1.6 = 12.5 ticks. ViaVersion's attack speed
  removes the wait, but a hand that learned the rhythm keeps it, and half of its hits come in tick 12: simulated at
  12.5 ticks with 1 tick of spread it failed HitSelectA with 10-12.
- **HitSelectB waits 30 ticks, not 10.** The same hands are silent for 10 ticks before every click. Two players on that
  rhythm keep their phase, so one who is hit just before the own click is due "reacts" at once every time: simulated,
  465 of 467 engagements failed with 10 ticks (seen first as one unconfirmed failure of a 1.12.2 bot in the live test).
  An axe's rhythm is up to 25 ticks. With 30: 0 failures (`cooldownRhythmsAreNoWaiting`).
- **Reach.** Their pick ray hits the bare box, so "surely within 3 blocks" is measured to that (a sneaking target's is
  lower), from every eye of the release, not to the box grown by 0.1.
- **Skipped ticks.** A 1.9-1.21.1 client (1.21.2+ before ViaVersion 5.13) sends nothing in an idle tick, so the age of a
  click is a range (`PlayerContext.skippedSince`). HitSelectA counts a sample only if all of its range is early, on time
  or late; a player who slid on through a span skipped no tick in it (`PlayerContext.likelyGap`). HitSelectB takes a
  reaction as fast only at its most and as slow only at its least. A module that holds its packets back at each hit is
  caught at 0, 35, 60 and 90 ms on 1.9, 1.12.2, 1.16.2 and 1.21 (`modulesWithDelayedHitsFail`).

Measured (`ModernHitSelectTest`, 9 releases, with and without the tick end, pings of 20, 90 and 210 ms with 5, 25 and 60 ms
of jitter): hands (a clicker, one on the knockback's rhythm of 10.8 ticks, one on the sword's 12.5; walking and standing)
0 failures on 49,527 samples, at most 16 of 20 on time, 662 left out for skipped ticks. A module over 12 CPS is flagged
within 80 seconds of fighting and one over 8 CPS within 5 minutes on every release and network. HitSelectB: 0 of 687
hand engagements, the module flagged on every release while the player walks. Real traces (one 1.9+, five legit 1.8
replayed as 1.21 and 1.21.2+): 0 failures.
