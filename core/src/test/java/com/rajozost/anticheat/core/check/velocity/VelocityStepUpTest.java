package com.rajozost.anticheat.core.check.velocity;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * VelocityJ next to stairs, judged against open air (a trace without blocks, or a view that missed the stair): a move
 * up from the ground is a known motion only when it is exactly the knockback or a jump. A knockback that steps the
 * player up onto a stair (the trace in {@code archive/velocity-test1_...}) moves up 0.5 with motionY zeroed, and a
 * walk up the next stair keeps onGround; neither may be followed with gravity.
 */
class VelocityStepUpTest {

    private static final double GROUND = (double) (0.6F * 0.91F);
    private static final double AIR = (double) 0.91F;
    private static final double VX = -0.314D;
    private static final double VY = 0.435D;
    private static final double VZ = 0.652D;

    /** A trace without blocks: open air everywhere, but nothing proven about the floor. */
    private static final MotionView OPEN_AIR = new MotionView() {
        @Override
        public boolean clear(double a, double b, double c, double d, double e, double f, long acked) {
            return true;
        }

        @Override
        public boolean plainFloor(double x, double y, double z, long acked) {
            return true;
        }
    };

    /** An open field the server's blocks prove: clear air over a floor of full cubes. */
    private static final MotionView FIELD = new MotionView() {
        @Override
        public boolean clear(double a, double b, double c, double d, double e, double f, long acked) {
            return true;
        }

        @Override
        public boolean plainFloor(double x, double y, double z, long acked) {
            return true;
        }

        @Override
        public boolean solidFloor(double minX, double minZ, double maxX, double maxZ, double feetY, long acked) {
            return true;
        }
    };

    /** Open air over stone, with slime from x = 6 on (friction 0.8 x 0.91). */
    private static final MotionView SLIME_EAST = new MotionView() {
        @Override
        public boolean clear(double a, double b, double c, double d, double e, double f, long acked) {
            return true;
        }

        @Override
        public boolean plainFloor(double x, double y, double z, long acked) {
            return Math.floor(x) < 6.0D;
        }
    };

    private MotionView view = OPEN_AIR;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "p");
    private final VelocityChecks checks = new VelocityChecks(CheckConfig::defaults, v -> { });
    private short tx = -1;
    private double x;
    private double y = 60.0D;
    private double z;

    VelocityStepUpTest() {
        ctx.addTickListener(checks);
        ctx.addAttackListener(checks);
        ctx.addMotionListener(checks);
        ctx.serverJoinGame(0, 7);
        // Past the ticks after a join in which an unloaded chunk may hold the client in place (sinceReset).
        for (int i = 0; i < 210; i++) {
            tick(0.0D, 0.0D, 0.0D, true);
        }
    }

    private void tick(double dx, double dy, double dz, boolean onGround) {
        short id = tx--;
        ctx.serverTransaction(0, 0, id, false);
        ctx.clientTransaction(0, 0, id, true);
        x += dx;
        y += dy;
        z += dz;
        ctx.clientFlying(0, true, x, y, z, true, 0.0F, 0.0F, onGround);
        checks.drain(view);
    }

    /** A tick that moved under 0.03 and sent no position. */
    private void silentTick(double dx, double dz) {
        short id = tx--;
        ctx.serverTransaction(0, 0, id, false);
        ctx.clientTransaction(0, 0, id, true);
        x += dx;
        z += dz;
        ctx.clientFlying(0, false, 0.0D, 0.0D, 0.0D, true, 0.0F, 0.0F, true);
        checks.drain(view);
    }

    /**
     * The knockback tick moves up {@code dy}; the next tick keeps 40 % of what gravity gives after it, and from there
     * the client follows its own physics again (a delayed cut).
     */
    private void cutAfter(double dy, boolean onGround) {
        knockback(dy, onGround, 0.4D);
    }

    /** The knockback tick moves up {@code dy}; the next tick keeps {@code keep} of the height gravity gives. */
    private void knockback(double dy, boolean onGround, double keep) {
        knockback();
        tick(VX, dy, VZ, onGround);
        double mx = VX * GROUND;
        double my = zeroSmall((dy - 0.08D) * (double) 0.98F) * keep;
        double mz = VZ * GROUND;
        tick(mx, my, mz, false);
        fall(mx, my, mz);
    }

    /** Vanilla air ticks after a move of {@code mx, my, mz} until it lands at y = 60, then stands. */
    private void fall(double mx, double my, double mz) {
        for (int i = 0; i < 60; i++) {
            mx = zeroSmall(mx * AIR);
            mz = zeroSmall(mz * AIR);
            my = zeroSmall((my - 0.08D) * (double) 0.98F);
            if (y + my <= 60.0D) {
                tick(mx, 60.0D - y, mz, true);
                break;
            }
            tick(mx, my, mz, false);
        }
        settle();
    }

    private static double zeroSmall(double v) {
        return Math.abs(v) < 0.005D ? 0.0D : v;
    }

    private void knockback() {
        ctx.serverEntityVelocity(0, 7, (int) (VX * 8000), (int) (VY * 8000), (int) (VZ * 8000));
    }

    /** Stands still until the knockback window is over. */
    private void settle() {
        for (int i = 0; i < 12; i++) {
            tick(0.0D, 0.0D, 0.0D, true);
        }
    }

    @Test
    void knockbackOntoAStairAndUpTheNextIsNotFollowedInHeight() {
        for (int n = 0; n < 6; n++) {
            knockback();
            // The knockback's 0.435 meets the stair's half block: Entity.moveEntity steps up 0.5, zeroes motionY and
            // leaves onGround off (the move asked to go up).
            tick(VX, 0.5D, VZ, false);
            // Air tick: motionY -0.0784 lands on the stair at once; x/z carry the floor's friction.
            double ax = VX * GROUND;
            double az = VZ * GROUND;
            tick(ax, 0.0D, az, true);
            // A walk up the next stair: a move down that stepped up 0.5, onGround kept.
            double bx = ax * 0.91D;
            double bz = az * 0.91D;
            tick(bx, 0.5D, bz, true);
            tick(bx * GROUND, 0.0D, bz * GROUND, true);
            settle();
        }
        assertEquals(0, checks.failures(CheckType.VELOCITY_J));
        assertEquals(0, checks.failures(CheckType.VELOCITY_C));
        assertEquals(0, checks.failures(CheckType.VELOCITY_H));
    }

    @Test
    void aHeightCutTheTickAfterAGroundKnockbackIsStillCaught() {
        for (int n = 0; n < 4; n++) {
            // Gravity gives (0.435 - 0.08) * 0.98 = 0.3479 after the knockback tick; the cut keeps 40 %.
            cutAfter(VY, false);
        }
        assertTrue(checks.failures(CheckType.VELOCITY_J) >= 4, "failures " + checks.failures(CheckType.VELOCITY_J));
    }

    @Test
    void theSameKnockbacksUncutPass() {
        view = FIELD;
        for (double dy : new double[]{VY, VY - 0.0015D, (double) 0.42F, (double) 0.42F - 0.0015D}) {
            for (int n = 0; n < 3; n++) {
                knockback(dy, false, 1.0D);
            }
        }
        assertEquals(0, checks.failures(CheckType.VELOCITY_J));
        assertEquals(0, checks.failures(CheckType.VELOCITY_C));
        assertEquals(0, checks.failures(CheckType.VELOCITY_H));
    }

    @Test
    void aKnockbackTickShavedInsideVelocityASlackDoesNotHideTheCut() {
        for (int n = 0; n < 4; n++) {
            cutAfter(VY - 0.0015D, false);
        }
        assertTrue(checks.failures(CheckType.VELOCITY_J) >= 4, "failures " + checks.failures(CheckType.VELOCITY_J));
    }

    @Test
    void aShavedJumpResetDoesNotHideTheCut() {
        for (int n = 0; n < 4; n++) {
            cutAfter((double) 0.42F - 0.0015D, false);
        }
        assertTrue(checks.failures(CheckType.VELOCITY_J) >= 4, "failures " + checks.failures(CheckType.VELOCITY_J));
    }

    @Test
    void aRiseAboveTheKnockbackIsFollowedOverAProvenFloorOnly() {
        // As if it stepped up: where the blocks prove there was nothing to step onto, the cut after it is judged...
        view = FIELD;
        for (int n = 0; n < 4; n++) {
            cutAfter(VY + 0.001D, false);
        }
        long field = checks.failures(CheckType.VELOCITY_J);
        assertTrue(field >= 4, "failures " + field);
        // ... and a trace without blocks proves nothing.
        view = OPEN_AIR;
        for (int n = 0; n < 4; n++) {
            cutAfter(VY + 0.001D, false);
        }
        assertEquals(field, checks.failures(CheckType.VELOCITY_J));
    }

    @Test
    void aLeftOutPositionNextToSlimeIsNotJudgedWithTheStoneFriction() {
        // Seen at x = 5.99 on stone, then a silent step onto the slime at 6.01; the knockback carries the slime's
        // 0.728 into the air tick, not stone's 0.546.
        view = SLIME_EAST;
        double slime = (double) (0.8F * 0.91F);
        double vx = 0.5D;
        for (int n = 0; n < 4; n++) {
            x = 5.99D;
            z = 0.0D;
            tick(0.0D, 0.0D, 0.0D, true);
            silentTick(0.02D, 0.0D);
            ctx.serverEntityVelocity(0, 7, (int) (vx * 8000), (int) (VY * 8000), 0);
            tick(vx, VY, 0.0D, false);
            double my = (VY - 0.08D) * (double) 0.98F;
            tick(vx * slime, my, 0.0D, false);
            fall(vx * slime, my, 0.0D);
        }
        assertEquals(0, checks.failures(CheckType.VELOCITY_J));
    }

    @Test
    void aGroundClaimInTheKnockbackTickDoesNotHideTheCut() {
        for (int n = 0; n < 4; n++) {
            // Moved up by the full knockback yet claims the ground: the move asked to go up, so it cannot be.
            cutAfter(VY, true);
        }
        assertTrue(checks.failures(CheckType.VELOCITY_J) >= 4, "failures " + checks.failures(CheckType.VELOCITY_J));
    }
}
