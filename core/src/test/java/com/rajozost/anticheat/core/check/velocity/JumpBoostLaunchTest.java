package com.rajozost.anticheat.core.check.velocity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;

import org.junit.jupiter.api.Test;

/** VelocityE where a server launches the player as high as a jump with the Jump Boost it gives in the same tick. */
class JumpBoostLaunchTest {

    private static final int LAUNCHES = 24;

    private final List<Violation> flags = new ArrayList<>();
    private final JumpResetChecks checks = new JumpResetChecks(CheckConfig::defaults, flags::add);

    /** {@code up}: the S12's vertical speed in 1/8000; {@code resets}: the player jumps in that tick. */
    private void launches(boolean effectFirst, int up, boolean resets) {
        PlayerContext ctx = new PlayerContext(new UUID(1, 2), "t");
        ctx.addListeners(checks);
        ctx.serverJoinGame(0L, 1);
        double x = 0.5D;
        double y = 64.0D;
        double mx = 0.0D;
        double my = 0.0D;
        boolean ground = true;
        short id = -1;
        long t = 1_000_000_000L;
        for (int i = 0; i < 40 * LAUNCHES; i++) {
            int phase = i % 40;
            t += 50_000_000L;
            short before = id--;
            short after = id--;
            ctx.serverTransaction(t, 0, before, false);
            if (phase == 10) {
                if (effectFirst) {
                    ctx.serverEntityEffect(t, 1, 8, 2);
                }
                ctx.serverEntityVelocity(t, 1, 3200, up, 0);
                if (!effectFirst) {
                    ctx.serverEntityEffect(t, 1, 8, 2);
                }
                mx = 0.4D;
                my = resets ? (double) 0.42F + (double) (0.1F * 3) : up / 8000.0D;
            } else if (phase == 12) {
                ctx.serverRemoveEntityEffect(t, 1, 8);
            }
            ctx.serverTransaction(t, 0, after, false);
            ctx.clientTransaction(t, 0, before, true);
            ctx.clientTransaction(t, 0, after, true);
            mx = Math.abs(mx) < 0.005D ? 0.0D : mx;
            my = Math.abs(my) < 0.005D ? 0.0D : my;
            double drag = ground ? 0.6D * 0.91D : 0.91D;
            x += mx;
            y += my;
            ground = y <= 64.0D;
            if (ground) {
                y = 64.0D;
                my = 0.0D;
            }
            mx *= drag;
            my = (my - 0.08D) * 0.98D;
            ctx.clientFlying(t, true, x, y, 0.5D, true, 0.0F, 0.0F, ground);
        }
    }

    private long failures() {
        return flags.stream().filter(v -> v.check == CheckType.VELOCITY_E).count();
    }

    @Test
    void aLaunchAfterTheEffectIsNoJump() {
        launches(true, 5760, false);
        assertEquals(0, checks.jumpResets());
        assertEquals(0, failures());
    }

    @Test
    void aLaunchBeforeTheEffectIsNoJump() {
        launches(false, 5760, false);
        assertEquals(0, checks.jumpResets());
        assertEquals(0, failures());
    }

    @Test
    void aJumpInTheTickOfAnOrdinaryKnockbackStillCounts() {
        for (boolean effectFirst : new boolean[]{true, false}) {
            flags.clear();
            launches(effectFirst, 2880, true);
            assertTrue(checks.jumpResets() >= 20, "resets " + checks.jumpResets());
            assertTrue(failures() > 0, "effect first " + effectFirst);
        }
    }
}
