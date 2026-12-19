package com.rajozost.anticheat.core.check.knockbackdisplace;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * KnockbackDisplaceA with a player standing 2 blocks in front (+z, yaw 0) of an attacker that hits every third tick.
 * A displacing client sends a yaw turned by the configured angle in the packet before the hit and the real yaw after.
 */
class KnockbackDisplaceChecksTest {

    private static final long MS = 1_000_000L;
    private static final int TARGET = 42;
    /** Off by default (until it works live); enabled here to test the checks themselves. */
    private static final CheckConfig ENABLED = enabled();

    private static CheckConfig enabled() {
        CheckConfig c = CheckConfig.defaults();
        for (CheckType t : new CheckType[]{CheckType.KNOCKBACK_DISPLACE_A, CheckType.KNOCKBACK_DISPLACE_B,
                CheckType.KNOCKBACK_DISPLACE_C}) {
            c = c.with(t, c.get(t).withEnabled(true));
        }
        return c;
    }

    @Test
    void aAndBOffByDefaultCOn() {
        // A and B judge hitflick statistics (legit hitflicks flagged live); C only turns no mouse made (2026-12-19).
        assertTrue(!CheckConfig.defaults().get(CheckType.KNOCKBACK_DISPLACE_A).enabled
                && !CheckConfig.defaults().get(CheckType.KNOCKBACK_DISPLACE_B).enabled
                && CheckConfig.defaults().get(CheckType.KNOCKBACK_DISPLACE_C).enabled);
    }

    private static final class Client {
        final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "sim");
        final List<String> failures = new ArrayList<>();
        final KnockbackDisplaceChecks checks = new KnockbackDisplaceChecks(() -> ENABLED,
                v -> failures.add(v.toString()));
        long t;

        Client() {
            ctx.addAttackListener(checks);
            ctx.addTickListener(checks);
            ctx.serverJoinGame(0, 7);
            ctx.serverTransaction(0, 0, (short) -1, false);
            ctx.serverSpawnPlayer(0, TARGET, 0, 64 * 32, 2 * 32);
            ctx.serverTransaction(0, 0, (short) -2, false);
            ctx.clientTransaction(MS, 0, (short) -1, true);
            ctx.clientTransaction(MS, 0, (short) -2, true);
            tick(0.0F); // the tick that may hold the join's new player
        }

        void tick(float yaw) {
            tick(yaw, 0.0F);
        }

        void tick(float yaw, float pitch) {
            t += 50 * MS;
            ctx.clientFlying(t, true, 0.0D, 64.0D, 0.0D, true, yaw, pitch, true);
        }

        void attack() {
            ctx.clientSwing(t);
            ctx.clientAttack(t, TARGET);
        }
    }

    @Test
    void displacedHitsAreConfirmed() {
        for (float angle : new float[]{45.0F, 90.0F, 180.0F, -60.0F}) {
            Client c = new Client();
            Random rnd = new Random(1);
            for (int i = 0; i < 60; i++) {
                float aim = (float) (rnd.nextGaussian() * 3.0D);
                c.tick(aim);
                c.tick(aim + angle);
                c.attack();
                c.tick(aim);
            }
            assertTrue(c.checks.violations() > 0, angle + ": " + c.failures);
            assertEquals(60, c.checks.failures(), angle + " deg");
        }
    }

    @Test
    void heldFlickFailsKnockbackDisplaceB() {
        // Vape HitFlick: the turned yaw (pitch 0) is sent 2-3 ticks before the hit and the real one in the hit's tick.
        for (int hold : new int[]{2, 3, 5}) {
            Client c = new Client();
            Random rnd = new Random(hold);
            for (int i = 0; i < 40; i++) {
                float aim = (float) (rnd.nextGaussian() * 3.0D);
                c.tick(aim);
                for (int k = 0; k < hold; k++) {
                    c.tick(aim + 88.0F + (float) (rnd.nextGaussian() * 4.0D));
                }
                c.attack();
                c.tick(aim);
            }
            assertEquals(0, c.checks.failures(), hold + " ticks: KnockbackDisplaceA");
            assertTrue(c.checks.violations(CheckType.KNOCKBACK_DISPLACE_B) > 0, hold + " ticks: " + c.failures);
            assertEquals(40, c.checks.failures(CheckType.KNOCKBACK_DISPLACE_B), hold + " ticks");
        }
    }

    @Test
    void lookingAwayForLongPasses() {
        // A legit hitflick: looking elsewhere for 6 ticks (longer than the longest hold), then turning back onto the target and hitting at once (mouse delay fix).
        Client c = new Client();
        for (int i = 0; i < 30; i++) {
            c.tick(0.0F);
            for (int k = 0; k < 6; k++) {
                c.tick(90.0F);
            }
            c.attack();
            c.tick(0.0F);
        }
        assertEquals(0, c.checks.failures(CheckType.KNOCKBACK_DISPLACE_B), c.failures.toString());
    }

    @Test
    void displaceWithCooldownIsConfirmed() {
        Client c = new Client();
        for (int i = 0; i < 100; i++) {
            c.tick(0.0F);
            // Every fourth hit (a cooldown of about 600 ms) is displaced to the right.
            c.tick(i % 4 == 0 ? 70.0F : 0.0F);
            c.attack();
            c.tick(0.0F);
        }
        assertTrue(c.checks.violations() > 0, c.failures.toString());
    }

    @Test
    void vanillaHitsPass() {
        Client c = new Client();
        Random rnd = new Random(2);
        float yaw = 0.0F;
        for (int i = 0; i < 300; i++) {
            yaw = (float) (rnd.nextGaussian() * 8.0D);
            c.tick(yaw);
            if (i % 3 == 0) {
                c.attack();
            }
        }
        assertEquals(0, c.checks.failures(), c.failures.toString());
        assertTrue(c.checks.judged() > 90);
    }

    @Test
    void fastTurnOntoTheTargetPasses() {
        // Mouse delay fix: the hit aims with the yaw after the tick while the server still has the one before.
        Client c = new Client();
        for (int i = 0; i < 50; i++) {
            c.tick(-120.0F);
            c.tick(-60.0F);
            c.attack();
            c.tick(0.0F);
        }
        assertEquals(0, c.checks.failures(), c.failures.toString());
    }

    @Test
    void smallFlickPasses() {
        Client c = new Client();
        for (int i = 0; i < 50; i++) {
            c.tick(0.0F);
            c.tick(35.0F);
            c.attack();
            c.tick(0.0F);
        }
        assertEquals(0, c.checks.failures(), c.failures.toString());
    }

    @Test
    void wrapsAngles() {
        assertEquals(-170.0D, KnockbackDisplaceChecks.wrap(190.0D), 1e-9);
        assertEquals(10.0D, KnockbackDisplaceChecks.wrap(-350.0D), 1e-9);
        assertEquals(-180.0D, KnockbackDisplaceChecks.wrap(180.0D), 1e-9);
    }

    /** A 1.8.9 mouse at 50 % sensitivity: every count turns 0.15 deg, added to the float angle as the client does. */
    private static final class Mouse {
        static final float F1 = 1.0F;
        float yaw;
        float pitch = 5.0F;

        void move(int dx, int dy) {
            yaw = (float) ((double) yaw + (double) ((float) dx * F1) * 0.15D);
            pitch = (float) ((double) pitch - (double) ((float) dy * F1) * 0.15D);
        }
    }

    /** Calm mouse movement (no attacks) so the mouse step is known, then {@code rounds} hits after a flick. */
    private static Client flicks(boolean mouseFlick, boolean smoothed, int rounds) {
        Client c = new Client();
        Mouse m = new Mouse();
        Random rnd = new Random(7);
        for (int i = 0; i < 80; i++) {
            m.move(rnd.nextInt(9) - 4, rnd.nextInt(9) - 4);
            c.tick(m.yaw, m.pitch);
        }
        for (int i = 0; i < rounds; i++) {
            for (int k = 0; k < 12; k++) {
                m.move(rnd.nextInt(5) - 2, rnd.nextInt(5) - 2);
                // A smoothed camera turns by fractions of a step.
                c.tick(smoothed ? m.yaw + 0.05F * (float) rnd.nextGaussian() : m.yaw, m.pitch);
            }
            if (mouseFlick) {
                // Looking away by hand and snapping back onto the target, clicking in the same tick.
                m.move(587, 0);
                c.tick(m.yaw, m.pitch);
                c.tick(m.yaw, m.pitch);
                m.move(-587 + rnd.nextInt(5) - 2, 0);
            } else {
                // Vape HitFlick: the real yaw plus 88 deg, held 2 ticks, then the real yaw again.
                c.tick(m.yaw + 88.0F, m.pitch);
                c.tick(m.yaw + 88.0F, m.pitch);
            }
            c.attack();
            c.tick(m.yaw, m.pitch);
        }
        return c;
    }

    @Test
    void addedAngleFailsKnockbackDisplaceC() {
        Client c = flicks(false, false, 30);
        assertTrue(c.checks.mouseStep() > 0.0D, "mouse step known");
        assertEquals(0.15D, c.checks.mouseStep(), 1e-5);
        assertEquals(30, c.checks.failures(CheckType.KNOCKBACK_DISPLACE_C), c.failures.toString());
        assertTrue(c.checks.violations(CheckType.KNOCKBACK_DISPLACE_C) > 0);
    }

    @Test
    void hitflickByMousePassesKnockbackDisplaceC() {
        Client c = flicks(true, false, 30);
        assertTrue(c.checks.mouseStep() > 0.0D, "mouse step known");
        // The same yaws as a held flick (KnockbackDisplaceB), but every turn is whole mouse steps.
        assertTrue(c.checks.failures(CheckType.KNOCKBACK_DISPLACE_B) > 0, "B sees the same pattern");
        assertEquals(0, c.checks.failures(CheckType.KNOCKBACK_DISPLACE_C), c.failures.toString());
    }

    @Test
    void smoothedCameraDisarmsKnockbackDisplaceC() {
        Client c = flicks(false, true, 30);
        assertEquals(0, c.checks.failures(CheckType.KNOCKBACK_DISPLACE_C), c.failures.toString());
    }
}
