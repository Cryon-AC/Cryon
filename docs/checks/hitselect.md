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
ticks; HitSelectC since 2026-12-21) and Criticals mode (waits until falling) give the first click later than tick 12;
both are still silent through the whole pause. Traces are needed to set a ping-dependent limit without false positives. Modules that only drop the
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

## HitSelectC: silent through the pause, then the same few ticks later every time

**The cheat.** HitSelect that waits for the server's hurt animation (`S19`) instead of counting 10 ticks itself
("Use server attack time"), or that adds a fixed delay: the client is silent for 10 + ping (+ delay) ticks after every
landed hit, so the first click lands in the same few ticks every time, after HitSelectA's 10-12.

**Sample.** HitSelectA's: a landed hit with the target certainly within 3 blocks in ticks 1-9, ended by the first
click or attack (fake swings and ids the client was never sent do not count, as in HitSelectA).

**Verdict.** The latest 20 samples have not one early (before tick 10) and at least `margin` (17) in one band of 3
ticks starting at tick 13 or later (up to 30) that holds this sample: every 5th such sample fails (weight 1,
threshold 2.5, decay 0.5 per sample that does not hold). Ticks come from flying packets, so a steady ping keeps the
band where it is and jitter of a tick either way stays in it.

**Measured (2026-12-21).** No legit trace has 20 samples in a row without an early click outside the one deliberate
one-hit-per-knockback test, whose late band holds 0 (its first clicks are in tick 10-12, HitSelectA's 16). Highest on
any trace: 12 of 20 (`hitflick-vape-angle90-delay200`, a cheat). Simulated (`KillAuraSimulation.hitSelectWait`, 12 CPS):
the module holding 14 ticks is confirmed (29 failures in 5 min) and HitSelectA does not fail it; a hand never early but
re-engaging at tick 13-24 at random (`HitSelectChecksTest`) passes. Red team: a 14-tick hold passed at any share before,
70 % now.

**Known false positives (theoretical).** A hand that stands next to its target without one click for 9 ticks after
each of 20 hits in a row and then clicks at the same tick (13+) give or take one, 17 times. Alerts only (ban-vl 0).
