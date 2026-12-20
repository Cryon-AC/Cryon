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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Ways around AimL and its false positives found in review. Harness as in {@link OneFrameTest}. */
class OneFrameEvasionTest {

    private static final int TARGET = 7;

    private static final class Sim {
        final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
        final List<Violation> raised = new ArrayList<>();
        final KillAuraChecks checks;
        final Random random;
        long t = 10;
        long tick;
        float yaw = 37.25F;
        float pitch = 4.0F;

        Sim(long seed) {
            this(seed, CheckConfig.defaults());
        }

        Sim(long seed, CheckConfig config) {
            checks = new KillAuraChecks(() -> config, raised::add);
            random = new Random(seed);
            ctx.addAttackListener(checks);
            ctx.addTickListener(checks);
            ctx.serverJoinGame(0, 1);
            ctx.serverSpawnPlayer(2, TARGET, 80, 64 * 32, 16);
            ctx.serverTransaction(2, 0, (short) -1, false);
            ctx.clientTransaction(3, 0, (short) -1, true);
            send(false);
            send(false);
        }

        void send(boolean attack) {
            if (attack) {
                ctx.clientSwing(t++);
                ctx.clientAttack(t++, TARGET);
            }
            ctx.clientFlying(t++, true, 0.5, 64, 0.5, true, yaw, pitch, true);
            tick++;
        }

        int[] turn(int maxYaw, int maxPitch) {
            int dx = random.nextInt(2 * maxYaw + 1) - maxYaw;
            int dy = random.nextInt(2 * maxPitch + 1) - maxPitch;
            if (pitch > 50.0F) {
                dy = Math.abs(dy);
            } else if (pitch < -50.0F) {
                dy = -Math.abs(dy);
            }
            return new int[]{dx, dy};
        }

        /** The hand: the tick's counts spread over {@code frames} frames (each frame rounds the floats). */
        void handFrames(float f1, int frames, int[] c) {
            int[] dx = new int[frames];
            int[] dy = new int[frames];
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
        }

        /** OneFrameTest.mouseTick: about fps / 20 frames per tick. */
        void mouseTick(float sensitivity, int fps, boolean attack) {
            handFrames(MouseFloat.f1(sensitivity), Math.max(1, fps / 20 + random.nextInt(3) - 1), turn(40, 25));
            send(attack);
        }

        /** Frames of this tick at a steady {@code fps} (a phase accumulator: 22 FPS = one tick in ten has two). */
        int steadyFrames(double fps) {
            return (int) (Math.floor((tick + 1) * fps / 20.0D) - Math.floor(tick * fps / 20.0D));
        }

        /** The aura: the tick's whole counts in one frame. */
        void auraTick(float sensitivity, boolean attack) {
            float f1 = MouseFloat.f1(sensitivity);
            int[] c = turn(40, 25);
            yaw = MouseFloat.yawFrame(yaw, c[0], f1);
            pitch = MouseFloat.pitchFrame(pitch, c[1], f1);
            send(attack);
        }

        /** Calm play at {@code fps}; {@code nudge}: every 4th tick the cheat adds 0.0055 degrees of pitch. */
        void calm(float sensitivity, int fps, int ticks, boolean nudge) {
            for (int i = 0; i < ticks; i++) {
                handFrames(MouseFloat.f1(sensitivity), Math.max(1, fps / 20 + random.nextInt(3) - 1), turn(40, 25));
                if (nudge && i % 4 == 0) {
                    pitch += pitch > 0.0F ? -0.0055F : 0.0055F;
                }
                send(false);
            }
        }

        void auraFight(float sensitivity, int ticks) {
            for (int i = 0; i < ticks; i++) {
                auraTick(sensitivity, i % 4 == 0);
            }
        }
    }

    // ------------------------------------------------ calm pitch nudges that fit no sensitivity

    @Test
    void control_oncePerTickAuraIsConfirmed() {
        for (int k : new int[]{30, 71, 120}) {
            float sensitivity = k / 142.0F;
            Sim s = new Sim(97L + k);
            s.calm(sensitivity, 144, 600, false);
            for (int round = 0; round < 3; round++) {
                s.auraFight(sensitivity, 200);
                s.calm(sensitivity, 144, 100, false);
            }
            assertTrue(s.checks.violations(CheckType.AIM_L) >= 1, "slider " + k);
        }
    }

    @Test
    void calmPitchNudgesDoNotHideTheAura() {
        // Every 4th calm tick the cheat adds 0.0055 degrees of pitch (no whole count of any sensitivity): the change is
        // skipped, and while the search runs again the last sensitivity found is still judged by.
        for (int k : new int[]{30, 71, 120}) {
            float sensitivity = k / 142.0F;
            Sim s = new Sim(97L + k);
            s.calm(sensitivity, 144, 600, true);
            for (int round = 0; round < 10; round++) {
                s.auraFight(sensitivity, 200);
                s.calm(sensitivity, 144, 100, true);
            }
            assertTrue(s.checks.violations(CheckType.AIM_L) >= 1, s.checks.floatProfile());
        }
    }

    // ------------------------------------------------ limit: an assist on top of a moving hand

    @Test
    void assistAddingItsCountsOncePerTickOnTopOfTheHandIsNotCaught() {
        // The hand turns at 144 FPS (a few counts a tick, spread over frames); the assist adds 5-30 counts of yaw and
        // up to 10 of pitch toward the target once per tick (setAngles in onUpdate), every fight tick.
        for (int k : new int[]{30, 71, 120}) {
            float sensitivity = k / 142.0F;
            float f1 = MouseFloat.f1(sensitivity);
            Sim s = new Sim(500L + k);
            s.calm(sensitivity, 144, 600, false);
            for (int round = 0; round < 10; round++) {
                for (int i = 0; i < 200; i++) {
                    s.handFrames(f1, 6 + s.random.nextInt(3) - 1, s.turn(4, 3));
                    int ax = (5 + s.random.nextInt(26)) * (s.random.nextBoolean() ? 1 : -1);
                    int ay = s.random.nextInt(21) - 10;
                    s.yaw = MouseFloat.yawFrame(s.yaw, ax, f1);
                    s.pitch = MouseFloat.pitchFrame(s.pitch, s.pitch > 50.0F ? Math.abs(ay)
                            : s.pitch < -50.0F ? -Math.abs(ay) : ay, f1);
                    s.send(i % 4 == 0);
                }
                s.calm(sensitivity, 144, 100, false);
            }
            assertTrue(s.checks.judged(CheckType.AIM_L) > 500, "" + s.checks.judged(CheckType.AIM_L));
            assertEquals(0, s.checks.failures(CheckType.AIM_L), s.checks.floatProfile());
        }
    }

    // ------------------------------------------------ false positive: fights at 22-30 FPS, calm at 60 FPS

    @Test
    void handFightingAtLowFpsAboveTwentyOneIsNeverConfirmed() {
        // Ten minutes of fighting at a steady frame rate (22 FPS: one tick in ten has two frames), calm at 60 FPS. At
        // 21 FPS or less a hand turns in one frame nearly every tick, as the aura does (a known limit of AimL).
        StringBuilder out = new StringBuilder();
        for (double fps : new double[]{22.0D, 23.0D, 25.0D, 30.0D}) {
            for (int k : new int[]{20, 30, 62, 71, 120}) {
                float sensitivity = k / 142.0F;
                float f1 = MouseFloat.f1(sensitivity);
                Sim s = new Sim(1000L * (long) fps + k);
                for (int minute = 1; minute <= 10; minute++) {
                    s.calm(sensitivity, 60, 300, false);
                    for (int i = 0; i < 1200; i++) {
                        s.handFrames(f1, Math.max(1, s.steadyFrames(fps)), s.turn(40, 25));
                        s.send(i % 4 == 0);
                    }
                }
                out.append(String.format("%.0f FPS slider %d: longest run %d%n", fps, k,
                        s.checks.longestOneFrameRun()));
                assertEquals(0, s.checks.violations(CheckType.AIM_L), out.toString());
            }
        }
    }

    @Test
    void auraOverThreeFightsOfTwentySecondsIsConfirmed() {
        for (int k : new int[]{0, 30, 71, 120, 142}) {
            float sensitivity = k / 142.0F;
            Sim s = new Sim(97L + k);
            s.calm(sensitivity, 144, 600, false);
            for (int round = 0; round < 3; round++) {
                s.auraFight(sensitivity, 400);
                s.calm(sensitivity, 144, 100, false);
            }
            assertTrue(s.checks.violations(CheckType.AIM_L) >= 1, "slider " + k);
        }
    }

    /**
     * Review 2026-12-20: one turn off the one-frame float used to start the run over, so an aura that spread one tick
     * in 120 over three frames, landing off one frame (about one telling turn in 280), stayed under the margin of 300
     * forever. The run now only loses {@value OneFrameCheck#OFF_FRAME_COST} per off-frame turn: such an aura needs one
     * in about 110 (one tick in 40-60 here).
     */
    @Test
    void auraWithARareMouseLikeTickIsConfirmed() {
        for (int k : new int[]{30, 71, 120}) {
            float sensitivity = k / 142.0F;
            float f1 = MouseFloat.f1(sensitivity);
            Sim s = new Sim(3721L + k);
            s.calm(sensitivity, 144, 600, false);
            for (int round = 0; round < 3; round++) {
                for (int i = 0; i < 600; i++) {
                    if (s.tick % 120 != 0) {
                        s.auraTick(sensitivity, i % 4 == 0);
                        continue;
                    }
                    // Three frames, split until the tick lands off what one frame of its counts makes.
                    int[] c = s.turn(40, 25);
                    float yaw = s.yaw;
                    float pitch = s.pitch;
                    float oneYaw = MouseFloat.yawFrame(yaw, c[0], f1);
                    float onePitch = MouseFloat.pitchFrame(pitch, c[1], f1);
                    for (int tries = 0; tries < 50; tries++) {
                        s.yaw = yaw;
                        s.pitch = pitch;
                        s.handFrames(f1, 3, c);
                        if (s.yaw != oneYaw || s.pitch != onePitch) {
                            break;
                        }
                    }
                    s.send(i % 4 == 0);
                }
                s.calm(sensitivity, 144, 100, false);
            }
            assertTrue(s.checks.violations(CheckType.AIM_L) >= 1, "slider " + k + ": "
                    + s.checks.failures(CheckType.AIM_L) + " failures, longest run " + s.checks.longestOneFrameRun());
        }
    }

    /**
     * Limit: a yaw of 36,000 (100 turns added once in calm: same direction, every check sees a turn of 0) makes the yaw
     * float too coarse for AimL, and pitch turns under two counts are never judged.
     */
    @Test
    void hugeYawWithPitchUnderTwoCountsIsNotCaught() {
        for (int k : new int[]{30, 71, 120}) {
            float sensitivity = k / 142.0F;
            float f1 = MouseFloat.f1(sensitivity);
            Sim s = new Sim(300L + k);
            s.calm(sensitivity, 144, 300, false);
            s.yaw += 36000.0F;
            s.calm(sensitivity, 144, 300, false);
            for (int round = 0; round < 10; round++) {
                for (int i = 0; i < 200; i++) {
                    // Whole counts once per tick: yaw any size, pitch at most one count a tick.
                    s.yaw = MouseFloat.yawFrame(s.yaw, s.random.nextInt(81) - 40, f1);
                    s.pitch = MouseFloat.pitchFrame(s.pitch, s.random.nextInt(3) - 1, f1);
                    s.send(i % 4 == 0);
                }
                s.calm(sensitivity, 144, 100, false);
            }
            assertEquals(0, s.checks.failures(CheckType.AIM_L), s.checks.floatProfile());
        }
    }
}
