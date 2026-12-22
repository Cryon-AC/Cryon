package com.rajozost.anticheat.core.check.velocity;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * VelocityA for a velocity down (review 2026-12-21): the first tick's fall must be the velocity in open air, and only
 * there. Before, a vertical velocity under 0.1 (every one down) was judged by neither VelocityA nor VelocityB.
 */
class VelocityDownwardTest {

    /** Top of the floor: every block below it is solid. */
    private static final double FLOOR = 64.0D;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "p");
    private final List<String> raised = new ArrayList<>();
    private final VelocityChecks checks = new VelocityChecks(CheckConfig::defaults, v -> raised.add(v.toString()));
    /** A boat or minecart next to the player. */
    private boolean boat;
    private final MotionView view = new MotionView() {
        @Override
        public boolean clear(double minX, double minY, double minZ, double maxX, double maxY, double maxZ,
                             long acked) {
            return minY >= FLOOR;
        }

        @Override
        public boolean alone(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
            return !boat;
        }
    };
    private short tx = -1;
    private double y;

    private void start(double startY) {
        y = startY;
        ctx.addTickListener(checks);
        ctx.addAttackListener(checks);
        ctx.addMotionListener(checks);
        ctx.serverJoinGame(0, 7);
        for (int i = 0; i < 3; i++) {
            tick(0.0D);
        }
    }

    private void tick(double dy) {
        short id = tx--;
        ctx.serverTransaction(0, 0, id, false);
        ctx.clientTransaction(0, 0, id, true);
        y += dy;
        ctx.clientFlying(0, true, 0.5D, y, 0.5D, true, 0.0F, 0.0F, y <= FLOOR);
        checks.drain(view);
    }

    /**
     * A vertical velocity applied before the next tick, which then moves {@code dy}; the tick after falls by the
     * client's own gravity from there (or lands).
     */
    private void knockback(double vy, double dy) {
        ctx.serverEntityVelocity(0, 7, 0, (int) Math.round(vy * 8000), 0);
        tick(dy);
        after(dy);
    }

    private void after(double dy) {
        tick(Math.max(FLOOR - y, (dy - 0.08D) * (double) 0.98F));
    }

    @Test
    void aFallTakenIsPassed() {
        start(80.0D);
        for (int i = 0; i < 6; i++) {
            knockback(-0.4D, -0.4D);
        }
        assertEquals(0, checks.failures(CheckType.VELOCITY_A), raised.toString());
        assertTrue(raised.isEmpty(), raised.toString());
        assertTrue(checks.judged() >= 6);
    }

    @Test
    void aFallIgnoredFails() {
        start(80.0D);
        for (int i = 0; i < 4; i++) {
            // The motion before it kept: hovering, or rising.
            knockback(-0.4D, i % 2 == 0 ? 0.0D : 0.2D);
        }
        assertEquals(4, checks.failures(CheckType.VELOCITY_A), raised.toString());
    }

    @Test
    void aFasterFallThanTheVelocityFails() {
        // Ignoring it while falling fast keeps falling faster: in the first tick nothing adds to the fall.
        start(80.0D);
        for (int i = 0; i < 4; i++) {
            knockback(-0.3D, -0.9D);
        }
        assertEquals(4, checks.failures(CheckType.VELOCITY_A), raised.toString());
    }

    @Test
    void aPartOfTheFallFails() {
        start(80.0D);
        for (int i = 0; i < 4; i++) {
            knockback(-0.5D, -0.4D);
        }
        assertEquals(4, checks.failures(CheckType.VELOCITY_A), raised.toString());
    }

    @Test
    void standingOnTheFloorIsNotJudged() {
        // The floor stops a fall at once: a player on the ground cannot show it.
        start(FLOOR);
        for (int i = 0; i < 4; i++) {
            knockback(-0.4D, 0.0D);
        }
        assertEquals(0, checks.failures(CheckType.VELOCITY_A), raised.toString());
    }

    @Test
    void aFloorWithinTheFallIsNotJudged() {
        start(FLOOR + 0.2D);
        for (int i = 0; i < 4; i++) {
            knockback(-0.4D, -0.2D);
        }
        assertEquals(0, checks.failures(CheckType.VELOCITY_A), raised.toString());
    }

    /**
     * The velocity may come in either of two ticks: the first in the air with the old motion (0.36 down, close to the
     * velocity's 0.4 and over a clear column), the second (where the client applied it) landing 0.05 lower. The air
     * tick alone must not judge it, since the landing tick is the one that tells.
     */
    @Test
    void aFallTakenWhileLandingIsNotJudgedFromTheTickBefore() {
        start(FLOOR + 0.41D);
        for (int i = 0; i < 4; i++) {
            short before = tx--;
            short after = tx--;
            ctx.serverTransaction(0, 0, before, false);
            ctx.serverEntityVelocity(0, 7, 0, -3200, 0);
            ctx.serverTransaction(0, 0, after, false);
            ctx.clientTransaction(0, 0, before, true);
            y -= 0.36D;
            ctx.clientFlying(0, true, 0.5D, y, 0.5D, true, 0.0F, 0.0F, false);
            checks.drain(view);
            ctx.clientTransaction(0, 0, after, true);
            y = FLOOR;
            ctx.clientFlying(0, true, 0.5D, y, 0.5D, true, 0.0F, 0.0F, true);
            checks.drain(view);
            tick(0.0D);
            // Back up for the next one, as a teleport would (no velocity in flight).
            y = FLOOR + 0.41D;
            tick(0.0D);
            tick(0.0D);
        }
        assertEquals(0, checks.failures(CheckType.VELOCITY_A), raised.toString());
    }

    @Test
    void aFallIgnoredInEitherOfTwoAirTicksFails() {
        start(80.0D);
        for (int i = 0; i < 4; i++) {
            short before = tx--;
            short after = tx--;
            ctx.serverTransaction(0, 0, before, false);
            ctx.serverEntityVelocity(0, 7, 0, -3200, 0);
            ctx.serverTransaction(0, 0, after, false);
            ctx.clientTransaction(0, 0, before, true);
            ctx.clientFlying(0, true, 0.5D, y, 0.5D, true, 0.0F, 0.0F, false);
            checks.drain(view);
            ctx.clientTransaction(0, 0, after, true);
            ctx.clientFlying(0, true, 0.5D, y, 0.5D, true, 0.0F, 0.0F, false);
            checks.drain(view);
            tick(0.0D);
        }
        assertEquals(4, checks.failures(CheckType.VELOCITY_A), raised.toString());
    }

    @Test
    void aBoatUnderTheFallIsNotJudged() {
        start(80.0D);
        boat = true;
        for (int i = 0; i < 4; i++) {
            knockback(-0.4D, 0.0D);
        }
        assertEquals(0, checks.failures(CheckType.VELOCITY_A), raised.toString());
    }

    @Test
    void theServersOwnFallIsTooSmallToJudge() {
        // Fall damage sends the server's resting motion (-0.0784): under MIN_VERTICAL, as before.
        start(80.0D);
        for (int i = 0; i < 4; i++) {
            knockback(-0.0784D, 0.0D);
        }
        assertEquals(0, checks.failures(CheckType.VELOCITY_A), raised.toString());
    }

    @Test
    void aFallReplacedByALaterVelocityUpIsNotJudged() {
        // Both in one frame: only the second moves the client, and up is never a fall cut short.
        start(80.0D);
        for (int i = 0; i < 4; i++) {
            ctx.serverEntityVelocity(0, 7, 0, -3200, 0);
            ctx.serverEntityVelocity(0, 7, 0, 3200, 0);
            tick(0.4D);
            after(0.4D);
        }
        assertEquals(0, checks.failures(CheckType.VELOCITY_A), raised.toString());
    }

    @Test
    void aVelocityUpIsJudgedAsBefore() {
        start(80.0D);
        knockback(0.4D, 0.4D);
        assertEquals(0, checks.failures(CheckType.VELOCITY_A), raised.toString());
        // Rising faster (a jump or step could add) still passes; short of it fails.
        knockback(0.4D, 0.6D);
        assertEquals(0, checks.failures(CheckType.VELOCITY_A), raised.toString());
        knockback(0.4D, 0.1D);
        assertEquals(1, checks.failures(CheckType.VELOCITY_A), raised.toString());
    }
}
