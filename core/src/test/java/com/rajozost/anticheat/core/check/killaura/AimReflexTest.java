package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.sim.HumanClicks;
import com.rajozost.anticheat.core.sim.HumanHand;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** AimP: the yaw answers what is new in the target's moves within 100 ms of seeing it. */
class AimReflexTest {

    private static final int A = 7;
    /** Ticks a hand needs to answer what it sees. */
    private static final int HAND_DELAY = 4;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<Violation> raised = new ArrayList<>();
    private final KillAuraChecks checks = new KillAuraChecks(CheckConfig::defaults, raised::add);
    private long t = 10;
    private float yaw;
    private int ticks;

    AimReflexTest() {
        ctx.addListeners(checks);
        ctx.serverJoinGame(0, 1);
        ctx.serverSpawnPlayer(2, A, (int) (0.5D * 32), 64 * 32, (int) (3.5D * 32));
        ctx.serverTransaction(4, 0, (short) -1, false);
        ctx.clientTransaction(5, 0, (short) -1, true);
        ctx.clientFlying(t++, true, 0.5D, 64, 0.5D, true, yaw, 0.0F, true);
    }

    /** Direction from the player (0.5, 0.5) to where the client shows target A. */
    private double shown() {
        TrackedPlayer p = ctx.entities().get(A);
        return Math.toDegrees(Math.atan2(p.branchZ(0) - 0.5D, p.branchX(0) - 0.5D)) - 90.0D;
    }

    /**
     * Target A circles the player 3 blocks away and changes its speed at random every 2-9 ticks; the player hits it
     * every 4 ticks. Each tick the hand closes 25 % of the angle to where it saw the target {@value #HAND_DELAY} ticks
     * ago (plus an aim point that wanders by 3 degrees and 1 degree of jitter), and an assist closes {@code assist} of
     * the angle left to where the last frame drew the target.
     * {@code foresight}: the hand aims at the target's next position instead, a player who knows the strafe by heart.
     */
    private AimReflexTest fight(long seed, double assist, boolean foresight, int length) {
        Random random = new Random(seed);
        double[] angles = new double[length + 2];
        double speed = 0.0D;
        int left = 0;
        for (int i = 1; i < angles.length; i++) {
            if (left-- <= 0) {
                left = 2 + random.nextInt(8);
                speed = random.nextGaussian() * 0.05D;
            }
            angles[i] = angles[i - 1] + speed;
        }
        double[] seen = new double[length];
        double wander = 0.0D;
        for (int i = 0; i < length; i++) {
            double angle = Math.PI / 2.0D + angles[i];
            int fx = (int) Math.floor((0.5D + 3.0D * Math.cos(angle)) * 32.0D);
            int fz = (int) Math.floor((0.5D + 3.0D * Math.sin(angle)) * 32.0D);
            // The frames of this tick draw the target where the last tick left it.
            seen[i] = shown();
            wander = 0.95D * wander + 0.31D * random.nextGaussian() * 3.0D;
            double goal = foresight ? Math.toDegrees(angles[i + 1]) : seen[Math.max(0, i - HAND_DELAY)];
            double turn = 0.25D * Math.IEEEremainder(goal + wander - yaw, 360.0D) + random.nextGaussian();
            turn += assist * Math.IEEEremainder(seen[i] - yaw - turn, 360.0D);
            short id = (short) -(2 + ticks++ % 30000);
            ctx.serverTransaction(t++, 0, id, false);
            ctx.serverEntityTeleport(t++, A, fx, 64 * 32, fz, true);
            short after = (short) -(2 + ticks++ % 30000);
            ctx.serverTransaction(t++, 0, after, false);
            ctx.clientTransaction(t++, 0, id, true);
            ctx.clientTransaction(t++, 0, after, true);
            yaw = (float) (yaw + turn);
            if (i % 4 == 3) {
                ctx.clientSwing(t++);
                ctx.clientAttack(t++, A);
            }
            // The hand's pitch wobbles by a count; a frozen one is FrozenPitchCheckTest's.
            ctx.clientFlying(t++, true, 0.5D, 64, 0.5D, true, yaw, (i & 1) * 0.15F, true);
        }
        return this;
    }

    /**
     * {@code minutes} of one fight: the target strafes around the player 3 blocks away and turns back at random every
     * 0.3-1.5 seconds, the player strafes across it.
     */
    static KillAuraSimulation.Track strafes(long seed, int minutes) {
        Random random = new Random(seed);
        KillAuraSimulation.Track track = new KillAuraSimulation.Track(minutes * 1200);
        double angle = 0.0D;
        double[] speed = new double[2];
        double[] want = {0.2D, -0.15D};
        int[] left = new int[2];
        double x = 0.0D;
        for (int i = 0; i < track.ticks(); i++) {
            for (int k = 0; k < 2; k++) {
                if (left[k]-- <= 0) {
                    left[k] = 6 + random.nextInt(25);
                    want[k] = (random.nextBoolean() ? 1.0D : -1.0D) * (0.1D + 0.15D * random.nextDouble());
                }
                speed[k] += 0.45D * (want[k] - speed[k]);
            }
            angle += speed[0] / 3.0D;
            x += speed[1];
            track.x[i] = x;
            track.y[i] = 64.0D;
            track.targetX[i] = x + 3.0D * Math.sin(angle);
            track.targetY[i] = 64.0D;
            track.targetZ[i] = 3.0D * Math.cos(angle);
            track.fight[i] = i >= 60;
        }
        return track;
    }

    /** A fitted hand ({@link HumanHand}) in {@link #strafes}, with an aim assist that closes {@code share} per tick. */
    static KillAuraSimulation.Profile hand(int hand, double share, long seed, int minutes) {
        KillAuraSimulation.Profile p = new KillAuraSimulation.Profile().named("hand " + hand + ", assist " + share);
        p.human(HumanHand.CORPUS[hand], HumanClicks.CORPUS[hand % HumanClicks.CORPUS.length]);
        p.track = strafes(seed, minutes);
        p.durationMs = p.track.durationMs();
        p.assistShare = share;
        p.assistPitch = true;
        return p;
    }

    /** The fitted hands on a strafing target: their reaction time keeps them clear, an assist on top of them is seen. */
    @Test
    void fittedHandsPassAndAssistsOnThemAreConfirmed() {
        List<String> problems = new ArrayList<>();
        for (int hand = 0; hand < HumanHand.CORPUS.length; hand++) {
            for (double share : new double[]{0.0D, 0.7D}) {
                AimReflexTest x = new AimReflexTest();
                PlayerContext player = new PlayerContext(UUID.randomUUID(), "sim");
                player.addListeners(x.checks);
                new KillAuraSimulation(hand(hand, share, hand, share == 0.0D ? 5 : 15), hand).run(player);
                assertTrue(x.checks.judged(CheckType.AIM_P) >= 3, "judged " + x.checks.judged(CheckType.AIM_P));
                if (share == 0.0D ? x.checks.failures(CheckType.AIM_P) > 0 : !x.confirmed()) {
                    problems.add(HumanHand.CORPUS[hand].trace + " assist " + share + ": " + x.checks.reflexEvidence());
                }
            }
        }
        assertTrue(problems.isEmpty(), String.join("\n", problems));
    }

    /** An assist too weak for any one session lifts the mean score over many of them. */
    @Test
    void weakAssistLiftsTheMeanOverSessions() {
        for (int hand : new int[]{0, 4, 8}) {
            double alone = mean(hand, 0.0D);
            double assisted = mean(hand, 0.1D);
            assertTrue(assisted > alone + 0.4D, "hand " + hand + ": " + alone + ", assisted " + assisted);
        }
    }

    private static double mean(int hand, double share) {
        double scores = 0.0D;
        long windows = 0L;
        for (int n = 1; n <= 6; n++) {
            AimReflexTest x = new AimReflexTest();
            PlayerContext player = new PlayerContext(UUID.randomUUID(), "sim");
            player.addListeners(x.checks);
            new KillAuraSimulation(hand(hand, share, n, 5), n).run(player);
            assertTrue(!x.confirmed(), "hand " + hand + " assist " + share + " confirmed in session " + n);
            scores += x.checks.reflexScores();
            windows += x.checks.reflexWindows();
        }
        return scores / windows;
    }

    private boolean confirmed() {
        return raised.stream().anyMatch(v -> v.check == CheckType.AIM_P && v.confirmed);
    }

    @Test
    void weakAssistOnAHumanHandIsConfirmed() {
        for (double assist : new double[]{0.2D, 0.3D, 0.5D}) {
            for (long seed = 0; seed < 5; seed++) {
                AimReflexTest x = new AimReflexTest().fight(seed, assist, false, 6000);
                assertTrue(x.confirmed(), assist + " seed " + seed + ": score " + x.checks.reflexEvidence());
            }
        }
    }

    @Test
    void handWithAReactionTimePasses() {
        for (long seed = 0; seed < 20; seed++) {
            AimReflexTest x = new AimReflexTest().fight(seed, 0.0D, false, 6000);
            assertTrue(x.checks.judged(CheckType.AIM_P) >= 12, "judged " + x.checks.judged(CheckType.AIM_P));
            assertEquals(0, x.checks.failures(CheckType.AIM_P), "seed " + seed + ": " + x.checks.reflexEvidence());
        }
    }

    @Test
    void playerWhoKnowsTheStrafeByHeartPasses() {
        // Turns with the target, but as much before the move is drawn as after it.
        for (long seed = 0; seed < 10; seed++) {
            AimReflexTest x = new AimReflexTest().fight(seed, 0.0D, true, 6000);
            assertTrue(x.checks.judged(CheckType.AIM_P) >= 12);
            assertEquals(0, x.checks.failures(CheckType.AIM_P), "seed " + seed + ": " + x.checks.reflexEvidence());
        }
    }

    @Test
    void targetThatStandsStillIsNotJudged() {
        Random random = new Random(3);
        for (int i = 0; i < 3000; i++) {
            yaw = (float) (random.nextGaussian() * 2.0D);
            if (i % 4 == 3) {
                ctx.clientSwing(t++);
                ctx.clientAttack(t++, A);
            }
            ctx.clientFlying(t++, true, 0.5D, 64, 0.5D, true, yaw, 0.0F, true);
        }
        assertEquals(0, checks.judged(CheckType.AIM_P));
    }

    @Test
    void ticksWithoutAnAttackAreNotJudged() {
        for (int i = 0; i < 3000; i++) {
            yaw += 1.0F;
            ctx.clientFlying(t++, true, 0.5D, 64, 0.5D, true, yaw, 0.0F, true);
        }
        assertEquals(0, checks.judged(CheckType.AIM_P));
    }
}
