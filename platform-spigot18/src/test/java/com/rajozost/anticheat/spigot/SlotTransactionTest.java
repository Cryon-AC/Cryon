package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.badpackets.BadPacketsChecks;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * A server tick that replaces the stack in hand and writes nothing else: the outbound bridge adds a transaction behind
 * it, so a use the client starts in its next tick is known to come after it.
 */
class SlotTransactionTest {

    private final List<Violation> raised = new ArrayList<>();
    private final SlotWire wire = new SlotWire();

    SlotTransactionTest() {
        wire.session.register(new BadPacketsChecks(CheckConfig::defaults, raised::add));
        wire.session.sink().clientEntityAction(wire.now, ConnectionEvents.ACTION_START_SPRINTING);
        wire.clientTick();
    }

    /** NoSlow: blocks in the tick after the packet, and its sprint goes on. */
    private void blockAndSprintOn() {
        wire.answer();
        wire.block();
        for (int i = 0; i < 4; i++) {
            wire.clientTick();
        }
        assertEquals(1, raised.stream().filter(v -> v.check == CheckType.BADPACKETS_G).count(), raised.toString());
    }

    @Test
    void blockRightAfterASlotPacketIsJudged() {
        wire.session.packets.sendTransaction(); // the server tick's own
        wire.slot(36, SlotWire.sword(12));
        assertEquals(2, wire.transactions.size());
        blockAndSprintOn();
    }

    @Test
    void blockRightAfterAnInventoryPacketIsJudged() {
        wire.session.packets.sendTransaction();
        wire.inventory(SlotWire.sword(12));
        assertEquals(2, wire.transactions.size());
        blockAndSprintOn();
    }

    /** Another slot ends nothing. */
    @Test
    void otherSlotsAddNoTransaction() {
        wire.slot(37, SlotWire.sword(12));
        wire.slot(9, SlotWire.sword(12));
        assertEquals(0, wire.transactions.size());
    }
}
