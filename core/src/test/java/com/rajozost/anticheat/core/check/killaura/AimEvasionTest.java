package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Cheap ways for an aim assist to keep AimF and AimP from judging, found in review. Harnesses as in
 * {@link AimAssistTest} and {@link AimReactionTest}.
 */
class AimEvasionTest {

    /** An entity id nobody has: the server ignores the attack (PlayerConnection: entity == null). */
    private static final int BOGUS = 0x3FFF_FFF0;

    // ---------------------------------------------------------------- AimF

    /** AimAssistTest's setup: target 2 blocks east, hitbox half-width 11.3 degrees. */
    private static final class FSim {
        static final int TARGET = 7;
        final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
        final List<Violation> raised = new ArrayList<>();
        final KillAuraChecks checks = new KillAuraChecks(CheckConfig::defaults, raised::add);
        long t = 10;
        float yaw = -90.0F;

        FSim() {
            ctx.addAttackListener(checks);
            ctx.addTickListener(checks);
            ctx.addFlagListener(checks);
            ctx.serverJoinGame(0, 1);
            ctx.serverSpawnPlayer(2, TARGET, 80, 64 * 32, 16);
            ctx.serverTransaction(2, 0, (short) -1, false);
            ctx.clientTransaction(3, 0, (short) -1, true);
            tick();
            tick();
        }

        void tick() {
            ctx.clientFlying(t++, true, 0.5, 64, 0.5, true, yaw, 0.0F, true);
        }

        void attack(int id) {
            ctx.clientSwing(t++);
            ctx.clientAttack(t++, id);
        }

        /**
         * AimAssistTest.acquire: 20 degrees off, slowly in (slow entry at 11 off), settle 2 off the centre, then on by
         * {@code past}. {@code bogus}: one swing + attack on an id nobody has, in the tick after the entry.
         */
        void acquire(float past, boolean bogus) {
            attack(TARGET);
            tick();
            yaw = -70.0F;
            tick();
            for (int i = 0; i < 6; i++) {
                yaw -= 3.0F;
                if (bogus && i == 4) {
                    attack(BOGUS);
                }
                tick();
            }
            for (float left = past; left > 0.0F; left -= 5.0F) {
                yaw -= Math.min(5.0F, left);
                tick();
            }
            for (int i = 0; i < 9; i++) {
                tick();
            }
        }
    }

    @Test
    void aimF_control_assistThatNeverCrossesFails() {
        FSim s = new FSim();
        for (int i = 0; i < OvershootCheck.WINDOW; i++) {
            s.acquire(0.0F, false);
        }
        assertTrue(s.checks.failures(CheckType.AIM_F) >= 1, s.raised.toString());
    }

    @Test
    void aimF_attackOnUnknownIdDoesNotDropApproaches() {
        FSim s = new FSim();
        for (int i = 0; i < OvershootCheck.WINDOW; i++) {
            s.acquire(0.0F, true);
        }
        assertTrue(s.checks.judged(CheckType.AIM_F) >= OvershootCheck.WINDOW, "" + s.checks.judged(CheckType.AIM_F));
        assertTrue(s.checks.failures(CheckType.AIM_F) >= 1, s.raised.toString());
    }

    @Test
    void aimF_crossingOnPurposeOnOneApproachInTwentyIsNotCaught() {
        // 2 degrees off + 8.8 = 6.8 degrees past the centre (0.6 half-width; the hitbox edge is 11.3): the crosshair
        // never leaves the player, 5 % of approaches "cross through", which is 7-8 of 150 > LIMIT 4.
        FSim s = new FSim();
        for (int i = 0; i < 4 * OvershootCheck.WINDOW; i++) {
            s.acquire(i % 20 == 0 ? 8.8F : 0.0F, false);
        }
        assertTrue(s.checks.judged(CheckType.AIM_F) >= 4 * OvershootCheck.WINDOW);
        assertEquals(0, s.checks.failures(CheckType.AIM_F), s.raised.toString());
    }

    // ---------------------------------------------------------------- AimP

    /** AimReactionTest's setup: target strafes around the player 3 blocks away. */
    private static final class JSim {
        static final int A = 7;
        final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
        final List<Violation> raised = new ArrayList<>();
        final KillAuraChecks checks = new KillAuraChecks(CheckConfig::defaults, raised::add);
        long t = 10;
        float yaw;
        final double[] seen = new double[16];
        int ticks;

        JSim() {
            ctx.addAttackListener(checks);
            ctx.addTickListener(checks);
            ctx.addFlagListener(checks);
            ctx.serverJoinGame(0, 1);
            ctx.serverSpawnPlayer(2, A, (int) (0.5D * 32), 64 * 32, (int) (3.5D * 32));
            ctx.serverTransaction(4, 0, (short) -1, false);
            ctx.clientTransaction(5, 0, (short) -1, true);
            ctx.clientFlying(t++, true, 0.5D, 64, 0.5D, true, yaw, 0.0F, true);
        }

        double shown() {
            TrackedPlayer p = ctx.entities().get(A);
            return Math.toDegrees(Math.atan2(p.branchZ(0) - 0.5D, p.branchX(0) - 0.5D)) - 90.0D;
        }

        /**
         * AimReactionTest.fight (assist: 80 % of the angle to the last shown position each tick, delay 0). Extra:
         * {@code bogusEvery} > 0: a swing + attack on an unknown id as the tick's first attack every that many ticks;
         * {@code flickEvery} > 0: every that many ticks the sent yaw is 170 degrees off for one tick (aim unchanged).
         */
        void fight(Random random, int length, int bogusEvery, int flickEvery) {
            fight(random, length, bogusEvery, flickEvery, 170.0F);
        }

        void fight(Random random, int length, int bogusEvery, int flickEvery, float flick) {
            double angle = Math.PI / 2.0D;
            for (int i = 0; i < length; i++) {
                angle += random.nextGaussian() * 0.04D;
                int fx = (int) Math.floor((0.5D + 3.0D * Math.cos(angle)) * 32.0D);
                int fz = (int) Math.floor((0.5D + 3.0D * Math.sin(angle)) * 32.0D);
                ctx.serverEntityTeleport(t++, A, fx, 64 * 32, fz, true);
                short id = (short) -(2 + ticks % 30000);
                ctx.serverTransaction(t++, 0, id, false);
                ctx.clientTransaction(t++, 0, id, true);
                seen[ticks % seen.length] = shown();
                double goal = seen[ticks % seen.length];
                ticks++;
                yaw = (float) (yaw + 0.8D * Math.IEEEremainder(goal - yaw, 360.0D)
                        + (random.nextDouble() * 2.0D - 1.0D) * 0.3D);
                if (bogusEvery > 0 && i % bogusEvery == 0) {
                    ctx.clientSwing(t++);
                    ctx.clientAttack(t++, BOGUS);
                }
                if (i % 4 == 3) {
                    ctx.clientSwing(t++);
                    ctx.clientAttack(t++, A);
                }
                float sent = flickEvery > 0 && i % flickEvery == flickEvery / 2 ? yaw + flick : yaw;
                ctx.clientFlying(t++, true, 0.5D, 64, 0.5D, true, sent, (i & 1) * 0.15F, true);
            }
        }
    }

    @Test
    void aimP_control_assistReactingAtOnceFails() {
        JSim s = new JSim();
        s.fight(new Random(1), 4000, 0, 0);
        assertTrue(s.checks.violations(CheckType.AIM_P) >= 1, s.raised.toString());
    }

    @Test
    void aimP_attackOnUnknownIdDoesNotBreakRuns() {
        JSim s = new JSim();
        s.fight(new Random(1), 4000, 6, 0);
        assertTrue(s.checks.violations(CheckType.AIM_P) >= 1, s.raised.toString());
    }

    @Test
    void aimP_silentFlicksDoNotHideTheAssist() {
        // One tick of 45-170 degrees off and straight back every 5-20 seconds would swamp the turn variance; the rows
        // around it are left out.
        StringBuilder out = new StringBuilder();
        for (float flick : new float[]{45.0F, 90.0F, 170.0F}) {
            for (int every : new int[]{100, 200, 400}) {
                JSim s = new JSim();
                s.fight(new Random(1), 4000, 0, every, flick);
                out.append(String.format("flick %.0f every %d ticks: AimP judged %d, failed %d%n", flick, every,
                        s.checks.judged(CheckType.AIM_P), s.checks.failures(CheckType.AIM_P)));
                assertTrue(s.checks.violations(CheckType.AIM_P) >= 1, out.toString());
            }
        }
    }
}
