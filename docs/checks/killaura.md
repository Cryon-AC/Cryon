# KillAuraA, KillAuraB, KillAuraD, KillAuraE, KillAuraF, KillAuraH, KillAuraI, KillAuraJ, KillAuraK, KillAuraL, KillAuraM, KillAuraN

Kill aura picks targets and attacks them for the player: any player in range or chosen ones, several at once, through
walls, without looking at them. Hits through walls are WallA's job (`docs/checks/wall.md`). Each check below judges one
thing a 1.8.9 client cannot do, from facts in `docs/reference/client-1.8.9.md` (cited as T1, M3, ...). **A legitimate
failure is a model bug and becomes a regression trace, never a reason to raise a threshold.** Only native 1.8.x clients
are checked, attacks while the client may be in spectator mode are not judged, and nothing is punished yet (alerts
only).

| Check | Fails when | Judged per | Magnitude |
|---|---|---|---|
| KillAuraA | an attack sits where a 1.8.9 client never puts one: no arm swing directly before it, after a sprint/sneak change of its own tick, after its tick's flying packet ("post"), or in the middle of a dig | attack | 1 |
| KillAuraB | two different players are attacked in one client tick | client tick with attacks | 1 |
| KillAuraD | a stretch of a fight holds rotations that are not whole mouse steps of the player's own sensitivity, while the movement around it is | combat rotation (a failed stretch counts once) | mean offset, in steps |
| KillAuraE | an attack while an item is in use (sword block, bow, eating, drinking), in the tick of a release, or after an item use in its tick (AutoBlock) | attack | 1 |
| KillAuraF | a yaw turn of 15+ degrees in one tick ends within 0.15 degrees of a player's centre, the next tick turns at most 1 degree, and one of the two ticks has an attack (aura snap) | turn of 15+ degrees with a player 1-6 blocks away | 1 |
| KillAuraM | 3 different players attacked within 10 ticks, each attack with its own swing, by a player who turns from one to the next for longer than a hand keeps it up (switch aura) | client tick with attacks | 1 |
| KillAuraN | 5 yaw turns in a row are one share of the angle left to a player other than the current target (AimH's rule) and get smaller, and that player is attacked within 10 ticks (smoothed switch aura) | target switch | 1 |
| KillAuraJ | a right click on a player (`C02` INTERACT/INTERACT_AT) that `rightClickMouse` cannot send: unpaired packets, a hit point off the hitbox, or while blocking (aura "interact" AutoBlock) | right click | 1 |

KillAuraC (aim geometry) is not built: it overlaps HitboxA and does not separate the KillAura traces from the Hitboxes
2x trace. That trace misses by up to 1.48 blocks of expansion and up to 135 degrees at 1.5-2 blocks, so aim geometry
only separates 8% of the aura attacks (more than 45 degrees off at 2 blocks or more) from it. Aim that misses the hitbox
is HitboxA's job (`docs/checks/reach-hitbox.md`); on the Vape traces below it is what catches an aura that does not
rotate.

Code: `core/.../check/killaura/` (`KillAuraChecks` for A, B, E and J, `InteractVector` for J's hit point, `RotationCheck` and `MouseStep` for D, `SnapCheck`
for F).

## KillAuraA: packet order

A 1.8.9 client attacks only from `clickMouse`, which sends the arm swing (`C0A`) and then the attack (`C02`) (T4).
Clicks are handled at the start of a tick (T3); sprint/sneak changes (`C0B`) follow later in the same tick, just before
its flying packet (M3), and every tick ends with exactly one flying packet (M1). Transaction and teleport answers are
sent only from the packet handlers at the start of a frame, before its ticks (P1, P2, M4), so they never fall inside a
tick. `PlayerContext` records for each attack whether a swing came directly before it (only `attackEntity`'s slot sync
`C09` may stand between; a flying packet, `C0B`, `C07`, `C08` or another attack, also one on a bait, disarms it), whether a `C0B` came earlier in its tick, and the acknowledged transaction and teleport-answer
counts when it arrived (`PacketOrderFactsTest`). An attack fails if

- no swing came directly before it (no-swing aura, attacks sent from another thread),
- a sprint/sneak change of the same tick came before it (attacks sent from the movement update, sprint resets for
  extra knockback), or
- a transaction or teleport answer arrived between it and the flying packet that ends its tick: it was sent after the
  previous tick's flying packet ("post" aura, attacking in the post-motion event).

The last is not judged in a tick in which the client may have applied a server teleport or respawn
(`PlayerContext.rotationForcedThisTick`), since a freshly spawned player can skip one flying packet. A post attack is
only visible when an answer lands between it and the next flying packet; the plugin sends a transaction at the start
of every server tick and after bursts, so in the simulation 99% are caught.

A span between two flying packets is one tick only while the client is its own camera (M1). With the camera on another
entity (spectating in spectator mode, or an `S43` from a plugin) the client keeps sending sneak/sprint changes, clicks
and transaction answers but no flying packets, so the span can hold many ticks. Such spans are not judged by A, B or D:
the platform stamps every camera packet onto another entity with the transaction sequence (`CameraWatch`), and a span
is skipped when the client may have processed one since the previous flying packet. Spans with spectator mode possible
at either end are skipped too (`KillAuraPacketTest`).

1.9+ clients (from 2026-12-21) attack first and swing after, so for them the swing must follow the attack. The other two
rules hold as they are (from 2026-12-22, #243), in a span that held one tick: 1.9-1.21.1 clients send no flying packet for
an idle tick. A pass and a failure weigh the same share there: all where the move proves the tick, an eighth where only
the packets' timing does, nothing in a longer span (`docs/CLIENT-1.9.md`, "When a span is proven one tick").

**In the middle of a dig (2026-12-22, #323).** The mouse-over that gave the attack its entity is still the tick's when
`sendClickBlockToController` runs after the clicks. It is no block, so `resetBlockRemoving` sends `C07 ABORT` in the
attack's own tick (left out only while an item is in use, i.e. after a `C08` of that tick). A `C07` START in an earlier
tick, an attack in a tick without `C07` or `C08`, and then an ABORT or FINISH with no START between them is an aura
next to a nuker or bed breaker. Judged at that ABORT or FINISH, which proves the dig was open (a block broken at once
leaves none), once per dig. A dig the held button resumed after its ABORT (`docs/checks/badpackets.md`, BadPacketsX)
sends none and is not judged. 1.8.x clients only. Red team (`aura-digging-40ms/-250ms`): 75-76 attacks a minute passed
every check before, 0 after. 0 failures on the corpus, the archive and 1,300 fuzz seeds.

## KillAuraB: several targets in one tick

`getMouseOver` runs once at the start of every tick and every click of that tick uses its one result (T3), so a vanilla
client attacks at most one entity per tick, however fast it clicks and however low its frame rate. Two different
players attacked between the same two flying packets fail if

- both targets are known to the client (a player it has spawned, or a tracked mob it has spawned), and
- they arrived in the same frame (same acknowledged transaction and teleport-answer counts).

Until 2026-12-20 (review) both attacks also had to be evaluated (attacker state known, view not degraded): a target
the reconstruction lost updates of, or one attacked from a vehicle, made the tick unjudged. The client still picks one
entity per tick there, so only the target's existence on the client counts now. A mob and a player in one tick fail
too; an id the client was never sent (the server ignores it) is not a second target.

A tick in which the client may have applied a server teleport or respawn is not judged (it may hold two ticks'
attacks). The design's extra condition (§5.C, "only if both targets cannot be on one ray") was dropped in review: a ray
through two players still selects only the nearer one (T3). It had let 82 of 230 two-target ticks of test 2 pass.

On 1.9+ a hit on an end crystal opens up what is behind it (`HitCrystals`, `docs/checks/packetorder.md`): the pair of
that crystal and a target hit after it is not judged; a target hit before the crystal, and two targets after it, are.

## KillAuraM: several targets within half a second (2026-12-06)

A switch aura with a short switch delay (50-150 ms) alternates targets between ticks, so KillAuraB (one tick) never
sees two. A hand has to swing the crosshair from one player to the next, stop it there and click.

- Every attack with its own arm swing (`C0A` directly before) on a player the client knew (status OK) is kept with its
  tick. At the end of each tick with such an attack, the distinct targets within the last 10 ticks are counted. **3 +
  `margin` (0)** fail when the player turns for longer than a hand keeps it up (next point), at most once per 10 ticks.
  Weight 1, threshold 2.5 (the second window confirms), decay 0.05 per judged tick. Alerts only, ban-vl 0.
- **Longer than a hand keeps it up (2026-12-23, #244).** Three players in half a second alone prove nothing: in a crowd
  they stand side by side, or walk into the crosshair one after the other. But every hit says where the crosshair was:
  on that player's box, so within an interval of yaws seen from the eye (every position and eye the client may have
  shown). The shortest way through these intervals in the order of the hits is the least any hand turned. Each of its
  swings (a stretch one way of 10+ degrees) takes a hand 3 ticks, to stop and turn back: tapping back and forth between
  targets as far apart as they are wide takes 180 ms a move (Fitts 1954), and here a click has to follow. Every 40
  degrees take one tick more. The rest of a hand's time goes into seeing, aiming and clicking. What the turning takes
  beyond half of the time adds up, time with less turning pays it back, and at **30 ticks** (three seconds of turning
  without a pause) no hand made the hits. An aura that goes on then fails in every window.
- Not judged: ticks with the camera on another entity, spectator, or a server-set rotation (they clear the window).
- Measured on simulated fights with 1-8 opponents (`AuraSimulation`; 30-240 FPS, 20-250 ms ping, hands that stay on one
  player and hands that take the next after every hit, fights of 4-120 s without a pause):

  | | 3 players in 10 ticks (before) | Now |
  |---|---|---|
  | Hands, 108 fights of 3 minutes (`CrowdFightTest`) | 107 confirmed, 11,522 failures | 0 failures |
  | Hands with random settings, 5 minutes each | 2,016 of 3,000 confirmed | 0 failures in 9,000 |
  | Auras that take the next of 3 players every 1 to 4 ticks (`CrowdFightTest`, `MultiTargetTest`) | confirmed | confirmed |

  Amid moving opponents no hand was owed more than 11.1 ticks. Around opponents that stand still (3,000 of the 9,000
  fights) a hand that takes the next one after every hit reached the limit in 101 fights, but never hit three of them
  within 10 ticks.
- Traces (corpus + project, 2026-12-06): none, legit or cheat, attacked 3 players within 10 ticks; the closest is Drip
  autoclicker 005 with 3 targets in 37 ticks. `CorpusTest` asserts 0 failures on every trace.
- Wanted: a legit FFA/teamfight trace with 3+ opponents close together.

## KillAuraN: smoothed turn onto a new target (2026-12-07)

AimH judges the turns towards the player attacked last, so the turn of a smoothed aura from its old target onto the
next one is invisible to it until the first hit on the new one, and KillAuraF only sees one-tick snaps. Code:
`SwitchAimCheck` (shares the run model `ShareRun` with AimH); unit tests `SpreadSwitchTest`.

- In combat (an attack within 20 ticks) and once KillAuraD knows the mouse step, every tracked player 1-6 blocks away
  other than the current target (at most 4 at a time) keeps its own run: each yaw turn that is one least-squares share
  `k` (0.05-0.95) of the angle left to that player, within one mouse step plus 0.01 degree, extends it (angles under 5
  degrees, turns away and 3+ idle ticks end it). A run of **5** that is followed within 10 ticks by an attack on that
  player fails the switch; every other switch (a new target while the last attack on the old one was at most 20 ticks
  ago) passes. A server rotation, riding, an unknown look or position clears all runs. Buffer as Aim (weight 1,
  threshold 3.5, decay 0.02). Alerts only, ban-vl 0.
- **High sensitivity (2026-12-22).** Amid several players a hand's sweep passes one of them at a fitting share now and
  then, the more often the coarser its mouse step. So a run counts only if its turns get smaller from the first to the
  last, by more than twice what one may be off by: an even sweep fits a share too when the step is coarse. And it weighs
  what AimH's does: full up to a step of 0.155 degrees (about 102 % sensitivity), `(0.155 / step)^2` of it above. One at
  a coarser step is only reported once others confirm it. Simulated fights (`AuraSimulation`, as for KillAuraM):

  | | Before | Now |
  |---|---|---|
  | Hands at 120-200 %, 36 fights of 5 minutes (`CrowdFightTest`) | 19 confirmed | 0 confirmed, none reported |
  | Hands with random settings, 3,000 fights of 5 minutes | 303 confirmed | 2 confirmed, both below 140 % |
  | Auras with a share of 0.1-0.5, fixed or drawn, at 50-200 %, 192 fights of 5 minutes | 166 confirmed | 146 confirmed |
  | The same auras, by AimH | 145 confirmed | 188 confirmed (its rule for the first tick of a turn, #408) |
  | The same auras, by either | 175 confirmed | 192 confirmed |

- Measured (2026-12-07): corpus + project traces hold only 45 judged switches (two-target Vape auras switch without
  rotating at all), **0 failures**. Simulated (`SpreadSwitchTest`, 40-degree switches rounded to whole mouse steps): a
  fixed share 0.3 fails and confirms; a share drawn from 0.28-0.32 each tick fails 1 of 6 switches (it fits one share
  only near the end of the turn, as with AimH); shares of 0.1-0.7 with 4 mouse counts of noise pass all 6.
- Also asked for and not built: "lock precision right after a switch". The legit traces land their first hit on a new
  target as close as 0.2 degrees from its centre after a 167-degree switch (`legit-player-lag-340ms`), so precision
  alone does not separate; the smoothing profile above does.
- Wanted: a smooth switch-aura trace (Slinky/Vape KillAura with rotations and switch mode) and a legit FFA trace.

## KillAuraD: rotations a mouse cannot make

**Mouse step.** Every frame turns the camera by whole multiples of `0.15 * f1` degrees, with
`f = sensitivity * 0.6 + 0.2` and `f1 = f * f * f * 8` (M5). The rotation between two flying packets is therefore a
whole number of steps (0.0096 degrees at 0% sensitivity, 0.6144 at 200%; up to 1.2 accepted for sensitivities set in
`options.txt`), up to the float rounding of each frame. An aura
that aims by computing the angle to its target sends arbitrary floats. `MouseStep` learns the player's step from pitch
changes outside combat (pitch is clamped to +-90 degrees, so its rounding stays tiny): the largest step that nearly
every one of the last 32 samples is a whole multiple of, refined by least squares, from 24 samples on. From 2026-12-06
(external review) a smaller step that is itself one of the samples and fits more of them wins: one single-step change
among 2-4-step ones (0.95 of 32 leaves one out) locked the estimate onto twice the step, which made every one-step
rotation ambiguous for KillAuraD. A stray fraction that is not itself a sample (a zoom) still leaves the larger step.

**Calm and combat.** Each tick's rotation is classified once the attacks of the following 20 ticks are known: combat if
an attack lies within 2 ticks, calm if none lies within 20. Only attacks on an entity the client knows (a tracked
player or mob) count (2026-12-20, review): a swing and a `C02` on an unknown id every 20 ticks made every tick combat,
so the sensitivity was never learnt and KillAuraD, AimG, AimK and AimL never judged (`OneFrameTest`
`attacksOnUnknownIdsDoNotHideTheSensitivity`). The server ignores such attacks. A rotation is on (whole steps on every usable axis), off,
or ambiguous (a whole number of half or third steps, which a wrong estimate would also produce; never off). An off calm
rotation means the camera is not driven by the mouse alone right now (cinematic camera, OptiFine zoom, a sensitivity
change, or an aura aiming before it attacks): the check disarms until 10 on-rotations were seen again.

**Runs.** Off combat rotations of at least one step are collected into a run; rotations in between (pauses in a fight)
neither join nor end it. A run is judged only after 4 on-rotations in a row followed it, so it is bounded on both sides
by plain mouse movement. It is dropped, not failed, if it has fewer than 6 usable angle changes, glides like a smoothed
camera (consecutive changes keep their direction), or is made of whole steps of another sensitivity (a zoom that
scales the mouse). A run that crosses a server-set rotation (any `S08`, respawn), spectator mode or a change of the
learned step is dropped too. A fight that goes on for 200 ticks (10 s) without plain mouse movement is judged at that
point and a new run starts. A failed run is one failure, however many rotations it holds; passes are the on-rotations
in combat while armed.

Pitch is the main axis. Yaw is used only while its magnitude keeps float rounding below an eighth of a step (yaw is
unbounded; at 3,000,000 degrees one float ulp is 0.25 degrees). Pitch within 15 degrees of +-90 is not used, since a
frame inside the tick may have been clamped.

## KillAuraE: attacks while blocking (2026-11-17)

`Minecraft.runTick` handles the mouse at the start of a tick. While an item is in use (sword block, bow, food) it
sends `C07 RELEASE_USE_ITEM` if the use key is up and then **drops every attack click of that tick**. Otherwise it
handles the attack clicks first (`clickMouse`: `C0A`, `C02`) and the use clicks after them (`rightClickMouse`: `C08`).
So a 1.8.9 client never sends:

- a release and an attack in the same tick (either order): the release tick drops the clicks;
- a `C08` (item use or block click) before an attack in the same tick;
- an attack while a use (sword block, bow draw, eating, drinking) from an earlier tick is still going.

The last needs to know that the use is still going. It starts with a `C08` (face 255) whose item the server knows to
be a sword, a bow, food or a potion (`traceItemUse`). Food and potions also end without a client packet when finished
(see 2026-12-22 below). It ends with a release, a slot change, from 1.9 a window click that may move the stack in hand
(which ends the use without a packet) or any server packet that may replace the stack in hand (`S2F`, `S30`, `S09`, death,
respawn) once the client may have processed it. The sword loses durability on every hit, so a hit is followed by an
`S2F`: a block sent before the client processed such a packet (it answered no transaction written after it yet) is not
judged either, because that packet ends it on the client. The sword block fix (`mitigation.sword-block-fix`) also ends
blocks with an `S2F`.

**Review (2026-12-20, red team).** Two ways to keep a block invisible, each with a unit test in `AutoBlockTest` that
failed on the old code, and the same in AutoBlockA, KillAuraJ and BadPacketsG (they share the model):

- *Any window click ended the use.* One click on a slot the sword is not in, or in a window the server never opened
  (it ignores such a click), made the rest of the block unjudged. A sword or bow is a stack of one, so only a click on
  the hotbar slot in hand (window 0, slot 36 + held slot) or a number-key swap with that slot (mode 2, button = held
  slot) can move it; any other window was opened with an `S30`, which ends the use already
  (`PlayerContext.handClicksThisTick`). Simulated AutoBlock (hold the block, hit every 2-4 ticks, one such click per
  block): KillAuraE 996 failures without the click, 0 with it; now 996 with it too.
- *The server's slot update ended the use when it was written.* The durability `S2F` after every hit dropped the block
  a round trip before the client could have processed it, so with a breakable sword the attacks after the first one
  were never judged (same simulation at 150 ms: 0 failures). The use now goes on until the client answered the
  transaction written before that packet (until then it surely has not processed it), and a `C08` while a use surely
  goes on does not replace it. Same simulation: 7 failures (the hit inside each round trip).

Measured after the change: `CorpusTest` (238) and `SimulatorTest` (corpus, archive, synthetic) unchanged, 0 new
failures.

**Eating and drinking (2026-12-22, #323).** Until then an aura could hit through a golden apple: only blocks and bows
were judged. The server ends a meal itself, 32 ticks after it handled the `C08`, and only then writes `S19`, so a client
that has answered at most 30 transactions written after the `C08` (at least one per server tick) surely still eats, at
any ping or server lag; the bound NoSlow and PredictionA use. An attack or right click on a player (KillAuraJ) in that
time fails as during a block. Red team (`aura-eating-40ms/-250ms`): 48-65 attacks a minute passed every check before,
0 after (`aura-blocking` was 0 already). 0 failures on the corpus and the archive (the fuzzer's client does not eat).

**A use that only looks over (2026-12-22, #323).** The server keeps a use going until its own player tick finds another
stack in hand; what ends it in the model but not there hid every attack that followed:

- *A click on the slot in hand.* A mode 3 click does nothing in survival, but it counted as "may have moved the sword".
  Up to 1.8.9 no such click exists during a use: the inventory key opens `GuiInventory` in the key loop of `runTick`,
  `setIngameNotInFocus` lets every key go, and the item-use part of the same tick, which runs behind that screen too
  (`allowUserInput`), sends `C07` RELEASE because the use key is up. Read in the 1.8.9 and 1.7.10 clients. The click no
  longer ends a use there (KillAuraE/J, AutoBlockA, BadPacketsG). 1.9+ clients keep the old rule for clicks that can
  move the stack; a mode 3 click never does.
- *A slot change out and back in one server tick, or a resent inventory, during a meal.* Both end the client's meal, not
  the server's. The packets are vanilla, so the proof is the server's: its own flag byte (`S1C` to the player itself,
  bit 16) still says "using" 6 transactions and 6 client ticks after the client's meal ended, with no `C08` since. A
  legit player can get there (a slot flicked out and back within 50 ms, or the use key let go within 4 ticks after a
  plugin's `updateInventory`), but not at most meals: attacks fail from the 3rd such meal on, while they are at least
  half of the meals (counted per meal of the server that lasted 10 transactions, the last 32). Not needed for sword
  blocks: `mitigation.sword-block-fix` ends those at the first hit.
- *Fewer than half of the meals* flag nobody, but gain nothing either: `mitigation.item-use-fix` ends the server's meal
  at the first hit that lands in it ([Inventory](inventory.md#item-use-fix-mitigationitem-use-fix)).

Red team (`aura-blocking-click`, `aura-eating-click`, `-swap`, `-resync`, 40 and 250 ms), attacks per minute that pass
every check: 60-114 → 0 with the click, 35-38 → 8-9 with the slot change, 87-95 → 3 with the resent inventory. Those
rest only pass the checks: with the item use fix (default) no meal with a landed hit in it is ever finished.
Corpus and archive: 0 failures; only 7 of their meals carry the server's
flag byte (recorded from 2026-12-19), none looked over early, so this rule still needs traces with eating.

Creative mode (2026-11-17): only the two same-tick rules are judged. The creative client replaces the stack in hand
itself (pick block, creative inventory, `C10`), which ends a block without a packet; alfa in gmc failed KillAuraE x95
while block-hitting ("sword bug").

What it catches: "vanilla" AutoBlock (block and keep attacking), and "packet"/"interact" AutoBlock that releases,
attacks and blocks again within one tick. An AutoBlock that releases a tick earlier and blocks after the attack is
what a block-hitting human does and passes; it only looks like blocking.

Measured: all 103 corpus traces and all 136 traces in `/mnt/project-files/traces` (legit block-hitting included:
570+ attack-then-block ticks, 300+ uses with item records): **0 failures**. No trace with AutoBlock exists yet. Exact,
so `margin` is unused; new check: alerts and `violations.log`, ban-vl 0, until a live or recorded AutoBlock confirms
it. Unit tests: `AutoBlockTest`.

## KillAuraF: snap onto a player (2026-11-18)

An aura that rotates computes the yaw to its target with `atan2` and sends it in one tick, then holds it. A mouse
flick of 15+ degrees takes several ticks (it speeds up and slows down) and ends degrees off the target's centre.
A turn fails if

- the yaw changes by at least 15 degrees between two flying packets,
- the yaw after it is within 0.15 degrees (minus `margin`) of the horizontal direction to a player's centre, measured
  from both eye positions of the tick to every candidate position the client may show the player at, 1-6 blocks away,
- the camera stays on the player: each next tick rotates by at most 1 degree (yaw and pitch together) or lands within
  0.15 degrees (minus `margin`) of the same player's centre again (an aura that keeps tracking a strafing target), and
- the player attacked that player in the turn tick or in one of the next 3 ticks it stays on (before 2026-12-20: the
  turn tick or the next one, and only a settle of 1 degree; until the aim review of 2026-12-20 any attack counted, also
  one on another entity).

Not judged: ticks with a server-set rotation (`S08`, respawn), spans that are not judged (spectator, camera elsewhere),
unknown look or position, riding. Each judged turn is a pass or one failure (weight 2); threshold 3.5 and decay 0.05,
so a second snap within 10 judged turns is confirmed. New check: alerts and `violations.log`, ban-vl 0.

**Measured.** 143 traces (corpus and `/mnt/project-files/traces`, legit and every non-aim cheat, 4,353 judged
turns): **0 failures**. The closest human landing among big turns that stopped dead was 0.18 degrees off (window
0.15). `killaura-snap-alfa-01` (filed as `autoclicker-held-alfa-01`, alfa) holds a rotating aura nothing else caught:
snaps of 37-110 degrees landing 0.003-0.09 degrees off the centre and settling with sub-step changes: 3 of 21 judged
turns fail, 2 confirmed. Unit tests: `SnapTest`.

**Review (2026-12-20).** Three ways around the old rule, each with a unit test in `SnapEvasionTest`: a pitch nudge of
1.2 degrees after the snap (settle over 1), an aura that keeps re-aiming at the centre while the player strafes (6-7
degrees a tick), and an attack two ticks after the snap. All three fail now. Measured again on corpus, archive and
project traces: the same 3 failures on `killaura-snap-alfa-01`, 0 elsewhere.

**External aim review (2026-12-20).** The attack must be on the player the snap landed on (an aura attacks the target
it aims at; a hand that flicks across one player while hitting another is not a snap onto it). Corpus, archive and the
simulator's synthetic patterns flag exactly as before. Unit test `SnapTest.snapOntoOnePlayerWhileAttackingAnotherPasses`.

**End crystals (2026-12-22).** For 1.9+ clients an end crystal counts like a player: a turn of 15+ degrees in one tick
onto its centre, then the attack on it. `SnapTest.snapOntoAnEndCrystalFailsFor19Only`.

**Weight on jittery lines (2026-12-23).** The closest of the target's candidate positions counts, and on a line with
jitter or loss they lie apart, so their windows together cover degrees instead of 0.3. Over 53,650 judged turns of the
synthetic legit fights the share that ends in a window grows with the angle covered: 0.3 % at one or two windows, 1.1 %
at 6-8, 2.1 % at 12-20, 3.2 % at 20-40. A 1.8.9 bot (80 ms, 35 ms jitter, 2 % loss) had two such failures within ten
turns, both right after a burst: confirmed. A failure now weighs `2 * min(1, 4 / windows covered)`: with up to 4 windows
(two candidates from two eye positions) nothing changes, beyond that an aura needs a few more snaps, and it keeps
snapping. `SnapTest.snapOntoOneOfManyCandidatesWeighsLess`.

**What it does not catch.** An aura that turns over several ticks (smoothing), aims at a random point of the hitbox,
or never rotates (Vape KillAura as recorded here; HitboxA catches its misses).

## KillAuraG: silent aim (2026-11-21)

**Rule.** The rotation of one tick jumps 20+ degrees onto the attacked player, an attack comes in that tick (pre aura:
`C02` before the tick's flying packet) or the next (post aura: after it), and the rotation comes back within `margin`
(5) degrees of where the camera was: the next tick, or after up to 2 more ticks held within 1 degree of the jumped
rotation. Where the camera was is the rotation before the jump, or, if the camera turned at most 10 degrees (each axis)
in the tick before the jump and the jump left that path by 20+ degrees, the point that turn carried on would reach (the
return then also 20+ degrees from the jumped rotation). The target is the first player of the tick's attacks that the
client knows: an attack on an unknown id or a player the client has not spawned (the server ignores it) does not count. "Onto" means: the jumped yaw lies inside the target's hitbox seen
from the eye (half-width 0.4 incl. the 0.1 border, target 1-6 blocks away horizontally) and is at least 10 degrees
closer to the target than the yaw before. A silent aura sends the target's rotation only for the attack while the
camera stays where the player holds it; a hand that flicks onto a player and away again lands somewhere else. A legit
hit-flick turns away from the target (KnockbackDisplace), so it is not judged.

**Not judged:** ticks with a server rotation, riding, spectator, camera on another entity, unknown target.

**Measured (all 145 uploaded traces + corpus, 2026-11-21):** 639 jumps onto an attacked target judged, **0 failures**.
The closest legit return after such a jump is 11.6 degrees (delta002 hit-flick); a 28-degree jump with a 0.3-degree
return in `legit-highping-200ms-25min` was at 0.2 blocks (yaw meaningless), now excluded by the 1-block minimum.
Simulated: `SilentAimTest` (pre and post aura fail; hit-flicks, flicks that stay and flicks that return 15+ degrees
pass). No silent-aura cheat trace yet.

**Review (2026-12-20).** Three ways around the old rule, each with a unit test in `SnapEvasionTest`: a silent rotation
held one extra tick, silent aim while the camera keeps turning (the return lands on the moved camera), and a swing +
attack on an unknown entity id first in the tick (the target became unknown, nothing was judged). All three fail now.
The path of a fast turn is not followed: a hand sweeping 48 and then 97 degrees onto a target and staying there lands
1.7 degrees from the sweep's extrapolation (`killaura-aimassist-lag75`, twice). With the 10-degree limit and the 20-degree
return the closest legit return on all corpus, archive and project traces is again 11.6 degrees, 0 failures.

**Margin 5 (2026-12-20, review).** At 2 an aura that returned 3 degrees off the camera passed; the closest legit
return is 11.6 degrees, so 5 keeps more than half of that gap (`SilentAimTest` `returnWithinFiveDegreesFails`). The old
standard 2 is in `RETIRED_DEFAULTS`.

**End crystals (1.9+, 2026-12-22).** An end crystal the client hits counts like a player, its box 2 blocks wide: a
crystal aura shows the server a look at the crystal only for the tick of the hit, however long it waits and however
roughly it aims. `CrystalSimulation`: an aura with 3-6 ticks before every click, one degree off, is confirmed in 40 of 40
fights, 7 s (median) after the start; hands that fight with crystals 0 of 1,580, also hands that flick between two blocks
up to five times a second (at most 13 single failures in 3,195 turns onto a crystal). Aimed by the hands fitted to real
players (`HumanHand`), up to two flicks a second: 0 of 900, 13 single failures in 8,062 turns. No real trace yet.
`SnapTest`, `sim19-crystalaura-inexact`, `sim19-legit-crystal-flick`, `sim19-legit-crystal-human`.

**Buffer.** A failure weighs 2, threshold 2.5: the second is confirmed. Alerts only, ban-vl 0. Bypassed by an aura that
keeps the rotation on the target (KillAuraF/D), returns more than 5 degrees off the camera, turns back slowly or over 3+ ticks, or jumps mostly in pitch (the gain
onto the target is measured in yaw: a camera at the floor with the yaw already within 10 degrees of the target).

## AimAssist: what the traces show (2026-11-18)

Vape AimAssist (`aimassist-vape-adaptive-closest`, `killaura-vape-angle25-aimassist`) moves the camera in whole
mouse steps (KillAuraD cannot see it) and pulls gently. Measured against 90+ traces of human aim (combat ticks only):
median aim error 1.7-2.3 degrees vs 2.9-12 for humans, and up to 17 rotating ticks within 0.1 degrees of the centre
per 40 ticks vs at most 7 for humans. Both separations vanish once ticks where the target stands still are left out
(a human micro-adjusting on a still target looks the same), and the lag of corrections (aim error to next turn) is the
same as a human's. No AimAssist check is built: none of these separates it from legit play without false flags. More
AimAssist traces (other clients, Simple/Center modes, moving targets) are needed. The research dump
`RotationDumpTest` (`-Drotdump=<dir> -Drotdump.out=<dir>`) writes the per-tick look, eye and nearest target.

### Three more aim ideas tested (2026-11-19), none built

- **Reaction time** (target strafe reversal to the player's yaw turning back): legit players are as fast as an aura
  would be. Across 33 traces with 10+ reversals the median lag was 1-5 ticks, 7 legit traces at 1 tick and up to 72 %
  of reversals answered within a tick (strafe duels are rhythmic and anticipated). No separation.
- **Same computed aim point** (pitch equal to `atan2` towards a fixed height on the target, tick after tick): the alfa
  aura aims 1.52 blocks above the target's feet every time (snaps at 2.8, 2.3 and 1.1 blocks, within 0.001). Over
  pitch changes with the yaw on the target: 6 matches within 0.001 in 17 s vs at most 1 per legit trace. The matches
  are the snaps KillAuraF already fails, and one aura trace is too little to set a limit for a client that aims at
  another height.
- **Exponential approach** (a constant share of the remaining angle per tick): no trace holds an aura that turns
  smoothly, so nothing can be measured. Needs Slinky KillAura "smooth" traces (wish list S5/S6).

## KillAuraH: Movement fix (2026-11-22)

A silent aura sends rotations the camera does not have. So that the player still walks where the camera points,
"Movement fix" (MoveFix, LiquidBounce/Vape and others) rotates the WASD input by the difference and takes the closest of the 8
key directions. The server sees the keys (PredictionA proves them relative to the sent yaw), and in every tick the
world direction of the walk (`yaw + key angle`) is within 22.5° of one direction I, the camera's, which a mouse only turns
gradually.

`MoveFixTracker`:
- Keys are only used from strict ticks that landed exactly without block contact, without a tie and without liquid or
  ladder (`MovementPredictor.certainKeys`).
- Between two key changes every tick narrows the interval of possible I (`world direction ±22.5°`, widened 1° per tick
  for the camera).
- A key change **fits** when an I in the interval lies within 22.5° of the new keys' direction and at least
  26.5° (22.5 + 4) from the old keys' direction after this tick's yaw. This means the yaw has turned the old
  keys out of their sector.
- A player who changes keys with a still yaw stands exactly on the edge and therefore does not fit. Neither does a
  strafe change (A↔D), and the same goes for keys held while the yaw turns more than 45°.
- 11 fitting out of the last 16 key changes give a failure (12 until 2026-12-04, 9 until 2026-12-20). Each failure adds 1, and each change that does not
  fit subtracts 0.1. It is confirmed at 2.5, i.e. after three failures. Alerts only (ban-vl 0).

**Measured:**
- Simulator (`MovementPredictorTest.moveFixIsSeen`): aura yaw with sweeps and snaps, MoveFix keys, the player's own
  key changes every ~8 ticks. Result: 83 failures over 10 seeds, up to 14 of 16 fitting.
- Legit client in the simulator (40 seeds, yaw random walk 15°/tick, random keys): at most 5 of 16 and 0 failures.
- Traces: only ticks with blocks give certain keys, so the numbers are small. 56 legit traces gave 55 key changes, of which 5
  fit, and at most 2 of 16. All 255 traces give 0 failures, and no trace is above 6 of 16.

- Live test 2026-12-20: a legit player strafing in a fight reached 9 of 16 (the replay of the 30 s trace, which
  starts later than the live session, shows 7 of 20 changes fitting). NEED raised to 11; the simulator's MoveFix aura
  still gives 199 failures over 10 seeds (up to 14 of 16).

**Known limitations and false positive risks:**
- No MoveFix trace yet. Wanted: Vape/LiquidBounce/Raven KillAura with "Movement fix"/"Move fix" enabled and
  WASD strafing in a fight (preferably over 2 minutes with blocks in the trace), plus a legit PvP trace with blocks.
- A legit player who systematically changes keys exactly against their own fast turns would fit. This is not seen in
  data, but is the reason for the 9 of 16.

**Tightened 2026-12-04 (12 -> 9 of 16).** Legit max is 4/16 in the simulator (40 seeds) and 6/16 on all traces, so 9
is 3 above. Simulator MoveFix: 83 -> 594 failures over 10 seeds. 0 new flags on any trace.
- An aura that also turns the camera (not silent) has nothing to hide and is not caught here.

**Only in fights (2026-12-11).** Key changes count only within 40 client ticks (2 s) of an attack; outside that the
keys are treated as unknown. A silent aura's rotations differ from the camera only while it has a target, so this loses
nothing it is meant for. The simulated legit 1.8.9 client (`MovementSimulationTest`, 6000 ticks, no combat) reached
9 of 16 in 1 of 200 seeds (seed 133): W+strafe to W while turning the camera toward the walk, repeated. With the gate:
0 of 200 (regression test `walkingWithoutFightsIsNoMoveFix`).

## KillAuraI: triggerbot (2026-11-22)

A triggerbot (or an aura without rotations) clicks only while the crosshair is on a player. A human keeps clicking
while the target slips out of the crosshair and swings into the air now and then.

- **Miss** is exact: the client sends `C02` with its `C0A` only when its own mouse-over is a player, so a click (as
  counted for AutoClicker) without an attack is a click on nothing.
- **Crosshair state** is the client's mouse-over at the start of each tick (where that tick's clicks look): from the
  eye at the end of the previous tick, against every candidate box of every tracked player then (grown by the
  collision border and the branch radius), with the tick's own pitch and **either yaw** (T6: vanilla aims with the
  previous tick's yaw, a mouse delay fix with the tick's own). "Next to" = eye within 3.0 of a box, "on" = either ray
  enters a box within 3.0. Off means off under both, so a crosshair that slips out for one tick and is back in the
  next is never off (until 2026-12-19: the previous tick's yaw and pitch only).
- Over the last 50 clicks next to a player (within 20 s): **0 misses** while the crosshair left every player at least
  `margin` (3) times and was off for 5+ ticks fails, at most every 10 clicks. Weight 1, threshold 2.5. Alerts only.
- Not judged: spectator, camera on another entity, riding, ticks with a server-set rotation.
- **Exit only while clicking** (2026-11-23): a span off the crosshair counts (exit and its off ticks) only if a click
  came during it (an aura's hit there, or a miss that ends the streak anyway), or the last click came at most 3 ticks
  before it left and the next at most 3 ticks after it came back. A player who stops clicking, looks around and starts
  again on the target paused. Known false positive it removes: alfa with an autoclicker, jumping and hitting an NPC
  (a still target) in bursts, "left it 4 times (39 ticks off)". The same rule with no gap limit gives the old result
  on every trace; with 3 ticks every confirmed detection stays (snap aura 8 -> 7 failures, Drip backtrack newkb 2 -> 1,
  Vape KeepSprint 0.7 (not reset-off) 1 -> 0, never confirmed). 0 legit failures before and after.

Measured (all corpus + 146 project traces): humans had 50 hits in a row only on still targets
(Charli/alfa velocity tests, `legit-highping`): the crosshair left the target at most 2 times, at most 3 ticks off.
Every other human window of 50 clicks has a miss (miss share 15-55 %). Fails: Vape KillAura 360/wall/2 targets/
low angle, the alfa aura batch and snap aura, KillAura AimAssist lag75, Hitbox Vape lag75, Vape AimAssist adaptive
(pending trace, nothing else catches it), Vape KeepSprint 0.7 traces and Drip backtrack newkb (clicker set to only
click on target). 0 legit failures.

**Both yaw interpretations (2026-12-19).** Live false positive: alfa (legit, Lunar, 14 ms) at 15-16 CPS, "50 clicks
next to a player in 3.2 s all hit, while the crosshair left it 3 times (6 ticks off)". With a mouse delay fix the click
in the tick after a slip aims with that tick's yaw, which is back on the player; the old estimate judged it with the
previous tick's yaw, so every one-tick slip at high CPS became an exit with an off-target hit. Measured (corpus +
archive + project traces, margin lowered to 1 to see every all-hit window): alfa's Drip backtrack newkb trace (3 exits,
11 ticks off) and Vape KeepSprint 0.7 reset-off (3 exits, 20 ticks off) no longer reach a failure; Vape KillAura 360
(10 -> 8), 2 targets (5 -> 3), low angle 16/180 ms (2, 4), wall (5), KillAura AimAssist lag75 (8 -> 5), Hitbox Vape
lag75 (3) still fail. Lost: the snap aura (7 -> 0; a snap onto the target in the tick of the hit is what a Lunar
hand's flick looks like; AimI, KillAuraF, AimE catch it), Vape AimAssist angle 25 and adaptive (1 -> 0, never
confirmed; the assist pulls the live yaw back on before the click). Red team `aim-smoothing-mouse`: hole unchanged
(0.826, caught at 0.841 by KillAuraI). Legit: 0 failures before and after.

**Misses on target (2026-12-06, review B7).** A triggerbot can inject misses (swings without an attack) so that no
window of 50 is miss-free. Its misses still come only while the crosshair is on a player; a human's come when the
target slips out. Second rule: the last 100 clicks next to a player (within 40 s) had **not one click while the
crosshair was off every player**, although it left at least `margin` (3) times while clicking, 5+ ticks off. Same
buffer, at most every 10 clicks. Measured on all corpus + project traces with only 1 exit required: legit 0 windows
(every human window with an exit has an off-target click); only the Vape 2-targets aura and alfa aura test 2 reach it.
`TriggerTest`: a bot that clicks only on target and swings into the air every 7th click fails; the same with one late
off-target click every 40 ticks passes.

**Expected clicks off target (2026-12-20).** Live-test false positive on the scripted legit `VeloHitter` (about 8
clicks a second, 10 misses on target per 100 clicks): "100 clicks next to a player in 12.5 s, none while the crosshair
was off it, though it left 4 times (9 ticks off)". At its own rate (100 clicks in 250 ticks) the 9 ticks off hold 3.6
clicks on average, so none there happens by chance in about 1 window of 40 (Poisson); a run of many sliding windows
reaches that now and then (it passed on the rerun). The second rule now also needs the window's click rate times its
ticks off to be at least **8** (below 1 in 3,000 by chance). In the simulator only synthetic network patterns
(outside KillAura's scope, expected 0.9-2.4) reached rule 2, and they no longer do; no real trace reached it at margin 3
before or after, so the corpus and simulator baseline are unchanged. The first rule (all 50 clicks hit) keeps its evidence in the misses: a
human misses 15-55 % of clicks. `TriggerTest.handWhoseClicksMissAFewShortSlipsPasses` replays the bot's pattern (4 slips,
8 ticks off, 3.2 expected) and failed before.

**Expected clicks in the first rule (2026-12-21, issue #191).** The live test flaked again on the same bot, now on
the first rule: "50 clicks next to a player in 5.8 s all hit, while the crosshair left it 3 times (6 ticks off)". At
its rate (50 clicks in 116 ticks) the 6 ticks off hold 2.6 clicks on average; with no misses on target in that stretch
nothing else was evidence. The first rule now needs either a click that **hit while the crosshair was off** every
player (an aura's own evidence, as before) or, with none there, the same **8** expected clicks as the second rule.
Measured on all corpus, archive and project traces at margin 3 and 2: every first-rule window has 2-47 hits while off
(Vape KillAura 360, 2 targets, low angle 16/180 ms, wall, AimAssist lag75, Hitbox lag75 and the alfa batch), so no
detection moves and the simulator baseline is unchanged. `TriggerTest`'s synthetic triggerbots expect 17-24 clicks off
target; `handWhoseClicksAllHitAndMissAFewShortSlipsPasses` replays the bot (3 slips, 6 ticks off, 2.5 expected) and
failed before.

**Clicks on blocks (2026-12-22, issue #393).** A click with the crosshair on a block sends a swing and a `C07 START`,
and its swing counts as digging, so a miss that landed on the floor or on a wall behind the opponent was no miss here.
Packet fuzzer, seed 5740 (1.8.9): a hand that clicks through every slip was confirmed, "50 clicks next to a player in
12.7 s all hit, while the crosshair left it 4 times (69 ticks off, 13.6 clicks expected there, none came)", with about
20 clicks on blocks in those ticks. A tick with a `START` next to a player is now one click that missed. No detection
moves on the corpus and the simulator baseline. `TriggerTest.humanWhoseMissesHitAWallPasses` failed before. Over 12,000
seeds KillAuraI failed on 11 before and on none now (#336); a triggerbot over a floor still fails (`TriggerTest`).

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

No real triggerbot trace yet: wanted is Vape/Slinky/Drip "TriggerBot" (or AutoClicker "only on entity") in a 1v1
where the opponent strafes, plus a legit trace of fast, accurate clicking against a strafing opponent.

## KillAuraJ: right clicks a vanilla client cannot send (2026-11-22)

Many auras block-hit for the player ("AutoBlock"). The "interact" modes imitate a vanilla right click on the target
before the `C08` block, so the server sees an entity right click, but they build the `C02` packets themselves. In
1.8.9 a right click on an entity comes only from `Minecraft.rightClickMouse` (T10, T11 in
`docs/reference/client-1.8.9.md`):

1. `C02 INTERACT_AT` with the hit point of the tick's mouse-over relative to the entity, and **directly after it**
   `C02 INTERACT` on the same entity (a player's `interactAt` returns false). The client sends both from its main
   thread in one method; only a keep-alive answer (`C00`, sent from the network thread) can land between them.
2. The hit point is where the look ray met the player's box grown by the collision border, so it lies **on the
   surface** of the box x, z in [-0.4, 0.4], y in [-0.1, 1.9] (relative to the player), or of the shrunk box of a dying or
   sleeping player (x, z in [-0.2, 0.2], y in [-0.1, 0.3]). Exact up to float rounding (tolerance 1e-4). The rule
   needs no model of where the client saw the player: the point is relative to it. Since 2026-12-20 only a **made-up**
   point fails it: not a finite number, inside the box off both surfaces, or farther outside than any box reaches
   (3.0). A point outside the box on some box's surface is a ray-traced bigger box (HitboxD) or a box moved closer
   (Reach module, ReachD), judged there: a reach cheat with block-hits raised KillAuraJ on every block-hit (build 147).
   An interior point is not made up either while the attacker's eye may be inside a box moved towards it (its ray
   leaves through the far face, inside the vanilla box).
   On a modern server the box is the target's own, from the pose and scale the server stated: inside it, a point must
   lie on that box's surface. While a change of either is in flight only a point outside every box is made up
   (2026-12-22, found by the fuzzer: a right click on a player scaled below 1 failed).
3. `rightClickMouse` is not called while an item is in use, nor in a tick that releases one (the same rule as
   KillAuraE for attacks). Two right clicks in one tick after a `C08` are vanilla (two presses of the use key).

A right click fails when its INTERACT has no INTERACT_AT on the same entity directly before it, an INTERACT_AT on a
tracked player has no INTERACT directly after it (any packet but a keep-alive between them counts), the hit point is
off both boxes, it came in the tick of a release, or while a use (from 2026-12-22 also eating and drinking) from an
earlier tick surely goes on (KillAuraE's model: not in creative, no click that may have moved the stack in hand, no server packet the client may
have processed that replaced it). Known
aura habits it catches: the target's absolute position as the hit point (LiquidBounce-style `positionVector`), `(0, 0,
0)` or the eye point (inside the box), INTERACT alone, or INTERACT_AT alone. An aura that ray-traces its own hit
point and sends both packets in order, outside a block, passes by construction.

Entities that are not tracked players (villagers, armor stands, whose `interactAt` may end the click) are held only
to rule 1 for INTERACT. The use rules are skipped in spectator mode and while the camera may be on another entity;
the packet rules hold there too. Each failure has magnitude 1 (weight 2), threshold 2.5: the second is confirmed.
Alerts only, ban-vl 0; `mitigate` cancels hits after a confirmed violation, like the other combat checks.

**Measured:** traces recorded before 2026-11-22 hold no right clicks on entities, so only unit tests judge it: vanilla
block-hit loops, keep-alive between the pair, two right clicks in one tick and the shrunk box pass; the absolute
position, `(0, 0, 0)`, the eye point, lone packets, a swing between the pair, a right click while blocking and one in
a release tick fail. A property test casts 200,000 random rays (eyes outside and inside the box, coordinates up to
29 million) through 1.8.9's `calculateIntercept` and every float hit point is on the box. 0 failures on every corpus
trace (nothing to judge). Traces now record `C02` INTERACT/INTERACT_AT, so the next legit block-hit trace checks it on
real traffic. Wanted: a legit trace with lots of block-hitting while the crosshair is on the opponent, and AutoBlock
traces (Vape, Slinky, Drip, Raven/LiquidBounce-style clients) with the "interact" or "packet" modes.

## KillAuraK: the bait (2026-11-23)

A different kind of check: instead of reading what the client sends, the server asks it a question only an aura
answers. A 1.8.9 client attacks only what its crosshair is on (`objectMouseOver`, the ray from the eye along the
look), so a player must first turn the view onto an entity before it can hit it. A 360-degree aura picks targets from
the world's entity list, turns its packets onto the closest one and hits it, wherever it is.

**The bait.** When a player hits another player and KillAuraK is enabled, at most every 15-30 s (random) and 2-10
ticks after the hit, the server shows only that player a fake player 2.2 blocks straight behind them
(`AuraBaitService`): a tab-list entry and a spawn, both removed again after 3 ticks. The packets are written
silently, so neither this plugin's checks, the trace nor other plugins see them. The server does not know the bait:
`InboundBridge` drops every attack and right click on it before the checks and the server.

**Looks like a player (2026-12-22).** Most auras have an "AntiBot" that leaves out what no real player looks like. Until
then the bait had a random entity id above a billion, a name of random characters, no skin, no armor and no move, so
LiquidBounce legacy's AntiBot left it out on two of its default settings, and no aura behind one hit it. Now it is shown
as the player being fought would be:

| An AntiBot asks for (default: LiquidBounce legacy's) | The bait |
|---|---|
| an entity id a server hands out (default) | the next one of the server's own counter, so no real entity gets it |
| a move on the ground (default) | appears 0.2 blocks further back and takes one step up to its place |
| a tab-list entry with the same name (default), a ping | the opponent's ping; a name as players pick them, that nobody online has |
| armor, an item in the hand | what the opponent wears and holds, as Anti-ESP shows it |
| an arm swing | one, as it appears |
| health of at most 20 | 2-8, so an aura that goes for the weakest picks it too |
| a skin | the opponent's |

Without a fight (`/ac probe`) it wears iron and the tested player's own skin. The live test's `Cheat360Aura` hits
only what such an AntiBot lets through. It found that none of our fake players had ever worn anything on 1.8.8: the
conversion of the items failed there without a word (2026-12-23, fixed for KillAuraL's clone too).

**The rule** (`AuraBaitChecks`). Every client tick from the spawn until the attack (or until 2 s after the removal,
which travels with the ping) records the angle between the look (vanilla look vector) and the direction from the eye
to the middle of the bait's box; the look the server had when it wrote the spawn counts as the tick before the first.
An attack that comes before any tick is judged on that look alone: on a ping under 50 ms an aura that takes the bait at
once hits it before its next flying packet, so that look is still the one of its last tick. Until 2026-12-23 those hits
were left out for 1.8.9 clients, at the live test's 9 ms nearly all of them. An attack on the bait fails

- **behind** (+1): the angle was at least **90 degrees** on every tick and at least **120 degrees** on the last tick
  before the attack. The click comes from a frame at most one tick after that tick, so a hand would have to flick
  100+ degrees in under 50 ms onto a player it never saw. Catches auras without rotations and auras that hit before
  they send the turn.
- **snap** (+0.5): at least 90 degrees on every tick but the last and under 90 on the last: the view found the bait in
  its first tick in view and the hit came in the next tick, under about 100 ms after a player it never saw appeared.
  Catches auras that send the turn first (most silent auras). Half weight, because a hand that flicks around while
  clicking can land on it by chance.

A player who has the bait in view on any tick before the last is never judged (turning around, seeing it and hitting
it is legit). One judgement per bait; each bait shown and not hit takes 0.25 off; threshold 2.5: the third bait hit
from behind, or the fifth snap, is confirmed. At the fastest cooldown that is 45 s to 75 s of fighting. Alerts only,
ban-vl 0.

**Off by default** (`KillAuraK.enabled: false`): it sends the client a fake player, which shows for 3 ticks in the
tab list and may be noticed. Turn it on in `config.yml` or the menu.

**Limits.** An aura with a field-of-view limit (under about 240 degrees), or an "AntiBot" that ignores players for some
seconds after they spawn, never hits the bait: no failure, only no detection. An aura that turns onto the bait and
waits a tick before hitting it is not caught here (KillAuraF/G judge that snap). A player looking almost straight down
has the bait under 90 degrees from the start and is never judged.

**Known false positives:** the hit needs the bait under the crosshair, so none come from rendering. A hand that spins
120+ degrees in one tick and clicks exactly on the bait fails behind once; one that flicks around (to an opponent
behind it) while spam-clicking and lands on the bait fails snap at half weight. Three behind or five snaps without
decay are not plausible for a hand.

**Measured:** unit tests only (`AuraBaitChecksTest`): three hits from behind confirm, five snaps confirm (also a snap in
the first tick, against the look at the spawn), a hit before any tick fails when the bait stood behind the look at the
spawn; turning to the bait first, a snap with a tick in view before the hit, a last tick only 100 degrees off, a bait in
view at the spawn, an unknown look and a disabled check never fail; one judgement per bait, the late window and decay. No
trace holds a bait (the packets are silent). The live test's `Cheat360Aura` counts the baits it hits and those its
AntiBot leaves out. Wanted: a live test with Vape/Drip/Raven KillAura (360 FOV) and a legit fight with the bait on.

**1.9+ clients (2026-12-22, only flags).** The same two rules, over every eye height the release and pose allow (sneaking
1.27 from 1.14, swimming 0.4 from 1.13 while it may sprint): behind and snap count only when all agree. Up to 1.21.1 a
tick without a move or a turn sends no flying packet: the last reported look still stands then, also when none came since
the bait appeared (behind is judged as usual), but a snap counts only if no such tick can lie between the turn and the
click (`PlayerContext.skippedSince`), or the hand had the bait in view for longer.

## KillAuraL: the guard clone (2026-11-29)

Built for Prison servers: prisoners gang up on a guard (often 30 players in one chunk), the last hit gives the guard
kill, and cheaters run a kill aura with friends set to everyone but the guards, a FOV limit and lowest-health
targeting. KillAuraK's bait behind the back never gets picked by such an aura (outside the FOV).

**The clone** (`GuardCloneService`). When a player hits a guard (a player with one of
`guard-clone.guard-permissions`, registered default false so ops are not guards) and KillAuraL is enabled, the server
shows only that player a packet-only copy of the guard: same armor and held item (stripped like Anti-ESP strips them
when it is on; on 1.8.8 only from 2026-12-23, it wore nothing before), the guard's sneak, sprint and block flags, and a
health that follows the guard's as this client is shown it: `health-offset` (1.0) above it (at most 20, equal at 20)
while the guard's real health is above `low-health` (4.0), so an aura sorting by health keeps the guard;
`health-offset` below it from `low-health` on (checked on every hit on the guard and every 5 ticks, one metadata packet
when it crosses), so the aura switches to the clone for the last hit. The clone is shown from the first hit anyway, so it has existed for seconds when it matters (antibots that
filter entities younger than a few ticks or that appear mid-fight). `low-health: 0` keeps it below the guard always. `spawn-mode: low-health` (default) shows the clone only once the guard is at
`low-health`, so few players ever see it; the price is age: an aura whose antibot skips entities younger than a few
seconds ignores it for the last hit. `spawn-mode: early` shows it from the first hit (above the guard until
`low-health`). Every attacker of a guard gets a clone (a closet cheater with a low rating toggles the aura
only for the last hit); when `max-clones` (16) is full, the clone whose attacker hit its guard longest ago (over 1 s)
gives way to the new attacker. Per clone `depth` varies by +-30 % and `health-offset` between 0.5 and 1.5 times (half
points), so a client cannot learn a fixed distance or health gap. Staff messages and the death summary show how many
ticks after the clone dropped below the guard the attacker first hit it (vanilla shows other players' health nowhere,
so going for it at once means the client reads metadata). An aim test (does the look follow the clone instead of the
guard) is not built: a clone that stays provably hidden may move at most about 0.3 x (s - 1) blocks sideways (0.05 at
3 blocks and depth 0.5, under two 1/32 position steps), about 1 degree, below every aura's aim randomisation. `GuardCloneChecks.place` puts it `depth` (0.5) blocks behind the guard on the horizontal line from
the attacker's eye. The guard's box scaled about the eye by `s = (L + depth) / L` (L the horizontal eye-guard distance)
contains a same-sized box at the scaled centre, so every line from the eye to the clone passes through the guard
first. With the eye within the guard's height the clone keeps the guard's feet height (still contained); otherwise it
sits on the scaled centre line. The clone moves on every client tick of the attacker (relative moves with the guard's
look and ground flag; a teleport past 4 blocks), from what this client was told about the guard and the attacker's own
reported position, and with every move of the guard written to this client, in the same flush (`guardMoved`, since
2026-12-20). The client then starts interpolating both in the same tick, and the 3-tick interpolation keeps a point
`depth` behind the guard on the line from the eye where it is. Before, the clone moved only at the attacker's next tick:
it trailed a strafing guard by up to a tick and peeked out beside it, where a vanilla client could hit it. The
attacker's own moves still reach the clone a round trip and two interpolation ticks late, so a fast strafing attacker
can still see it peek out (the rule below never fails such a hit). A vanilla client's `getMouseOver` always picks the guard; an aura that picks from the entity list
(lowest health, inside its FOV, not a friend) picks the clone. Hits on it never reach the server: the guard takes no
damage from them, so the aura also stops killing guards while the clone stands. A hit on the clone that is not proven
hidden (it peeked out from behind the guard: interpolation, a fast strafe, a steep angle) is one a vanilla client can
make: it is rewritten to the guard's entity id and goes to the server, so a legit player never loses a hit (the
checks still do not see it, as their geometry would judge it against the guard's box). Unless every box the clone can
show is beyond reach from every eye the attacker can have (ReachB's margin, the omitted-position ball): then no vanilla
client could have made it, and it is dropped (review 2026-12-21: such hits reached the guard unjudged;
`GuardCloneChecks.beyondReachHits`). Behind-attacker mode always drops them.

**Getting past AntiBots.** Spawned when the fight starts, not when the guard is low (AntiBots often want 20-100 ticks
of age). Entity id taken from the server's own counter (`Entity.entityCount`), never handed to a real entity. Identity
in `guard-clone.identities` order:

- `borrow`: a guard online at least `borrow-min-distance` (128) away or in another world, so the attacker's client has
  its real tab entry (real ping, signed skin, UUID v4) but no entity for it. No new tab line, no duplicate name. The
  clone ends when that guard comes near, leaves, or its tab entry is removed, and before its real spawn.
- `fake`: a realistic random name (letters, digits, underscores, 3-16) in the tab list only for the attacker, with the
  attacked guard's signed skin and real ping.
- `own`: the guard's own UUID: one tab line and a coinciding name tag, but two entities with one name, which
  "duplicate" AntiBot filters catch.

With `hide-nametag` the clone's name joins a team only the attacker knows, with the source guard's Bukkit team prefix
and suffix and the name tag hidden, so nobody sees two names over the guard (not for `own`, where it would hide the
real guard's tag). The guard's head turns, swings, hurt flashes, equipment and metadata (health lowered) are mirrored
onto the clone as this client is shown them; a hit on the clone flashes it red at most every 0.5 s. The clone ends
with the guard's death or removal, a respawn, `keep-seconds` (6) after the attacker's last hit on the guard, or more
than `max-distance` (8) between them.

**The rule** (`GuardCloneChecks`). The clone's moves go through a `TrackedPlayer`, as every real player's, so a hit on
it is judged against every position the client may have shown it at (interpolation, ping), with the combat engine's
geometry. A hit fails (+2) when no vanilla client can make it:

- **hidden** (judged when the hit arrives, the hit is dropped): the guard took every line of sight first, whatever the
  look. The guard's cover (the part of its box, grown by the collision border, that every candidate position shares,
  less `NUMERIC_SLACK`) must meet the segment between every corner of the attacker's eye box and every corner of every
  candidate box of the clone. That is exact for convex sets: for a fixed target point the eyes whose segment to it
  passes through the cover form a convex set (`t + k (c - t)`, `k >= 1`), and for a fixed eye its shadow of the cover
  is convex too, so the corners decide for all points. WallB's axis-plane proof is tried as well (another player may
  cover the clone), but alone it cannot prove a clone seen at an angle, whose box overlaps the guard's.
- **aimed through** (judged at the flying packet that ends the hit's tick, which brings its look): every ray along
  every look the tick's mouse-over may have used (yaw of the previous, the hit's own and the last tick-ending packet,
  each with the three pitches, every trig implementation; the eye box grown for their rounding) that reaches a
  candidate of the clone within reach crosses the guard's near face (inside it) at least 0.001 before the clone:
  WallE's proof (`AttackLooks`, `PlayerCovers.hiddenAlong`). The vanilla mouse-over picks the nearest entity along the
  look, so it held the guard.
- **no look ray** (same moment): no such ray reaches any candidate of the clone within reach (3.0, 6.0 in creative):
  the mouse-over never held it. The no-rotation aura and the aura beyond 3 blocks.

Otherwise the hit is **open** (some look ray may reach the clone first: it peeked out from behind the guard): a hit a
vanilla client can make. It passes (removes `decay`) and goes to the guard. Not judged: eye possibly inside the guard,
the guard not certainly on the client or unreliable (dying, spectator), riding, spectator mode, a teleport pending or
answered between the hit and its flying packet, the camera elsewhere, 1.7 clients along the look (they pick before
they handle a teleport). A clone never hit passes too. Threshold 2.5: the second proven hit is confirmed. Alerts only,
ban-vl 0.

Before 2026-12-20 only "hidden" existed. In the client simulation below it almost never holds while the guard moves
(the cover is what every candidate position of the guard shares, the target every candidate of the clone): 3 of
about 10,000 aura hits. Aimed through and no look ray catch the rest, hit by hit.

**Cross-check with WallB.** Each failure says whether WallB also failed within 1 s (two independent proofs), or not
("Wall gap": an aura WallB has not caught on real targets). `/ac info` counts both, and clones never hit while WallB
failed during their life (an aura that ray traces and so hits the guard, or a WallB false positive worth a trace). A
confirmed KillAuraL failure saves an auto-replay like any confirmed flag; the clone's packets and the hits on it are
not in it (they are silent).

**Optional mode** `behind-attacker`: the clone stands 2.2 blocks behind the attacker's back, for 360-degree auras that
prefer distance; a hit fails like KillAuraK's "behind" (at least 90 degrees off the look on each of the last ticks, at
least 120 on the last).

**Slots.** At most `max-clones` (16; configs with the first default 5 are migrated once) at once. Not chosen by
suspicion: a closet cheater (autoclicker and aim assist, aura only for the last hit) has no flags. When full, the clone
whose attacker hit its guard longest ago (over 1 s) gives way to the new attacker, and a clone older than
`rotate-seconds` (15) that was never hit gives way to an attacker waiting for one.

**Cost.** Main thread: one pass over at most `max-clones` clones every 5 ticks, a few reflective calls when a clone is
made. Network thread: one move packet per clone and client tick (no allocation in the check itself), one mirrored
packet per server packet about the guard, 0.18 us and no allocation per move of the guard (`guardMoved`), 64 segment
tests per candidate box when the clone is hit. A hit on the clone costs about 2.7 us when hidden and 6 us when judged
along the look (JDK 17, one core; it allocates the candidate boxes, the proof parts and the failure message, 2-5.6 KB).
Only an attacker of a guard who hits the clone pays it.

**Limits.** An aura that prefers distance or angle picks the guard (0.5 closer, same direction): no detection, no
failure. One whose range ends between the guard and the clone also hits the guard. An aura that ray traces hits the
guard. With Anti-ESP `names` on, the clone carries the guard's real name while players are sent under the shared fake
name, so an aura that compares names can tell the clone from the guard. A tab plugin that sets prefixes with its own packets (not Bukkit teams) loses the
borrowed guard's prefix for the attacker while the clone stands.

**Known false positives:** none possible from the rule: a vanilla client attacks what its mouse-over holds, the nearest
entity along the look within 3.0. A failure needs, for every eye point, every position the client may have shown the
guard and the clone at, and every look the mouse-over may have used, that the ray reaches the guard first or never
reaches the clone within reach. Rendering does not matter (the click follows the ray, not the picture). Legit hits on a
clone that peeks out are open: they pass and go to the guard.

**Staff test of KillAuraL (alone).** `/ac probe <player> lasthit [seconds]` (default 20, at most 120) shows only
the player a fake guard 2.8 blocks ahead (tab line, realistic name, the player's skin, iron armour and sword, 20 health,
walks 1.5 blocks back and forth) and the KillAuraL clone behind it, built exactly as for a real guard (fake identity, 19
health, hidden name tag). Hits on them never reach the server. Afterwards five short lines: hits on the dummy, hits on the clone
and how many were proven (hidden, aimed through the dummy, no look ray on the clone) or open (a legit player can make
them too), the clone's ping/skin/name tag and at the bottom a conclusion (WORKS, LEGIT HITS ONLY, PARTIAL, NOT CAUGHT or
NO HITS with a one-line reason). LEGIT HITS ONLY: every hit on the clone was open, so it says nothing about a cheat
(until 2026-12-20 such a test said "PARTIAL. The cheat picked the clone"). Also works with KillAuraL disabled and gives no violations.

**Messages to staff in a real fight** (`guard-clone.staff-messages`, on by default; staff with `cryon.alerts` and
the console): when a clone is shown (guard, attacker, the clone's name and health), at the first hit on the clone (hidden
or aimed through the guard, no look ray on it, or where a legit player could hit it too) and when a guard dies: one conclusion per attacker in the fight (clones shown, hits, proven hidden and a verdict:
KILLAURA CONFIRMED when KillAuraL flagged, suspicious on proven hits without a flag, no cheat seen, or not tested
with the reason: KillAuraL disabled, the attacker is a guard itself, all slots taken). A fight is forgotten 2 min after the last
clone if the guard did not die. Costs only one lookup per death and two numbers per clone hit.

**Measured:** unit tests (`GuardCloneChecksTest`): a hit on the hidden clone fails and the second confirms, a hit on a
clone peeking out under the crosshair is open, a hit aimed through the guard at a peeking clone fails and the second
confirms, a hit no look ray reaches fails, a hit before a teleport answer is not judged along the look, the clone moves
in the guard's flush, the clone follows a sideways step and stays proven at an angle, late hits after the removal count
for 2 s, a disabled check never fails, behind-attacker mode, and 200,000 random rays (eyes level, above and below,
depth 0.05-1.5) all enter the guard before the clone. No trace holds a clone (silent packets).

Client simulation (`GuardCloneSimulationTest`, 2026-12-20): the core against a 1.8.9 client model (packets at the start
of a tick, 3-tick interpolation of the guard and the clone, `getMouseOver` with the previous tick's head yaw and the
live pitch, 3.0 reach), the guard strafing 0.2 blocks/tick, the attacker strafing 0.2 blocks/tick at 1.6-2.9 blocks:

| Run | Result |
|---|---|
| Legit, aiming at the guard (edges included) or at the clone wherever it shows, RTT 0/50/100/200/300 ms, jitter 0/30 ms, 3 seeds, 1,200 ticks each | 36,024 clicks, 623 hits on a peeking clone, all open: 0 failures |
| Legit, attacker standing, RTT 0-200 ms | 0 hits on the clone with the move in the guard's flush, 94 without |
| Lowest-health aura on the clone: RTT 20/100/250 ms, rotating to it or not, range 3.0/3.4/4.2, standing or strafing (36 runs, 600 ticks) | all 36 confirmed; per run 102-188 aimed through, 0-107 no look ray, 62-132 open (the look on a peeking clone) |

**1.9+ clients (2026-12-22, only flags).** The clone goes through the same tracker as every real player
(`PlayerContext.decoys`), so it is ticked with the release's own interpolation, the ticks the client may have skipped
and the lower box of a sneaking guard. A hit is judged with the release's pick (`PlayerContext.clickFacts`: no border
around boxes from 1.9, its look formula, every eye height, an eye within the move threshold unless the tick is proven).
A 1.21.11+ item picks 0.1 beside the box, so the clone's margin always peeks out beside the guard: no hit is dropped as
hidden there, the look of the tick decides (`docs/CLIENT-1.9.md`, "The 1.21.11+ item pick"). The same simulation with
each release's tick, pick, sneaking and idle ticks, attacker and guard sneaking now and then, on 1.9, 1.11, 1.12.2,
1.13.2, 1.14.4, 1.16.5, 1.20.1, 1.21.1, 1.21.4 and 1.21.11:

| Run | Result |
|---|---|
| Legit, aiming at the guard or at the clone, RTT 0/100/300 ms, jitter 0/30 ms, 4 seeds, 1,200 ticks each | 287,280 clicks, 4,418 hits on a peeking clone, 3,331 of them judged, all open: 0 failures |
| Lowest-health aura, RTT 20/100/250 ms, rotating to the clone or not, standing or strafing (12 runs a release, 600 ticks) | all 120 confirmed; failures per run 14-81 up to 1.21.1, 85-156 on 1.21.4, 33-134 on 1.21.11 |

Wanted: a fight with a FOV-limited, friends-filtering aura (Vape/Raven/Drip, lowest health) and a legit fight around a
guard with the clone on.

## Alerts, buffer and confirmation

As for the other checks: every failed event is reported (staff alert with `cryon.alerts`, a line in
`violations.log`), and a per-player buffer decides whether it is **confirmed**. A failure adds
`1 + min(1, magnitude / 0.25)`, a pass removes `decay`, and a failure that leaves the buffer at or above `threshold` is
confirmed. A and B fail with magnitude 1 (weight 2), so a second failure within 30 passes of the first is
confirmed. D's weight grows with how far off the run's rotations were. `/ac info <player>` shows judged events,
failures, confirmed violations, buffers and the learned mouse step.

| Setting | KillAuraA | KillAuraB | KillAuraD | KillAuraE | KillAuraF |
|---|---|---|---|---|---|
| threshold | 2.5 | 2.5 | 2.5 | 2.5 | 3.5 |
| decay (per pass) | 0.05 | 0.05 | 0.05 | 0.05 | 0.05 |
| margin | not used | not used | 0.0 (fraction of a step a rotation may be off) | not used | 0.0 (degrees taken off the 0.15 landing window) |

## Measured (2026-10-20)

**Real traces** (PaperSpigot 1.8.8 test server, Vape v4, default settings). `failed / confirmed`; in brackets the events
judged (attacks, ticks with attacks, combat rotations). HitboxA (geometry) is listed because it is what catches these
Vape settings. "Step not learned": too little calm mouse movement in the trace for KillAuraD to learn the mouse step
(fewer than 24 calm pitch changes; these recordings start in the fight).

| Trace | Attacks | KillAuraA | KillAuraB | KillAuraD | HitboxA | First confirmed attack |
|---|---|---|---|---|---|---|
| legit PvP, player A | 393 | 0 / 0 (393) | 0 / 0 (393) | 0 / 0 (745) | 0 / 0 | none |
| legit PvP, player B | 192 | 0 / 0 (192) | 0 / 0 (190) | 0 / 0 (489) | 0 / 0 | none |
| legit ~200 ms (Clumsy), 25 min | 447 | 0 / 0 (447) | 0 / 0 (443) | 0 / 0 (11) | 0 / 0 | none |
| legit vs a player, ~340 ms (Clumsy) | 230 | 0 / 0 (230) | 0 / 0 (229) | 0 / 0 (128) | 0 / 0 | none |
| legit vs a player, ~18 ms | 256 | 0 / 0 (256) | 0 / 0 (256) | step not learned | 0 / 0 | none |
| 5 reach traces (Vape, Drip) | 685 | 0 / 0 | 0 / 0 | 0 / 0 (666) | see reach-hitbox.md | |
| KillAura 360 degrees, range 4.2 | 708 | 0 / 0 (708) | 0 / 0 (708) | step not learned | 513 / 512 | 2 |
| Hitboxes 2x | 335 | 0 / 0 (335) | 0 / 0 (335) | step not learned | 247 / 246 | 2 |
| test 1: KillAura through a wall | 117 | 0 / 0 (117) | 0 / 0 (117) | step not learned | 32 / 31 | 33 |
| test 2: 2 targets behind a wall, angle 90 then 360 | 472 | 0 / 0 (476) | 230 / 229 (246) | step not learned | 248 / 246 | 2 |
| test 3: 2 targets | 144 | 0 / 0 (144) | 24 / 23 (120) | step not learned | 94 / 93 | 2 |
| test 4: low angle (90 down to ~20 degrees), ~180 ms | 425 | 0 / 0 (425) | 0 / 0 (425) | 0 / 0 (472) | 245 / 244 | 10 |
| test 5: as test 4, 16 ms | 227 | 0 / 0 (227) | 0 / 0 (226) | 0 / 0 (129) | 118 / 116 | 3 |

Vape v4 as configured here sends attacks in vanilla order (swing first, inside the tick) and sends no aim rotation of
its own: the rotations judged in tests 4 and 5 are the player's mouse (all whole steps). So A and D see nothing in
these traces; B catches the two-target ticks, and HitboxA the attacks whose look ray misses the target.

**How small an aura angle is caught** (tests 4 and 5, 652 attacks, by the horizontal angle between the sent look and
the target's centre). The hitbox is 0.8 wide with the collision border, so the look ray misses it horizontally beyond
about 7.6 degrees at 3 blocks and 11 degrees at 2 blocks (median distance 2.89). Vape does not correct the pitch
either, so some attacks inside that width still miss above or below the box.

| Horizontal angle off | Attacks | Caught by HitboxA | Of those, missed only in height |
|---|---|---|---|
| 15 degrees or more | 18 | 18 (100%) | 0 |
| 12-15 degrees | 126 | 100 (79%) | 0 |
| 9-12 degrees | 175 | 66 (38%) | 31 |
| under 9 degrees | 333 | 179 (54%) | 179 |

In the last part of both traces (the owner at his lowest setting, 20-25 degrees) the attacks were at most 5.6-11 degrees
off and 31-72% were still caught. An aura that only attacks targets whose hitbox is under the crosshair is
geometrically a legit hit; it can only be caught by its rotations (D, if it rotates) or by its clicking (not built).

**Simulation** (`KillAuraChecksTest`, a 1.8.9 client written from the reference: frames, ticks, mouse counts, smoothed
camera, packet handling at frame start; server-side wire log only). Legit: 21 profiles, 10 seeds each, 8 simulated
hours with 250 ms ping and 80 ms jitter, 20-400 fps with stutters, 16 cps at 20 fps, cinematic camera all the time or
during fights, OptiFine zoom (smoothing and mouse-scaling), sensitivity changes, sensitivity 0% and 200%, server
teleports, respawn, yaw near 3,000,000, no sprint, fights of 30-60 s. **0 failures** in 144,350 judged attacks
(KillAuraA), 132,567 ticks with attacks (KillAuraB) and 271,571 combat rotations (KillAuraD). A 20-seed run of the same
profiles gave 0 too.

Auras, 10 seeds x 2 min each; seconds from the start of the first fight, worst seed:

| Aura | Check | Failed / judged | First alert | First confirmed |
|---|---|---|---|---|
| no swing | KillAuraA | 5,560 / 5,560 attacks | 0.6 s | 0.8 s |
| post (attacks after the flying packet) | KillAuraA | 5,731 / 5,780 attacks | 0.2 s | 0.7 s |
| sprint reset before every attack | KillAuraA | 5,780 / 5,780 attacks | 0.2 s | 0.6 s |
| two targets per tick (front and back) | KillAuraB | 5,374 / 5,374 ticks | 0.2 s | 0.6 s |
| two targets in one line in front | KillAuraB | 5,039 / 5,182 ticks | 0.6 s | 0.8 s |
| visible rotations onto the target | KillAuraD | 168 runs, holding 11,898 of 12,250 combat rotations | 6.9 s | 14.6 s |
| silent rotations (flying packet only) | KillAuraD | 168 runs, holding 12,018 of 12,251 | 6.9 s | 14.6 s |
| rotations rounded to the mouse step ("GCD fix") | KillAuraD | 0 (by construction) | | |

In fights of 30-60 s (10 seeds x 5 min) the rotating auras fail KillAuraD 298 times each, about once per 200 ticks of
fighting.

## Limitations

- An aura that turns smoothly towards its target looks like a smoothed camera and is dropped by KillAuraD; one that
  rounds its turns to the player's mouse step passes it by construction. KillAuraF catches one that snaps onto the
  target in one tick, whatever it rounds to. Neither is caught by any check here unless it
  also misses the hitbox, reaches too far or hits several targets per tick.
- An aura that does not rotate and only attacks targets under the crosshair is a legit hit geometrically. A click
  pattern check would be needed.
- KillAuraD needs about 24 calm pitch changes (a few seconds of looking around outside fights) before it judges
  anything, and re-learns after a sensitivity change. It judges a fight when plain mouse movement follows it, so its
  first alert comes at the end of a fight (up to 15 s to confirmed in the simulation).
- KillAuraA catches a post aura only when a transaction answer lands between the attack and the next flying packet.
  Auras that keep vanilla packet order (swing, attack, inside the tick) pass A by design.
- KillAuraB needs both attacks in one tick; a switch aura that alternates targets between ticks passes it
  (KillAuraM catches 3 targets within 10 ticks; a switch between only 2 targets passes both, and KillAuraF and G judge
  how it turns, `SwitchAuraTest`).
- KillAuraB skips attacks while the attacker or the target may be riding, like the reach checks;
  KillAuraA and KillAuraD still judge riding players, and no riding trace exists yet.
- 1.9+ clients (ViaVersion, from 2026-12-21): KillAuraA (the swing directly after the attack, from 2026-12-22 the whole
  order), KillAuraB and KillAuraI (only on spans proven one tick) as version branches, only flags; from 2026-12-22 also KillAuraD, F, G, M and N with
  the tick gap of each flying packet (KillAuraF and G: a one-frame snap of a 1.11+ client at a low frame rate is not
  judged), and (#390) KillAuraE, J and KillAuraA's attack in the middle of a dig, with the use a 1.9+ client surely goes
  on with (`SureUse`). Facts, rules and measurements: `docs/CLIENT-1.9.md`, "KillAura and AutoClicker" and "Aim".

## Modern servers (from 2026-12-22)

On a modern server (`docs/design/multi-server-version.md`; behind `-Dcryon.modernServer=true`, only flags) A, B, D, F, G,
I, M and N and every Aim check judge 1.20.5+ clients by the same version branches, on what that server itself says:

- **Turns by the server.** `ClientboundPlayerRotationPacket` (1.21.2+) turns the player without a teleport id and is
  answered at once with a look packet; `ServerTurns` matches the answer by the transactions around it, so neither the
  turn nor the answer is the player's hand. `ClientboundPlayerLookAtPacket` has no answer: the next turn is unknown.
- **Size.** Aim, snaps and the triggerbot look from the eye and at the box as the server's pose, `scale` and
  `entity_interaction_range` make them, for the player and for the target.
- **KillAuraI counts a click on a block.** A 1.9+ client sends the START of a dig before its swing, and a block that
  breaks at once gives no ABORT. Such a click missed the player next to it, as a click into the air does. Without it
  the packet fuzzer's legit clients were flagged (they click on blocks around their target); also right for 1.9+
  clients on a 1.8 server.

E and J need the modern shield and item uses (phase 5).

Measured:

- `PacketFuzzTest.modernServer`, 2,000 connections of 1.20.5-26.4 clients (about 66 hours of play, with `/rotate`, look-at,
  scale and reach changes): 0 flags of KillAuraA, B, D, I, M and N. The fuzzer's mouse is no hand, so it says nothing
  about F, G and Aim.
- `ModernServerAuraTest` (simulated hands and auras, 1.20.5 and 1.21.11): every legit profile and mouse x 3 seeds without
  a failure; every aura of the 1.9+ aim simulation, no swing (A) and two players a tick (B) confirmed. It does not turn
  or resize the player.
- Paper 1.21.11 (`LiveModernServerTest`): no swing gives KillAuraA, everyone near in one tick KillAuraB, a look at the
  target only for the tick of the hit KillAuraG; no flag on the two legit clients, which the server turns 5 times in the
  fight. One single AimD failure by chance was seen in a run (equal small turns, not confirmed).

## Ideas from other anticheats

Studied for ideas only, no code copied. NoCheatPlus (GPLv3): `NoSwing`, the multi-target `Angle` heuristic, `Visible`
(hits through blocks by ray tracing the server's world; WallA proves a wall instead and tracks what the client had).
Hawk (GPLv3): `FightMulti` (several entities in one tick), `FightSynchronized` (attacks timed with movement packets) and
occlusion checks. GrimAC (GPLv3): packet-order checks (`PacketOrder`, `Post`; the idea of an attack while using an item for KillAuraE), `MultiInteract` (several entities in one
tick) and the aim processor's sensitivity estimate from the greatest common divisor of rotation changes, which KillAuraD
replaces with a fit of the vanilla step formula over calm pitch changes only.

**Staff test of KillAuraK.** `/ac probe <player> killaura` shows the bait (a fake player behind the back for 3 ticks)
at once, also outside combat and with KillAuraK disabled. The result comes after 2 s: HIT from behind/with a snap (with
angles), HIT but not judged, or NOT hit. At most one per player every 15 seconds. Outside combat the bait is often
the only target nearby, so an aura hits it even more surely. `/ac probe <player> velocity` sends one velocity probe
(small visible jump, needs VelocityA) and reports whether the client took the jump.
