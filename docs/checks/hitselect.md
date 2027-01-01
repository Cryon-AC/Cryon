# HitSelect

## HitSelectA: silent through the whole damage pause, hits exactly when it ends

**The cheat.** A 1.8 server only deals damage and knockback when the target's `hurtResistantTime` is down to 10
(half), so for the 9 ticks after a hit that lands, clicks are wasted. A HitSelect module (e.g. Raven's) cancels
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
(`keepsprint-cheat-11`, a player deliberately hitting once per knockback to measure sprint). Hands that
click almost always hit the dead time (spam clicking: early in 1-2 ticks); hands that time deliberately hit tick 9 or
13+ now and then. Simulated HitSelect over a 12 CPS clicker and over a hand at 8 CPS: confirmed. No HitSelect trace yet. 2026-12-20 (margin audit): margin 18 → 17, one above that legit maximum; at 16 that trace fails once, at 17 nothing on any trace fails.

**Known false positives (theoretical).** A hand that deliberately hits exactly once per knockback and is never early
in 20 hits in a row. Alerts only (ban-vl 0).

## HitSelectB: waits for the first hit, clicks faster than a reaction

**The cheat.** HitSelect "Wait for first hit": no hits until you have been hit yourself; then the module lets the clicks
loose. Under a clicker (or a hand that has been clicking all along) the first click comes 0-1 tick after the client has
processed the knockback. A hand that waits must see the hit first: 150 ms+ = 3+ ticks.

**Engagement.** The player had stood 10+ ticks with another player certainly within 3 blocks (all lag branches) without
clicking and without using an item when its client processed its own `S12` (answered the transaction after it); the
first click within 20 ticks decides it: *fast* at most 1 tick. A silence that ended while the hit was still on its way is
none. An item that is not kept in use (a snowball, a rod) ends the silence only in the tick it is used.
A use the server ends is over once the client has answered the transaction after it (2027-01-01). 300 simulated sessions
of honest hands that eat before every fight, 60,991 engagements: one failure, none confirmed; recordings unchanged.

**The player's own silences (2026-12-23, #244).** A hand is silent next to a player for reasons of its own too: it rests
a moment, or hits once per knockback. Its next click is due with or without a hit, so now and then it comes right after
one. The check keeps how the last 64 silences of 10+ ticks ended, hit or not. Of those that lasted as long as this one
it takes the share that ended by a click within the same 2 ticks (one in eight, with the weight of four silences, before
any is known). Above 25 % a fast click tells little, and the engagement is not judged.

**Verdict.** A fast engagement adds ln(0.7 / share) to the evidence, a slow one ln(0.3 / (1 - share)), which is below zero;
the sum never falls below 0. 0.7 is a module's share of fast ones: all of them over a clicker at 12 CPS, 0.8 at 8 CPS,
0.6 at 6. From ln(100,000) on each fast one fails (weight 1, threshold 2.5, decay 1 per slow one). Only confirmed failures
are reported.

Until 2026-12-23 3 of the latest 4 engagements had to be fast, whatever the player's own silences were like, and the
silence was counted when the server sent the hit. The legit PvP bots of the live test (#427) were flagged by that.

**Measured (2026-12-23).** Simulated, 6,960 fights of 15 minutes (1,740 hours): hands at 6-13 CPS that rest 150-3,000 ms
after 3-25 % of their clicks, and hands that hit every 10-20 ticks (spread 0.5-4) against an opponent with a rhythm of
its own. 1 fight is flagged; the old rule flagged 918 of 1,740 (`FirstHitTest`). Reactions of 3-6 ticks: 0 failures. Real
traces: 0 failures, and only 4 engagements beside 4,728 landed hits, because most players are clicking before they are
within reach.

The module is caught later than before. Flagged of 480 simulated fights (5 and 100 ms ping, waits of different lengths),
by how often it has waited, and the wait it is reported at; in brackets the old rule:

| Clicker under it | 25 waits | 50 | 100 | 200 | Reported at wait |
|---|---|---|---|---|---|
| 6 CPS | 210 (379) | 401 (468) | 463 (480) | 480 (480) | 22 (15) |
| 8 CPS | 397 (476) | 470 (480) | 480 (480) | 480 (480) | 13 (8) |
| 12 CPS | 468 (480) | 480 (480) | 480 (480) | 480 (480) | 9 (5) |

**Known false positives (theoretical).** A hand whose clicks fall right after a hit by chance again and again, although
its own silences seldom end that way (the 1 in 6,960 above). Alerts only (ban-vl 0).

## HitSelectC: swings at a player in the crosshair without hitting it (from 2026-12-31)

**The cheat.** The module takes the hits of the damage pause away but keeps their swings, so that others see an arm that
never rests, and HitSelectA sees no silence. Auras and triggerbots that swing at nothing on purpose do the same.

**The fact.** `Minecraft.clickMouse` swings and then sends `C02` on the entity the mouse-over holds, whatever its hurt time.
A click without an attack therefore never comes while the mouse-over held a player.

**The rule.** The tick has a click and no attack on anything, and every look the client may have had in it enters the box
of the player it hit last (at most 40 ticks ago) within 3.0 (`PlayerContext.probePick`, the test HitSelectA leaves out fake
early clicks with). It counts when the client hits that player again within 20 ticks: one who died, became a spectator or
was removed is not hit again. All swings between two hits are one failure (weight 1, threshold 2.5, decay 0.05 per hit
without one), so three are reported.

**Not judged.** A tick with a dig, a placed block, a dropped or a used item (the rod and, from 1.9, most items swing);
a target the server has begun to remove, or whose box the eye may stand in; adventure mode, where a click on a block in the
way sends nothing; modern servers, which do not tell when a dig ended.

**The block's hit delay.** A button held on a block in front of the target swings without a dig packet while the last
break's `blockHitDelay` lasts. It counts down only in those ticks, so it may be left over from long ago. The first 5 such
swings after every break (in creative after every START, and at the start of a session) are therefore not counted
(`swingsOfTheBlockHitDelayPass`; found by the packet fuzzer, 1 of 300 seeds behind a proxy).

**Measured (2026-12-31).** All 380 recordings: 20,736 ticks with a click surely at the player. 37 gaps with such swings, all
in 5 recordings with a cheat in use (30 in one aura, reported 18 times); 0 in the honest ones. Simulator: 0 in
every legit scenario, `hitselect-swing-only` reported at 5 and 150 ms. 1.9+ (`ModernHitSelectTest`): every release reported
at pings of 20, 90 and 210 ms, hands 0.

**Known false positives (theoretical).** A plugin or proxy that swallows attack packets before Cryon sees them. Alerts only
(ban-vl 0).

## 1.9+ clients (from 2026-12-22)

The server is 1.8, so its hurt resistance and the module are the same. What differs:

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
  click is a range (`TickSpans.skippedSince`). HitSelectA counts a sample only if all of its range is early, on time
  or late; a player who slid on through a span skipped no tick in it (`TickSpans.likelyGap`). HitSelectB takes a
  reaction as fast only at its most and as slow only at its least. A module that holds its packets back at each hit is
  caught at 0, 35, 60 and 90 ms on 1.9, 1.12.2, 1.16.2 and 1.21 (`modulesWithDelayedHitsFail`).

Measured (`ModernHitSelectTest`, 9 releases, with and without the tick end, pings of 20, 90 and 210 ms with 5, 25 and 60 ms
of jitter): hands (a clicker, one on the knockback's rhythm of 10.8 ticks, one on the sword's 12.5; walking and standing)
0 failures on 49,527 samples, at most 16 of 20 on time, 662 left out for skipped ticks. A module over 12 CPS is flagged
within 80 seconds of fighting and one over 8 CPS within 5 minutes on every release and network. HitSelectB: 0 of 1,451
hand engagements, the module flagged on every release while the player walks. Real traces (one 1.9+, five legit 1.8
replayed as 1.21 and 1.21.2+): 0 failures.

## Modern servers

Hurt resistance is still 10 ticks, but the attack charge is real, and a hand that waits for it does what HitSelectA looks
for: a sword with Haste II is charged after 10.4 ticks, and hands that click then failed it 106 times. So A judges only a
weapon that is charged within 5 ticks (`AttackCharge.chargedAt`), as it is where a server raises the attack speed to turn the
cooldown off. HitSelectB asks for a silence of twice the charge, 30 ticks at the least: a mace takes 33 to charge.

Measured: `ModernHitSelectTest` with 1.20.6, 1.21.1, 1.21.11 and 26.4 servers (`SimClient.modern`): hands on a charged sword's,
axe's, mace's and Haste II sword's rhythm 0 failures (`handsThatWaitForTheChargePass`), the modules flagged.
