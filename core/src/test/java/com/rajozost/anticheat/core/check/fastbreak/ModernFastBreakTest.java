package com.rajozost.anticheat.core.check.fastbreak;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * FastBreakA for 1.9+ clients: a simulated client of the release digs as its {@code MultiPlayerGameMode} does (START
 * before the click's swing, a swing in every tick it digs, the break delay of 5), skipping the flying packet of idle
 * ticks where the release does.
 */
class ModernFastBreakTest {

    private static final long TICK = 50_000_000L;
    private static final int STONE = 1;
    private static final int PISTON = 33;
    private static final int HAY = 170;
    private static final int DIAMOND_PICKAXE = 278;
    private static final int DIAMOND_HOE = 293;
    private static final int V1_12_2 = 340;
    private static final int V1_15_2 = 578;
    private static final int V1_16_5 = 754;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "p");
    private final FastBreakChecks checks = new FastBreakChecks(CheckConfig::defaults, v -> { });
    private long nanos;
    private int idle;
    private boolean skipping;
    private int nextX;

    ModernFastBreakTest() {
        ctx.addDigListener(checks);
        ctx.addTickListener(checks);
        ctx.addMotionListener(checks);
        ctx.serverJoinGame(0L, 1);
    }

    /** {@code tickEnd}: 1.21.2+ with ViaVersion's tick end (a flying packet every tick). */
    private void client(int protocol, boolean tickEnd) {
        ctx.clientVersion(nanos, protocol);
        if (tickEnd) {
            ctx.clientTickEnd(nanos);
        }
        skipping = Protocols.skipsTicks(protocol, tickEnd);
        // A second of walking: anchors for the skipped-tick bound.
        for (int i = 0; i < 40; i++) {
            nanos += TICK;
            ctx.clientFlying(nanos, true, i * 0.2D, 64, 0, false, 0, 0, true);
        }
    }

    /** The end of a tick standing still: a 1.9-1.21.1 client sends its position only every 20th idle tick. */
    private void endTick() {
        if (!skipping || ++idle >= 20) {
            idle = 0;
            ctx.clientFlying(nanos, true, 8.0D, 64, 0, false, 0, 0, true);
        }
        nanos += TICK;
    }

    private static int ticksToBreak(float damage) {
        float sum = 0.0F;
        int n = 0;
        while (sum < 1.0F) {
            sum += damage;
            n++;
        }
        return n;
    }

    /**
     * Blocks dug one after the other as the release does: a fresh click each ({@code fresh}) after the break delay, or
     * the button held (the delay swings, START without damage in its tick). FINISH after {@code damageTicks} damage
     * ticks; {@code swings} per tick (1 vanilla).
     */
    private void dig(int block, int item, int blocks, int damageTicks, boolean fresh, int swings) {
        for (int b = 0; b < blocks; b++) {
            int x = nextX++;
            for (int d = 0; d < FastBreakChecks.BREAK_DELAY_TICKS; d++) {
                if (!fresh) {
                    swing(swings);
                }
                endTick();
            }
            ctx.clientDigging(nanos, ConnectionEvents.DIG_START);
            ctx.digTarget(nanos, x, 64, 0, block, item, 0);
            swing(swings);
            int dealt = 0;
            if (fresh) {
                // continueAttack in the same tick: damage, then its swing.
                dealt++;
                if (dealt >= damageTicks) {
                    finish(x, block, item);
                }
                swing(swings);
            }
            endTick();
            while (dealt < damageTicks) {
                dealt++;
                if (dealt >= damageTicks) {
                    finish(x, block, item);
                }
                swing(swings);
                endTick();
            }
        }
    }

    private void swing(int n) {
        for (int i = 0; i < n; i++) {
            ctx.clientSwing(nanos);
        }
    }

    private void finish(int x, int block, int item) {
        ctx.clientDigging(nanos, ConnectionEvents.DIG_FINISH);
        ctx.digTarget(nanos, x, 64, 0, block, item, 0);
    }

    private int vanilla(int block, int item, int protocol) {
        float own = BreakSpeed.modernStrength(block, item, protocol);
        float damage = own > 0 ? BreakSpeed.relativeDamage(BreakSpeed.modernHardness(block, protocol), own, true)
                : (float) BreakSpeed.damage(block, item, 0);
        return ticksToBreak(damage);
    }

    @Test
    void skippingClientDiggingStillPasses() {
        client(V1_12_2, false);
        int n = vanilla(STONE, DIAMOND_PICKAXE, V1_12_2);
        dig(STONE, DIAMOND_PICKAXE, 20, n, true, 1);
        dig(STONE, DIAMOND_PICKAXE, 20, n, false, 1);
        assertEquals(0, checks.failures(), "max x" + checks.maxSpeed());
        assertEquals(40, checks.judged());
    }

    @Test
    void tickEndClientPasses() {
        client(Protocols.V1_21_2, true);
        int n = vanilla(STONE, DIAMOND_PICKAXE, Protocols.V1_21_2);
        dig(STONE, DIAMOND_PICKAXE, 20, n, true, 1);
        dig(STONE, DIAMOND_PICKAXE, 20, n, false, 1);
        assertEquals(0, checks.failures(), "max x" + checks.maxSpeed());
        assertEquals(40, checks.judged());
    }

    @Test
    void tickEndHeldClientOneTickEarlyFails() {
        // Held: no damage in the START tick, so a FINISH one damage tick early is beyond vanilla.
        client(Protocols.V1_21_2, true);
        int n = vanilla(STONE, DIAMOND_PICKAXE, Protocols.V1_21_2);
        dig(STONE, DIAMOND_PICKAXE, 10, n - 1, false, 1);
        assertEquals(10, checks.failures());
    }

    /**
     * Held button, the tick before the START in the air: the START's tick deals no damage, so the air's fifth must not
     * be counted for it in place of the last tick's full damage (each tick damages with the last move's ground).
     */
    @Test
    void heldStartAfterAJumpPasses() {
        client(Protocols.V1_21_2, true);
        float full = (float) BreakSpeed.damage(STONE, DIAMOND_PICKAXE, 0);
        int n = ticksToBreak(full);
        for (int b = 0; b < 10; b++) {
            int x = nextX++;
            for (int d = 0; d < FastBreakChecks.BREAK_DELAY_TICKS; d++) {
                swing(1);
                boolean air = d == FastBreakChecks.BREAK_DELAY_TICKS - 1;
                ctx.clientFlying(nanos, true, 8.0D, air ? 64.4D : 64, 0, false, 0, 0, !air);
                nanos += TICK;
            }
            ctx.clientDigging(nanos, ConnectionEvents.DIG_START);
            ctx.digTarget(nanos, x, 64, 0, STONE, DIAMOND_PICKAXE, 0);
            swing(1);
            endTick();
            for (int dealt = 1; dealt <= n; dealt++) {
                if (dealt == n) {
                    finish(x, STONE, DIAMOND_PICKAXE);
                }
                swing(1);
                endTick();
            }
        }
        assertEquals(10, checks.judged());
        assertEquals(0, checks.failures(), "max x" + checks.maxSpeed());
    }

    @Test
    void skippingFastBreakFails() {
        client(V1_12_2, false);
        int n = vanilla(STONE, DIAMOND_PICKAXE, V1_12_2);
        dig(STONE, DIAMOND_PICKAXE, 10, n / 2, true, 1);
        assertEquals(10, checks.failures());
    }

    @Test
    void skippingFastBreakWithSwingSpamFails() {
        // Extra swings loosen the swing bound only; a flying packet every tick (turning, walking) still counts them.
        client(V1_12_2, false);
        skipping = false;
        int n = vanilla(STONE, DIAMOND_PICKAXE, V1_12_2);
        dig(STONE, DIAMOND_PICKAXE, 10, n / 2, true, 10);
        assertTrue(checks.failures() >= 9, "failures " + checks.failures());
    }

    @Test
    void hoeOnHayFrom116() {
        client(V1_16_5, false);
        int n = vanilla(HAY, DIAMOND_HOE, V1_16_5);
        assertTrue(n < vanilla(HAY, DIAMOND_HOE, V1_15_2), "a hoe digs hay faster from 1.16");
        dig(HAY, DIAMOND_HOE, 10, n, true, 1);
        assertEquals(0, checks.failures());
    }

    @Test
    void hoeOnHayBefore116Fails() {
        client(V1_15_2, false);
        dig(HAY, DIAMOND_HOE, 10, vanilla(HAY, DIAMOND_HOE, V1_16_5), true, 1);
        assertEquals(10, checks.failures());
    }

    @Test
    void pickaxeOnPistonFrom116() {
        client(V1_16_5, false);
        int n = vanilla(PISTON, DIAMOND_PICKAXE, V1_16_5);
        dig(PISTON, DIAMOND_PICKAXE, 10, n, true, 1);
        assertEquals(0, checks.failures());
        client(V1_15_2, false);
        dig(PISTON, DIAMOND_PICKAXE, 10, n, true, 1);
        assertEquals(10, checks.failures());
    }

    /**
     * ViaVersion (1.16+) drops the swings from the S2D it writes on, before the client has the window: the last ticks
     * of a dig reach us without them, so they do not bound its ticks.
     */
    @Test
    void windowOpenedDuringADigIsNotJudged() {
        client(V1_16_5, false);
        int n = vanilla(STONE, DIAMOND_PICKAXE, V1_16_5);
        for (int b = 0; b < 10; b++) {
            int x = nextX++;
            for (int d = 0; d < FastBreakChecks.BREAK_DELAY_TICKS; d++) {
                endTick();
            }
            ctx.clientDigging(nanos, ConnectionEvents.DIG_START);
            ctx.digTarget(nanos, x, 64, 0, STONE, DIAMOND_PICKAXE, 0);
            swing(2);
            endTick();
            ctx.serverOpenWindow(nanos, 5);
            for (int i = 2; i < n; i++) {
                endTick();
            }
            finish(x, STONE, DIAMOND_PICKAXE);
            endTick();
            ctx.clientCloseWindow(nanos, 5);
            endTick();
        }
        assertEquals(0, checks.failures(), "max x" + checks.maxSpeed());
        // Without a window the same missing swings fail.
        int x = nextX++;
        endTick();
        ctx.clientDigging(nanos, ConnectionEvents.DIG_START);
        ctx.digTarget(nanos, x, 64, 0, STONE, DIAMOND_PICKAXE, 0);
        swing(2);
        for (int i = 1; i < n; i++) {
            endTick();
        }
        finish(x, STONE, DIAMOND_PICKAXE);
        endTick();
        assertEquals(1, checks.failures());
    }
}
