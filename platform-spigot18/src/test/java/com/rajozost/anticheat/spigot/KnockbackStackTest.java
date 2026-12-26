package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import io.netty.buffer.ByteBuf;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The stacks of an {@code S2F} or {@code S30} that have Knockback, from the server's bytes to the core. */
class KnockbackStackTest {

    private static final int HAND = 36;
    private static final int SWORD_WEAR = 1561;
    private static final int STICK = 280;
    private static final int WOOL = 35;
    private static final int SHARPNESS = 16;
    private static final int KNOCKBACK = 19;

    private final SlotWire wire = new SlotWire();

    private boolean known() {
        wire.session.packets.sendTransaction();
        wire.answer();
        return wire.session.context().hand().surelyKnockback();
    }

    @Test
    void aSwordWithKnockbackIsNamed() {
        wire.slot(HAND, stack(SlotWire.SWORD, 3, "ench", SHARPNESS, 5, KNOCKBACK, 2));
        assertEquals(true, known());
        wire.slot(HAND, stack(SlotWire.SWORD, 4, "ench", SHARPNESS, 5));
        assertEquals(false, known());
        wire.inventory(stack(SlotWire.SWORD, 4, "ench", KNOCKBACK, 1));
        assertEquals(true, known());
        wire.inventory(SlotWire.sword(5));
        assertEquals(false, known());
        wire.slot(HAND, stack(STICK, 0, "ench", KNOCKBACK, 1));
        assertEquals(true, known());
        wire.slot(HAND, buf -> buf.writeShort(-1));
        assertEquals(false, known());
    }

    /** No level, another tag's, a stack a use takes from the hand, one that may break first. */
    @Test
    void whatMayNotSlowTheClientIsNot() {
        wire.slot(HAND, stack(SlotWire.SWORD, 0, "ench", KNOCKBACK, 0));
        assertEquals(false, known());
        wire.slot(HAND, stack(SlotWire.SWORD, 0, "StoredEnchantments", KNOCKBACK, 2));
        assertEquals(false, known());
        wire.slot(HAND, stack(WOOL, 0, "ench", KNOCKBACK, 2));
        assertEquals(false, known());
        wire.slot(HAND, stack(SlotWire.SWORD, SWORD_WEAR - 10, "ench", KNOCKBACK, 2));
        assertEquals(false, known());
        wire.slot(HAND, stack(SlotWire.SWORD, 0, "ench", KNOCKBACK, 2));
        assertEquals(true, known());
        // What cannot be read is not known, and the packet goes out as it is.
        wire.sent.clear();
        wire.slot(HAND, buf -> buf.writeShort(SlotWire.SWORD).writeByte(1).writeShort(0).writeByte(10).writeShort(99));
        assertEquals(1, wire.sent.size());
        assertEquals(false, known());
    }

    /** The hotbar of the player's own window only: another window's slot 36 is another stack. */
    @Test
    void anotherWindowsSlotIsNoHotbarSlot() {
        wire.write(PacketType.Play.Server.SET_SLOT,
                buf -> stack(SlotWire.SWORD, 0, "ench", KNOCKBACK, 2).accept(buf.writeByte(3).writeShort(HAND)));
        assertEquals(false, known());
    }

    /** A stack whose tag holds a name and the list {@code tag} of {@code {id, level}} pairs. */
    private static Consumer<ByteBuf> stack(int id, int damage, String tag, int... enchantments) {
        return buf -> {
            buf.writeShort(id).writeByte(1).writeShort(damage);
            named(buf, 10, "");
            named(buf, 10, "display");
            named(buf, 8, "Name").writeShort(3).writeBytes("lvl".getBytes(StandardCharsets.UTF_8));
            buf.writeByte(0);
            named(buf, 9, tag).writeByte(10).writeInt(enchantments.length / 2);
            for (int i = 0; i < enchantments.length; i += 2) {
                named(buf, 2, "lvl").writeShort(enchantments[i + 1]);
                named(buf, 2, "id").writeShort(enchantments[i]);
                buf.writeByte(0);
            }
            named(buf, 3, "RepairCost").writeInt(KNOCKBACK);
            buf.writeByte(0);
        };
    }

    private static ByteBuf named(ByteBuf buf, int type, String name) {
        return buf.writeByte(type).writeShort(name.length()).writeBytes(name.getBytes(StandardCharsets.UTF_8));
    }
}
