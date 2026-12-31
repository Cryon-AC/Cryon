package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes;
import com.github.retrooper.packetevents.protocol.entity.type.EntityType;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.item.type.ItemType;
import com.github.retrooper.packetevents.protocol.item.type.ItemTypes;
import com.github.retrooper.packetevents.protocol.player.Equipment;
import com.github.retrooper.packetevents.protocol.player.EquipmentSlot;
import com.github.retrooper.packetevents.protocol.world.Location;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityEquipment;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnEntity;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.replay.NoOpConnectionEvents;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** What the core gets of the shields a modern server shows the client: up while the hand in use holds one. */
class RaisedShieldsTest {

    private static final int OTHER = 40;
    private static final int ZOMBIE = 41;
    private static final byte MAIN_HAND = 1;
    private static final byte OFF_HAND = 3;

    private final List<String> got = new ArrayList<>();

    @Test
    void aShieldIsUpWhileTheHandInUseHoldsOne() {
        for (int server : new int[]{Protocols.V1_20_3, Protocols.V1_20_5, Protocols.V1_21_11, Protocols.V26_3}) {
            got.clear();
            ModernWire wire = wire(server);
            spawn(wire, server, EntityTypes.PLAYER, OTHER);
            wears(wire, OTHER, item(EquipmentSlot.MAIN_HAND, ItemTypes.DIAMOND_SWORD),
                    item(EquipmentSlot.OFF_HAND, ItemTypes.SHIELD), item(EquipmentSlot.HELMET, ItemTypes.IRON_HELMET));
            uses(wire, OTHER, OFF_HAND);
            uses(wire, OTHER, 0);
            // An apple in the main hand, with the shield in the other.
            wears(wire, OTHER, item(EquipmentSlot.MAIN_HAND, ItemTypes.GOLDEN_APPLE));
            uses(wire, OTHER, MAIN_HAND);
            uses(wire, OTHER, 0);
            assertEquals(Arrays.asList("40 up", "40 down"), got, "server " + server);

            // One in the main hand, which another item takes the place of.
            got.clear();
            wears(wire, OTHER, item(EquipmentSlot.OFF_HAND, ItemTypes.AIR));
            uses(wire, OTHER, OFF_HAND);
            uses(wire, OTHER, MAIN_HAND);
            wears(wire, OTHER, item(EquipmentSlot.MAIN_HAND, ItemTypes.SHIELD));
            wears(wire, OTHER, item(EquipmentSlot.MAIN_HAND, ItemTypes.DIAMOND_AXE));
            wears(wire, OTHER, item(EquipmentSlot.MAIN_HAND, ItemTypes.AIR));
            assertEquals(Arrays.asList("40 up", "40 down"), got, "server " + server);
        }
    }

    @Test
    void whoIsGoneOrNoPlayerIsNotTold() {
        ModernWire wire = wire(Protocols.V1_21_11);
        spawn(wire, Protocols.V1_21_11, EntityTypes.PLAYER, OTHER);
        spawn(wire, Protocols.V1_21_11, EntityTypes.ZOMBIE, ZOMBIE);
        wears(wire, ZOMBIE, item(EquipmentSlot.MAIN_HAND, ItemTypes.SHIELD));
        uses(wire, ZOMBIE, MAIN_HAND);
        wears(wire, OTHER, item(EquipmentSlot.MAIN_HAND, ItemTypes.SHIELD));
        wire.send(new WrapperPlayServerDestroyEntities(OTHER), 3L);
        spawn(wire, Protocols.V1_21_11, EntityTypes.PLAYER, OTHER);
        uses(wire, OTHER, MAIN_HAND);
        assertEquals(Collections.emptyList(), got);
    }

    private ModernWire wire(int protocol) {
        PacketEventsForTests.install();
        ModernWire wire = new ModernWire(protocol, protocol, 1, violation -> { });
        wire.session.recorders.setTraceSink(new NoOpConnectionEvents() {
            @Override
            public void serverEntityShield(long nanos, int id, boolean up) {
                got.add(id + (up ? " up" : " down"));
            }
        });
        return wire;
    }

    private static void spawn(ModernWire wire, int server, EntityType type, int id) {
        if (type == EntityTypes.PLAYER && server < Protocols.V1_20_2) {
            throw new IllegalArgumentException("has a packet of its own there");
        }
        wire.send(new WrapperPlayServerSpawnEntity(id, new UUID(1L, id), type,
                new Location(1.5D, 80.0D, -3.5D, 0.0F, 0.0F), 0.0F, 0, new Vector3d(0.0D, 0.0D, 0.0D)), 1L);
    }

    private static Equipment item(EquipmentSlot slot, ItemType type) {
        return new Equipment(slot, ItemStack.builder().type(type).amount(type == ItemTypes.AIR ? 0 : 1).build());
    }

    private static void wears(ModernWire wire, int id, Equipment... worn) {
        wire.send(new WrapperPlayServerEntityEquipment(id, Arrays.asList(worn)), 2L);
    }

    private static void uses(ModernWire wire, int id, int flags) {
        wire.send(new WrapperPlayServerEntityMetadata(id, Collections.singletonList(
                new EntityData<>(RaisedShields.FLAGS_INDEX, EntityDataTypes.BYTE, (byte) flags))), 2L);
    }
}
