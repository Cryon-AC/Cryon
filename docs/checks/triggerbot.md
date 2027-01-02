# TriggerBotA, TriggerBotB, TriggerBotC

A triggerbot leaves the aim to the player and only clicks for them: the moment somebody is under the crosshair. These were
KillAuraI, KillAuraO and KillAuraP until 2027-01-02, and a config.yml that still uses those names is rewritten at start. Alerts
only.

| Check | Fails when | Judged per | Magnitude |
|---|---|---|---|
| TriggerBotA | the crosshair keeps slipping off a player in the middle of clicking and hardly a click comes beside it, or the clicks on end crystals come the same number of ticks late (triggerbot) | click next to a player | the evidence, ln of the odds |
| TriggerBotB | with a weapon that charges (modern servers): the hits come the same number of ticks after the first one in which the player can hit, or never sooner, more often than a hand manages (triggerbot, auto-mace) | hit that could come at once | the evidence, ln of the odds |
| TriggerBotC | clicks fall on invisible players, which only this client is shown at moments drawn by lot, more often than those lots allow (triggerbot trap) | click that follows a quiet time | the evidence, ln of the odds |

Code: `core/.../check/killaura/`, next to the rules they share the crosshair with ([killaura.md](killaura.md)): `TriggerCheck`,
`QuietSlips` and `CrystalRhythmCheck` (A), `FirstChanceCheck` and `FirstChance` (B), `TriggerTrapChecks`, `TrapMoment` and
`TrapDraws` (C).

## TriggerBotA: triggerbot (2026-11-22)

A triggerbot (or an aura without rotations) clicks only while the crosshair is on a player. A human keeps clicking
while the target slips out of the crosshair and swings into the air now and then.

- **Miss** is exact: the client sends `C02` with its `C0A` only when its own mouse-over is a player, so a click (as
  counted for AutoClicker) without an attack is a click on nothing.
- **Crosshair state** is the client's mouse-over at the start of each tick (where that tick's clicks look): from the
  eye at the end of the previous tick, against every candidate box of every tracked player then (grown by the
  collision border and the branch radius), with the tick's own pitch and **either yaw** (T6: vanilla aims with the
  previous tick's yaw, a mouse delay fix with the tick's own). "Next to" = eye within 3.0 of a box, "on" = either ray
  enters a box within 3.0. Off means off under both, so a crosshair that slips out for one tick and is back in the
  next is never off (until 2026-12-19: the previous tick's yaw and pitch only). A 1.8.9 client leaves out a move below
  0.03 blocks, so in such a tick the boxes grow by that much (2026-12-28).
- **Hits while off (an aura):** the last 50 clicks next to a player (within 20 s) all hit, some of them while the
  crosshair was off every player, which it left at least `margin` (3) times, 5+ ticks in all. At most every 10 clicks.
- **No click beside the target (a triggerbot, `QuietSlips`, 2026-12-29):** below.
- A failure weighs 2, threshold 2.5: the second confirms. Alerts only.
- Not judged: spectator, camera on another entity, riding, ticks with a server-set rotation.
- **Hits on mobs are left out** (2026-12-27), and so is a span off the players that one came in: a player fighting mobs
  next to a friend hit "while off" every time (`TriggerTest`, `hitsOnAMobNextToAPlayerPass`).
- **Exit only while clicking** (2026-11-23): a span off the crosshair counts (exit and its off ticks) only if a click
  came during it (an aura's hit there, or a miss that ends the streak anyway), or the last click came at most 3 ticks
  before it left and the next at most 3 ticks after it came back. A player who stops clicking, looks around and starts
  again on the target paused. Known false positive it removes: alfa with an autoclicker, jumping and hitting an NPC
  (a still target) in bursts, "left it 4 times (39 ticks off)".

**No click beside the target (2026-12-29).** A *slip* is a time the crosshair was just off a player in the middle of
clicking: the last click hit at most 3 ticks before it, the crosshair stayed within 1 block of a player's box, and the right
hand did nothing (while a sword blocks, the client drops the clicks). A hand needs time to react to a slip, so for its first
4 ticks (200 ms) it clicks on in its own rhythm: the last 100 times it waited on a player after a hit, until its next click
or until something else ended the wait (the crosshair left, the weapon changed, 20 ticks passed). For every tick from the
last click, that says how often a hand that has waited so long clicks now (Kaplan and Meier's estimate), and so how often
it makes no click from the start of the slip to its end (at most 4 ticks later). It may also have stopped by itself after
its last click: that is given 15 % of the slips after which it hits again within 3 ticks (25 % with a weapon that charges)
and 60 % of the others, and the longer it has made no click, the likelier it is. A bot makes no click in 98 %.

Every slip is weighed as "a bot" against "a hand" (`Evidence`): one without a click speaks for the bot by at most e^1.9, one
click beside the player speaks against it by e^3. The first failure needs a million to one, the second ten times more, and
confirms. Hands slower than 4 clicks per second on a player, which may time each click, are not judged (TriggerBotB and
TriggerBotC).

**The later ticks on their own, and no slip that ends a fight (2027-01-02, #1056).** Ticks 3-4 of a slip, and tick 4, are two
more kinds of evidence: what came before them only says how long the hand has waited. A hand is given more stops of its own
there (20 and 60 % when it hits again, 60 and 85 % when it does not), since the quickest may have seen the slip in tick 4.
Three kinds cost ln 3, so the first failure comes at 14.9. Only for clients whose weapons do not charge (1.7 and 1.8): a hand
that times each hit foresees that its opponent will be out of the crosshair, and reached 52.9 in an hour with a weapon that
charges in 2 ticks.

A slip after which the player turns away from everybody, or stays off for more than a second, no longer counts. In
simulated fights the hand had stopped by itself in 67-98 % of them, more than the 60 % it was given: in 384 hours against
opponents that stand still, one hand was confirmed and five more got past 10. In the slips that count, hands stop by
themselves (the share without a click beyond what the rhythm gives) in 0 % on 76 recordings of people and 0-11 % in
simulated fights when they hit again, and in 14-88 % when they do not, the more the longer since the last click.

| Most evidence, 384 hours of each, opponents stand still | Before (of 13.8, 128 hours) | Now (of 14.9) |
|---|---|---|
| A hand that clicks on | 10.3 | 3.9 |
| ... that stops 200 ms after every slip | 17.0 (confirmed) | 3.5 |
| ... that always stops after 150 ms, quicker than people do | 12.3 | 10.7 |

With a weapon that charges in 1-3 ticks the most in 792 hours is 11.1 (before, 11.2 of 13.8).

**Every wait counts (2026-12-31, #978).** The rhythm was the last 50 gaps from a hit to the next, but only of those
where the crosshair never left the player. Whoever waits for a weapon to charge mostly has it off for a moment in between,
or changes weapon, so what was left were the few double clicks: 30 of 4,300 clicks, most of them one tick apart, said that
this hand clicks all the time. With axe hits between the sword hits 1-3 of 36 simulated hands were confirmed in an hour,
and with a weapon that charges in 3 ticks 13 of 72 in half an hour. Now 0 of 144 hours with an axe, 0 of 72 half hours at
each of 4, 6, 10 and 20 hits a second (`LongFightTest`).

Until 2026-12-29 one click beside a player started over, so a triggerbot that misses once in a while, or whose player clicks
too, took minutes; only slips with a hit right after them counted; and a hand's own stops had no share, so its threshold was
no real probability. Before 2026-12-28 two rules counted all ticks off the crosshair and took the break between two fights
(1.5-4 s) and a hand that stops when it sees its miss for a triggerbot.

Fitted hands and clicks (`HumanHand`, `HumanClicks`), 40-300 ms of ping, 15-240 fps, 56 ten-minute sessions of each kind; the
same sessions for both rules. Median time to a confirmed flag:

| Session | One click starts over | Evidence | With TriggerBotC (56) |
|---|---|---|---|
| Legit, opponents move or stand still; also stopping 100, 150 or 250 ms after a slip | - | 0 of 448 confirmed, no failure | 0 |
| Triggerbot, opponents move | 56 of 56, 122 s | 56 of 56, 98 s | 64 s, 9 in 10 within 126 s |
| The same, one click in ten at nothing | - | 56 of 56, 116 s | 73 s |
| Triggerbot with a random delay of 0-150 ms, opponents move | - | - | 83 s, 9 in 10 within 148 s |
| Triggerbot, opponent stands still | 53 of 56, 162 s | 55 of 56, 272 s | 97 s, 9 in 10 within 314 s |

Since every wait counts (2026-12-31): opponents move 52 of 56 (all 56 with the old rhythm; the four are of a hand that
clicks 3 times a second), 93 s against 85 s in the same sessions; one that stands still 55 of 56 and 237 s, as before.
Since the later ticks count too and the end of a fight does not (2027-01-02): opponents move 52 of 56, 105 s; one that stands
still 43 of 56 within the ten minutes, 199 s (TriggerBotC has those first). A client whose clicks stop sooner after
every slip than a hand could is confirmed as well, in most sessions against opponents that move.

On the recorded traces no legit one fails, and the strongest evidence against a person is 2.1 of the 14.9 it takes. A silent
aura turns to its target for every hit, so it never clicks beside anyone; KillAuraD, AimH and AimM confirm it.
`TriggerFightTest`, `TriggerTest`, simulator `sim-triggerbot-hand`.

Measured (all corpus + 146 project traces): humans had 50 hits in a row only on still targets
(Charli/alfa velocity tests, `legit-highping`): the crosshair left the target at most 2 times, at most 3 ticks off.
Every other human window of 50 clicks has a miss (miss share 15-55 %). Fails: killaura-cheat-01/wall/2 targets/
low angle, the alfa aura batch and snap aura, killaura-cheat-07, hitbox-cheat-02, AimAssist adaptive
(pending trace, nothing else catches it), KeepSprint 0.7 traces and `backtrack-cheat-06` (clicker set to only
click on target). 0 legit failures.

**Both yaw interpretations (2026-12-19).** Live false positive: alfa (legit, Lunar, 14 ms) at 15-16 CPS, "50 clicks
next to a player in 3.2 s all hit, while the crosshair left it 3 times (6 ticks off)". With a mouse delay fix the click
in the tick after a slip aims with that tick's yaw, which is back on the player; the old estimate judged it with the
previous tick's yaw, so every one-tick slip at high CPS became an exit with an off-target hit. Measured (corpus +
archive + project traces, margin lowered to 1 to see every all-hit window): `backtrack-cheat-06` (3 exits,
11 ticks off) and keepsprint-cheat-12 (3 exits, 20 ticks off) no longer reach a failure; killaura-cheat-01
(10 -> 8), 2 targets (5 -> 3), low angle 16/180 ms (2, 4), wall (5), killaura-cheat-07 (8 -> 5), hitbox-cheat-02
(3) still fail. Lost: the snap aura (7 -> 0; a snap onto the target in the tick of the hit is what a Lunar
hand's flick looks like; its click runs (AutoClickerI) catch it), AimAssist angle 25 and adaptive (1 -> 0, never
confirmed; the assist pulls the live yaw back on before the click). Red team `aim-smoothing-mouse`: hole unchanged
(0.826, caught at 0.841 by TriggerBotA). Legit: 0 failures before and after.

**Clicks on blocks (2026-12-22, issue #393).** A click with the crosshair on a block sends a swing and a `C07 START`,
and its swing counts as digging, so a miss that landed on the floor or on a wall behind the opponent was no miss here.
Packet fuzzer, seed 5740 (1.8.9): a hand that clicks through every slip was confirmed, "50 clicks next to a player in
12.7 s all hit, while the crosshair left it 4 times (69 ticks off, 13.6 clicks expected there, none came)", with about
20 clicks on blocks in those ticks. A tick with a `START` next to a player is now one click that missed. No detection
moves on the corpus and the simulator baseline. `TriggerTest.humanWhoseMissesHitAWallPasses` failed before. Over 12,000
seeds TriggerBotA failed on 11 before and on none now (#336); a triggerbot over a floor still fails (`TriggerTest`).

**End crystals (1.9+ clients, 2026-12-22, `CrystalRhythmCheck`).** A crystal aura hits when the spawn arrives, or a fixed
delay later. The first tick a crystal can be clicked in is exact: packets are processed and answered between ticks, so
it is the tick whose answers include a transaction written after the spawn, if the tick before had not answered the one
written before it. The last **60** crystals (first hits) all hit the same number of ticks after they appeared, without a
click on nothing or on a block in the 5 ticks before, fail; every 10 more fail again, the third is confirmed.
A hand waits for the crystal (reaction times spread over several ticks) or clicks in the rhythm of its own placing.
Both clicks are cut to ticks, so even two clicks exactly a multiple of 50 ms apart, off by 8 ms (the steadiest hands),
are the same number of ticks apart 87 % of the time; the rest comes late or, too early, clicks on nothing. Crystals whose
first tick is not certain are left out. Simulated (`CrystalRhythmTest`): 20,000 crystals at 29 rhythms, longest run 37;
3,000 by reaction (180 ms, spread 25 ms), under 30; an aura at the spawn and one 100 ms later are confirmed. On a 1.8 server
crystals stand in the End only, too few for a run.

**Hits on anything but a player (2026-12-28).** A hit on a mob is left out, but only the mobs with a known box counted as
one. A squid, a guardian, an armor stand, a boat, a minecart or an item frame hit next to a friend was a "hit while
off", and so was every mob on a modern server. The ids of all of them are known now (`OtherTargets`), with those
of the ender dragon's parts, which are what the crosshair hits; an attack on an id
the client was never sent, or no longer has, still counts. In creative the crosshair reaches 6 blocks, not 3.
`TriggerTest`: five tests, four failed before. No detection moves on the corpus and the simulator baseline.

## TriggerBotB: triggerbots that wait for the charge (2026-12-29, #815)

On a modern server a weapon charges between hits (13 ticks with a sword, 20-25 with an axe, 34 with a mace), so a
triggerbot there clicks once or twice a second. TriggerBotA judges who clicks four times a second and more. What gives this
one away is not what it hits but when: in the tick the crosshair comes onto the player, or a fixed delay after it.

**Rule.** The client picks its target at the start of a tick, from its eye and every player's place at the end of the
tick before and this tick's look, all of which the server knows exactly (`Crosshair`). A *chance* is the first tick in
which a player is surely under the crosshair and within reach after a tick in which surely nobody was, with the weapon
charged long before. For each number of ticks after it, 0 to 5, and each two in a row, one kind of `Evidence` weighs "a
module hits then in 95 % of the chances" (99 % within two ticks) against "a hand in 70 %" (92 %). A hit in another tick,
no hit though the chance goes on, or a miss in the five ticks before it speak for the hand. A chance that is gone before
the module would hit says nothing. The same is counted a second time for hits on the way down only, where the fall may be
what comes last: critical hits and the mace. A chance to hit the way a mace falls is over in two or three ticks, so
there two ticks in a row are not counted.

**Never sooner (2026-12-31).** A module that waits for a random time spreads its hits over so many ticks that no one or two
hold them all. But it never hits sooner than its least delay, and a hand that hits a tick or two after it could does now and
then: it foresaw the chance, or clicked at nothing just before it. Too soon to have seen it, 1 and 2 ticks are asked: of the
hits in that tick and the sooner ones (a miss in the five ticks before counts as sooner), a module has 1.5 % sooner, a hand
25 % and more. Real players' first hits after a rest of six ticks (1.8.9, no charge, 187 chances): 74 % sooner than one tick,
54 % without their clicks at nothing. A module that sometimes hits at once is TriggerBotC's.

The first report needs odds of a million to one with all 26 kinds paid for, the second ten times more; the second confirms.

**Not judged.** A charge of less than 8 ticks (servers without the cooldown: TriggerBotA), a player on its way up, one that
uses an item, whose eye height is changing or that may have skipped a tick, and a target with more than one possible
place. Another item in the hand starts the charge over, but not once a chance is open: an auto-mace takes the mace out
for the hit.

**Why a hand cannot.** In a tick of 50 ms it would have to hit within 17 ms (one standard deviation) of when it means to,
every time, though its reach is not drawn anywhere. Measured in `ChargedFightSimulation`: two players walk, strafe, jump,
knock each other back and dive with a mace; one of them has a mouse fitted to a real player
(`docs/HUMAN-MODEL.md`) and clicks by `ChargedHand`: it foresees when the other one comes into reach, reacts to it, or hits
to the rhythm of the charge.

| Simulated, clients 1.16.4 to 26.2 on servers 1.20.5 to 1.21.11 | Same tick | Within two | TriggerBotB |
|---|---|---|---|
| Hands of any skill, 40 hours | at most 42 % | at most 66 % | 0 reports |
| Hands off by 10 ms and 0.05 block that never hesitate, 24 hours | at most 64 % | at most 96 % | 0 reports |
| Either with a mace, 16 hours | at most 37 % | - | 0 reports |
| Hands of five styles (any, exact, careful, by reaction only, calm) with a sword, an axe or a mace, 530 hours | - | - | 0 reports, at most 4.9 of 13.8 |
| Triggerbot, hits at once | 99 % | 100 % | confirmed in 24 of 24 after 2 minutes (median) |
| 3 ticks late | 99 % | 100 % | 24 of 24, 3 minutes |
| 0 or 1 tick late, at random | 50 % | 100 % | 24 of 24, 9 minutes |
| 1 to 4 ticks late, at random | 34 % | 61 % | 32 of 32, 8 minutes |
| 2 to 5 ticks late, at random | 34 % | 61 % | 32 of 32, 10 minutes |
| A timer of its own (540-550 ms) and the crosshair of the last frame | 95 % | 100 % | 24 of 24, 3 minutes |
| Critical hits only | 99 % | 100 % | 24 of 24, 4.5 minutes |
| Auto-mace, held or taken out for the hit | 99 % | 100 % | 48 of 48, 9 minutes |

Tests: `FirstChanceTest`.

## TriggerBotC: the triggerbot trap (2026-12-29, #830)

A triggerbot does not aim. It asks the client who is under the crosshair and clicks. Now and then this client alone is told
of an invisible player right there, for 4 ticks. Vanilla's mouse-over picks invisible players like any others, and draws
nothing of them: no body, no shadow, no name, no sound (`ClientOracleTest`, `Unseen`: every release from 1.20.1 to 26.3). Its line
in the tab list comes and goes between two frames. A person cannot know that it is there; a triggerbot hits it.

**Why no hand is reported.** *When* it comes is a lot. In each tick in which the moment fits, the server draws whether to
show one, and a hand's click cannot depend on a lot it does not know: whatever it does, its clicks fall on one no more often
than the lots say. Every click that follows a quiet time is weighed with that known chance `p`: `0.8 / p` if it hit what was
shown up to 4 ticks (200 ms) before, `0.2 / (1 - p)` if not (`TrapDraws`, one kind of `Evidence` per tick and one for any of
the four, so a random delay up to 200 ms does not help). That is an e-value for every hand there is, not a measured one: a
report costs a person a million such clicks. The second needs ten times more, and confirms. From 1.9 on the attack indicator
comes up at what is shown, and a quick hand may answer it within 200 ms: there (from 2026-12-31) a hit in the fourth tick says
nothing, and the first three are weighed with their chances among the clicks that are left. A click that may have been on a
real player (TriggerBotA's crosshair, with every place that player may have) says nothing either, whether a trap stood before
them or not, nor does a second click on the same one: its lot is used up. A client mod that colours the crosshair on a
player does show it, but most answers of an eye and a finger come after those 200 ms, and speak for the hand.

**The moment** (`TrapMoment`). No click for 5 ticks (with a weapon that charges: until it is ready), the look calm and
level, an even walk, nothing in the way for 4.5 blocks, no screen, no ride, and nobody to hit: no player within 3.8 blocks
whose body is less than 10 degrees from the crosshair, no mob within 5 blocks and 40 degrees. It stands 2.6-3.1 blocks ahead,
where the player will be looking when the client reads it, and goes at once if the player walks towards it, is knocked back,
or somebody else comes that close to the crosshair. While a knock is on its way to the client none is shown. Above about 300
ms of ping it would come too late: no trap. None either for a player that moves more than 0.45 blocks a tick (a glide with a
rocket): it could reach the one it is shown before a slow line tells it that it is gone, and a 1.9+ client pushes its player
away from it. The movement check knows of that push anyway (`Pushers`).

Until 2026-12-31 the look had to be 40 degrees past every player within 5 blocks as well. In a sword fight on a modern server
that left 8 % of the ticks, and few triggerbots met five traps in ten minutes. Now it is 27 %.

**How often.** One tick in 200 that fits, one in 40 for 30 s after a hit, one in 20 after six hits without a click at nothing
(a triggerbot makes none), one in 10 when something speaks against the player: its own clicks on it, or the evidence of
TriggerBotA or TriggerBotB. 1.9+ clients that click at nothing like a hand get 0.4 times as many: the attack indicator may blink.

**What it costs.** A tick without a lot costs a comparison. A click on it is dropped before the server hears of it, and the
checks count it as the hit it was to the client (sprint, charge). In watch-only mode nobody is shown one. To leave it out: `checks.TriggerBot.rules.C.enabled: false`.

| Measured | |
|---|---|
| Simulated sword fights at 1.21.11, 64 of ten minutes, 10-90 ms one way (`TriggerTrapFightTest`), triggerbot that hits at once | 64 confirmed, after 69 s (median); before 2026-12-31: 29 of 32, after 290 s |
| The same, 0-3 ticks at random before each hit | 64 confirmed, after 146 s; before: 13 of 32 |
| The same, 0-5 ticks at random | 59 confirmed, after 212 s; before: 5 of 32 |
| The same, 1-4 / 2-5 ticks at random | 50, after 317 s / 22, after 431 s |
| The same, hands of every skill, 1,600 fights | 0 reports, strongest evidence 4.7 of 13.8; 4 shown a minute, seven hits in four hours lost to one, pushed by one for a tick every other hour |
| 13 recorded 1.8.9 fights of 2 minutes on average, three draws each, the people's own clicks | 0 reports, strongest evidence 0.4 of 13.8 (62 fights with those of other cheats: 0, 1.9) |
| The same fights with a triggerbot added | confirmed in 23 of 39 runs, after 59 s (median), before in 12; with a random delay of 0-150 ms in 18, before in 8 |
| Real 1.8.8 server, 1.8.9 bot with a triggerbot (`LiveTriggerTest`) | 49 of 49 hit, confirmed after 17 s; a clicking hand 0 reports |
| The same with 1.20.1 and 1.21.4 clients through ViaVersion | confirmed; hands 0 reports |
| Real 1.21.11 server, triggerbot that waits for the charge and 0-150 ms more (`LiveModernPvpTest`) | 31 of 31 hit, confirmed; hands 0 reports |

Code: `TriggerTrapChecks`, `TrapMoment`, `TrapDraws`; in the plugin `TriggerBait` (the lots, the blocks ahead) and
`UnseenPlayer` (its packets). Each lot and each trap is in the trace (`SERVER_DECOY`), so a replay judges the same. Tests:
`TriggerTrapTest`, `TriggerTrapFightTest`.

