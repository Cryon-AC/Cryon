package com.rajozost.anticheat.core.check.badpackets;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.self.SureUse;
import com.rajozost.anticheat.core.version.Protocols;

/** BadPacketsG: still sprinting while the client surely blocks with a sword ({@link SureUse}). */
final class SwordBlockRule {

    private final PacketRule rule;
    private final SureUse use = new SureUse(0);
    private long tick;
    private long since;
    private boolean failed;
    private boolean pending;
    private boolean slotChanged;

    SwordBlockRule(PacketRule rule) {
        this.rule = rule;
    }

    void onSlotChange() {
        slotChanged = true;
    }

    void onUse(PlayerContext player, int kind) {
        boolean block = kind == ConnectionEvents.USE_BLOCK;
        if (!block && use.surely(player, player.latency().ackedSequence())) {
            return; // a C08 while the block surely goes on does not end it
        }
        use.start(player, block ? kind : ConnectionEvents.USE_NONE);
        since = tick;
        failed = false;
    }

    void onUseEnd(PlayerContext player, boolean fromServer) {
        use.end(player, fromServer);
    }

    void onServerSlot() {
        use.slotSet();
    }

    /** Sprinting at a tick end while blocking; judged once the next tick shows no silent end (C09, click in hand). */
    void onTick(PlayerContext player) {
        boolean handClick = player.window().handClicksThisTick() > 0;
        boolean silentEnd = slotChanged || handClick;
        slotChanged = false;
        if (pending) {
            pending = false;
            if (!silentEnd && !failed) {
                failed = true;
                rule.fail(player, "kept sprinting while blocking with a sword (" + (tick - since)
                        + " ticks after the block started)");
            }
        }
        if (handClick) {
            // A click on the slot in hand may move the sword away, which ends the block without a packet.
            use.end(player, false);
        }
        // 1.14+ keep sprinting while they use an item (Protocols.itemUseStopsSprint); a 1.9-1.13.2 client only blocks
        // when ViaVersion's shield-blocking put a shield in its off hand, which the server does not see.
        if (!Protocols.newerThan18(player.protocol()) && use.surely(player, player.latency().ackedSequence())
                && !player.selfPossiblyRiding() && player.self().sprintKnown()) {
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
