package com.rajozost.anticheat.core.check.badpackets;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.version.Protocols;

/** BadPacketsG: still sprinting while blocking with a sword, from the item use, its end and the slot changes. */
final class SwordBlockRule {

    private final PacketRule rule;
    private long tick;
    private boolean blocking;
    private long since;
    private boolean failed;
    /** Sequence written before the last server packet that ends the use; a C08 sent before it was processed ends. */
    private long serverEndSeq = Long.MIN_VALUE;
    /**
     * Sequence written before the first server packet that ends the current block, or {@link Long#MAX_VALUE}: the
     * block surely goes on until the client answered it.
     */
    private long endSeq = Long.MAX_VALUE;
    private boolean pending;
    private boolean slotChanged;

    SwordBlockRule(PacketRule rule) {
        this.rule = rule;
    }

    void onSlotChange() {
        slotChanged = true;
    }

    void onUse(PlayerContext player, int kind) {
        long acked = player.latency().ackedSequence();
        boolean tracked = kind == ConnectionEvents.USE_BLOCK && acked > serverEndSeq;
        if (!tracked && blocking && acked < endSeq) {
            return; // a C08 while the block surely goes on does not end it
        }
        blocking = tracked;
        since = tick;
        failed = false;
        endSeq = Long.MAX_VALUE;
    }

    void onUseEnd(PlayerContext player, boolean fromServer) {
        if (!fromServer) {
            blocking = false;
            return;
        }
        serverEndSeq = player.latency().sentSequence();
        if (blocking && endSeq == Long.MAX_VALUE) {
            endSeq = serverEndSeq;
        }
    }

    /** Sprinting at a tick end while blocking; judged once the next tick shows no silent end (C09, click in hand). */
    void onTick(PlayerContext player) {
        boolean silentEnd = slotChanged || player.window().handClicksThisTick() > 0;
        slotChanged = false;
        if (pending) {
            pending = false;
            if (!silentEnd && !failed) {
                failed = true;
                rule.fail(player, "kept sprinting while blocking with a sword (" + (tick - since)
                        + " ticks after the block started)");
            }
        }
        if (player.window().handClicksThisTick() > 0 || player.latency().ackedSequence() >= endSeq) {
            // A click on the slot in hand may move the sword away, which ends the block without a packet; so does the
            // server packet that replaced it once the client may have processed it.
            blocking = false;
        }
        // 1.14+ keep sprinting while they use an item (Protocols.itemUseStopsSprint); a 1.9-1.13.2 client only blocks
        // when ViaVersion's shield-blocking put a shield in its off hand, which the server does not see.
        if (blocking && !player.selfPossiblyRiding() && player.self().sprintKnown()
                && !Protocols.newerThan18(player.protocol())) {
            rule.count();
            if (player.self().sprinting()) {
                pending = true;
            } else {
                rule.pass();
            }
        }
        tick++;
    }
}
