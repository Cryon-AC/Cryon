# KillAuraA, KillAuraD, KillAuraE, KillAuraG, KillAuraH, KillAuraI, KillAuraJ, KillAuraL, KillAuraM, KillAuraO, KillAuraP, KillAuraQ, KillAuraR

Some checks named in the measurements below are gone: [removed.md](removed.md).

Kill aura picks targets and attacks them for the player: any player in range or chosen ones, several at once, through
walls, without looking at them. Hits through walls are WallA's job (`docs/checks/wall.md`). Each check below judges one
thing a 1.8.9 client cannot do, from facts in `docs/reference/client-1.8.9.md` (cited as T1, M3, ...). **A legitimate
failure is a model bug and becomes a regression trace, never a reason to raise a threshold.** Only native 1.8.x clients
are checked, attacks while the client may be in spectator mode are not judged, and nothing is punished yet (alerts
only).

| Check | Fails when | Judged per | Magnitude |
|---|---|---|---|
| KillAuraA | an attack sits where a 1.8.9 client never puts one: no arm swing directly before it, after a sprint/sneak change of its own tick, after its tick's flying packet ("post"), or in the middle of a dig | attack | 1 |
| KillAuraD | a stretch of a fight holds rotations that are not whole mouse steps of the player's own sensitivity, while the movement around it is | combat rotation (a failed stretch counts once) | mean offset, in steps |
| KillAuraE | an attack while an item is in use (sword block, bow, eating, drinking), in the tick of a release, or after an item use in its tick (AutoBlock) | attack | 1 |
| KillAuraL | a hit on a copy of a guard that is hidden straight behind the guard, when the guard is about to die (last-hit trap; only players staff chose) | hit on the copy | 1 |
| KillAuraM | 3 different players attacked within 10 ticks, each attack with its own swing, by a player who turns from one to the next for longer than a hand keeps it up (switch aura) | client tick with attacks | 1 |
| KillAuraJ | a right click on a player (`C02` INTERACT/INTERACT_AT) that `rightClickMouse` cannot send: unpaired packets, a hit point off the hitbox, or while blocking (aura "interact" AutoBlock) | right click | 1 |
| KillAuraO | with a weapon that charges (modern servers): the hits come the same number of ticks after the first one in which the player can hit, or never sooner, more often than a hand manages (triggerbot, auto-mace) | hit that could come at once | the evidence, ln of the odds |
| KillAuraP | clicks fall on invisible players, which only this client is shown at moments drawn by lot, more often than those lots allow (triggerbot trap) | click that follows a quiet time | the evidence, ln of the odds |
| KillAuraQ | a spear's stab before the spear was charged (modern servers, 1.21.11+) | stab | 1 |
| KillAuraR | another item, the axe, comes into the hand the same number of ticks after the crosshair is on a raised shield, more often than a hand manages (shield breaker, modern servers) | item taken out for a shield | the evidence, ln of the odds |

KillAuraC (aim geometry) is not built: it overlaps HitboxA and does not separate the KillAura traces from the Hitboxes
2x trace. That trace misses by up to 1.48 blocks of expansion and up to 135 degrees at 1.5-2 blocks, so aim geometry
only separates 8% of the aura attacks (more than 45 degrees off at 2 blocks or more) from it. Aim that misses the hitbox
is HitboxA's job (`docs/checks/reach-hitbox.md`); on the cheat traces below it is what catches an aura that does not
rotate.

Code: `core/.../check/killaura/`, one class per rule, run by `KillAuraChecks` when a tick ends: `OrderCheck` (A),
`UseCheck` and `GhostMeals` (E, with `SureUse`, which PredictionA uses too), `RightClickCheck` and `InteractVector` (J);
the rotation rules read one `AimTick` (the look, its turn and where the opponent stood, measured once per tick):
`RotationCheck` and `MouseStep` (D), `SilentAimCheck` (G), `TriggerCheck`, `QuietSlips` and `CrystalRhythmCheck` (I),
`MultiTargetCheck` (M), `FirstChanceCheck` and `FirstChance` (O). `Crosshair` tells I and O who is under the crosshair. P
is `TriggerTrapChecks`, with `TrapMoment` and `TrapDraws`.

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

A 1.21.2+ client whose tick ends are read (from 2026-12-28, `docs/checks/packetorder.md`) needs no answer in between: an
attack between a tick's movement packet and its `CLIENT_TICK_END` was sent after the tick. Its key packet counts as a
sprint or sneak change.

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
From 2026-12-28 a FINISH counts only on the block of the last START: a 1.14+ client that breaks another block at once
still has the one it dug before, goes on with it without a START, and its FINISH there says nothing about an attack in
between (`KillAuraPacketTest.attackAfterABlockBrokenAtOnceBeforeTheHeldDigGoesOnPasses` failed before).

## KillAuraM: several targets within half a second (2026-12-06)

A switch aura with a short switch delay (50-150 ms) alternates targets between ticks, so no tick
holds two. A hand has to swing the crosshair from one player to the next, stop it there and click.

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
- Traces (corpus + project, 2026-12-06): none, legit or cheat, attacked 3 players within 10 ticks; the closest is
  autoclicker-cheat-03 with 3 targets in 37 ticks. `CorpusTest` asserts 0 failures on every trace.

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
so the sensitivity was never learnt and KillAuraD never judged. The server ignores such attacks. A rotation is on (whole steps on every usable axis), off,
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
in combat while armed. A zoom at a low sensitivity turns by less than any sensitivity's own step (a spyglass by an
eighth of the player's, so below about 65 % sensitivity): a run whose every change is a whole fourth to eighth of the
player's step is dropped too (2026-12-28). `ZoomedTurnsTest`: failed before; random angles at 5-30 % sensitivity fail
in 49 of 50 fights, as before.

Pitch is the main axis. Yaw is used only while its magnitude keeps float rounding below an eighth of a step (yaw is
unbounded; at 3,000,000 degrees one float ulp is 0.25 degrees). Pitch within 15 degrees of +-90 is not used, since a
frame inside the tick may have been clamped.

**Second rule: only the yaw is off (2026-12-25, #578).** The game turns both axes by the same step, and a cinematic
camera, a zoom or another sensitivity changes both, so a tick whose pitch turned 2 or more whole steps and whose yaw
is no whole, half or third step needs no context (`YawStepCheck`). The step is learnt from every pitch change, in
fights too. 5 such ticks among the last 100 judged fail; not if more than 2 of them have a pitch off the step as well,
or if all yaw turns share a step of their own (a separate sensitivity per axis). Not judged: server rotations, riding
(a 1.9+ boat turns its passenger), spectator, a yaw whose rounding exceeds an eighth of a step. A tick with a whole
yaw takes a tenth of the decay. It has its own buffer.

Measured on a public dataset of aim recorded as legit (2,219 players, 282 hours, attacks guessed because it has none):
10 players confirmed. All 10 have a pitch on whole steps and yaw turns off them (from 26 to over 2,000), three of them
rounded to 0.15 degrees whatever the player's own step, which no mouse makes. Of the other 2,209 players, 2 failed once
each, unconfirmed. Corpus and project traces (374, 0.5 million ticks): 0 failures. `YawStepTest`.

The yaw turn is taken as the client counted it (2026-12-28). Wrapped into half a circle, a flick of more than 180
degrees in one tick was off the step by whatever 360 degrees leave
(`YawStepTest.flicksOfMoreThanHalfACirclePass` failed before).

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
judged either, because that packet ends it on the client. An `S09` counts also when it names the slot in hand: it may
hide a switch of the client's own ([AutoBlock](autoblock.md), 2026-12-31). The sword block fix (`mitigation.sword-block-fix`) also ends
blocks with an `S2F`.

**Review (2026-12-20, red team).** Two ways to keep a block invisible, each with a unit test in `AutoBlockTest` that
failed on the old code, and the same in AutoBlockA, KillAuraJ and BadPacketsG (they share the model):

- *Any window click ended the use.* One click on a slot the sword is not in, or in a window the server never opened
  (it ignores such a click), made the rest of the block unjudged. A sword or bow is a stack of one, so only a click on
  the hotbar slot in hand (window 0, slot 36 + held slot) or a number-key swap with that slot (mode 2, button = held
  slot) can move it; any other window was opened with an `S30`, which ends the use already
  (`WindowState.handClicksThisTick`). Simulated AutoBlock (hold the block, hit every 2-4 ticks, one such click per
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
time fails as during a block. 0 failures on the corpus and the archive (the fuzzer's client does not eat).

**A meal that ends early (2026-12-29, #469).** The 32 ticks are not the server's: `EntityPlayer.l` counts them, once for
every flying packet, and a second `C08` of the same stack does not start them again. After a stall the ticks that waited
arrive at once, and the meal ends before the client has answered 30 transactions. An honest player who right-clicked
right after it failed KillAuraJ (two live bots on lines with a full upload), and PredictionA took it for slowed. The
`S2F` of the eaten stack told of the end, but that comes one to five ticks later. The `S19` itself is read now
(`ConnectionEvents.serverUseDone`, 1.8 servers) and ends the use as a server packet does. `MovementSimulation.mealsByPacket`
plays such a server: without the `S19` PredictionA fails up to 16 ticks in 5 minutes, with it none.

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

Corpus and archive: 0 failures; only 7 of their meals carry the server's
flag byte (recorded from 2026-12-19), none looked over early.

Creative mode (2026-11-17): only the two same-tick rules are judged. The creative client replaces the stack in hand
itself (pick block, creative inventory, `C10`), which ends a block without a packet; alfa in gmc failed KillAuraE x95
while block-hitting ("sword bug").

What it catches: "vanilla" AutoBlock (block and keep attacking), "packet"/"interact" AutoBlock that releases,
attacks and blocks again within one tick, and a client that keeps its releases back (NoItemRelease).

Crit fights (2026-12-25): a sword loses durability with each hit, and the `S2F` for it ends a block without a release,
also for a legit client. Those blocks prove nothing, and in a crit fight a block follows every hit. So that packet now
waits for the end of the block (`mitigation.sword-wear-waits`,
[Inventory](inventory.md#sword-wear-waits-mitigationsword-wear-waits)), and the first release a client keeps back shows.
Where blocks still end that way (a plugin that resends the inventory on every hit, a sword about to break, the option
off), proven failures lie further apart than the 30 attacks one was remembered (decay 0.05): two within 300 attacks are
confirmed (0.005).
AutoBlockA/B and BadPacketsG remember as long and also judge a block that began while the packet was on its way
([AutoBlock](autoblock.md)). The plugin writes a transaction right behind each slot packet for the stack in hand (`S2F`,
`S30`), so a use right after it is sure at once. `SwordFightTest` (`SwordFightSimulation`: a crit on every jump and a block
after each, 2-200 ms ping, jitter up to 40 ms, 25 and 200 fps): NoItemRelease is confirmed at the first release it keeps
back in every fight. Without the wait: after 1.5-4 s in half of the fights and within 14 s in all of them. 240 fights by
hand, with and without it: 0 failures. A block whose release comes in the very tick that ends it anyway proves nothing,
nor does one without a move, a sprint or a hit after it.

Measured: all 103 corpus traces and all 136 traces in `/mnt/project-files/traces` (legit block-hitting included: 570+
attack-then-block ticks, 300+ uses with item records): **0 failures**. Exact, so `margin` is unused; new check: alerts
and `violations.log`, ban-vl 0, until a live or recorded AutoBlock confirms it. Unit tests: `AutoBlockTest`.

A meal only the server still eats is counted among all meals from its first such attack (2026-12-28): one the server
ended within 10 transactions was in the share's numerator and not in its denominator, so 3 lucky flicks in 8 meals read
as 3 of 5 and failed (`AutoBlockTest.luckyFlicksInMealsTheServerEndsEarlyPass`).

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
pass).

**Review (2026-12-20).** Three ways around the old rule, each with a unit test in `SnapEvasionTest`: a silent rotation
held one extra tick, silent aim while the camera keeps turning (the return lands on the moved camera), and a swing +
attack on an unknown entity id first in the tick (the target became unknown, nothing was judged). All three fail now.
The path of a fast turn is not followed: a hand sweeping 48 and then 97 degrees onto a target and staying there lands
1.7 degrees from the sweep's extrapolation (`killaura-cheat-07`, twice). With the 10-degree limit and the 20-degree
return the closest legit return on all corpus, archive and project traces is again 11.6 degrees, 0 failures.

**Margin 5 (2026-12-20, review).** At 2 an aura that returned 3 degrees off the camera passed; the closest legit
return is 11.6 degrees, so 5 keeps more than half of that gap (`SilentAimTest` `returnWithinFiveDegreesFails`). The old
standard 2 is in `RETIRED_DEFAULTS`.

**End crystals (1.9+, 2026-12-22).** An end crystal the client hits counts like a player, its box 2 blocks wide: a
crystal aura shows the server a look at the crystal only for the tick of the hit, however long it waits and however
roughly it aims. `CrystalSimulation`: an aura with 3-6 ticks before every click, one degree off, is confirmed in 40 of
40 fights, 7 s (median) after the start; hands that fight with crystals 0 of 1,580, also hands that flick between two
blocks up to five times a second (at most 13 single failures in 3,195 turns onto a crystal). Aimed by the hands fitted
to real players (`HumanHand`), up to two flicks a second: 0 of 900, 13 single failures in 8,062 turns. `SilentAimTest`,
`sim19-crystalaura-inexact`, `sim19-legit-crystal-flick`, `sim19-legit-crystal-human`.

**Buffer.** A failure weighs 2, threshold 2.5: the second is confirmed. Alerts only, ban-vl 0. Bypassed by an aura that
keeps the rotation on the target (AimH, KillAuraD), returns more than 5 degrees off the camera, turns back slowly or over 3+ ticks, or jumps mostly in pitch (the gain
onto the target is measured in yaw: a camera at the floor with the yaw already within 10 degrees of the target).

## AimAssist: what the traces show (2026-11-18)

AimAssist (`aimassist-cheat-01`, `killaura-cheat-08`) moves the camera in whole
mouse steps (KillAuraD cannot see it) and pulls gently. Measured against 90+ traces of human aim (combat ticks only):
median aim error 1.7-2.3 degrees vs 2.9-12 for humans, and up to 17 rotating ticks within 0.1 degrees of the centre
per 40 ticks vs at most 7 for humans. Both separations vanish once ticks where the target stands still are left out
(a human micro-adjusting on a still target looks the same), and the lag of corrections (aim error to next turn) is the
same as a human's. No AimAssist check is built: none of these separates it from legit play without false flags. More
AimAssist traces (other clients, Simple/Center modes, moving targets) are needed.

### Three more aim ideas tested (2026-11-19), none built

- **Reaction time** (target strafe reversal to the player's yaw turning back): legit players are as fast as an aura
  would be. Across 33 traces with 10+ reversals the median lag was 1-5 ticks, 7 legit traces at 1 tick and up to 72 %
  of reversals answered within a tick (strafe duels are rhythmic and anticipated). No separation.
- **Same computed aim point** (pitch equal to `atan2` towards a fixed height on the target, tick after tick): the alfa
  aura aims 1.52 blocks above the target's feet every time (snaps at 2.8, 2.3 and 1.1 blocks, within 0.001). Over
  pitch changes with the yaw on the target: 6 matches within 0.001 in 17 s vs at most 1 per legit trace. The matches
  are its snaps, and one aura trace is too little to set a limit for a client that aims at
  another height.
- **Exponential approach** (a constant share of the remaining angle per tick): no trace holds an aura that turns
  smoothly, so nothing can be measured. Needs KillAura "smooth" traces (wish list S5/S6).

## KillAuraH: Movement fix (2026-11-22)

A silent aura sends rotations the camera does not have. So that the player still walks where the camera points,
"Movement fix" (MoveFix, LiquidBounce and others) rotates the WASD input by the difference and takes the closest of the 8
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
- A legit player who systematically changes keys exactly against their own fast turns would fit. This is not seen in
  data, but is the reason for the 9 of 16.

**Tightened 2026-12-04 (12 -> 9 of 16).** Legit max is 4/16 in the simulator (40 seeds) and 6/16 on all traces, so 9
is 3 above. Simulator MoveFix: 83 -> 594 failures over 10 seeds. 0 new flags on any trace.

**Only in fights (2026-12-11).** Key changes count only within 40 client ticks (2 s) of an attack; outside that the
keys are treated as unknown. A silent aura's rotations differ from the camera only while it has a target, so this loses
nothing it is meant for. The simulated legit 1.8.9 client (`MovementSimulationTest`, 6000 ticks, no combat) reached
9 of 16 in 1 of 200 seeds (seed 133): W+strafe to W while turning the camera toward the walk, repeated. With the gate:
0 of 200 (regression test `walkingWithoutFightsIsNoMoveFix`).

**1.9+ clients (2026-12-26).** The same rule on the keys the version branches prove (`ModernMoveFixTest`). Simulated
fights on ten releases from 1.9 to 1.21.11 (5 minutes each): a silent aura with Movement fix is confirmed in 4 of 4 on
every release; legit fights (20 a release) and the same aura without Movement fix fail 0 times, at most 7 of 16.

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
confirms. Hands slower than 4 clicks per second on a player, which may time each click, are not judged (KillAuraO and
KillAuraP).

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

| Session | One click starts over | Evidence | With KillAuraP (56) |
|---|---|---|---|
| Legit, opponents move or stand still; also stopping 100, 150 or 250 ms after a slip | - | 0 of 448 confirmed, no failure | 0 |
| Triggerbot, opponents move | 56 of 56, 122 s | 56 of 56, 98 s | 64 s, 9 in 10 within 126 s |
| The same, one click in ten at nothing | - | 56 of 56, 116 s | 73 s |
| Triggerbot with a random delay of 0-150 ms, opponents move | - | - | 83 s, 9 in 10 within 148 s |
| Triggerbot, opponent stands still | 53 of 56, 162 s | 55 of 56, 272 s | 97 s, 9 in 10 within 314 s |

Since every wait counts (2026-12-31): opponents move 52 of 56 (all 56 with the old rhythm; the four are of a hand that
clicks 3 times a second), 93 s against 85 s in the same sessions; one that stands still 55 of 56 and 237 s, as before.
Since the later ticks count too and the end of a fight does not (2027-01-02): opponents move 52 of 56, 105 s; one that stands
still 43 of 56 within the ten minutes, 199 s (KillAuraP has those first). A client whose clicks stop sooner after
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
(0.826, caught at 0.841 by KillAuraI). Legit: 0 failures before and after.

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

**Hits on anything but a player (2026-12-28).** A hit on a mob is left out, but only the mobs with a known box counted as
one. A squid, a guardian, an armor stand, a boat, a minecart or an item frame hit next to a friend was a "hit while
off", and so was every mob on a modern server. The ids of all of them are known now (`OtherTargets`), with those
of the ender dragon's parts, which are what the crosshair hits; an attack on an id
the client was never sent, or no longer has, still counts. In creative the crosshair reaches 6 blocks, not 3.
`TriggerTest`: five tests, four failed before. No detection moves on the corpus and the simulator baseline.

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

From 26.1 (the client or the server) a right click is one packet on its way, so its pair is not judged, and its hit point
is rounded (`Translation.oneRightClick`, `docs/checks/misplace.md`). A spear's ray (1.21.11+) begins two blocks from the
eye, often inside the player it is charged at, so with one in the hand MisplaceA judges a point inside the box
(2026-12-31, `reach-hitbox.md`).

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
position, `(0, 0, 0)`, the eye point, lone packets, a swing between the pair, a right click while blocking and one in a
release tick fail. A property test casts 200,000 random rays (eyes outside and inside the box, coordinates up to 29
million) through 1.8.9's `calculateIntercept` and every float hit point is on the box. 0 failures on every corpus trace
(nothing to judge). Traces now record `C02` INTERACT/INTERACT_AT.

## KillAuraL: the last-hit trap (2026-12-27)

A KillAura that goes for the weakest player steals the last hit on a guard. A tested player who fights a guard is
shown a copy of the guard that no other player and no plugin sees. It has a tab line, a ping, armor and the guard's
skin, moves with the guard, and waits 10 blocks below it. When the guard's next hit may kill it, the copy comes up
0.4-0.6 blocks straight behind the guard as the player sees it, with a little less health than the guard. A player
sees and hits the guard; a KillAura that sorts by health turns to the copy. When the guard is dead, staff gets a line per
tested player: KILLAURA, SUSPICIOUS, CLEAN or NOT TESTED with the reason.

- **Who is tested.** `/cryon lasthit add <player>`, `remove <player>`, `list`, `clear` (kept across restarts in
  `last-hit-players.txt`), or everyone with `last-hit.players: everyone`. A chosen player gets a copy when it comes within 8
  blocks of a guard, so the copy is no newcomer to an AntiBot when the fight starts (with `everyone`: when it hits a guard, or
  is near one in a fight). A guard that dies within 2.5 s of that gives NOT TESTED, not CLEAN. Guards have a permission of `last-hit.guard-permissions`
  (`cryon.lasthit`; ops do not have it unless given) and are never tested. Nobody is chosen at first.
- **Proof.** A client attacks what its crosshair meets first. A hit on the copy fails only if, for every place the
  client can have both players at and every look it can have had, the guard's box is met before the copy's
  (`LastHitProof`, exact, no margin). A client that turned past the guard and met the copy where it sticks out is never
  a failure. Two proven hits confirm (weight 2, threshold 2.5, decay 0.05). Alerts only, no ban, no mitigation.
- **No hit is lost.** A hit on the copy that a normal player can have made goes to the guard; a hit that no client can make
  is dropped.
- **Without a guard.** `/cryon probe <player> lasthit` shows the player a guard of its own for 14 s (iron armor, the
  player's skin, moving from side to side), first healthy, then about to die, and tells the staff member who asked the result.
  No hit reaches the server.

Code: `LastHitChecks` (where the copy stands, the verdicts), `LastHitPlace`, `LastHitProof`, `DecoyHits`; in the plugin
`LastHitService` (fights), `LastHitCopy` (packets), `LastHitDummy` (the probe). The trace record `SERVER_DECOY` keeps it,
so a replay judges the same hits.

Simulated (`LastHitSimulationTest`): legit 0 failures and 0 lost hits in 36,026 clicks on 1.8.9 (341 on the copy) and
about 14,300 on each of ten releases from 1.9 to 1.21.11; on 1.8.9 a weakest-first aura is confirmed at the first or
second guard kill, on newer clients it takes more.

## KillAuraO: triggerbots that wait for the charge (2026-12-29, #815)

On a modern server a weapon charges between hits (13 ticks with a sword, 20-25 with an axe, 34 with a mace), so a
triggerbot there clicks once or twice a second. KillAuraI judges who clicks four times a second and more. What gives this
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
54 % without their clicks at nothing. A module that sometimes hits at once is KillAuraP's.

The first report needs odds of a million to one with all 26 kinds paid for, the second ten times more; the second confirms.

**Not judged.** A charge of less than 8 ticks (servers without the cooldown: KillAuraI), a player on its way up, one that
uses an item, whose eye height is changing or that may have skipped a tick, and a target with more than one possible
place. Another item in the hand starts the charge over, but not once a chance is open: an auto-mace takes the mace out
for the hit.

**Why a hand cannot.** In a tick of 50 ms it would have to hit within 17 ms (one standard deviation) of when it means to,
every time, though its reach is not drawn anywhere. Measured in `ChargedFightSimulation`: two players walk, strafe, jump,
knock each other back and dive with a mace; one of them has a mouse fitted to a real player
(`docs/HUMAN-MODEL.md`) and clicks by `ChargedHand`: it foresees when the other one comes into reach, reacts to it, or hits
to the rhythm of the charge.

| Simulated, clients 1.16.4 to 26.2 on servers 1.20.5 to 1.21.11 | Same tick | Within two | KillAuraO |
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

## KillAuraP: the triggerbot trap (2026-12-29, #830)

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
real player (KillAuraI's crosshair, with every place that player may have) says nothing either, whether a trap stood before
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
KillAuraI or KillAuraO. 1.9+ clients that click at nothing like a hand get 0.4 times as many: the attack indicator may blink.

**What it costs.** A tick without a lot costs a comparison. A click on it is dropped before the server hears of it, and the
checks count it as the hit it was to the client (sprint, charge). In watch-only mode nobody is shown one. To leave it out: `checks.KillAura.rules.P.enabled: false`.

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

## KillAuraQ: a stab before the spear is charged (2026-12-31, #956)

A 1.21.11+ client does not click at all while the spear in hand is not charged (`Minecraft.startAttack` asks
`Player.cannotAttackWithItem(stack, 0)`; the item's `minimum_attack_charge` is 1). The server lets a stab through up to five
ticks early. A program that stabs by packet, or as fast as the server takes it, uses those ticks.

**Rule.** Every attack and every stab sets the client's ticker to 0 and every tick adds 1. The ticks since the last one are the
most it can have; the highest attack speed the client may know gives the least it needs. Fewer ticks than that is a stab no
client makes. Such a client ends every tick with a packet, so its ticks are counted, not guessed. A change of the
item sets the ticker back as well, which only makes a real client wait longer.

A spear from a plugin or data pack that needs less than a full charge is not judged (`ModernItems.fullCharge`). Exact; threshold
2.5, so the second is confirmed. Alerts and log only. Code: `SpearChecks`; tests: `SpearChecksTest`, `ModernSpearTest`.

## KillAuraR: the axe for a raised shield (2026-12-31, #971)

An axe hit breaks a shield for five seconds. A shield breaker watches the player under the crosshair and, when the shield
is up, takes the axe out, hits and goes back to the sword. What gives it away is when the axe comes.

**What the client saw.** `RaisedShields` reads which hand another player uses (metadata) and whether that hand holds a shield
(equipment), and puts a transaction right behind the packet that raises or lowers one (`serverEntityShield`, also in the
trace). `Shields`, in `EntityTracker`, counts the ticks from the client's answer on, as `LivingEntity` does. A shield stops
hits only from its sixth tick (`BlocksAttacks.blockDelayTicks`), and a program may wait for that or not.

**Rule.** A chance opens in the first tick in which the crosshair is surely on one player only (`Crosshair`, as for KillAuraO)
whose shield is up, after a tick in which it was not so: once for the raised shield, once for the shield that stops hits.
For each number of ticks after it, 0 to 5, one kind of `Evidence` weighs "a program takes another item out then in 95 % of
the times" against "a hand in 70 %". An item in another tick, up to 20 later or 5 before the chance, speaks for the hand. No
other item at all says nothing: a hit with what is in the hand is nobody's fault. The first report needs odds of a million
to one with all 12 kinds paid for, the second ten times more; the second confirms.

**Why a hand cannot.** The other player chooses the moment. To answer it in the same tick in more than 70 % of the times, a hand
would have to answer all of them, foresee none, and be off by less than 25 ms (one standard deviation). The rule still holds
at 10 ms.

Not judged: ticks in which the player uses an item itself or may have skipped one, and a target with more than one possible
place.

| Simulated duels, clients 1.20.4 to 26.2 on servers 1.20.5 to 1.21.11 (`ShieldDuel`) | KillAuraR |
|---|---|
| Hands of any skill: react, foresee the shield, or take the axe out with the next click, 36 hours | 0 reports, evidence below 3 of 13.8 |
| Hands that only react, off by 20 ms, 36 hours | 0 reports, evidence below 3 of 13.8 |
| Hands that only react, off by 10 ms, 6 hours | 0 reports |
| The axe with the player's own click, 6 hours | 0 reports |
| Program that waits until the shield stops hits, axe at once / 1 / 3 ticks later | confirmed in 35 of 36 duels each, after 8.4 / 9.5 / 13.5 minutes (median) |
| Program that goes by the raised shield, axe at once / 2 ticks later | 35 and 36 of 36, 8.3 / 10.5 minutes |

Alerts and log only. Code: `ShieldBreakCheck`, `ShieldReaction`, `Shields`; in the plugin `RaisedShields`. Tests:
`ShieldBreakTest`, `ShieldsTest`, `RaisedShieldsTest`; simulator `sim19-shield-breaker`, `sim19-legit-shield-duel`.

## Alerts, buffer and confirmation

As for the other checks: every failed event is reported (staff alert with `cryon.alerts`, a line in
`violations.log`), and a per-player buffer decides whether it is **confirmed**. A failure adds
`1 + min(1, magnitude / 0.25)`, a pass removes `decay`, and a failure that leaves the buffer at or above `threshold` is
confirmed. A fails with magnitude 1 (weight 2), so a second failure within 30 passes of the first is
confirmed. D's weight grows with how far off the run's rotations were. `/ac info <player>` shows failures, flags and buffers.

| Setting | KillAuraA | KillAuraD | KillAuraE |
|---|---|---|---|
| threshold | 2.5 | 2.5 | 2.5 |
| decay (per pass) | 0.05 | 0.05 | 0.005 |
| margin | not used | 0.0 (fraction of a step a rotation may be off) | not used |

## Measured on recordings

**Real traces** (PaperSpigot 1.8.8, 1.8.9 client). `failed / confirmed`; in brackets the events
judged (attacks, combat rotations). HitboxA (geometry) is listed because it is what catches these auras. "Step not
learned": fewer than 24 calm pitch changes in the trace (these recordings start in the fight).

| Trace | Attacks | KillAuraA | KillAuraD | HitboxA | First confirmed attack |
|---|---|---|---|---|---|
| legit PvP, player A | 393 | 0 / 0 (393) | 0 / 0 (745) | 0 / 0 | none |
| legit PvP, player B | 192 | 0 / 0 (192) | 0 / 0 (489) | 0 / 0 | none |
| legit ~200 ms (Clumsy), 25 min | 447 | 0 / 0 (447) | 0 / 0 (11) | 0 / 0 | none |
| legit vs a player, ~340 ms (Clumsy) | 230 | 0 / 0 (230) | 0 / 0 (128) | 0 / 0 | none |
| legit vs a player, ~18 ms | 256 | 0 / 0 (256) | step not learned | 0 / 0 | none |
| 5 reach traces | 685 | 0 / 0 | 0 / 0 (666) | see reach-hitbox.md | |
| KillAura 360 degrees, range 4.2 | 708 | 0 / 0 (708) | step not learned | 513 / 512 | 2 |
| Hitboxes 2x | 335 | 0 / 0 (335) | step not learned | 247 / 246 | 2 |
| test 1: KillAura through a wall | 117 | 0 / 0 (117) | step not learned | 32 / 31 | 33 |
| test 2: 2 targets behind a wall, angle 90 then 360 | 472 | 0 / 0 (476) | step not learned | 248 / 246 | 2 |
| test 3: 2 targets | 144 | 0 / 0 (144) | step not learned | 94 / 93 | 2 |
| test 4: low angle (90 down to ~20 degrees), ~180 ms | 425 | 0 / 0 (425) | 0 / 0 (472) | 245 / 244 | 10 |
| test 5: as test 4, 16 ms | 227 | 0 / 0 (227) | 0 / 0 (129) | 118 / 116 | 3 |

The aura recorded here sends attacks in vanilla order (swing first, inside the tick) and sends no aim rotation of
its own: the rotations judged in tests 4 and 5 are the player's mouse (all whole steps). So A and D see nothing in these
traces; HitboxA catches the attacks whose look ray misses the target, those on a
second player in the same tick among them.

**How small an aura angle is caught** (tests 4 and 5, 652 attacks, by the horizontal angle between the sent look and
the target's centre). The hitbox is 0.8 wide with the collision border, so the look ray misses it horizontally beyond
about 7.6 degrees at 3 blocks and 11 degrees at 2 blocks (median distance 2.89). It does not correct the pitch
either, so some attacks inside that width still miss above or below the box.

| Horizontal angle off | Attacks | Caught by HitboxA | Of those, missed only in height |
|---|---|---|---|
| 15 degrees or more | 18 | 18 (100%) | 0 |
| 12-15 degrees | 126 | 100 (79%) | 0 |
| 9-12 degrees | 175 | 66 (38%) | 31 |
| under 9 degrees | 333 | 179 (54%) | 179 |

In the last part of both traces (the smallest angle) the attacks were at most 5.6-11 degrees
off and 31-72% were still caught. An aura that only attacks targets whose hitbox is under the crosshair is
geometrically a legit hit; it can only be caught by its rotations (the aim checks, if it rotates) or by its clicking (not built).

**Simulation** (`KillAuraChecksTest`, a 1.8.9 client written from the reference: frames, ticks, mouse counts, smoothed
camera, packet handling at frame start; server-side wire log only). Legit: 21 profiles, 10 seeds each, 8 simulated
hours with 250 ms ping and 80 ms jitter, 20-400 fps with stutters, 16 cps at 20 fps, cinematic camera all the time or
during fights, OptiFine zoom (smoothing and mouse-scaling), sensitivity changes, sensitivity 0% and 200%, server
teleports, respawn, yaw near 3,000,000, no sprint, fights of 30-60 s. **0 failures** in 144,350 judged attacks
(KillAuraA) and 271,571 combat rotations (KillAuraD). A 20-seed run of the same
profiles gave 0 too.

Auras, 10 seeds x 2 min each; seconds from the start of the first fight, worst seed:

| Aura | Check | Failed / judged | First alert | First confirmed |
|---|---|---|---|---|
| no swing | KillAuraA | 5,560 / 5,560 attacks | 0.6 s | 0.8 s |
| post (attacks after the flying packet) | KillAuraA | 5,731 / 5,780 attacks | 0.2 s | 0.7 s |
| sprint reset before every attack | KillAuraA | 5,780 / 5,780 attacks | 0.2 s | 0.6 s |
| visible rotations onto the target | KillAuraD | 168 runs, holding 11,898 of 12,250 combat rotations | 6.9 s | 14.6 s |
| silent rotations (flying packet only) | KillAuraD | 168 runs, holding 12,018 of 12,251 | 6.9 s | 14.6 s |
| rotations rounded to the mouse step ("GCD fix") | KillAuraD | 0 (by construction) | | |

In fights of 30-60 s (10 seeds x 5 min) the rotating auras fail KillAuraD 298 times each, about once per 200 ticks of
fighting. `sim-aura-smooth-unrounded` (smoothed aim without whole mouse steps) is confirmed by KillAuraD alone.

## Limitations

- KillAuraD needs about 24 calm pitch changes (a few seconds of looking around outside fights) before it judges
  anything, and re-learns after a sensitivity change. It judges a fight when plain mouse movement follows it, so its
  first alert comes at the end of a fight (up to 15 s to confirmed in the simulation).
- KillAuraA catches a post aura only when a transaction answer lands between the attack and the next flying packet.
- KillAuraA and KillAuraD still judge riding players.
- 1.9+ clients (ViaVersion, from 2026-12-21): KillAuraA (the swing directly after the attack, from 2026-12-22 the whole
  order) and KillAuraI (only on spans proven one tick) as version branches; from 2026-12-22 also KillAuraD, F, G
  and M with the tick gap of each flying packet (KillAuraG: a one-frame jump of a 1.11+ client at a low frame rate is not
  judged), and (#390) KillAuraE, J and KillAuraA's attack in the middle of a dig, with the use a 1.9+ client surely goes
  on with (`SureUse`); from 2026-12-26 also KillAuraH. Facts, rules and measurements: `docs/CLIENT-1.9.md`, "KillAura and AutoClicker" and "Aim".

## Modern servers (from 2026-12-22)

On a modern server (`docs/design/multi-server-version.md`; behind `-Dcryon.modernServer=true`) A, D, F, G, I,
M and O and every Aim check judge 1.14+ clients by the same version branches, on what that server itself says:

- **Turns by the server.** `ClientboundPlayerRotationPacket` (1.21.2+) turns the player without a teleport id and is
  answered at once with a look packet; `ServerTurns` matches the answer by the transactions around it, so neither the
  turn nor the answer is the player's hand. `ClientboundPlayerLookAtPacket` has no answer: the next turn is unknown.
- **Size.** Aim, snaps and the triggerbot look from the eye and at the box as the server's pose, `scale` and
  `entity_interaction_range` make them, for the player and for the target.
- **KillAuraI counts a click on a block.** A 1.9+ client sends the START of a dig before its swing, and a block that
  breaks at once gives no ABORT. Such a click missed the player next to it, as a click into the air does. Without it
  the packet fuzzer's legit clients were flagged (they click on blocks around their target); also right for 1.9+
  clients on a 1.8 server.

- **KillAuraE behind a shield.** A shield, a crossbow, a trident and a plugin's own item count from the server's flag byte
  on (`USE_HELD`, `docs/CLIENT-1.9.md`, "On a modern server"). `ModernUseAttackTest`: hits from behind a raised shield are
  flagged in 40 to 60 % of their attacks, no legit fighter once.

Measured:

- `PacketFuzzTest.modernServer`, 2,000 connections of 1.20.5-26.4 clients (about 66 hours of play, with `/rotate`, look-at,
  scale and reach changes): 0 flags of KillAuraA, D, I and M. The fuzzer's mouse is no hand, so it says nothing
  about F, G and Aim.
- `ModernServerAuraTest` (simulated hands and auras, 1.20.5 and 1.21.11): every legit profile and mouse x 3 seeds without
  a failure; every aura of the 1.9+ aim simulation, no swing (A) among them, confirmed. It does not turn
  or resize the player.
- Paper 1.21.11 (`LiveModernServerTest`): no swing gives KillAuraA, everyone near in one tick HitboxA, a look at the
  target only for the tick of the hit KillAuraG; no flag on the two legit clients, which the server turns 5 times in the
  fight.

## Ideas from other anticheats

Studied for ideas only, no code copied. NoCheatPlus (GPLv3): `NoSwing`, the multi-target `Angle` heuristic, `Visible`
(hits through blocks by ray tracing the server's world; WallA proves a wall instead and tracks what the client had).
Hawk (GPLv3): `FightMulti` (several entities in one tick), `FightSynchronized` (attacks timed with movement packets) and
occlusion checks. GrimAC (GPLv3): packet-order checks (`PacketOrder`, `Post`; the idea of an attack while using an item for KillAuraE) and the aim processor's sensitivity estimate from the greatest common divisor of rotation changes, which KillAuraD
replaces with a fit of the vanilla step formula over calm pitch changes only.
