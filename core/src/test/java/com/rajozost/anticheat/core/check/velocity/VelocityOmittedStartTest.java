package com.rajozost.anticheat.core.check.velocity;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * VelocityA and B when the tick before the knockback left its position out: the client may stand up to 0.03 from the
 * last position it sent, so a block just beside the sent box may stop the knockback (packet fuzzer, #252).
 */
class VelocityOmittedStartTest {

    /** The sent position: on a block (top at y 65), its box 0.0102 from the block beside it at x 1-2, z -8 to -7. */
    private static final double X = 2.4357D;
    private static final double Z = -6.6898D;
    private static final double Y = 65.0D;
    private static final float YAW = -197.22F;
    private static final float PITCH = 49.45F;

    /** The cell beside, two blocks high; under y 65 everything is solid. */
    private static final MotionView BLOCK_BESIDE = (minX, minY, minZ, maxX, maxY, maxZ, acked) ->
            minY >= Y && !(minX < 2.0D && maxX > 1.0D && minY < 66.0D && maxY > 64.0D && minZ < -7.0D
                    && maxZ > -8.0D);

    /** A ceiling block at x 1-2, y 72-73, z -8 to -7; air everywhere else. */
    private static final MotionView CEILING_BESIDE = (minX, minY, minZ, maxX, maxY, maxZ, acked) ->
            !(minX < 2.0D && maxX > 1.0D && minY < 73.0D && maxY > 72.0D && minZ < -7.0D && maxZ > -8.0D);

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "p");
    private final VelocityChecks checks = new VelocityChecks(CheckConfig::defaults, v -> { });
    private short tx = -1;
    private MotionView view = BLOCK_BESIDE;

    VelocityOmittedStartTest() {
        ctx.addTickListener(checks);
        ctx.addAttackListener(checks);
        ctx.addMotionListener(checks);
        ctx.serverJoinGame(0, 7);
    }

    private void tick(boolean hasPos, double x, double y, double z, boolean onGround) {
        short id = tx--;
        ctx.serverTransaction(0, 0, id, false);
        ctx.clientTransaction(0, 0, id, true);
        ctx.clientFlying(0, hasPos, x, y, z, true, YAW, PITCH, onGround);
        checks.drain(view);
    }

    /**
     * The fuzzer's vanilla client (seed 337 of the earlier generator): standing, it moved 0.027 towards the block in
     * ticks below the move threshold, then the knockback pushed it into the block, which stopped x at 2.3 (the block's
     * face plus half the width) while z moved on. With {@code omitted} false the two ticks before send the position.
     */
    private void knockbackIntoTheBlockBeside(boolean omitted) {
        for (int i = 0; i < 4; i++) {
            tick(true, X, Y, Z, true);
        }
        // The client stood at (2.4156, -6.7081): 0.0183 into the next cell in z, which the sent box does not reach.
        tick(!omitted, X, Y, Z, true);
        tick(!omitted, X, Y, Z, true);
        ctx.serverEntityVelocity(0, 7, -2592, 3200, 1872);
        tick(true, 2.3000000119209290D, 65.4D, -6.4737D, false);
        tick(true, 2.3000000119209290D, 65.7136D, -6.3457D, false);
        tick(true, 2.3000000119209290D, 65.9425D, -6.2293D, false);
    }

    @Test
    void aBlockBesideAnOmittedStartMayHaveStoppedTheKnockback() {
        for (int i = 0; i < 4; i++) {
            knockbackIntoTheBlockBeside(true);
        }
        assertEquals(0, checks.failures(CheckType.VELOCITY_B));
    }

    @Test
    void theSameCutFromASentStartIsStillJudged() {
        // From the sent position the block is 0.0102 beside the box: nothing could have stopped x.
        for (int i = 0; i < 4; i++) {
            knockbackIntoTheBlockBeside(false);
        }
        assertTrue(checks.failures(CheckType.VELOCITY_B) >= 4, "failures " + checks.failures(CheckType.VELOCITY_B));
    }

    /**
     * In the air at the top of a jump (a move under the threshold, left out), knocked up into a ceiling block whose
     * cell the sent box misses by 0.01: the client stood 0.02 further, and the head stopped the rise at 0.2.
     */
    private void knockedUpUnderTheCeilingBeside(boolean omitted) {
        double x = 2.3102D;
        double z = -7.2D;
        for (int i = 0; i < 4; i++) {
            tick(true, x, 70.0D, z, false);
        }
        tick(!omitted, x, 70.0D, z, false);
        ctx.serverEntityVelocity(0, 7, 0, 3200, 0);
        tick(true, x - 0.02D, 70.2D, z, false);
        tick(true, x - 0.02D, 70.2D - 0.0784D, z, false);
        tick(true, x - 0.02D, 70.2D - 0.0784D - 0.1552D, z, false);
    }

    @Test
    void aCeilingBesideAnOmittedStartMayHaveStoppedTheRise() {
        view = CEILING_BESIDE;
        for (int i = 0; i < 4; i++) {
            knockedUpUnderTheCeilingBeside(true);
        }
        assertEquals(0, checks.failures(CheckType.VELOCITY_A));
    }

    @Test
    void theSameRiseFromASentStartIsStillJudged() {
        view = CEILING_BESIDE;
        for (int i = 0; i < 4; i++) {
            knockedUpUnderTheCeilingBeside(false);
        }
        assertTrue(checks.failures(CheckType.VELOCITY_A) >= 4, "failures " + checks.failures(CheckType.VELOCITY_A));
    }

    /**
     * A real client standing in a cobweb (1.12.2; 1.8.9 moves alike): the knockback lifts it 0.018 (0.05 of 0.36) and
     * out of the web, and it stays there. The tick after, with its position left out, is closer to the velocity by its
     * slack.
     */
    private void knockedOutOfACobweb() {
        for (int i = 0; i < 4; i++) {
            tick(true, 9.111833107401669D, 4.0D, 13.54442028130555D, true);
        }
        ctx.serverEntityVelocity(0, 7, 9049, 2880, -1451);
        ctx.clientFlying(0, true, 9.394614357401668D, 4.018000000268221D, 13.49907653130555D, true, YAW, PITCH, false);
        checks.drain(view);
        tick(false, 0.0D, 0.0D, 0.0D, true);
        tick(false, 0.0D, 0.0D, 0.0D, true);
    }

    /** VelocityA failures of a 1.8.9 and a 1.12.2 client after four such knockbacks with the web at {@code webX}. */
    private static long[] knockedBesideAWeb(int webX) {
        long[] failures = new long[2];
        for (int i = 0; i < 2; i++) {
            VelocityOmittedStartTest run = new VelocityOmittedStartTest();
            run.ctx.clientVersion(0, i == 0 ? Protocols.V1_8 : 340);
            run.view = (minX, minY, minZ, maxX, maxY, maxZ, acked) -> minY >= 4.0D && !(minX < webX + 1.0D
                    && maxX > webX && minY < 5.0D && maxY > 4.0D && minZ < 14.0D && maxZ > 13.0D);
            for (int k = 0; k < 4; k++) {
                run.knockedOutOfACobweb();
            }
            failures[i] = run.checks.failures(CheckType.VELOCITY_A);
        }
        return failures;
    }

    @Test
    void aCobwebAroundAnotherTickOfTheWindowMayHaveHeldTheRise() {
        assertArrayEquals(new long[] {0L, 0L}, knockedBesideAWeb(8));
    }

    @Test
    void theSameRiseFarFromTheCobwebIsStillJudged() {
        assertArrayEquals(new long[] {4L, 4L}, knockedBesideAWeb(20));
    }
}
