package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Evidence;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.sim.HumanHand;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** AimP's third sign: the pitch answers an opponent's jump within 150 ms of seeing it. */
class PitchReflexTest {

    private static final int A = 7;
    private static final double EYE = 65.62D;
    /** The height of a jump above the ground after each of its ticks (MovementInput, gravity 0.08, drag 0.98). */
    private static final double[] JUMP = {0.42D, 0.7532D, 1.0013D, 1.1661D, 1.2492D, 1.2522D, 1.1768D, 1.0244D, 0.7967D,
            0.4951D, 0.1212D, 0.0D};

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<Violation> raised = new ArrayList<>();
    private final KillAuraChecks checks = new KillAuraChecks(CheckConfig::defaults, raised::add);
    private long t = 10;
    private int ticks;

    PitchReflexTest() {
        ctx.addListeners(checks);
        ctx.serverJoinGame(0, 1);
        ctx.serverSpawnPlayer(2, A, 16, 64 * 32, 112);
        ctx.serverTransaction(4, 0, (short) -1, false);
        ctx.clientTransaction(5, 0, (short) -1, true);
        ctx.clientFlying(t++, true, 0.5D, 64, 0.5D, true, 0.0F, 0.0F, true);
    }

    /** What the pitch follows: the opponent's middle {@code delay} ticks ago (-1: as it will be after this tick). */
    private static final class Aim {
        final double share;
        final int delay;
        /** Degrees the pitch trembles by. */
        final double tremble;

        Aim(double share, int delay, double tremble) {
            this.share = share;
            this.delay = delay;
            this.tremble = tremble;
        }
    }

    /** The heights of an opponent who jumps at random, 1 to 40 ticks after the last landing. */
    private static double[] jumps(Random random, int length) {
        double[] height = new double[length + 1];
        for (int i = 1 + random.nextInt(40); i + JUMP.length < length; i += JUMP.length + 1 + random.nextInt(40)) {
            System.arraycopy(JUMP, 0, height, i, JUMP.length);
        }
        return height;
    }

    /**
     * The opponent strafes a little 3 blocks away and has these heights; the player hits every 4 ticks and stands. The
     * yaw stays on the middle of the strafe, the pitch turns by {@code aim}.
     */
    private PitchReflexTest fight(long seed, double[] height, Aim aim) {
        Random random = new Random(seed);
        double[] middle = new double[height.length];
        double pitch = 0.0D;
        for (int i = 0; i + 1 < height.length; i++) {
            TrackedPlayer shown = ctx.entities().get(A);
            middle[i] = pitchTo(shown.branchY(0));
            double goal = aim.delay < 0 ? pitchTo(64.0D + height[i + 1]) : middle[Math.max(0, i - aim.delay)];
            pitch += aim.share * (goal - pitch) + random.nextGaussian() * aim.tremble;
            short before = (short) -(2 + ticks++ % 30000);
            short after = (short) -(2 + ticks++ % 30000);
            ctx.serverTransaction(t++, 0, before, false);
            ctx.serverEntityTeleport(t++, A, 16 + (int) (8.0D * Math.sin(i * 0.2D)),
                    (int) Math.floor((64.0D + height[i]) * 32.0D), 112, true);
            ctx.serverTransaction(t++, 0, after, false);
            ctx.clientTransaction(t++, 0, before, true);
            ctx.clientTransaction(t++, 0, after, true);
            if (i % 4 == 3) {
                ctx.clientSwing(t++);
                ctx.clientAttack(t++, A);
            }
            ctx.clientFlying(t++, true, 0.5D, 64, 0.5D, true, 0.0F, (float) pitch, true);
        }
        return this;
    }

    private static double pitchTo(double feet) {
        return Math.toDegrees(Math.atan2(EYE - feet - 0.9D, 3.0D));
    }

    private static PitchReflexTest fight(long seed, double share, int delay) {
        return new PitchReflexTest().fight(seed, jumps(new Random(seed), 6000), new Aim(share, delay, 0.3D));
    }

    private boolean confirmed() {
        return raised.stream().anyMatch(v -> v.check == CheckType.AIM_P && v.confirmed);
    }

    @Test
    void auraThatFollowsJumpsIsConfirmed() {
        for (double share : new double[]{0.3D, 0.6D, 1.0D}) {
            for (long seed = 0; seed < 5; seed++) {
                PitchReflexTest x = fight(seed, share, 0);
                assertTrue(x.confirmed(), share + " seed " + seed + ": score " + x.checks.reflexEvidence());
                assertTrue(x.raised.get(0).detail.contains("up or down"), x.raised.get(0).detail);
            }
        }
    }

    @Test
    void handThatFollowsJumpsAfterItsReactionTimePasses() {
        for (int delay : new int[]{3, 4, 5}) {
            for (long seed = 0; seed < 10; seed++) {
                PitchReflexTest x = fight(seed, 0.4D, delay);
                assertTrue(x.checks.pitchReflexWindows() >= 10, "windows " + x.checks.pitchReflexWindows());
                assertEquals(0, x.checks.failures(CheckType.AIM_P), "delay " + delay + " seed " + seed + ": "
                        + x.checks.reflexEvidence());
            }
        }
    }

    /** An opponent who jumps in a rhythm: the hand turns before the move is drawn as much as after it. */
    @Test
    void playerWhoKnowsTheJumpsByHeartPasses() {
        for (long seed = 0; seed < 10; seed++) {
            Aim byHeart = new Aim(0.4D, -1, 1.5D);
            PitchReflexTest x = new PitchReflexTest().fight(seed, jumps(new Random(seed), 6000), byHeart);
            assertTrue(x.checks.pitchReflexWindows() >= 10, "windows " + x.checks.pitchReflexWindows());
            assertEquals(0, x.checks.failures(CheckType.AIM_P), "seed " + seed + ": " + x.checks.reflexEvidence());
        }
    }

    @Test
    void opponentWhoNeverJumpsIsNotJudged() {
        PitchReflexTest x = new PitchReflexTest().fight(1, new double[3000], new Aim(1.0D, 0, 0.3D));
        assertEquals(0, x.checks.pitchReflexWindows());
        assertEquals(0, x.checks.failures(CheckType.AIM_P));
    }

    /** Fitted hands in fights with jumps: alone they pass, a both-axis assist on top is seen. */
    @Test
    void fittedHandsPassAndAssistsOnThemAreSeenUpAndDown() {
        for (int hand = 0; hand < HumanHand.CORPUS.length; hand++) {
            for (double share : new double[]{0.0D, 0.5D}) {
                PitchReflexTest x = new PitchReflexTest();
                PlayerContext player = new PlayerContext(UUID.randomUUID(), "sim");
                player.addListeners(x.checks);
                KillAuraSimulation.Profile p = AimReflexTest.hand(hand, share, hand, 5);
                System.arraycopy(jumps(new Random(hand), p.track.ticks()), 0, p.track.targetY, 0, p.track.ticks());
                for (int i = 0; i < p.track.ticks(); i++) {
                    p.track.targetY[i] += 64.0D;
                }
                new KillAuraSimulation(p, hand).run(player);
                double evidence = x.checks.reflexEvidence();
                assertTrue(x.checks.pitchReflexWindows() >= 5, "windows " + x.checks.pitchReflexWindows());
                assertTrue(share == 0.0D ? evidence < Evidence.FIRST / 2.0D : evidence > Evidence.FIRST,
                        HumanHand.CORPUS[hand].trace + " assist " + share + ": " + evidence);
            }
        }
    }
}
