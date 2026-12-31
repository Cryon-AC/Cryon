# AutoBlockA, AutoBlockB

The order of sword block (`C08` item use) and unblock (`C07 RELEASE_USE_ITEM`) packets a 1.8.9 client can send.
Exact rules from `Minecraft.runTick`, judged at each tick-ending flying packet. Code:
`core/.../check/autoblock/AutoBlockChecks.java`; unit tests `AutoBlockChecksTest`. Alerts and `violations.log` only
(ban-vl 0, no mitigation). Idea from Grim's `PacketOrderI` (see `CREDITS.md`).

| Check | Fails when | Targets |
|---|---|---|
| AutoBlockA | a `C08` (item use or block click) while a sword block or bow draw started in an earlier tick surely still goes on | aura "packet"/"fake" AutoBlock that re-sends the block every tick or after every hit without unblocking |
| AutoBlockB | a `C07` release and a `C08` in the same tick, in either order | aura AutoBlock that unblocks and re-blocks around its hit in one tick, NoSlow "switch" modes |

Related, already in place: an attack while blocking or in a release tick is KillAuraE, an entity right click
(`C02`) while blocking KillAuraJ, a release without a use BadPacketsI, sprint while blocking BadPacketsG. An AutoBlock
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
[KillAuraE](killaura.md#killaurae-attacks-while-blocking-2026-11-17)).

Better than Grim's `PacketOrderI`: Grim judges only inside one tick (release after a right click, use after a
release); AutoBlockA also catches a re-block across ticks with no unblock at all, which keeps every hit inside the
block and so never trips a per-tick rule.

### The client's inventory is ahead (2026-12-31)

What a `C08` starts was read from the server's inventory when it arrived. The client's may be another one, and then the use
never began on it (AutoBlockA, KillAuraE and the slowdown of NoSlowA and PredictionA). `OwnItems` follows the difference, and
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
stack ends the draw without a `C07`, and the held key clicks again: a new `C08`, and a new slowed draw. A, KillAuraE,
BadPacketsG and PredictionA let the use end with that packet and not before; a click without one still fails.

**A switch the server hides.** Two rare legit failures, found with the vanilla client code and a server that sets slots at
random (about 1 in 200 of its runs):

- A key takes the client to another slot, which ends the use in that tick; an `S09` back to the slot it had arrives
  before `syncCurrentPlayItem` reports the switch, so no `C09` is ever sent. From the `S09` on, a use is sure only until
  the client answered the transaction before it (A), or not at all until the next use (KillAuraE, BadPacketsG).
- The client's first `C09` after its join named the same slot as an `S09` on its way, and was not taken for its own
  switch.

`VanillaClientTest` judges A, KillAuraE and BadPacketsG besides PredictionA since: sword, bow, golden apple and steak in
use, with `S2F`, `S30`, `S09` and hits at any time. 14 scenarios, 3 sets of events, seeds 0-449: 0 failures. The same
client that clicks on while it uses an item fails A (`clicksDuringAUseAreFlagged`).

## Known false positives and risks

None in the traces. Risks: a client mod that right-clicks outside `runTick` (none known for 1.8.9); a lossy uplink
cannot cause either, since TCP keeps the order and a tick's packets stay between its two flying packets. Wanted: a
trace of an aura with AutoBlock (packet/interact/fake modes) and of NoSlow switch.
