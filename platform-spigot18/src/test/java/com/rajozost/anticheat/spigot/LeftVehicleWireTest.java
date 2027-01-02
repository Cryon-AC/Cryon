package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.rajozost.anticheat.core.version.Protocols;

import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.List;

/** A player gets off a boat or horse: a 1.9+ client, which steered it itself, is told at once where the server has it. */
class LeftVehicleWireTest {

    private static final int SELF = 1;
    private static final int BOAT = 9;
    private static final int HORSE = 10;
    private static final int CART = 11;

    private final SlotWire wire = new SlotWire();

    private void rides(int entity, int vehicle) {
        wire.write(PacketType.Play.Server.ATTACH_ENTITY, buf -> {
            buf.writeInt(entity);
            buf.writeInt(vehicle);
            buf.writeByte(0);
        });
    }

    /** What goes out after the packet that puts it off {@code vehicle}. */
    private List<String> off(int protocol, int rider, int vehicle) {
        wire.session.sink().clientVersion(wire.now, protocol);
        wire.session.sink().serverSpawnObject(wire.now, BOAT, 1, 0, 128, 0, 0, 0, 0);
        wire.session.sink().serverSpawnMob(wire.now, HORSE, 100, 0, 128, 0);
        wire.session.sink().serverSpawnObject(wire.now, CART, 10, 0, 128, 0, 0, 0, 0);
        rides(rider, vehicle);
        wire.sent.clear();
        rides(rider, -1);
        return wire.sent.subList(1, wire.sent.size());
    }

    @Test
    void aNewerClientIsToldWhereItIs() {
        assertEquals(Collections.singletonList("150900000001"), off(Protocols.V1_21_11, SELF, BOAT));
        assertEquals(Collections.singletonList("150a00000001"), off(Protocols.V1_9, SELF, HORSE));
    }

    @Test
    void nobodyElseIs() {
        assertEquals(Collections.emptyList(), off(Protocols.V1_8, SELF, BOAT));
        assertEquals(Collections.emptyList(), off(Protocols.V1_8, SELF, HORSE));
    }

    @Test
    void notOfAnotherVehicleNorAnotherRider() {
        assertEquals(Collections.emptyList(), off(Protocols.V1_21_11, SELF, CART));
        assertEquals(Collections.emptyList(), off(Protocols.V1_21_11, HORSE, BOAT));
    }
}
