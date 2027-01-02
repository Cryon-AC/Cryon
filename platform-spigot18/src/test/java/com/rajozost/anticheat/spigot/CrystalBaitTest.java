package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.retrooper.packetevents.protocol.component.ComponentType;
import com.github.retrooper.packetevents.protocol.component.ComponentTypes;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.item.type.ItemTypes;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerAcknowledgeBlockChanges;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetPlayerInventory;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetSlot;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerWindowItems;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.version.Protocols;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import com.rajozost.anticheat.spigot.engine.ServerEngine;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** CrystalAuraB's look-alikes on the wire. */
class CrystalBaitTest {

    private static final int CRYSTAL = ConnectionEvents.ITEM_END_CRYSTAL;
    private static final int SWORD_SLOT = 0;
    private static final int FULL = 2;
    private static final int REST = 5;

    /** A client with 64 crystals in one slot, 7 in another, and a sword in its hand. */
    private static final class Client implements PlayerContext.HotbarItemsListener {
        final ModernWire wire = new ModernWire(Protocols.V1_21_11, Protocols.V1_21_11, 1, v -> { });
        final CrystalBait bait = wire.session.check(CrystalBait.class);
        final List<Integer> told = new ArrayList<>();
        /** What we wrote ourselves, by slot. */
        final Map<Integer, ItemStack> own = new TreeMap<>();
        long now = 1_000_000_000L;

        Client() {
            wire.engine.copyable = new int[41];
            wire.engine.copyable[FULL] = 64;
            wire.engine.copyable[REST] = 7;
            wire.engine.mainHand = CRYSTAL;
            wire.session.setHeldSlot(SWORD_SLOT);
            wire.session.context().addListeners(this);
            ModernWire.Api.own = packet -> {
                WrapperPlayServerSetPlayerInventory set = (WrapperPlayServerSetPlayerInventory) packet;
                own.put(set.getSlot(), set.getStack());
            };
            assertNull(slot(FULL, plain(64)));
        }

        @Override
        public void onHotbarItems(PlayerContext player, int flags, long nanos) {
            told.add(flags);
        }

        /** The server writes a slot of the hotbar; null: as it is. */
        ItemStack slot(int slot, ItemStack item) {
            now += 50_000_000L;
            ItemStack one = wire.rewritten(new WrapperPlayServerSetSlot(0, 7, CrystalBait.HOTBAR_SLOT + slot, item), now);
            assertEquals(one, wire.rewritten(new WrapperPlayServerSetPlayerInventory(slot, item), now));
            return one;
        }

        boolean fake() {
            return (told.get(told.size() - 1) & ConnectionEvents.HOTBAR_LOOKALIKE) != 0;
        }

        void untilFake() {
            do {
                assertTrue(bait.deal(false));
            } while (!fake());
            own.clear();
        }

        void tick() {
            bait.onClientTick(wire.session.context(), now);
        }

        void assertRealAgain() {
            assertEquals(0, told.get(told.size() - 1));
            assertEquals(2, own.size());
            for (ItemStack item : own.values()) {
                assertEquals(ItemTypes.END_CRYSTAL, item.getType());
                assertFalse(item.hasComponentPatches(), "nothing of its own");
            }
        }

        void click(int slot) {
            wire.session.setHeldSlot(slot);
            wire.session.sink().traceUsedItem(now, CRYSTAL, 0);
            wire.session.sink().clientBlockPlace(now, 1);
        }

        void clicksDone() {
            now += 50_000_000L;
            wire.send(new WrapperPlayServerAcknowledgeBlockChanges(3), now);
        }
    }

    private static ItemStack plain(int amount) {
        return ItemStack.builder().type(ItemTypes.END_CRYSTAL).amount(amount).build();
    }

    @AfterEach
    void nobodyListens() {
        ModernWire.Api.own = packet -> { };
    }

    @Test
    void everyStackIsAnotherItemEachTime() {
        Client client = new Client();
        int fakes = 0;
        ItemStack last = null;
        for (int i = 0; i < 400; i++) {
            client.own.clear();
            assertTrue(client.bait.deal(false));
            fakes += client.fake() ? 1 : 0;
            assertEquals(2, client.own.size());
            assertEquals(64, client.own.get(FULL).getAmount());
            assertEquals(7, client.own.get(REST).getAmount());
            for (ItemStack item : client.own.values()) {
                assertEquals(client.fake() ? ItemTypes.ARMOR_STAND : ItemTypes.END_CRYSTAL, item.getType());
            }
            ItemStack item = client.own.get(FULL);
            assertFalse(item.equals(last), "the hand dips only for another item");
            last = item;
        }
        assertEquals(400, client.told.size());
        assertEquals(0.5D, fakes / 400D, 0.1D);
    }

    /** The name and all else a kit gives them: the same on the look-alikes, and as it was when the server's come back. */
    @Test
    void kitsToo() {
        Client client = new Client();
        client.wire.engine.own = KitItem::dress;
        ItemStack kit = plain(64);
        KitItem.dress(kit);
        client.untilFake();
        ItemStack rewritten = client.slot(FULL, kit);
        assertTrue(client.bait.deal(false));
        for (ItemStack item : Arrays.asList(rewritten, client.own.get(FULL))) {
            for (ComponentType<?> type : kit.getComponents().getPatches().keySet()) {
                if (type != ComponentTypes.REPAIR_COST) { // tells two looks apart
                    assertEquals(kit.getComponent(type), item.getComponent(type), type.getName().toString());
                }
            }
        }
        assertEquals(ItemTypes.ARMOR_STAND, rewritten.getType());
        assertTrue(client.bait.putBack(false));
        assertEquals(kit, client.own.get(FULL));
        assertNull(client.slot(FULL, kit));
    }

    /** The server counts its crystals down, or picks some up: the client sees its count of what it has. */
    @Test
    void theServersOwnPacketsMatch() {
        Client client = new Client();
        boolean[] seen = new boolean[2];
        for (int i = 0; i < 40; i++) {
            assertTrue(client.bait.deal(false));
            ItemStack ours = client.own.get(FULL);
            ItemStack item = client.slot(FULL, plain(63));
            assertEquals(ours.getType(), item.getType());
            assertEquals(ours.getComponents(), item.getComponents());
            assertEquals(63, item.getAmount());
            assertNull(client.slot(FULL, ItemStack.EMPTY));
            assertNull(client.slot(FULL, KitItem.special(plain(9))));
            assertNull(client.slot(FULL, ItemStack.builder().type(ItemTypes.OBSIDIAN).amount(64).build()));
            seen[client.fake() ? 1 : 0] = true;
        }
        assertTrue(seen[0] && seen[1]);
        assertTrue(client.bait.putBack(false));
        client.assertRealAgain();
        assertNull(client.slot(FULL, plain(62)));
    }

    @Test
    void notWhileTheHandHoldsThem() {
        Client client = new Client();
        client.wire.session.setHeldSlot(FULL);
        assertFalse(client.bait.deal(false));
        assertTrue(client.bait.deal(true));
        assertFalse(client.bait.putBack(false));
        assertTrue(client.bait.putBack(true));
        client.assertRealAgain();
        client.wire.session.setHeldSlot(-1);
        assertFalse(client.bait.deal(false), "not known");
    }

    @Test
    void notWithTheLastFew() {
        Client client = new Client();
        client.wire.engine.copyable[REST] = 1;
        client.wire.engine.copyable[FULL] = 3;
        assertFalse(client.bait.deal(true));
        client.wire.engine.copyable[FULL] = 4;
        assertTrue(client.bait.deal(true));
    }

    /** One there would otherwise be enough to never get a look-alike. They never leave the hand. */
    @Test
    void theOffHandsAreAmongThem() {
        Client client = new Client();
        client.wire.engine.offHand = CRYSTAL;
        client.wire.engine.copyable[ServerEngine.SLOT_OFFHAND] = 1;
        assertFalse(client.bait.deal(false));
        do {
            assertTrue(client.bait.deal(true));
        } while (!client.fake());
        assertEquals(3, client.own.size());
        assertEquals(ItemTypes.ARMOR_STAND, client.own.get(ServerEngine.SLOT_OFFHAND).getType());
        client.own.clear();
        ItemStack written = client.wire.rewritten(new WrapperPlayServerSetSlot(0, 7, TotemBait.OFFHAND, plain(5)), client.now);
        assertEquals(ItemTypes.ARMOR_STAND, written.getType());
        assertEquals(5, written.getAmount());
        client.wire.engine.copyable[ServerEngine.SLOT_OFFHAND] = 5;
        client.wire.session.sink().clientOffhand(client.now, ConnectionEvents.OFFHAND_USE_ON, CRYSTAL,
                ConnectionEvents.USE_NONE, 2, 63, 0, 1);
        client.clicksDone();
        assertEquals(1, client.own.size(), "it placed nothing at the server");
        assertEquals(5, client.own.get(ServerEngine.SLOT_OFFHAND).getAmount());
        assertTrue(client.bait.putBack(true));
        assertEquals(ItemTypes.END_CRYSTAL, client.own.get(ServerEngine.SLOT_OFFHAND).getType());
    }

    /** The client moves the items of a click itself: ours must not land in a slot it has just emptied. */
    @Test
    void theServersComeBackAfterAClickInAWindow() {
        Client client = new Client();
        client.untilFake();
        client.wire.session.sink().clientWindowClick(client.now, 0, 20, 0, 0);
        assertEquals(0, client.told.get(client.told.size() - 1));
        assertNull(client.slot(FULL, plain(64)));
        client.wire.session.packets.tickBegan(WindowClicks.TICKS - 1);
        client.tick();
        assertFalse(client.bait.deal(true));
        assertTrue(client.own.isEmpty());
        client.wire.session.packets.tickBegan(WindowClicks.TICKS);
        client.tick();
        client.assertRealAgain();
        client.own.clear();
        client.tick();
        assertTrue(client.own.isEmpty(), "once");
    }

    /** Ours were on their way when the client clicked: the server says what is really there. */
    @Test
    void itemsThatCrossedAClickAreSetRight() {
        Client client = new Client();
        assertTrue(client.bait.deal(false));
        client.wire.session.sink().clientWindowClick(client.now, 0, 20, 0, 0);
        client.tick();
        assertEquals(0, client.wire.engine.resent);
        client.wire.session.packets.tickBegan(WindowClicks.TICKS);
        client.tick();
        client.tick();
        assertEquals(1, client.wire.engine.resent);
    }

    @Test
    void aWholeWindowEndsIt() {
        Client client = new Client();
        client.untilFake();
        client.wire.send(new WrapperPlayServerWindowItems(3, 1, Collections.nCopies(63, ItemStack.EMPTY), ItemStack.EMPTY),
                client.now);
        assertEquals(0, client.told.get(client.told.size() - 1));
        client.tick();
        client.assertRealAgain();
    }

    /** Beside the obsidian only a look-alike is used up, and the server says nothing about a slot that it did not change. */
    @Test
    void aClickThatPlacedNothingUsesNothingUp() {
        Client client = new Client();
        client.untilFake();
        client.click(FULL);
        client.clicksDone();
        assertEquals(1, client.own.size());
        assertEquals(64, client.own.get(FULL).getAmount());
        assertEquals(ItemTypes.ARMOR_STAND, client.own.get(FULL).getType());
        client.own.clear();
        client.clicksDone();
        assertTrue(client.own.isEmpty(), "once");
        client.click(FULL);
        client.slot(FULL, plain(63));
        client.clicksDone();
        assertTrue(client.own.isEmpty(), "the server's count is there");
    }

    @Test
    void doesNothingWhereItMayNot() {
        Client client = new Client();
        client.wire.watching = true;
        assertFalse(client.bait.deal(true));
        client.wire.watching = false;
        CheckConfig on = client.wire.config;
        client.wire.config = on.with(CheckType.CRYSTALAURA_B, on.get(CheckType.CRYSTALAURA_B).withEnabled(false));
        assertFalse(client.bait.deal(true));
        client.wire.config = on;
        client.wire.session.sink().serverGameMode(client.now, 1);
        assertFalse(client.bait.deal(true));
        assertTrue(client.told.isEmpty());
        assertTrue(client.own.isEmpty());
    }

    /** A creative client writes its own items: the look-alikes must be gone before it can. */
    @Test
    void comeBackWhenTheyMayNotBeThere() {
        Client client = new Client();
        client.untilFake();
        client.tick();
        assertTrue(client.own.isEmpty());
        client.wire.session.setHeldSlot(FULL);
        client.wire.session.sink().serverGameMode(client.now, 1);
        client.tick();
        client.assertRealAgain();
    }
}
