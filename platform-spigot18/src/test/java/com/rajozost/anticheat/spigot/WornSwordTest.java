package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.rajozost.anticheat.core.ConnectionEvents;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

/** The slot packet for the wear of the sword in hand, from the server's bytes to the client's. */
class WornSwordTest {

    private static final int HAND = 36;

    private final SlotWire wire = new SlotWire();
    private boolean enabled = true;
    private final WornSword sword = wire.session.register(new WornSword(wire.session.user(), () -> enabled));

    WornSwordTest() {
        wire.inventory(enchanted(3, "Blade"));
        wire.answer();
        wire.sent.clear();
    }

    private void hit() {
        wire.session.sink().clientSwing(wire.now);
        wire.session.sink().clientAttack(wire.now, 7);
    }

    private void tick() {
        wire.clientTick();
        sword.send(wire.now);
    }

    private void release() {
        wire.session.sink().clientDigging(wire.now, ConnectionEvents.DIG_RELEASE_USE_ITEM);
    }

    @Test
    void theNewestGoesOutBehindTheRelease() {
        hit();
        tick();
        wire.slot(HAND, enchanted(4, "Blade"));
        wire.block();
        tick();
        wire.slot(HAND, enchanted(5, "Blade"));
        for (int i = 0; i < 40; i++) {
            tick();
        }
        assertEquals("[]", wire.sent.toString(), "no server packet ends the block");
        assertEquals(0, wire.transactions.size());
        release();
        tick();
        assertEquals("[" + packet(enchanted(5, "Blade")) + "]", wire.sent.toString());
        assertEquals(1, wire.transactions.size(), "the core knows when the client has it");
        tick();
        assertEquals(1, wire.sent.size());
    }

    @Test
    void withoutABlockItGoesOutWithinASecond() {
        hit();
        wire.slot(HAND, enchanted(4, "Blade"));
        wire.now = Math.max(wire.now, System.nanoTime());
        for (int i = 0; i < 21; i++) {
            tick();
        }
        assertEquals("[" + packet(enchanted(4, "Blade")) + "]", wire.sent.toString());
    }

    @Test
    void anythingButTheWearGoesOutAtOnce() {
        hit();
        wire.slot(HAND, enchanted(4, "Blade II"));
        assertEquals(1, wire.sent.size());
        wire.slot(HAND, SlotWire.sword(5));
        assertEquals(2, wire.sent.size());
        wire.slot(HAND, SlotWire.sword(5));
        assertEquals(3, wire.sent.size(), "ItemUseFix writes an equal one to end the use");
        wire.slot(HAND, buf -> buf.writeShort(-1));
        assertEquals(4, wire.sent.size());
        wire.slot(HAND + 1, enchanted(9, "Blade"));
        assertEquals(5, wire.sent.size());
    }

    /** A dropped sword, a cleared inventory, another world: what waits never comes behind them. */
    @Test
    void neverBehindANewerInventory() {
        Runnable[] newer = {() -> wire.slot(HAND, buf -> buf.writeShort(-1)), () -> wire.inventory(buf -> buf.writeShort(-1)),
                () -> wire.write(PacketType.Play.Server.WINDOW_ITEMS, buf -> buf.writeByte(3).writeShort(0)),
                () -> wire.write(PacketType.Play.Server.RESPAWN, buf -> {
                    buf.writeInt(0).writeByte(2).writeByte(0).writeByte(4);
                    buf.writeBytes("flat".getBytes(StandardCharsets.UTF_8));
                })};
        for (Runnable packet : newer) {
            wire.inventory(enchanted(3, "Blade"));
            hit();
            wire.slot(HAND, enchanted(4, "Blade"));
            wire.sent.clear();
            packet.run();
            release();
            for (int i = 0; i < 40; i++) {
                tick();
            }
            assertEquals(1, wire.sent.size(), wire.sent.toString());
        }
    }

    @Test
    void openingTheInventoryBringsIt() {
        hit();
        wire.slot(HAND, enchanted(4, "Blade"));
        wire.session.sink().clientStatus(wire.now, ConnectionEvents.STATUS_OPEN_INVENTORY);
        tick();
        assertEquals(1, wire.sent.size());
    }

    @Test
    void offMeansEveryPacketAtOnce() {
        enabled = false;
        hit();
        wire.slot(HAND, enchanted(4, "Blade"));
        wire.slot(HAND, enchanted(5, "Blade"));
        assertEquals(2, wire.sent.size());
        release();
        tick();
        assertEquals(2, wire.sent.size());
    }

    /** {@code /cryon reload} in the middle of a block. */
    @Test
    void turningItOffBringsWhatWaits() {
        hit();
        wire.slot(HAND, enchanted(4, "Blade"));
        wire.block();
        tick();
        assertEquals(0, wire.sent.size());
        enabled = false;
        tick();
        tick();
        assertEquals("[" + packet(enchanted(4, "Blade")) + "]", wire.sent.toString());
    }

    /** A proxy names the version after the join: the client compares the item, so no packet ends its block. */
    @Test
    void aNewerClientBehindAProxyIsToldAtOnce() {
        wire.session.settleVersion(340, "1.12.2", "test", true);
        hit();
        wire.slot(HAND, enchanted(4, "Blade"));
        assertEquals(1, wire.sent.size());
    }

    /** Every NBT type is passed over to the next stack's first byte, and one other byte is another tag. */
    @Test
    void readsAStackOfAnyNbt() {
        WireStack stack = new WireStack();
        ByteBuf buf = Unpooled.buffer();
        enchanted(12, "Blade").accept(buf);
        enchanted(12, "Blada").accept(buf);
        buf.writeShort(-1);
        SlotWire.sword(700).accept(buf);
        stack.read(buf);
        long tag = stack.tag;
        assertEquals(SlotWire.SWORD, stack.id);
        assertEquals(12, stack.damage);
        stack.read(buf);
        assertNotEquals(tag, stack.tag);
        stack.read(buf);
        assertEquals(-1, stack.id);
        stack.read(buf);
        assertEquals(700, stack.damage);
        assertEquals(0, buf.readableBytes());
    }

    /** A newer server's: its translators keep a hash of the wear in the NBT. */
    @Test
    void whatViaVersionKeepsIsNoOtherTag() {
        WireStack stack = new WireStack();
        ByteBuf buf = Unpooled.buffer();
        translated("VV|original_hashes", 1).accept(buf);
        translated("VV|original_hashes", 2).accept(buf);
        translated("VB|Protocol", 2).accept(buf);
        translated("other", 1).accept(buf);
        translated("other", 2).accept(buf);
        stack.read(buf);
        long tag = stack.tag;
        stack.read(buf);
        assertEquals(tag, stack.tag);
        stack.read(buf);
        assertEquals(tag, stack.tag);
        stack.read(buf);
        long other = stack.tag;
        assertNotEquals(tag, other);
        stack.read(buf);
        assertNotEquals(other, stack.tag);
        assertEquals(0, buf.readableBytes());
    }

    private static Consumer<ByteBuf> translated(String name, int hash) {
        return buf -> {
            buf.writeShort(SlotWire.SWORD).writeByte(1).writeShort(5);
            named(buf, 10, "");
            named(buf, 1, "Unbreakable").writeByte(0);
            named(buf, 3, name).writeInt(hash);
            buf.writeByte(0);
        };
    }

    private static String packet(Consumer<ByteBuf> stack) {
        SlotWire other = new SlotWire();
        other.slot(HAND, stack);
        return other.sent.get(0);
    }

    /** A diamond sword whose NBT holds every type there is. */
    private static Consumer<ByteBuf> enchanted(int damage, String name) {
        return buf -> {
            buf.writeShort(SlotWire.SWORD).writeByte(1).writeShort(damage);
            named(buf, 10, "");
            named(buf, 9, "ench").writeByte(10).writeInt(2);
            for (int i = 0; i < 2; i++) {
                named(buf, 2, "id").writeShort(16 + i);
                named(buf, 2, "lvl").writeShort(5);
                buf.writeByte(0);
            }
            named(buf, 10, "display");
            text(named(buf, 8, "Name"), name);
            buf.writeByte(0);
            named(buf, 1, "b").writeByte(1);
            named(buf, 3, "i").writeInt(1);
            named(buf, 4, "l").writeLong(1L);
            named(buf, 5, "f").writeFloat(1.0F);
            named(buf, 6, "d").writeDouble(1.0D);
            named(buf, 7, "bytes").writeInt(3).writeBytes(new byte[]{1, 2, 3});
            named(buf, 11, "ints").writeInt(2).writeLong(5L);
            named(buf, 9, "none").writeByte(0).writeInt(0);
            buf.writeByte(0);
        };
    }

    private static ByteBuf named(ByteBuf buf, int type, String name) {
        return text(buf.writeByte(type), name);
    }

    private static ByteBuf text(ByteBuf buf, String text) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        return buf.writeShort(bytes.length).writeBytes(bytes);
    }
}
