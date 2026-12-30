package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetPlayerInventory;
import com.rajozost.anticheat.core.check.ModernGates;
import com.rajozost.anticheat.core.sim.LookalikeItems;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.spigot.engine.ServerEngine;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import java.util.Arrays;
import java.util.function.BiFunction;
import org.junit.jupiter.api.Test;

/** What {@code ClientOracleTest} lets Mojang's own clients read is what the plugin writes. */
class LookalikesTest {

    @Test
    void totems() {
        same(LookalikeItems.TOTEM, ServerEngine.SLOT_OFFHAND, Lookalikes::totem);
    }

    @Test
    void crystals() {
        same(LookalikeItems.CRYSTALS, 0, (lookalike, look) -> Lookalikes.crystals(lookalike, look, 10));
    }

    @Test
    void glowstone() {
        same(LookalikeItems.GLOWSTONE, 0, (lookalike, look) -> Lookalikes.glowstone(lookalike, look, 10));
    }

    private static void same(String name, int slot, BiFunction<Boolean, Integer, ItemStack> items) {
        for (int protocol : LookalikeItems.protocols(name)) {
            new ModernWire(protocol, protocol, 1, v -> { });
            for (int item = 0; item < 4; item++) {
                byte[] written = write(new WrapperPlayServerSetPlayerInventory(slot, items.apply(item >= 2, item % 2)));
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
