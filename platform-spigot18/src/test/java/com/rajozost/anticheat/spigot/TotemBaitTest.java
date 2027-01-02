package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.retrooper.packetevents.protocol.component.ComponentTypes;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.item.type.ItemTypes;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetPlayerInventory;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetSlot;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.autototem.TotemBaitChecks;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.spigot.engine.ServerEngine;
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
            wire.engine.copyable = new int[41];
            Arrays.fill(wire.engine.copyable, 1);
            wire.engine.offHand = TOTEM;
            wire.engine.mainHand = TOTEM;
            bait = wire.session.check(TotemBait.class);
            wire.session.context().addListeners(this);
            ModernWire.Api.own = packet -> own.add(((WrapperPlayServerSetPlayerInventory) packet).getStack());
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
            return wire.rewritten(packet == SET_SLOT ? new WrapperPlayServerSetSlot(0, 7, TotemBait.OFFHAND, item)
                    : new WrapperPlayServerSetPlayerInventory(ServerEngine.SLOT_OFFHAND, item), now += 50_000_000L);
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
            assertEquals(TotemBaitChecks.FAKES, fakes / (double) windows, 0.1D);
        }
    }

    /** The item changes every time, whatever it was: nobody sees which of the two it is by that. */
    @Test
    void whoIsAskedGetsALookalikeEveryTime() {
        Client client = new Client(Protocols.V1_21_11);
        client.untilFake();
        client.told.clear();
        for (int i = 0; i < 20; i++) {
            assertTrue(client.bait.deal());
            assertEquals(ConnectionEvents.TOTEM_SHOWN | ConnectionEvents.TOTEM_MORE | ConnectionEvents.TOTEM_LOOKALIKE
                    | ConnectionEvents.TOTEM_ASKED, client.last());
            ItemStack item = client.own.get(i);
            assertEquals(ItemTypes.RECOVERY_COMPASS, item.getType());
            assertTrue(i == 0 || item.getComponentOr(ComponentTypes.REPAIR_COST, 0).intValue()
                    != client.own.get(i - 1).getComponentOr(ComponentTypes.REPAIR_COST, 0));
        }
        assertEquals(20, client.told.size());
    }

    /** What comes by itself only says whom to ask; whoever is asked has the real one until the next deal. */
    @Test
    void whoIsAskedGetsRealOnesOtherwise() {
        Client client = new Client(Protocols.V1_21_11);
        client.untilFake();
        client.answerAll();
        client.wire.session.sink().traceUsedItem(client.now, TOTEM, 0);
        client.wire.session.sink().clientOffhand(client.now, ConnectionEvents.OFFHAND_SWAP, TOTEM, 0, 0, 0, 0, 0);
        assertTrue(client.wire.session.check(TotemBaitChecks.class).asking());
        assertEquals(ConnectionEvents.TOTEM_SHOWN | ConnectionEvents.TOTEM_MORE, client.last(), "the real one is back");
        for (int i = 0; i < 50; i++) {
            assertNull(client.given(SET_SLOT, ItemStack.EMPTY));
            assertNull(client.given(SET_SLOT, totem()));
        }
    }

    @Test
    void theServersTotemComesBack() {
        Client client = new Client(Protocols.V1_21_11);
        client.untilFake();
        client.bait.putBack();
        assertEquals(1, client.own.size());
        assertEquals(ItemTypes.TOTEM_OF_UNDYING, client.own.get(0).getType());
        assertEquals(ConnectionEvents.TOTEM_SHOWN | ConnectionEvents.TOTEM_MORE, client.last());
        assertNull(client.given(SET_SLOT, totem()));
        assertEquals(ConnectionEvents.TOTEM_SHOWN | ConnectionEvents.TOTEM_MORE, client.last(), "still a real one");
        client.bait.putBack();
        assertEquals(1, client.own.size(), "it is there already");
        client.untilFake();
        client.wire.engine.offHand = 0;
        client.bait.putBack();
        assertEquals(1, client.own.size(), "the server has none there any more");
        assertFalse(client.bait.deal());
    }

    /** A totem from before anything was known: staff asks about it. */
    @Test
    void staffAsksAboutATotemThatWasThere() {
        Client client = new Client(Protocols.V1_21_11);
        assertNull(client.bait.problem(client));
        client.ticks(1);
        assertEquals(0, client.told.size());
        client.bait.asks(client);
        client.ticks(1);
        assertEquals(ConnectionEvents.TOTEM_SHOWN | ConnectionEvents.TOTEM_MORE, client.last());
        client.ticks(1);
        assertEquals(1, client.told.size());
        assertTrue(client.bait.deal());
        client.wire.engine.mainHand = 0;
        assertNotNull(client.bait.problem(client), "a module would have none to answer with");
        client.wire.engine.offHand = 0;
        assertNotNull(client.bait.problem(client));
    }

    /** The server ends its tick with a totem there as before, and says nothing. */
    @Test
    void itComesBackAfterAPopAndASwapInOneTick() {
        Client client = new Client(Protocols.V1_21_11);
        client.untilFake();
        client.wire.engine.offHand = 0; // it popped
        client.bait.putBack();
        client.ticks(1);
        assertEquals(0, client.own.size());
        client.wire.engine.offHand = TOTEM; // the swap that the check saw
        client.ticks(1);
        assertEquals(1, client.own.size());
        assertEquals(ItemTypes.TOTEM_OF_UNDYING, client.own.get(0).getType());
        client.ticks(1);
        assertEquals(1, client.own.size());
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
    void aKitsTotemHasALookalike() {
        Client client = new Client(Protocols.V1_21_11);
        client.wire.engine.own = KitItem::dress;
        ItemStack kit = totem();
        KitItem.dress(kit);
        ItemStack item = null;
        while (item == null) {
            assertNull(client.given(SET_SLOT, ItemStack.EMPTY));
            item = client.given(SET_SLOT, kit);
        }
        assertEquals(ItemTypes.RECOVERY_COMPASS, item.getType());
        assertEquals(kit.getComponent(ComponentTypes.CUSTOM_NAME), item.getComponent(ComponentTypes.CUSTOM_NAME));
        assertTrue(client.bait.deal());
        assertEquals(kit.getComponent(ComponentTypes.CUSTOM_NAME), client.own.get(0).getComponent(ComponentTypes.CUSTOM_NAME));
        client.bait.putBack();
        assertEquals(kit, client.own.get(1));
    }

    @Test
    void leavesEveryOtherItemAlone() {
        Client client = new Client(Protocols.V1_21_11);
        ItemStack special = KitItem.special(totem());
        for (int i = 0; i < 50; i++) {
            assertNull(client.given(SET_SLOT, special));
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
