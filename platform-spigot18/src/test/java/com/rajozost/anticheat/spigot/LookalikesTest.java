package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.item.type.ItemType;
import com.github.retrooper.packetevents.protocol.item.type.ItemTypes;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetPlayerInventory;
import com.rajozost.anticheat.core.check.ModernGates;
import com.rajozost.anticheat.core.sim.LookalikeItems;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.spigot.engine.ServerEngine;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import java.util.Arrays;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** What {@code ClientOracleTest} lets Mojang's own clients read is what the plugin writes. */
class LookalikesTest {

    /** PacketEvents' items need a release. */
    @BeforeAll
    static void someRelease() {
        new ModernWire(Protocols.V26_4, Protocols.V26_4, 1, v -> { });
    }

    @Test
    void totems() {
        same(LookalikeItems.TOTEM, ServerEngine.SLOT_OFFHAND, ItemTypes.TOTEM_OF_UNDYING, 1);
    }

    @Test
    void crystals() {
        same(LookalikeItems.CRYSTALS, 0, ItemTypes.END_CRYSTAL, 10);
    }

    @Test
    void glowstone() {
        same(LookalikeItems.GLOWSTONE, 0, ItemTypes.GLOWSTONE, 10);
    }

    private static void same(String name, int slot, ItemType type, int amount) {
        same(name, slot, type, amount, item -> { });
        same(LookalikeItems.KIT + name, slot, type, amount, KitItem::dress);
    }

    private static void same(String name, int slot, ItemType type, int amount, Consumer<ItemStack> kit) {
        for (int protocol : LookalikeItems.protocols(name)) {
            new ModernWire(protocol, protocol, 1, v -> { });
            ItemStack real = ItemStack.builder().type(type).amount(amount).build();
            kit.accept(real);
            for (int item = 0; item < 4; item++) {
                byte[] written = write(new WrapperPlayServerSetPlayerInventory(slot, Lookalikes.of(real, item >= 2, item % 2)));
                byte[] asked = LookalikeItems.packet(name, protocol, item >= 2, item % 2);
                Arrays.sort(written); // PacketEvents writes an item's components in any order
                Arrays.sort(asked);
                assertArrayEquals(asked, written, name + " " + protocol);
            }
        }
    }

    private static byte[] write(WrapperPlayServerSetPlayerInventory packet) {
        ByteBuf buf = Unpooled.buffer();
        packet.buffer = buf;
        packet.write();
        byte[] bytes = new byte[buf.readableBytes()];
        buf.readBytes(bytes);
        return bytes;
    }

    @Test
    void onlyWhereTheClientsWereAsked() {
        for (String name : new String[] {LookalikeItems.TOTEM, LookalikeItems.CRYSTALS, LookalikeItems.GLOWSTONE}) {
            for (int server = Protocols.V1_9; server <= Protocols.V26_4 + 1; server++) {
                assertEquals(LookalikeItems.packet(name, server, true, 0) != null, ModernGates.showsLookalikes(server, server), name + " " + server);
            }
        }
        assertFalse(ModernGates.showsLookalikes(Protocols.V1_21_2 - 1, Protocols.V26_3), "a client that knows no picture's name");
        assertTrue(ModernGates.showsLookalikes(Protocols.V26_4 + 1, Protocols.V26_4), "ViaVersion on the server");
    }
}
