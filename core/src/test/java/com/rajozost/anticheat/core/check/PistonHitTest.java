package com.rajozost.anticheat.core.check;

import com.rajozost.anticheat.core.PlayerContext;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * Hits while a piston pushes ({@code TileEntityPiston.launchWithSlimeBlock}): the client moves its own player and the
 * others after the tick has sent its position, and picks the next tick's target from there.
 */
class PistonHitTest {

    private static final int TARGET = 7;
    private static final double X = 0.5D;
    /** One tick of a piston. */
    private static final double PUSH = 0.5625D;

    private final List<Violation> raised = new ArrayList<>();
    private final PlayerContext ctx = new PlayerContext(new UUID(0, 1), "t");
    private long now = 1_000_000_000L;
    private short transaction;
    private double x = X;

    PistonHitTest() {
        ctx.addListeners(new CombatChecks(CheckConfig::defaults, raised::add));
        ctx.serverJoinGame(now, 1);
        tick();
    }

    private void target(double distance) {
        // Its box begins 0.4 before its middle.
        ctx.serverSpawnPlayer(now, TARGET, (int) Math.ceil((X + 0.4D + distance) * 32.0D), 64 * 32, 16);
    }

    private void tick() {
        now += 50_000_000L;
        ctx.serverTransaction(now, 0, --transaction, false);
        ctx.clientTransaction(now, 0, transaction, true);
        ctx.clientFlying(now, true, x, 64.0D, 0.5D, true, -90.0F, 0.0F, true);
    }

    /**
     * Two hits, seconds apart, each while a piston at {@code px}, {@code z} moves the client by {@code push} after a tick: the hit is
     * made from there, and its tick's packet shows it.
     */
    private void hits(int px, int z, double push) {
        for (int n = 0; n < 2; n++) {
            x = X;
            for (int i = 0; i < 60; i++) {
                tick();
            }
            ctx.serverPiston(now, px, 64, z);
            tick();
            ctx.clientSwing(now);
            ctx.clientAttack(now, TARGET);
            x += push;
            tick();
        }
    }

    private void hit() {
        ctx.clientSwing(now);
        ctx.clientAttack(now, TARGET);
        tick();
    }

    @Test
    void aPushTowardsTheTarget() {
        target(2.9D + PUSH);
        hits(-1, 0, PUSH);
        assertEquals(new ArrayList<Violation>(), raised);
    }

    @Test
    void noReachBeyondThePush() {
        target(3.1D + PUSH);
        hits(-1, 0, PUSH);
        assertFalse(raised.isEmpty());
    }

    /** The client reports where it is: a piston beside it that has not moved it explains nothing. */
    @Test
    void aPistonThatDoesNotPush() {
        target(3.2D);
        hits(-1, 0, 0.0D);
        assertFalse(raised.isEmpty());
    }

    @Test
    void aPistonInAnotherRow() {
        target(3.2D);
        hits(-4, 6, PUSH);
        assertFalse(raised.isEmpty());
    }

    /** The target stands in front of the piston: the client shows it closer than the server ever says. */
    @Test
    void aPistonBehindTheTarget() {
        target(2.95D + 2.0D * PUSH);
        for (int i = 0; i < 2; i++) {
            ctx.serverPiston(now, 9, 64, 0);
            tick();
            tick();
            hit();
        }
        assertEquals(new ArrayList<Violation>(), raised);
        for (int i = 0; i < 60; i++) {
            tick();
        }
        hit();
        hit();
        assertFalse(raised.isEmpty(), "long after it");
    }
}
