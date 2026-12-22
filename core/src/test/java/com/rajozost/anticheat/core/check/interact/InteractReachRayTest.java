package com.rajozost.anticheat.core.check.interact;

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

/** InteractC with a known look: the look ray must enter the dug block within the block reach. */
class InteractReachRayTest {

    private static final long MS = 1_000_000L;
    private static final double EYE = 64.0 + 1.62;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<Violation> raised = new ArrayList<>();
    private final InteractChecks checks = new InteractChecks(CheckConfig::defaults, raised::add);
    private long t = 10 * MS;

    InteractReachRayTest() {
        ctx.addDigListener(checks);
        ctx.addTickListener(checks);
    }

    private void look(float pitch) {
        ctx.clientFlying(t, true, 0.5, 64, 0.5, true, -90F, pitch, true);
        t += 50 * MS;
    }

    /** Looks along +x onto the top of the block at x 4, y 63 (cell 4..5), meeting it at {@code hitX}, and digs. */
    private void digAt(double hitX) {
        float pitch = (float) Math.toDegrees(Math.atan2(EYE - 64.0, hitX - 0.5));
        look(pitch);
        look(pitch);
        ctx.clientDigging(t, ConnectionEvents.DIG_START);
        ctx.digTarget(t, 4, 63, 0, 1, 0, 0);
        look(pitch);
    }

    @Test
    void rayEnteringBeyondReachFails() {
        // The block's nearest corner is 3.9 away, but the look meets its top at 4.69 (BlockReach on a far face).
        for (int i = 0; i < 6; i++) {
            digAt(4.9);
        }
        assertTrue(checks.violations(CheckType.INTERACT_C) > 0, raised.toString());
        assertEquals(0, checks.violations(CheckType.INTERACT_D), raised.toString());
    }

    @Test
    void rayEnteringWithinReachPasses() {
        for (int i = 0; i < 6; i++) {
            digAt(4.3);
            digAt(4.6);
        }
        assertTrue(raised.isEmpty(), raised.toString());
    }
}
