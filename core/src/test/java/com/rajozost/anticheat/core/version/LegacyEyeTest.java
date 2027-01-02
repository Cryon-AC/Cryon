package com.rajozost.anticheat.core.version;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import java.util.Arrays;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The eye of a 1.7.10 client in the ticks after it let go of the sneak key: {@code ySize} (0.2) times 0.4 per move. */
class LegacyEyeTest {

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final BlockPick pick = new BlockPick();
    private long now;

    private void tick(int action) {
        if (action >= 0) {
            ctx.clientEntityAction(++now, action);
        }
        ctx.clientFlying(++now, true, 0.5D, 64.0D, 0.5D, false, 0.0F, 0.0F, true);
    }

    private void assertEyes(double... heights) {
        pick.follow(ctx);
        double[] eyes = new double[BlockPick.MAX_EYES];
        assertArrayEquals(heights, Arrays.copyOf(eyes, pick.eyes(ctx, eyes, 0)), 1.0e-6D, Arrays.toString(eyes));
    }

    @Test
    void itRisesForSomeTicks() {
        ctx.clientVersion(0L, Protocols.V1_7_6);
        tick(ConnectionEvents.ACTION_START_SNEAKING);
        tick(-1);
        tick(ConnectionEvents.ACTION_STOP_SNEAKING);
        assertEyes(1.54D, 1.62D - 0.032D, 1.62D);
        tick(-1);
        assertEyes(1.54D, 1.62D - 0.0128D, 1.62D);
        for (int i = 0; i < 12; i++) {
            tick(-1);
        }
        assertEyes(1.62D);
    }

    @Test
    void a18ClientStandsAtOnce() {
        ctx.clientVersion(0L, Protocols.V1_8);
        tick(ConnectionEvents.ACTION_START_SNEAKING);
        tick(ConnectionEvents.ACTION_STOP_SNEAKING);
        assertEyes(1.54D, 1.62D);
        tick(-1);
        assertEyes(1.62D);
    }
}
