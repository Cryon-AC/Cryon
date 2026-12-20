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
(`C02`) while blocking KillAuraJ, a release without a use BadPacketsI, sprint while blocking BadPacketsG, blocking
through hits while holding packets BlockHitA.

## Rules

`runTick` handles the use key once per tick, before the tick's flying packet. While an item is in use it can only
release it (`onStoppedUsingItem`, only when the use key is up) and drains every attack, use and pick click of the
tick. Otherwise it runs the attack clicks, then `rightClickMouse` per use press (block click `C08` with a position,
then `sendUseItem` `C08` face 255 that starts the block). The held-key repeat calls `rightClickMouse` only while no
item is in use.

**A.** So no `C08` can come while the client is still using an item from an earlier tick. "Surely still using": a
sword block or bow draw (`traceItemUse` kind) started in an earlier tick, and since then no release, no slot change
(`C09` to another slot), no window click on the slot in hand (slot 36 + held slot in window 0, or a number-key swap
with it; any other click cannot move a stack of one, review 2026-12-20), not creative (the client swaps the stack in
hand itself), and no server packet that may have replaced the stack in hand (`S2F`/`S30` on the held slot, `S09`,
respawn) that the client may have processed: until it answered the transaction written before that packet the use
surely goes on (review 2026-12-20: it was dropped when the packet was written, so the durability update after each hit
hid a re-block for a round trip). A use sent before the client processed such a packet is not tracked, and a `C08`
while a use surely goes on does not replace it. Several `C08`s in one tick are
fine (buffered presses, block click + use). Food and potions are not tracked (they end without a packet).

**B.** After a release the use key is up, so nothing right-clicks later in that tick; a `C08` starts a use only after
the tick's release point, so no release can follow it in the same tick. Any tick with both fails.

Not judged: ticks where the camera may have been another entity (several client ticks between two flying packets)
and ticks where spectator mode is possible. A failure weighs 2, a judged click/release tick removes 0.05, threshold
3.5: the second failure within ~30 judged events is confirmed.

Better than Grim's `PacketOrderI`: Grim judges only inside one tick (release after a right click, use after a
release); AutoBlockA also catches a re-block across ticks with no unblock at all, which keeps every hit inside the
block and so never trips a per-tick rule.

## Measured (2026-12-05)

| Set | A judged clicks | A failures | B judged release ticks | B failures |
|---|---|---|---|---|
| Corpus (`CorpusTest`) | 3,206 | 0 | 2,258 | 0 |
| `/mnt/project-files/traces` (175 traces, `AutoBlockStatsTest`) | 2,660 | 0 | 1,670 | 0 |

The traces cover legit blockhitting under ping, jitter and packet loss (corpus) and the aura traces (Vape, Slinky,
others); none of the auras in them uses an AutoBlock mode that sends these packets, so the cheat side is unit tests
only (packet AutoBlock, re-block after hits, unblock-hit-block in one tick, NoSlow switch).

## Known false positives and risks

None in the traces. Risks: a client mod that right-clicks outside `runTick` (none known for 1.8.9); a lossy uplink
cannot cause either, since TCP keeps the order and a tick's packets stay between its two flying packets. Wanted: a
trace of an aura with AutoBlock (packet/interact/fake modes) and of NoSlow switch.
