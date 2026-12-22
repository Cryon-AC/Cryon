package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.atomic.LongAdder;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * MouseFloat (exact sensitivity) and AimK. The mouse is simulated as the 1.8.9 client turns: frame by frame, each frame
 * a whole number of counts, the float angle rounded after every frame. The aura turns by whole steps once per tick with
 * one of the GCD fixes.
 */
class GcdFixTest {

    private static final int TARGET = 7;

    /** One simulated player. */
    private static final class Sim {

        private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
        private final List<Violation> raised = new ArrayList<>();
        private final KillAuraChecks checks = new KillAuraChecks(CheckConfig::defaults, raised::add);
        private final Random random;
        private long t = 10;
        private float yaw = 37.25F;
        private float pitch = 4.0F;

        private Sim(long seed) {
            random = new Random(seed);
            ctx.addAttackListener(checks);
            ctx.addTickListener(checks);
            ctx.addFlagListener(checks);
            ctx.addItemUseListener(checks);
            ctx.addPlaceListener(checks);
            ctx.serverJoinGame(0, 1);
            ctx.serverSpawnPlayer(2, TARGET, 80, 64 * 32, 16);
            ctx.serverTransaction(2, 0, (short) -1, false);
            ctx.clientTransaction(3, 0, (short) -1, true);
            send(false);
            send(false);
        }

        private void send(boolean attack) {
            if (attack) {
                ctx.clientSwing(t++);
                ctx.clientAttack(t++, TARGET);
            }
            ctx.clientFlying(t++, true, 0.5, 64, 0.5, true, yaw, pitch, true);
        }

        /** Counts of one tick's turn: up to {@code max}, pitch kept within +-50 degrees. */
        private int[] turn(int maxYaw, int maxPitch) {
            int dx = random.nextInt(2 * maxYaw + 1) - maxYaw;
            int dy = random.nextInt(2 * maxPitch + 1) - maxPitch;
            if (pitch > 50.0F) {
                dy = Math.abs(dy);
            } else if (pitch < -50.0F) {
                dy = -Math.abs(dy);
            }
            return new int[]{dx, dy};
        }

        /** One tick of a mouse at {@code fps}: the counts land in random frames, each frame rounds the float angles. */
        private void mouseTick(float sensitivity, int fps, int maxYaw, int maxPitch, boolean attack) {
            float f1 = MouseFloat.f1(sensitivity);
            int frames = Math.max(1, fps / 20 + random.nextInt(3) - 1);
            int[] dx = new int[frames];
            int[] dy = new int[frames];
            int[] c = turn(maxYaw, maxPitch);
            for (int i = 0; i < Math.abs(c[0]); i++) {
                dx[random.nextInt(frames)] += Integer.signum(c[0]);
            }
            for (int i = 0; i < Math.abs(c[1]); i++) {
                dy[random.nextInt(frames)] += Integer.signum(c[1]);
            }
            for (int i = 0; i < frames; i++) {
                if (dx[i] != 0 || dy[i] != 0) {
                    yaw = MouseFloat.yawFrame(yaw, dx[i], f1);
                    pitch = MouseFloat.pitchFrame(pitch, dy[i], f1);
                }
            }
            send(attack);
        }

        /** One tick of an aura whose GCD fix applies the turn once from the last sent angles. */
        private void auraTick(float sensitivity, int formula, int maxYaw, int maxPitch, boolean attack) {
            int candidate = MouseFloat.candidateOf(sensitivity);
            int[] c = turn(maxYaw, maxPitch);
            yaw = MouseFloat.formula(candidate, formula, yaw, c[0], false);
            pitch = MouseFloat.formula(candidate, formula, pitch, c[1], true);
            send(attack);
        }

        private void calm(float sensitivity, int fps, int ticks) {
            for (int i = 0; i < ticks; i++) {
                mouseTick(sensitivity, fps, 40, 25, false);
            }
        }

        private void mouseFight(float sensitivity, int fps, int ticks) {
            for (int i = 0; i < ticks; i++) {
                mouseTick(sensitivity, fps, 40, 25, i % 4 == 0);
            }
        }

        private void auraFight(float sensitivity, int formula, int ticks) {
            for (int i = 0; i < ticks; i++) {
                auraTick(sensitivity, formula, 40, 25, i % 4 == 0);
            }
        }
    }

    @Test
    void findsTheExactSliderSensitivity() {
        for (int k : new int[]{0, 13, 30, 71, 100, 142}) {
            Sim test = new Sim(k);
            test.calm((float) k / 142.0F, 144, 300);
            String profile = test.checks.floatProfile();
            assertTrue(profile.startsWith("sensitivity slider " + k + "/142"), k + ": " + profile);
        }
    }

    @Test
    void findsAnEditedSensitivity() {
        Sim sim = new Sim(5L);
        sim.calm(0.37F, 240, 300);
        assertTrue(sim.checks.floatProfile().startsWith("sensitivity 0.37 in options.txt"), sim.checks.floatProfile());
    }

    @Test
    void mouseAtAnyFrameRateNeverFailsAimK() {
        long judged = 0;
        for (int fps : new int[]{20, 45, 60, 144, 300, 1000}) {
            for (int k : new int[]{17, 71, 120}) {
                Sim test = new Sim(31L * fps + k);
                float sensitivity = (float) k / 142.0F;
                for (int round = 0; round < 8; round++) {
                    test.calm(sensitivity, fps, 300);
                    test.mouseFight(sensitivity, fps, 600);
                }
                assertEquals(0, test.checks.failures(CheckType.AIM_K), fps + " fps, slider " + k + ": "
                        + test.raised);
                judged += test.checks.judged(CheckType.AIM_K);
            }
        }
        assertTrue(judged > 100, "windows judged: " + judged);
    }

    /**
     * Slider steps where a turn spread over the frames often rounds to a fix's float.
     */
    @Test
    void handIsNotFlaggedWhereItOftenLandsOnAFixByChance() {
        for (int slider : new int[]{75, 133, 134, 142}) {
            for (long seed = 900; seed < 904; seed++) {
                KillAuraSimulation.Profile p = new KillAuraSimulation.Profile();
                p.sensitivity = slider / 142.0F;
                p.fps = seed % 2 == 0 ? 60 : 90;
                PlayerContext player = new PlayerContext(UUID.randomUUID(), "sim");
                KillAuraChecks checks = new KillAuraChecks(CheckConfig::defaults, v -> { });
                player.addListeners(checks);
                new KillAuraSimulation(p, seed).run(player);
                assertTrue(checks.judged(CheckType.AIM_K) > 0, "slider " + slider + " not judged");
                assertEquals(0, checks.violations(CheckType.AIM_K), "slider " + slider + " seed " + seed);
            }
        }
    }

    /**
     * At 150 % (0.75 in options.txt) turns of a few counts, frame by frame, round to a fix's float every time, and a
     * steady hand on a strafing player turns by the same few counts tick after tick: up to 32 of 32 before
     * {@link GcdFixCheck#framesMakeIt}.
     */
    @Test
    void fewCountsThatRoundLikeAFixAreNoEvidence() {
        LongAdder judged = new LongAdder();
        List<String> failed = IntStream.of(0, 9, 10, 11, 12).parallel().mapToObj(hand -> {
            KillAuraSimulation.Profile p = AimReflexTest.hand(hand, 0.0D, 1, 10);
            p.sensitivity = 0.75F;
            PlayerContext player = new PlayerContext(UUID.randomUUID(), "sim");
            KillAuraChecks checks = new KillAuraChecks(CheckConfig::defaults, v -> { });
            player.addListeners(checks);
            new KillAuraSimulation(p, 1L).run(player);
            judged.add(checks.judged(CheckType.AIM_K));
            return checks.failures(CheckType.AIM_K) == 0 ? "" : "hand " + hand + ": " + checks.failures(CheckType.AIM_K);
        }).filter(s -> !s.isEmpty()).collect(Collectors.toList());
        assertTrue(failed.isEmpty(), "AimK on a legit hand: " + failed);
        assertTrue(judged.sum() > 0, "no window judged");
    }

    /** A turn tells only where most ways to spread its counts over frames miss the fix's float. */
    @Test
    void turnTheFramesMakeIsNoEvidence() {
        int candidate = MouseFloat.candidateOf(0.75F);
        int alike = 0;
        int telling = 0;
        Random random = new Random(3L);
        for (int i = 0; i < 200_000; i++) {
            float from = 180.0F * random.nextFloat();
            int k = 1 + random.nextInt(12);
            float fixed = MouseFloat.formula(candidate, 4, from, k, false);
            float ones = from;
            for (int n = 0; n < k; n++) {
                ones = MouseFloat.frame(candidate, ones, 1, false);
            }
            if (fixed == MouseFloat.frame(candidate, from, k, false)) {
                continue;
            }
            if (GcdFixCheck.framesMakeIt(candidate, from, k, false, fixed)) {
                alike++;
            } else {
                telling++;
                assertTrue(k > 2 || ones != fixed, k + " counts from " + from + " make the fix's float");
            }
        }
        assertTrue(alike > 0 && telling > 0, alike + " alike, " + telling + " telling");
    }

    @Test
    void everyGcdFixFailsAimK() {
        for (int formula = 0; formula < MouseFloat.FORMULAS; formula++) {
            for (int k : new int[]{30, 71, 120}) {
                float sensitivity = (float) k / 142.0F;
                int candidate = MouseFloat.candidateOf(sensitivity);
                if (!MouseFloat.distinct(candidate, formula) || !telling(candidate, formula)) {
                    // Turns exactly like an earlier formula, or like one frame of the mouse (f1 = 1 at 100 %, so
                    // f1 * 0.15D in double is the client's own frame): nothing to tell it by.
                    continue;
                }
                Sim test = new Sim(97L * formula + k);
                test.calm(sensitivity, 144, 600);
                for (int round = 0; round < 6 && test.checks.violations(CheckType.AIM_K) == 0; round++) {
                    test.auraFight(sensitivity, formula, 800);
                    test.calm(sensitivity, 144, 100);
                }
                assertTrue(test.checks.violations(CheckType.AIM_K) >= 1, MouseFloat.FORMULA_NAMES[formula]
                        + ", slider " + k + ": " + test.checks.failures(CheckType.AIM_K) + " failures, profile "
                        + test.checks.floatProfile());
            }
        }
    }

    /** True if the formula's float differs from one frame of the mouse for some turn. */
    private static boolean telling(int candidate, int formula) {
        for (float from = -40.0F; from < 40.0F; from += 3.7F) {
            for (int k = 1; k <= 40; k++) {
                if (MouseFloat.formula(candidate, formula, from, k, true) != MouseFloat.frame(candidate, from, k, true)) {
                    return true;
                }
            }
        }
        return false;
    }

    @Test
    void clientThatTurnsOncePerTickItselfIsNotJudged() {
        Sim sim = new Sim(6L);
        float sensitivity = 71 / 142.0F;
        sim.calm(sensitivity, 144, 600);
        for (int round = 0; round < 4; round++) {
            for (int i = 0; i < 400; i++) {
                sim.auraTick(sensitivity, MouseFloat.STEP_DOUBLE, 40, 25, false);
            }
            sim.auraFight(sensitivity, MouseFloat.STEP_DOUBLE, 800);
        }
        assertEquals(0, sim.checks.failures(CheckType.AIM_K), sim.raised.toString());
    }

    @Test
    void sensitivityChangeIsFoundAgain() {
        Sim sim = new Sim(7L);
        sim.calm(30 / 142.0F, 144, 300);
        assertTrue(sim.checks.floatProfile().startsWith("sensitivity slider 30/142"), sim.checks.floatProfile());
        sim.calm(90 / 142.0F, 144, 300);
        assertTrue(sim.checks.floatProfile().startsWith("sensitivity slider 90/142"), sim.checks.floatProfile());
    }

    @Test
    void frameArithmeticIsTheClients() {
        // 1.8.9: (float) ((double) yaw + (double) ((float) counts * f1) * 0.15D), f1 = f^3 * 8, f = s * 0.6 + 0.2.
        float f1 = MouseFloat.f1(0.5F);
        assertEquals(1.0F, f1);
        assertEquals((float) (100.0D + 3.0D * 0.15D), MouseFloat.yawFrame(100.0F, 3, f1));
        assertEquals(90.0F, MouseFloat.pitchFrame(89.9F, -10, f1));
    }
}
