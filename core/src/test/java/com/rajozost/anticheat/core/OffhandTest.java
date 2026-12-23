package com.rajozost.anticheat.core;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The off hand of a client on a modern server ({@link ConnectionEvents#clientOffhand}). */
class OffhandTest {

    private static final int BOW = 261;
    private static final int GOLDEN_APPLE = 322;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<String> uses = new ArrayList<>();
    private final List<Integer> clicks = new ArrayList<>();
    private long t = 10;

    @BeforeEach
    void join() {
        ctx.serverVersion(0, 774);
        ctx.clientVersion(0, 774);
        ctx.addTickListener((p, nanos) -> clicks.add(p.clicks().clicksThisTick()));
        ctx.addItemUseListener(new PlayerContext.ItemUseListener() {
            @Override
            public void onItemUse(PlayerContext player, int kind) {
                uses.add("use " + kind + " of " + player.hand().usedItemId());
            }

            @Override
            public void onItemUseEnd(PlayerContext player, boolean fromServer) {
                uses.add(fromServer ? "maybe over" : "over");
            }
        });
        ctx.serverJoinGame(0, 1);
        tick();
        ctx.serverHeldItemChange(t++, 0);
        uses.clear();
        clicks.clear();
    }

    private void tick() {
        ctx.clientFlying(t++, true, 0.5, 64, 0.5, true, 0F, 30F, true);
    }

    private void offhand(int kind, int item, int use) {
        ctx.clientOffhand(t++, kind, item, use, 0, 0, 0, 0);
    }

    /** A right click with a sword at a block, and a crystal in the off hand: one use, no click of its own. */
    @Test
    void itsSwingIsNoClick() {
        ctx.clientBlockPlace(t++, 1);
        ctx.placeTarget(t++, 1, 63, 1, 8, 16, 8);
        ctx.traceItemUse(t++, ConnectionEvents.USE_NONE);
        ctx.clientBlockPlace(t++, ConnectionEvents.PLACE_FACE_USE_ITEM);
        offhand(ConnectionEvents.OFFHAND_USE_ON, 426, ConnectionEvents.USE_NONE);
        offhand(ConnectionEvents.OFFHAND_SWING, -1, ConnectionEvents.USE_NONE);
        tick();
        assertEquals(Collections.singletonList(0), clicks);
        // The main hand's swing after it is a click: the use that failed took none.
        ctx.clientBlockPlace(t++, 1);
        offhand(ConnectionEvents.OFFHAND_USE_ON, 426, ConnectionEvents.USE_NONE);
        ctx.clientSwing(t++);
        tick();
        assertEquals(Arrays.asList(0, 1), clicks);
    }

    @Test
    void itsUseLastsUntilItsOwnStackChanges() {
        offhand(ConnectionEvents.OFFHAND_USE, GOLDEN_APPLE, ConnectionEvents.USE_CONSUME);
        assertEquals(Collections.singletonList("use 3 of 322"), uses);
        ctx.serverSetSlot(t++, 0, 20);
        ctx.serverSetSlot(t++, 0, 37);
        ctx.clientHeldItemChange(t++, 4); // handleSetCarriedItem stops a use of the main hand only
        assertEquals(1, uses.size());
        ctx.serverSetSlot(t++, 0, 45);
        assertEquals(Arrays.asList("use 3 of 322", "maybe over"), uses);
        // Used with the main hand, the off hand's slot does not matter.
        uses.clear();
        ctx.traceUsedItem(t++, BOW, 0);
        ctx.traceItemUse(t++, ConnectionEvents.USE_BOW);
        ctx.clientBlockPlace(t++, ConnectionEvents.PLACE_FACE_USE_ITEM);
        ctx.serverSetSlot(t++, 0, 45);
        assertEquals(Collections.singletonList("use 2 of 261"), uses);
        // The key that swaps the hands ends it.
        offhand(ConnectionEvents.OFFHAND_SWAP, -1, ConnectionEvents.USE_NONE);
        assertEquals(Arrays.asList("use 2 of 261", "over"), uses);
    }

    @Test
    void anOffhandItemThatDoesNothingIsNoUse() {
        offhand(ConnectionEvents.OFFHAND_USE, 89, ConnectionEvents.USE_NONE);
        assertEquals(Collections.emptyList(), uses);
    }
}
