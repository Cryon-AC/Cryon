package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityStatus;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetPlayerInventory;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetSlot;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.check.autototem.TotemPopTrial;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.spigot.engine.ServerEngine;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

/** The pops staff shows a player, on the wire. */
class FakePopsTest {

    private static final Object PLAYER = new Object();

    private final List<PacketWrapper<?>> own = new ArrayList<>();

    private ModernWire wire(int client, int server) {
        ModernWire wire = new ModernWire(client, server, 1, v -> { });
        wire.engine.offHand = ConnectionEvents.ITEM_TOTEM;
        own.clear();
        ModernWire.Api.own = own::add;
        return wire;
    }

    @AfterEach
    void nobodyListens() {
        ModernWire.Api.own = packet -> { };
    }

    /** The pop, the empty off hand, and in the end everything the server has. */
    @Test
    void aPopEmptiesTheOffHand() {
        for (int server : new int[]{Protocols.V1_21, Protocols.V1_21_11}) {
            ModernWire wire = wire(Protocols.V1_21, server);
            FakePops pops = wire.session.check(FakePops.class);
            wire.engine.bag = ConnectionEvents.ITEM_TOTEM;
            assertNull(pops.problem(PLAYER));
            pops.asks(PLAYER);
            assertTrue(pops.pop());
            WrapperPlayServerEntityStatus status = (WrapperPlayServerEntityStatus) own.get(0);
            assertEquals(1, status.getEntityId());
            assertEquals(35, status.getStatus());
            if (server >= Protocols.V1_21_2) {
                WrapperPlayServerSetPlayerInventory slot = (WrapperPlayServerSetPlayerInventory) own.get(1);
                assertEquals(ServerEngine.SLOT_OFFHAND, slot.getSlot());
                assertTrue(slot.getStack().isEmpty());
            } else {
                WrapperPlayServerSetSlot slot = (WrapperPlayServerSetSlot) own.get(1);
                assertEquals(-2, slot.getWindowId());
                assertEquals(ServerEngine.SLOT_OFFHAND, slot.getSlot());
                assertTrue(slot.getItem().isEmpty());
            }
            assertEquals(0, wire.engine.resent);
            pops.restore();
            assertEquals(1, wire.engine.resent);
        }
    }

    @Test
    void notWithoutTotemsNorWithOneInTheMainHand() {
        ModernWire wire = wire(Protocols.V1_21_11, Protocols.V1_21_11);
        FakePops pops = wire.session.check(FakePops.class);
        assertNotNull(wire.session.check(TotemPopTrial.class));
        assertTrue(pops.problem(PLAYER).contains("another totem"));
        wire.engine.bag = ConnectionEvents.ITEM_TOTEM;
        wire.engine.mainHand = ConnectionEvents.ITEM_TOTEM;
        assertNull(pops.problem(PLAYER));
        pops.asks(PLAYER);
        assertFalse(pops.pop());
        wire.engine.mainHand = 0;
        wire.engine.offHand = 0;
        assertTrue(pops.problem(PLAYER).contains("in the off hand"));
        assertFalse(pops.pop());
        assertTrue(own.isEmpty());
    }
}
