package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.protocol.component.ComponentTypes;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.item.type.ItemTypes;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetPlayerInventory;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetSlot;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.autototem.SpareTotemChecks;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** AutoTotemC's look-alikes on the wire. What they share with the hotbar's: {@link CrystalBaitTest}. */
class SpareTotemsTest {

    private static final int TOTEM = ConnectionEvents.ITEM_TOTEM;
    private static final int BAR = 7;
    private static final int BAG = 20;
    private static final long TICK = 50_000_000L;

    /** A client with a totem in the off hand, one in the hotbar and one in the main inventory. */
    private static final class Client implements PlayerContext.OffhandListener {
        final ModernWire wire = new ModernWire(Protocols.V1_21_11, Protocols.V1_21_11, 1, v -> { });
        final SpareTotems spares = wire.session.check(SpareTotems.class);
        final TotemBait offhand = wire.session.check(TotemBait.class);
        final Map<Integer, ItemStack> own = new TreeMap<>();
        /** What the checks were told last. */
        long slots;
        int real = SpareTotemChecks.NONE;
        int inOffhand;
        long now = 1_000_000_000L;

        Client() {
            wire.engine.plain = new int[41];
            wire.engine.plain[BAR] = 1;
            wire.engine.plain[BAG] = 1;
            wire.engine.plain[40] = 1;
            wire.engine.offHand = TOTEM;
            wire.engine.mainHand = TOTEM;
            wire.session.setHeldSlot(0);
            wire.session.context().addListeners(this);
            ModernWire.Api.own = packet -> {
                WrapperPlayServerSetPlayerInventory set = (WrapperPlayServerSetPlayerInventory) packet;
                own.put(set.getSlot(), set.getStack());
            };
            assertNull(written(BAG, totem()));
        }

        @Override
        public void onSpareTotems(PlayerContext player, long slots, int real, long nanos) {
            this.slots = slots;
            this.real = real;
        }

        @Override
        public void onOffhandTotem(PlayerContext player, int flags, long nanos) {
            inOffhand = flags;
        }

        /** The server writes a slot of the inventory, both ways it can; null: as it is. */
        ItemStack written(int slot, ItemStack item) {
            now += TICK;
            ItemStack one = wire.rewritten(new WrapperPlayServerSetSlot(0, 7, slot < 9 ? 36 + slot : slot, item), now);
            assertEquals(one, wire.rewritten(new WrapperPlayServerSetPlayerInventory(slot, item), now));
            return one;
        }

        /** Until this one is the real one. */
        void deal(int slot) {
            do {
                own.clear();
                assertTrue(spares.deal(false));
            } while (real != slot);
        }

        /** Until the off hand's own bait gives a look-alike there. */
        void totemInOffhand() {
            do {
                wire.rewritten(new WrapperPlayServerSetSlot(0, 7, TotemBait.OFFHAND, ItemStack.EMPTY), now += TICK);
                wire.rewritten(new WrapperPlayServerSetSlot(0, 7, TotemBait.OFFHAND, totem()), now += TICK);
            } while ((inOffhand & ConnectionEvents.TOTEM_LOOKALIKE) == 0);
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
    void oneSpareTotemIsReal() {
        Client client = new Client();
        int inBar = 0;
        for (int i = 0; i < 400; i++) {
            client.own.clear();
            assertTrue(client.spares.deal(false));
            assertEquals(Arrays.asList(BAR, BAG), new ArrayList<>(client.own.keySet()), "not the off hand's");
            assertEquals(1L << BAR | 1L << BAG, client.slots);
            for (Map.Entry<Integer, ItemStack> item : client.own.entrySet()) {
                assertEquals(item.getKey() == client.real ? ItemTypes.TOTEM_OF_UNDYING : ItemTypes.RECOVERY_COMPASS,
                        item.getValue().getType());
            }
            inBar += client.real == BAR ? 1 : 0;
        }
        assertEquals(0.5D, inBar / 400D, 0.1D);
    }

    @Test
    void aSingleOneIsRealHalfOfTheTime() {
        Client client = new Client();
        client.wire.engine.plain[BAG] = 0;
        int real = 0;
        for (int i = 0; i < 400; i++) {
            client.own.clear();
            assertTrue(client.spares.deal(false));
            assertEquals(1L << BAR, client.slots);
            assertEquals(client.real == BAR ? ItemTypes.TOTEM_OF_UNDYING : ItemTypes.RECOVERY_COMPASS,
                    client.own.get(BAR).getType());
            real += client.real == BAR ? 1 : 0;
        }
        assertEquals(0.5D, real / 400D, 0.1D);
    }

    /** One it picks up, or one that a swap brings back. */
    @Test
    void whatTheServerWritesMatches() {
        Client client = new Client();
        client.deal(BAG);
        for (int slot : new int[] {BAR, 3, 35}) {
            ItemStack item = client.written(slot, totem());
            assertNotNull(item);
            assertEquals(ItemTypes.RECOVERY_COMPASS, item.getType());
        }
        ItemStack named = ItemStack.builder().type(ItemTypes.TOTEM_OF_UNDYING).amount(1)
                .component(ComponentTypes.REPAIR_COST, 3).build();
        assertEquals(ItemTypes.TOTEM_OF_UNDYING, client.written(BAG, totem()).getType(), "the real one stays real");
        assertNull(client.written(BAG, named));
        assertNull(client.written(BAR, ItemStack.EMPTY));
        assertTrue(client.spares.putBack(false));
        assertEquals(ItemTypes.TOTEM_OF_UNDYING, client.own.get(BAR).getType());
        assertEquals(ItemTypes.TOTEM_OF_UNDYING, client.own.get(BAG).getType());
        assertEquals(0L, client.slots);
        assertNull(client.written(BAG, totem()));
    }

    /** Without a totem that can pop, or another to bring, there is nothing to see. */
    @Test
    void onlyWhileATotemCanPop() {
        Client client = new Client();
        client.wire.engine.offHand = 0;
        assertFalse(client.spares.deal(true));
        client.wire.engine.offHand = TOTEM;
        client.wire.engine.plain[BAR] = 0;
        assertTrue(client.spares.deal(true), "one in the main inventory");
        client.wire.engine.plain[BAG] = 0;
        assertFalse(client.spares.deal(true));
    }

    /** AutoTotemB asks who puts a new one over a look-alike: that takes one a module can find. */
    @Test
    void theOffhandsBaitWaitsForRealOnes() {
        Client client = new Client();
        client.totemInOffhand();
        client.deal(BAR);
        assertFalse(client.offhand.deal());
        client.totemInOffhand();
        assertEquals(0, client.inOffhand & ConnectionEvents.TOTEM_MORE);
        client.spares.putBack(true);
        assertTrue(client.offhand.deal());
    }

    @Test
    void aClickEndsItAndTheServersComeBack() {
        Client client = new Client();
        client.deal(BAR);
        client.own.clear();
        client.wire.session.sink().clientWindowClick(client.now, 0, BAG, 0, 0);
        assertEquals(0L, client.slots);
        assertFalse(client.spares.deal(true));
        client.wire.session.packets.tickBegan(WindowClicks.TICKS);
        client.spares.onClientTick(client.wire.session.context(), client.now);
        assertEquals(2, client.own.size());
        assertEquals(ItemTypes.TOTEM_OF_UNDYING, client.own.get(BAG).getType());
    }

    @Test
    void doesNothingWhereCryonOnlyWatches() {
        Client client = new Client();
        client.wire.watching = true;
        assertFalse(client.spares.deal(true));
        client.wire.watching = false;
        CheckConfig on = client.wire.config;
        client.wire.config = on.with(CheckType.AUTOTOTEM_C, on.get(CheckType.AUTOTOTEM_C).withEnabled(false));
        assertFalse(client.spares.deal(true));
        client.wire.config = on;
        client.deal(BAG);
        client.wire.session.sink().serverGameMode(client.now, 1);
        client.own.clear();
        client.spares.onClientTick(client.wire.session.context(), client.now);
        assertEquals(ItemTypes.TOTEM_OF_UNDYING, client.own.get(BAR).getType(), "before a creative client can write it");
        assertFalse(client.spares.deal(true));
    }
}
