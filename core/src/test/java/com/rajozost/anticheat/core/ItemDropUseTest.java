package com.rajozost.anticheat.core;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Eat + jump + drop (Q): the 1.8.9 client keeps using the item after its own C07 drop and stops only when the
 * server's S2F replaces the stack in hand. So the drop itself is no end; the S2F is a server end.
 */
class ItemDropUseTest {

    @Test
    void dropEndsUseOnlyWithTheServersSetSlot() {
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
        List<String> events = new ArrayList<>();
        ctx.addItemUseListener(new PlayerContext.ItemUseListener() {
            @Override
            public void onItemUse(PlayerContext player, int kind) {
                events.add("use");
            }

            @Override
            public void onItemUseEnd(PlayerContext player, boolean fromServer) {
                events.add(fromServer ? "server-end" : "client-end");
            }
        });
        ctx.serverJoinGame(0, 1);
        ctx.serverHeldItemChange(0, 0);
        events.clear();
        ctx.traceItemUse(1, ConnectionEvents.USE_CONSUME);
        ctx.clientBlockPlace(1, ConnectionEvents.PLACE_FACE_USE_ITEM);
        ctx.clientDigging(2, ConnectionEvents.DIG_DROP_ITEM);
        ctx.clientDigging(2, ConnectionEvents.DIG_DROP_STACK);
        assertEquals(Arrays.asList("use"), events);
        // Hotbar slot 0 is window 0 slot 36.
        ctx.serverSetSlot(3, 0, 36);
        assertEquals(Arrays.asList("use", "server-end"), events);
    }
}
