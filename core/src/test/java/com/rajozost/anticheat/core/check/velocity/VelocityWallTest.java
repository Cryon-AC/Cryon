package com.rajozost.anticheat.core.check.velocity;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** VelocityB next to a wall: only the axis and side the knockback could have hit decides. */
class VelocityWallTest {

    /** A wall filling everything at x below 0; the player stands against it at x = 0.3. */
    private static final MotionView WALL_WEST = (minX, minY, minZ, maxX, maxY, maxZ, acked) -> minX >= 0.0D;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "p");
    private final VelocityChecks checks = new VelocityChecks(CheckConfig::defaults, v -> { });
    private short tx = -1;
    private double x = 0.3D;
    private double z;

    VelocityWallTest() {
        ctx.addTickListener(checks);
        ctx.addAttackListener(checks);
        ctx.addMotionListener(checks);
        ctx.serverJoinGame(0, 7);
        for (int i = 0; i < 3; i++) {
            tick(0, 0);
        }
    }

    private void tick(double dx, double dz) {
        short id = tx--;
        ctx.serverTransaction(0, 0, id, false);
        ctx.clientTransaction(0, 0, id, true);
        x += dx;
        z += dz;
        ctx.clientFlying(0, true, x, 64.0D, z, true, 0.0F, 0.0F, true);
        checks.drain(WALL_WEST);
    }

    /** Knockback (blocks per tick) applied before the next tick, which then moves by {@code dx, dz}. */
    private void knockback(double vx, double vz, double dx, double dz) {
        ctx.serverEntityVelocity(0, 7, (int) (vx * 8000), 0, (int) (vz * 8000));
        tick(dx, dz);
        tick(0, 0);
    }

    @Test
    void knockbackAwayFromTheWallIsJudged() {
        for (int i = 0; i < 4; i++) {
            knockback(0.4D, 0.0D, 0.0D, 0.0D);
            x = 0.3D;
        }
        assertEquals(4, checks.failures(CheckType.VELOCITY_B));
    }

    @Test
    void knockbackIntoTheWallIsNotJudged() {
        for (int i = 0; i < 4; i++) {
            knockback(-0.4D, 0.0D, 0.0D, 0.0D);
        }
        assertEquals(0, checks.failures(CheckType.VELOCITY_B));
    }

    @Test
    void theOtherAxisIsStillJudgedAlongTheWall() {
        // Pushed into the wall and sideways: x is blocked, z must still move.
        knockback(-0.3D, 0.4D, 0.0D, 0.4D);
        assertEquals(0, checks.failures(CheckType.VELOCITY_B));
        for (int i = 0; i < 3; i++) {
            knockback(-0.3D, 0.4D, 0.0D, 0.0D);
        }
        assertEquals(3, checks.failures(CheckType.VELOCITY_B));
    }
}
