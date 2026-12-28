package com.rajozost.anticheat.core.check.autopot;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** AutoPotB on hand-written tick sequences. */
class AutoPotChecksTest {

    private static final long MS = 1_000_000L;
    private static final int USE_ITEM_FACE = 255;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<Violation> raised = new ArrayList<>();
    private final AutoPotChecks checks = new AutoPotChecks(CheckConfig::defaults, raised::add);
    private long t = 10 * MS;
    private float yaw;
    private float pitch = 10F;

    AutoPotChecksTest() {
        ctx.addListeners(checks);
        ctx.serverJoinGame(0, 1);
        ctx.serverHealth(0, 20.0F, 20);
        ctx.serverGameMode(0, 0);
        // The client has processed the join (its new player's rotation) once it answers a transaction after it.
        ctx.serverTransaction(0, 0, (short) -1, false);
        ctx.clientTransaction(0, 0, (short) -1, true);
        for (int i = 0; i < 3; i++) {
            tick();
        }
    }

    private void tick() {
        ctx.clientFlying(t, true, 0.5, 64, 0.5, true, yaw, pitch, true);
        t += 50 * MS;
    }

    private long count(CheckType type) {
        return raised.stream().filter(v -> v.check == type && v.confirmed).count();
    }

    @Test
    void vanillaSwitchUseSwitchOverTicksPasses() {
        for (int i = 0; i < 20; i++) {
            ctx.clientHeldItemChange(t, 3);
            ctx.clientBlockPlace(t, USE_ITEM_FACE);
            tick();
            ctx.clientHeldItemChange(t, 0);
            ctx.clientAttack(t, 7);
            tick();
            ctx.clientDigging(t, ConnectionEvents.DIG_DROP_ITEM);
            ctx.clientBlockPlace(t, USE_ITEM_FACE);
            tick();
        }
        assertTrue(raised.isEmpty(), raised.toString());
    }

    @Test
    void creativeIsNotJudged() {
        ctx.serverGameMode(t, 1);
        ctx.clientBlockPlace(t, USE_ITEM_FACE);
        ctx.clientHeldItemChange(t, 0);
        tick();
        assertTrue(raised.isEmpty(), raised.toString());
    }

    /** One tick at the ground, then the use and the camera's own rotation again. */
    private void silentThrow(float backOffset) {
        float oldPitch = pitch;
        pitch = 90F;
        tick();
        ctx.clientBlockPlace(t, USE_ITEM_FACE);
        pitch = oldPitch + backOffset;
        tick();
        tick();
        tick();
    }

    @Test
    void silentRotationForAUseFailsAndSecondIsConfirmed() {
        silentThrow(0F);
        assertEquals(1, checks.failures(CheckType.AUTOPOT_B));
        assertEquals(0, count(CheckType.AUTOPOT_B));
        silentThrow(0F);
        assertEquals(2, checks.failures(CheckType.AUTOPOT_B));
        assertEquals(1, count(CheckType.AUTOPOT_B), raised.toString());
    }

    @Test
    void handFlickDownAndBackElsewherePasses() {
        for (int i = 0; i < 10; i++) {
            silentThrow(i % 2 == 0 ? 6F : -6F);
        }
        assertEquals(0, checks.failures(CheckType.AUTOPOT_B), raised.toString());
        assertEquals(10, checks.usesJudged());
    }

    @Test
    void lookingDownAndStayingPasses() {
        pitch = 90F;
        tick();
        ctx.clientBlockPlace(t, USE_ITEM_FACE);
        tick();
        assertEquals(0, checks.failures(CheckType.AUTOPOT_B));
    }

    @Test
    void forcedRotationIsNotJudged() {
        ctx.serverPlayerPosLook(t, 0.5, 64, 0.5, 0F, 90F, 0);
        ctx.clientFlying(t, true, 0.5, 64, 0.5, true, 0F, 90F, false);
        t += 50 * MS;
        ctx.clientBlockPlace(t, USE_ITEM_FACE);
        tick();
        assertEquals(0, checks.failures(CheckType.AUTOPOT_B));
    }

    private short txId;
    private float health = 20.0F;

    /** A hit: transaction, S06 lower, transaction; the client answers both before its next tick. */
    private void hit() {
        ctx.serverTransaction(t, 0, --txId, false);
        health -= 1.0F;
        ctx.serverHealth(t, health, 20);
        ctx.serverTransaction(t, 0, (short) (txId - 1), false);
        ctx.clientTransaction(t, 0, txId, true);
        txId--;
        ctx.clientTransaction(t, 0, txId, true);
    }

    private void heal(int itemId, int data) {
        ctx.traceUsedItem(t, itemId, data);
        ctx.traceItemUse(t, ConnectionEvents.USE_NONE);
        ctx.clientBlockPlace(t, USE_ITEM_FACE);
    }

    @Test
    void reflexHealsOverSessionsFailAutoPotC() {
        checks.setLongTermHeals(30, 30);
        for (int i = 0; i < 10; i++) {
            hit();
            heal(373, 16421);
            tick();
            for (int k = 0; k < 15; k++) {
                tick();
            }
        }
        assertEquals(10, checks.heals());
        assertEquals(10, checks.reflexHeals());
        assertEquals(1, raised.stream().filter(v -> v.check == CheckType.AUTOPOT_C).count());
    }

    @Test
    void humanReactionPassesAutoPotC() {
        checks.setLongTermHeals(30, 5);
        for (int i = 0; i < 10; i++) {
            hit();
            for (int k = 0; k < 2 + (i % 2) * 3 + 1; k++) {
                tick();
            }
            // Soup 4-6 ticks after the hit; a second soup right after counts no more.
            heal(282, 0);
            tick();
            heal(282, 0);
            tick();
            for (int k = 0; k < 15; k++) {
                tick();
            }
        }
        assertEquals(10, checks.heals());
        assertEquals(0, checks.reflexHeals());
        assertEquals(0, raised.stream().filter(v -> v.check == CheckType.AUTOPOT_C).count());
    }

    /** A hit, the switch to a meal in the same tick and back to the sword after it. */
    private void meal(int itemId, int data) {
        hit();
        ctx.clientHeldItemChange(t, 3);
        heal(itemId, data);
        tick();
        for (int k = 0; k < 15; k++) {
            tick();
        }
        ctx.clientHeldItemChange(t, 0);
        tick();
    }

    @Test
    void goldenApplesAndHeadsAreHeals() {
        checks.setLongTermHeals(30, 30);
        for (int i = 0; i < 5; i++) {
            meal(322, i % 2);
            meal(397, 3);
        }
        assertEquals(10, checks.heals());
        assertEquals(10, checks.reflexHeals());
        assertEquals(1, raised.stream().filter(v -> v.check == CheckType.AUTOPOT_C).count());
    }

    @Test
    void mealsStartedAgainByAHeldButtonAreNotCounted() {
        // A plugin resends the inventory at every hit: the client's meal ends and the held button starts the next one.
        ctx.clientHeldItemChange(t, 3);
        tick();
        for (int i = 0; i < 20; i++) {
            hit();
            heal(322, 0);
            for (int k = 0; k < 10; k++) {
                tick();
            }
        }
        assertEquals(1, checks.heals());
        // Other skulls are no meal.
        ctx.clientHeldItemChange(t, 4);
        hit();
        heal(397, 1);
        assertEquals(1, checks.heals());
    }

    @Test
    void otherItemsAndOldTracesAreNotHeals() {
        checks.setLongTermHeals(39, 39);
        hit();
        heal(373, 16388); // splash poison
        ctx.clientBlockPlace(t, USE_ITEM_FACE); // no item record (older trace)
        heal(332, 0); // snowball
        tick();
        assertEquals(0, checks.heals());
    }
}
