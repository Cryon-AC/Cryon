package com.rajozost.anticheat.core.check.prediction;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.inventory.InventoryChecks;
import com.rajozost.anticheat.core.movement.PlayerPhysics;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A 1.8.9 client in a nether portal closes its screen without a packet ({@code EntityPlayerSP.onLivingUpdate}: {@code
 * inPortal}, set by the last move, then {@code displayGuiScreen(null)}): the inventory key still sends a {@code C16},
 * and from the next tick on the client walks and turns freely.
 */
class PortalScreenTest {

    /** Stone below y=0, a portal from x=0 to 3 two blocks high. */
    private static final class World extends ClientHasteTest.World {
        @Override
        public int state(int x, int y, int z) {
            return y >= 0 && y < 2 && x >= 0 && x < 3 && z == 0 ? 90 << 4 | 1 : super.state(x, y, z);
        }
    }

    private final World world = new World();
    private final List<String> rules = new ArrayList<>();
    private final List<String> inventory = new ArrayList<>();
    private final ViolationSink sink = v -> {
        if (v.check == CheckType.PREDICTION_A) {
            rules.add(v.detail);
        } else if (v.confirmed) {
            inventory.add(v.check + " " + v.detail);
        }
    };
    private final PredictionChecks prediction = new PredictionChecks(CheckConfig::defaults, sink);
    private final InventoryChecks walk = new InventoryChecks(CheckConfig::defaults, sink);
    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final PlayerPhysics client = new PlayerPhysics();
    private long nanos = 1_000_000_000L;
    private short id = -1;
    private boolean screen;

    PortalScreenTest() {
        ctx.addListeners(walk);
        ctx.addListeners(prediction);
        ctx.addTickListener((pc, n) -> prediction.drain(world));
        ctx.serverJoinGame(0L, 1);
        client.x = 0.5;
        client.z = 0.5;
        client.onGround = true;
    }

    private void openInventory() {
        ctx.clientStatus(nanos, ConnectionEvents.STATUS_OPEN_INVENTORY);
        screen = true;
    }

    /** {@code cheat}: the keys work behind the screen. */
    private void tick(int forward, float turn, boolean cheat) {
        ctx.serverTransaction(nanos, 0, id, false);
        ctx.clientTransaction(nanos, 0, id--, true);
        if (client.x + 0.299D > 0.0D && client.x - 0.299D < 3.0D && client.z - 0.299D < 1.0D && client.z + 0.299D > 0.0D) {
            screen = false;
        }
        boolean keys = cheat || !screen;
        client.yaw += keys ? turn : 0.0F;
        client.moveSpeed = 0.1F;
        client.tick(world, keys ? forward : 0, 0, false, false);
        ctx.clientFlying(nanos, true, client.x, client.y, client.z, true, client.yaw, 0.0F, client.onGround);
        nanos += 50_000_000L;
    }

    @Test
    void theInventoryKeyInAPortalOpensNothing() {
        client.yaw = -90.0F;
        for (int i = 0; i < 20; i++) {
            tick(0, 0.0F, false);
        }
        for (int press = 0; press < 3; press++) {
            openInventory();
            for (int i = 0; i < 5; i++) {
                tick(0, 0.5F, false);
            }
        }
        for (int i = 0; i < 60; i++) {
            tick(1, 0.5F, false);
        }
        assertTrue(client.x > 5.0D, "walked out of it: " + client.x);
        assertEquals(new ArrayList<String>(), rules);
        assertEquals(new ArrayList<String>(), inventory);
    }

    @Test
    void walkingOnWithTheInventoryOpenOutsideFails() {
        client.x = 6.5D;
        client.yaw = -90.0F;
        for (int i = 0; i < 20; i++) {
            tick(0, 0.0F, false);
        }
        openInventory();
        for (int i = 0; i < 30; i++) {
            tick(1, 0.0F, true);
        }
        assertTrue(rules.size() > 3, "rules " + rules);
        assertTrue(inventory.size() > 0, "inventory " + inventory);
    }

    @Test
    void aWindowOpenedAfterThePortalCounts() {
        client.yaw = -90.0F;
        for (int i = 0; i < 20; i++) {
            tick(0, 0.0F, false);
        }
        openInventory();
        for (int i = 0; i < 60; i++) {
            tick(1, 0.0F, false);
        }
        openInventory();
        for (int i = 0; i < 30; i++) {
            tick(1, 0.0F, true);
        }
        assertTrue(rules.size() > 3, "rules " + rules);
        assertTrue(inventory.size() > 0, "inventory " + inventory);
    }
}
