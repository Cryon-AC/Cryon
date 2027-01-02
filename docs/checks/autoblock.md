# AutoBlockA, AutoBlockB, AutoBlockC, AutoBlockD

AutoBlockA and B are two signs of one rule, the order of block and unblock. AutoBlockC (attacks while blocking) and
AutoBlockD (right clicks a vanilla click cannot send) have their own sections at the end.

| Rule | Fails when | Judged per | Magnitude |
|---|---|---|---|
| AutoBlockC | an attack while an item is in use (sword block, bow, eating, drinking), in the tick of a release, or after an item use in its tick (AutoBlock) | attack | 1 |
| AutoBlockD | a right click on a player (`C02` INTERACT/INTERACT_AT) that `rightClickMouse` cannot send: unpaired packets, a hit point off the hitbox, or while blocking (aura "interact" AutoBlock) | right click | 1 |

## AutoBlockA and AutoBlockB: block and unblock order

The order of sword block (`C08` item use) and unblock (`C07 RELEASE_USE_ITEM`) packets a 1.8.9 client can send.
Exact rules from `Minecraft.runTick`, judged at each tick-ending flying packet. Code:
`core/.../check/autoblock/AutoBlockChecks.java`; unit tests `AutoBlockChecksTest`. Alerts and `violations.log` only
(ban-vl 0, no mitigation). Idea from Grim's `PacketOrderI` (see `CREDITS.md`).

| Check | Fails when | Targets |
|---|---|---|
| AutoBlockA | a `C08` (item use or block click) while a sword block or bow draw started in an earlier tick surely still goes on | aura "packet"/"fake" AutoBlock that re-sends the block every tick or after every hit without unblocking |
| AutoBlockB | a `C07` release and a `C08` in the same tick, in either order | aura AutoBlock that unblocks and re-blocks around its hit in one tick, NoSlow "switch" modes |

Related, already in place: an attack while blocking or in a release tick is AutoBlockC, an entity right click
(`C02`) while blocking AutoBlockD, a release without a use BadPacketsI, sprint while blocking BadPacketsG. An AutoBlock
that keeps this order but holds its packets back, so that the block stays up through a hit or the release arrives only
with the next block, is BlockHitA's (`blockhit.md`).

## Rules

`runTick` handles the use key once per tick, before the tick's flying packet. While an item is in use it can only
release it (`onStoppedUsingItem`, only when the use key is up) and drains every attack, use and pick click of the
tick. Otherwise it runs the attack clicks, then `rightClickMouse` per use press (block click `C08` with a position,
then `sendUseItem` `C08` face 255 that starts the block). The held-key repeat calls `rightClickMouse` only while no
item is in use.

**A.** So no `C08` can come while the client is still using an item from an earlier tick. "Surely still using": a
sword block or bow draw (`traceItemUse` kind) started in an earlier tick, and since then no release, no slot change
(`C09` to another slot), from 1.9 no window click on the slot in hand (slot 36 + held slot in window 0, or a number-key
swap with it; up to 1.8.9 the release comes before any click, 2026-12-22, `docs/checks/killaura.md`), not creative (the client swaps the stack in
hand itself), and no server packet that may have replaced the stack in hand (`S2F`/`S30` on the held slot, `S09`,
respawn) that the client may have processed: until it answered the transaction written before that packet the use
surely goes on (review 2026-12-20: it was dropped when the packet was written, so the durability update after each hit
hid a re-block for a round trip). An `S09` counts also when it names the slot in hand ("A switch the server hides"). A use sent while such a packet is on its way goes on the same way until the client
answered the transaction before it (1.7/1.8; `ServerEnds`, 2026-12-25; from 1.9 it is not tracked). If the `C08` names a
sword or bow that only this packet put in its hand, the client has the packet and the use is sure from its start
(`HandProof`, 2026-12-27; before, a block begun right behind a new sword was not judged until the next click). A `C08`
while a use surely goes on does not replace it. Several `C08`s in one tick are
fine (buffered presses, block click + use). Food and potions are not tracked (they end without a packet).

**B.** After a release the use key is up, so nothing right-clicks later in that tick; a `C08` starts a use only after
the tick's release point, so no release can follow it in the same tick. Any tick with both fails.

Not judged: ticks where the camera may have been another entity (several client ticks between two flying packets)
and ticks where spectator mode is possible. A failure weighs 2, a judged click/release tick removes 0.005, threshold
3.5: the second failure within 100 judged events is confirmed (until 2026-12-25 0.05: within 10, too few in a crit fight,
[AutoBlockC](#autoblockc-attacks-while-blocking-2026-11-17)).

Better than Grim's `PacketOrderI`: Grim judges only inside one tick (release after a right click, use after a
release); AutoBlockA also catches a re-block across ticks with no unblock at all, which keeps every hit inside the
block and so never trips a per-tick rule.

### The client's inventory is ahead (2026-12-31)

What a `C08` starts was read from the server's inventory when it arrived. The client's may be another one, and then the use
never began on it (AutoBlockA, AutoBlockC and the slowdown of NoSlowA and PredictionA). `OwnItems` follows the difference, and
such a use is unclear, so nothing is judged on it:

| The client | Until |
|---|---|
| Moved stacks in its inventory (`C0E`) and names another item than the server has in that slot, or draws a bow | The server's main thread has handled the click (two server ticks) |
| Has no arrow, as its first one is on its way or not written yet | It answered the transaction after the `S2F`/`S30` with it |
| Shot its last arrow (`C07`), gone for the client at once | The server's main thread has handled the release |

One more arrow for a client that has some changes nothing, and neither does another item named without a click.
`OwnItemsTest`: the four legit uses failed AutoBlockA before, and a use the client surely has is still judged. Left: two
releases with two arrows while the server's main thread stalls.

## 1.9+ clients (ViaVersion, from 2026-12-22)

A and B judge 1.9+ clients that join through this server's ViaVersion, as version branches. The key
handling is the same in every release read (1.9.4, 1.12.2, 1.21.3, 26.1, decompiled): `handleKeybinds` releases only
while an item is in use and then drops the tick's clicks, otherwise it runs each buffered press through
`startUseItem` and repeats it while the key is held, no item is in use and `rightClickDelay` (4) ran out.
`startUseItem` sends `USE_ITEM` for each hand with a non-empty stack until one starts a use. What differs is the sword
block, which a 1.9+ client does not have and gets from ViaVersion (`core/.../version/SwordBlocking.java`,
`docs/CLIENT-1.9.md`):

| Client | ViaVersion | The block on the client | Judged |
|---|---|---|---|
| 1.9-1.21.3 | `shield-blocking: true` (default) | A shield ViaVersion puts in the off hand. Default: the main hand's `USE_ITEM` is cancelled and the off hand's becomes the `C08`; `no-delay-shield-blocking`: the main hand's becomes the `C08`, sent before the client may have a shield; `show-shield-when-sword-in-hand`: the shield stays while a sword is held. | A and B, with ViaVersion's shield packets (below) |
| 1.9-1.21.3 | `shield-blocking: false` | Nothing: the sword starts no use, so the client sends a `C08` every 4 ticks while the key is held. | Sword blocks not tracked; bows judged |
| 1.21.4 | 5.2.1+ (5.2.0: as 1.9-1.21.3) | The sword itself, made a consumable with the block animation. | A and B as 1.8 |
| 1.21.5+ | 5.3.0+ | The sword itself (`blocks_attacks`). | A and B as 1.8 |
| any 1.9+ | on a proxy | Settings unknown; the whole 1.8 set waits for the proxy's version and then judges only the combat branches (`LateViaCombat`). | Not judged |

**ViaVersion's shield packets.** With the shield patch ViaVersion takes the shield away (an equipment packet of its
own) at every release, drop and use of another item, gives it back with the next block, and with
`show-shield-when-sword-in-hand` syncs it after slot changes, window clicks and slot updates of the server. The
server never sees these packets, and each may end the client's block without a release: an empty off hand ends any
off-hand use, and up to 1.12.2 a new shield stack does too (`updatingUsingItem` compares by identity there, by item
from 1.13). With `no-delay-shield-blocking`, the first block after a release reaches the server before the client may
have the shield to block with. So a sword block is "surely going on" only if its `C08` came after the client answered
a transaction written after the last such moment. ViaVersion queues its packet on the connection's event loop
(`scheduleSend`), behind transaction writes already queued there, so the third transaction after the moment is taken
(two queued writes, 100 ms of backlog; `AutoBlockChecks.VIA_MARGIN`). The cost is about one round trip after each
release in which a re-block is not judged; the first moment of a block is not seen when ViaVersion cancelled its
`C08`, which only makes more blocks unjudged.

**Also 1.9+:** the client drops its stack and moves window stacks itself (1.8.9 waits for the server), so a drop or
any window click that can move the stack ends the use; a click on its off-hand slot reaches the server as a throw. B is judged only on spans
proven to be one tick (`TickSpans.skippedBeforeTick() == 0`): a release and the next block may lie in two ticks
that sent one flying packet.

**Not on this server.** Shield warm-up (5 ticks), the axe disabling a shield, sweep attacks, offhand swaps (`PLAYER_ACTION`
status 6 is cancelled by ViaVersion; the client never swaps by itself), totems and the mace are server-side 1.9+
mechanics or items a 1.8 server does not have: nothing reaches it.

**Measured.** `ModernAutoBlockTest` simulates the client above with ViaVersion 5.13's translation (each mode, the patch
off, 1.21.4+ swords) at 0/25/75/150 ms each way with up to 80 ms of jitter, a blockhitter that re-presses the key in
the next tick, taps twice in a tick and holds 1-12 ticks, and ViaVersion's packet behind a queued transaction half the
time: 1.9.4, 1.12.2, 1.16.5, 1.21.3, 1.21.4, 1.21.11, 3 seeds, 2 minutes each: 0 failures of A and B. Without the
shield packets a 1.9.4 client fails A 28 times in 2 minutes at 25 ms; with only one transaction of margin, 5 times
(no-delay mode, 75 ms); a sword `C08` tracked with the patch off, 467 times. A packet AutoBlock (the block re-sent
every tick) is confirmed by A in every mode and release at every network; unblock and re-block in one tick by B
(1.12.2, 1.16.5, 1.21.4). The real 1.21.9+ trace (`ViaTraceTest`, 49 judged clicks): 0 failures.

**The flag byte (2026-12-22).** The byte of a release, or of any flag change the server sent before it read the next
`C08`, stops the use the client has started since (`docs/CLIENT-1.9.md`, "The server's flag byte"); with the key held it
clicks again after 4 ticks, without a release. A no longer counts a use as going on once the client may have processed such
a byte. Before: 64 failures of A in 2 minutes for a legit 1.21.4 blockhitter at 150 ms ping; now 0 in the simulation above,
which sends the byte and starts and stops the use by it.

## Measured (2026-12-05)

| Set | A judged clicks | A failures | B judged release ticks | B failures |
|---|---|---|---|---|
| Corpus (`CorpusTest`) | 3,206 | 0 | 2,258 | 0 |
| `/mnt/project-files/traces` (175 traces) | 2,660 | 0 | 1,670 | 0 |

The traces cover legit blockhitting under ping, jitter and packet loss (corpus) and the aura traces;
none of the auras in them uses an AutoBlock mode that sends these packets, so the cheat side is unit tests
only (packet AutoBlock, re-block after hits, unblock-hit-block in one tick, NoSlow switch).

## Worn items and server slots (2026-12-31)

**A worn bow.** A shot wears the bow, and its `S2F` comes a round trip later, on a line or a client that stutters in the
middle of the next draw. `EntityPlayer.onUpdate` compares the stack in use with the one in hand by identity, so the new
stack ends the draw without a `C07`, and the held key clicks again: a new `C08`, and a new slowed draw. A, AutoBlockC,
BadPacketsG and PredictionA let the use end with that packet and not before; a click without one still fails.

**A switch the server hides.** Two rare legit failures, found with the vanilla client code and a server that sets slots at
random (about 1 in 200 of its runs):

- A key takes the client to another slot, which ends the use in that tick; an `S09` back to the slot it had arrives
  before `syncCurrentPlayItem` reports the switch, so no `C09` is ever sent. From the `S09` on, a use is sure only until
  the client answered the transaction before it (A), or not at all until the next use (AutoBlockC, BadPacketsG).
- The client's first `C09` after its join named the same slot as an `S09` on its way, and was not taken for its own
  switch.

`VanillaClientTest` judges A, AutoBlockC and BadPacketsG besides PredictionA since: sword, bow, golden apple and steak in
use, with `S2F`, `S30`, `S09` and hits at any time. 14 scenarios, 3 sets of events, seeds 0-449: 0 failures. The same
client that clicks on while it uses an item fails A (`clicksDuringAUseAreFlagged`).

## Known false positives and risks

None in the traces. Risks: a client mod that right-clicks outside `runTick` (none known for 1.8.9); a lossy uplink
cannot cause either, since TCP keeps the order and a tick's packets stay between its two flying packets.

## AutoBlockC: attacks while blocking (2026-11-17)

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
failed on the old code, and the same in AutoBlockA, AutoBlockD and BadPacketsG (they share the model):

- *Any window click ended the use.* One click on a slot the sword is not in, or in a window the server never opened
  (it ignores such a click), made the rest of the block unjudged. A sword or bow is a stack of one, so only a click on
  the hotbar slot in hand (window 0, slot 36 + held slot) or a number-key swap with that slot (mode 2, button = held
  slot) can move it; any other window was opened with an `S30`, which ends the use already
  (`WindowState.handClicksThisTick`). Simulated AutoBlock (hold the block, hit every 2-4 ticks, one such click per
  block): AutoBlockC 996 failures without the click, 0 with it; now 996 with it too.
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
any ping or server lag; the bound NoSlow and PredictionA use. An attack or right click on a player (AutoBlockD) in that
time fails as during a block. 0 failures on the corpus and the archive (the fuzzer's client does not eat).

**A meal that ends early (2026-12-29, #469).** The 32 ticks are not the server's: `EntityPlayer.l` counts them, once for
every flying packet, and a second `C08` of the same stack does not start them again. After a stall the ticks that waited
arrive at once, and the meal ends before the client has answered 30 transactions. An honest player who right-clicked
right after it failed AutoBlockD (two live bots on lines with a full upload), and PredictionA took it for slowed. The
`S2F` of the eaten stack told of the end, but that comes one to five ticks later. The `S19` itself is read now
(`ConnectionEvents.serverUseDone`, 1.8 servers) and ends the use as a server packet does. `MovementSimulation.mealsByPacket`
plays such a server: without the `S19` PredictionA fails up to 16 ticks in 5 minutes, with it none.

**A use that only looks over (2026-12-22, #323).** The server keeps a use going until its own player tick finds another
stack in hand; what ends it in the model but not there hid every attack that followed:

- *A click on the slot in hand.* A mode 3 click does nothing in survival, but it counted as "may have moved the sword".
  Up to 1.8.9 no such click exists during a use: the inventory key opens `GuiInventory` in the key loop of `runTick`,
  `setIngameNotInFocus` lets every key go, and the item-use part of the same tick, which runs behind that screen too
  (`allowUserInput`), sends `C07` RELEASE because the use key is up. Read in the 1.8.9 and 1.7.10 clients. The click no
  longer ends a use there (AutoBlockC/J, AutoBlockA, BadPacketsG). 1.9+ clients keep the old rule for clicks that can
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
itself (pick block, creative inventory, `C10`), which ends a block without a packet; alfa in gmc failed AutoBlockC x95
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

## AutoBlockD: right clicks a vanilla client cannot send (2026-11-22)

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
   (Reach module, ReachD), judged there: a reach cheat with block-hits raised AutoBlockD on every block-hit (build 147).
   An interior point is not made up either while the attacker's eye may be inside a box moved towards it (its ray
   leaves through the far face, inside the vanilla box).
   On a modern server the box is the target's own, from the pose and scale the server stated: inside it, a point must
   lie on that box's surface. While a change of either is in flight only a point outside every box is made up
   (2026-12-22, found by the fuzzer: a right click on a player scaled below 1 failed).
3. `rightClickMouse` is not called while an item is in use, nor in a tick that releases one (the same rule as
   AutoBlockC for attacks). Two right clicks in one tick after a `C08` are vanilla (two presses of the use key).

From 26.1 (the client or the server) a right click is one packet on its way, so its pair is not judged, and its hit point
is rounded (`Translation.oneRightClick`, `docs/checks/misplace.md`). A spear's ray (1.21.11+) begins two blocks from the
eye, often inside the player it is charged at, so with one in the hand MisplaceA judges a point inside the box
(2026-12-31, `reach-hitbox.md`).

A right click fails when its INTERACT has no INTERACT_AT on the same entity directly before it, an INTERACT_AT on a
tracked player has no INTERACT directly after it (any packet but a keep-alive between them counts), the hit point is
off both boxes, it came in the tick of a release, or while a use (from 2026-12-22 also eating and drinking) from an
earlier tick surely goes on (AutoBlockC's model: not in creative, no click that may have moved the stack in hand, no server packet the client may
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
