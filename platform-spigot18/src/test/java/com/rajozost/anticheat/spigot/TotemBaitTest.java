package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.protocol.component.ComponentTypes;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.item.type.ItemTypes;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetPlayerInventory;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetSlot;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.BlindTest;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.sim.LookalikeTotems;
import com.rajozost.anticheat.core.version.Protocols;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** AutoTotemB's look-alikes on the wire. */
class TotemBaitTest {

    private static final int TOTEM = ConnectionEvents.ITEM_TOTEM;
    private static final int SET_SLOT = 0;
    private static final int SET_PLAYER_INVENTORY = 1;

    /** What the client was given: the flags told to the checks, and the items we wrote ourselves. */
    private static final class Client implements PlayerContext.OffhandListener {
        final ModernWire wire;
        final TotemBait bait;
        final List<Integer> told = new ArrayList<>();
        final List<ItemStack> own = new ArrayList<>();
        long now = 1_000_000_000L;

        Client(int protocol) {
            wire = new ModernWire(protocol, protocol, 1, v -> { });
            wire.engine.plainTotems = true;
            wire.engine.offHand = TOTEM;
            wire.engine.mainHand = TOTEM;
            bait = wire.session.check(TotemBait.class);
            wire.session.context().addListeners(this);
            ModernWire.Api.own = packet -> {
                if (packet instanceof WrapperPlayServerSetPlayerInventory) {
                    own.add(((WrapperPlayServerSetPlayerInventory) packet).getStack());
                }
            };
        }

        @Override
        public void onOffhandSwap(PlayerContext player, int item, long nanos) {
        }

        @Override
        public void onOffhandTotem(PlayerContext player, int flags, long nanos) {
            told.add(flags);
        }

        /** The server writes the off hand; what leaves, null if the packet is left as it is. */
        ItemStack given(int packet, ItemStack item) {
            PacketSendEvent[] event = new PacketSendEvent[1];
            PacketWrapper<?> set = packet == SET_SLOT ? new WrapperPlayServerSetSlot(0, 7, TotemBait.OFFHAND, item)
                    : new WrapperPlayServerSetPlayerInventory(40, item);
            wire.send(set.getPacketTypeData().getPacketType(), now += 50_000_000L, buf -> {
                set.buffer = buf;
                set.write();
            }, e -> event[0] = e);
            PacketWrapper<?> written = event[0].getLastUsedWrapper();
            if (written == null) {
                return null;
            }
            assertTrue(event[0].needsReEncode());
            return written instanceof WrapperPlayServerSetSlot ? ((WrapperPlayServerSetSlot) written).getItem()
                    : ((WrapperPlayServerSetPlayerInventory) written).getStack();
        }

        /** The server's tick has this number. */
        void ticks(int number) {
            wire.session.packets.tickBegan(number);
            bait.onClientTick(wire.session.context(), now);
        }

        /** The client has everything that was written so far. */
        void answerAll() {
            wire.session.sink().serverTransaction(now, 0, (short) -77, false);
            wire.session.sink().clientTransaction(now, 0, (short) -77, true);
        }

        int last() {
            return told.get(told.size() - 1);
        }

        /** Totems come and are used up until the client is given a look-alike. */
        void untilFake() {
            while (told.isEmpty() || (last() & ConnectionEvents.TOTEM_LOOKALIKE) == 0) {
                given(SET_SLOT, ItemStack.EMPTY);
                given(SET_SLOT, totem());
            }
        }
    }

    private static ItemStack totem() {
        return ItemStack.builder().type(ItemTypes.TOTEM_OF_UNDYING).amount(1).build();
    }

    @AfterEach
    void nobodyListens() {
        ModernWire.Api.own = packet -> { };
    }

    /** The bytes that {@code ClientOracleTest} lets Mojang's own clients read. */
    @Test
    void writesWhatTheClientsWereAsked() {
        for (int protocol : LookalikeTotems.protocols()) {
            new ModernWire(protocol, protocol, 1, v -> { });
            for (int item = 0; item < 4; item++) {
                PacketWrapper<?> packet = new WrapperPlayServerSetPlayerInventory(40,
                        TotemBait.items(item >= 2)[item % 2]);
                ByteBuf buf = Unpooled.buffer();
                packet.buffer = buf;
                packet.write();
                byte[] bytes = new byte[buf.readableBytes()];
                buf.readBytes(bytes);
                byte[] asked = LookalikeTotems.packet(protocol, item >= 2, item % 2);
                Arrays.sort(bytes); // PacketEvents writes an item's components in any order
                Arrays.sort(asked);
                assertArrayEquals(asked, bytes, "" + protocol);
            }
        }
    }

    @Test
    void onlyWhereTheClientsWereAsked() {
        for (int server = Protocols.V1_9; server <= Protocols.V26_4 + 1; server++) {
            assertEquals(LookalikeTotems.packet(server, true, 0) != null, TotemBait.fits(server, server), "" + server);
        }
        assertFalse(TotemBait.fits(Protocols.V1_21_2 - 1, Protocols.V26_3), "a client that knows no picture's name");
        assertTrue(TotemBait.fits(Protocols.V26_4, Protocols.V26_3), "ViaVersion on the server");
    }

    @Test
    void mostTotemsComeAsLookalikes() {
        for (int packet = SET_SLOT; packet <= SET_PLAYER_INVENTORY; packet++) {
            Client client = new Client(Protocols.V1_21_11);
            int fakes = 0;
            int windows = 400;
            for (int i = 0; i < windows; i++) {
                assertNull(client.given(packet, ItemStack.EMPTY));
                ItemStack item = client.given(packet, totem());
                boolean fake = (client.last() & ConnectionEvents.TOTEM_LOOKALIKE) != 0;
                assertEquals(fake, item != null);
                assertTrue(client.last() == (ConnectionEvents.TOTEM_SHOWN | ConnectionEvents.TOTEM_MORE
                        | (fake ? ConnectionEvents.TOTEM_LOOKALIKE : 0)));
                if (fake) {
                    fakes++;
                    assertEquals(ItemTypes.RECOVERY_COMPASS, item.getType());
                    // The server says it again, as after a click it did not expect: it stays what it was.
                    int told = client.told.size();
                    assertNotNull(client.given(packet, totem()));
                    assertEquals(told, client.told.size());
                }
            }
            assertEquals(BlindTest.FAKES, fakes / (double) windows, 0.1D);
        }
    }

    @Test
    void ourOwnWindowsChangeTheItemEveryTime() {
        Client client = new Client(Protocols.V1_21_11);
        client.untilFake();
        client.told.clear();
        int fakes = 0;
        for (int i = 0; i < 200; i++) {
            assertTrue(client.bait.deal());
            boolean fake = (client.last() & ConnectionEvents.TOTEM_LOOKALIKE) != 0;
            ItemStack item = client.own.get(i);
            assertEquals(fake ? ItemTypes.RECOVERY_COMPASS : ItemTypes.TOTEM_OF_UNDYING, item.getType());
            assertTrue((client.last() & ConnectionEvents.TOTEM_ASKED) != 0);
            assertTrue(i == 0 || item.getComponentOr(ComponentTypes.REPAIR_COST, 0).intValue()
                    != client.own.get(i - 1).getComponentOr(ComponentTypes.REPAIR_COST, 0));
            fakes += fake ? 1 : 0;
        }
        assertEquals(200, client.told.size());
        assertEquals(BlindTest.FAKES, fakes / 200.0D, 0.12D);
    }

    @Test
    void theServersTotemComesBack() {
        Client client = new Client(Protocols.V1_21_11);
        client.untilFake();
        client.bait.putBack();
        assertEquals(1, client.own.size());
        assertEquals(ItemTypes.TOTEM_OF_UNDYING, client.own.get(0).getType());
        assertEquals(0, client.last());
        client.bait.putBack();
        assertEquals(1, client.own.size(), "it is there already");
        client.untilFake();
        client.wire.engine.offHand = 0;
        client.bait.putBack();
        assertEquals(1, client.own.size(), "the server has none there any more");
        assertFalse(client.bait.deal());
    }

    /** The client moves the items of a click itself: ours must not land in a slot it has just emptied. */
    @Test
    void waitsUntilTheServerHasDoneAClick() {
        Client client = new Client(Protocols.V1_21_11);
        client.untilFake();
        client.wire.session.sink().clientWindowClick(client.now, 0, TotemBait.OFFHAND, 0, 0);
        client.bait.putBack();
        assertFalse(client.bait.deal());
        client.wire.session.packets.tickBegan(WindowClicks.TICKS - 1);
        client.bait.onClientTick(client.wire.session.context(), client.now);
        assertEquals(0, client.own.size());
        client.wire.session.packets.tickBegan(WindowClicks.TICKS);
        client.bait.onClientTick(client.wire.session.context(), client.now);
        assertEquals(1, client.own.size());
        assertEquals(ItemTypes.TOTEM_OF_UNDYING, client.own.get(0).getType());

        client.untilFake();
        client.own.clear();
        client.wire.session.sink().clientWindowClick(client.now, 0, TotemBait.OFFHAND, 0, 0);
        client.bait.putBack();
        client.wire.engine.offHand = 0; // that is what the click did
        client.wire.session.packets.tickBegan(2 * WindowClicks.TICKS);
        client.bait.onClientTick(client.wire.session.context(), client.now);
        assertEquals(0, client.own.size());
        assertFalse(client.bait.deal());
    }

    /** Ours was on its way when the client clicked: the server says what is really there, once. */
    @Test
    void anItemThatCrossedAClickIsSetRight() {
        Client client = new Client(Protocols.V1_21_11);
        client.untilFake();
        client.wire.session.sink().clientWindowClick(client.now, 0, TotemBait.OFFHAND, 0, 0);
        client.ticks(2 * WindowClicks.TICKS);
        assertEquals(0, client.wire.engine.resent, "the server's own packet, as any");

        assertTrue(client.bait.deal());
        client.wire.session.sink().clientWindowClick(client.now, 0, 20, 0, 0);
        client.ticks(3 * WindowClicks.TICKS - 1);
        assertEquals(0, client.wire.engine.resent);
        client.ticks(3 * WindowClicks.TICKS);
        client.ticks(4 * WindowClicks.TICKS);
        assertEquals(1, client.wire.engine.resent);

        assertTrue(client.bait.deal());
        client.answerAll();
        client.wire.session.sink().clientWindowClick(client.now, 0, 20, 0, 0);
        client.ticks(5 * WindowClicks.TICKS);
        assertEquals(1, client.wire.engine.resent, "the client had it when it clicked");
    }

    @Test
    void leavesEveryOtherItemAlone() {
        Client client = new Client(Protocols.V1_21_11);
        ItemStack named = ItemStack.builder().type(ItemTypes.TOTEM_OF_UNDYING).amount(1)
                .component(ComponentTypes.REPAIR_COST, 3).build();
        for (int i = 0; i < 50; i++) {
            assertNull(client.given(SET_SLOT, named));
            assertNull(client.given(SET_SLOT, ItemStack.builder().type(ItemTypes.SHIELD).amount(1).build()));
        }
        assertEquals(0, client.told.size());
    }

    @Test
    void doesNothingWhereCryonOnlyWatches() {
        Client client = new Client(Protocols.V1_21_11);
        client.wire.watching = true;
        nothing(client);
        client.wire.watching = false;
        CheckConfig on = client.wire.config;
        client.wire.config = on.with(CheckType.AUTOTOTEM_B, on.get(CheckType.AUTOTOTEM_B).withEnabled(false));
        nothing(client);
        client.wire.config = on;
        client.wire.session.sink().serverGameMode(client.now, 1);
        nothing(client);
    }

    /** A creative client writes its own items: the look-alike must be gone before it can. */
    @Test
    void comesBackWhenItMayNotBeThere() {
        Client client = new Client(Protocols.V1_21_11);
        client.untilFake();
        client.bait.onClientTick(client.wire.session.context(), client.now);
        assertEquals(0, client.own.size());
        client.wire.session.sink().serverGameMode(client.now, 1);
        client.bait.onClientTick(client.wire.session.context(), client.now);
        assertEquals(1, client.own.size());
        assertEquals(ItemTypes.TOTEM_OF_UNDYING, client.own.get(0).getType());
    }

    private static void nothing(Client client) {
        for (int i = 0; i < 50; i++) {
            assertNull(client.given(SET_SLOT, ItemStack.EMPTY));
            assertNull(client.given(SET_SLOT, totem()));
            assertFalse(client.bait.deal());
        }
        assertTrue(client.told.isEmpty());
        assertTrue(client.own.isEmpty());
    }
}
