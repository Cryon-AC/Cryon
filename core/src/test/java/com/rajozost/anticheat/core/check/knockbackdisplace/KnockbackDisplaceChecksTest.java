package com.rajozost.anticheat.core.check.knockbackdisplace;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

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
            this(Protocols.V1_8);
        }

        Client(int protocol) {
            ctx.addAttackListener(checks);
            ctx.addTickListener(checks);
            ctx.serverJoinGame(0, 7);
            if (protocol != Protocols.V1_8) {
                ctx.clientVersion(0L, protocol);
            }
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
            // From 1.9 a client sends its rotation only when it turned.
            boolean look = !Protocols.newerThan18(ctx.protocol()) || !ctx.self().hasLook() || yaw != ctx.self().yaw()
                    || pitch != ctx.self().pitch();
            ctx.clientFlying(t, true, 0.0D, 64.0D, 0.0D, look, yaw, pitch, true);
        }

        /** A 1.9-1.21.1 client standing still: {@code ticks} idle ticks without a flying packet. */
        void skip(int ticks) {
            t += ticks * 50 * MS;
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
        return flicks(Protocols.V1_8, mouseFlick, smoothed, rounds);
    }

    private static Client flicks(int protocol, boolean mouseFlick, boolean smoothed, int rounds) {
        Client c = new Client(protocol);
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

    /**
     * 1.9-1.12.2 turn as 1.8.9 (once per frame in float): an added angle fails C on 1.9 (aims with the head yaw, like
     * 1.8.9) and 1.12.2 (aims with the yaw after the attack), a hand's hitflick does not.
     */
    @ParameterizedTest(name = "protocol {0}")
    @ValueSource(ints = {107, 316, 340})
    void addedAngleFailsKnockbackDisplaceCOnAOneNineClient(int protocol) {
        Client cheat = flicks(protocol, false, false, 30);
        assertEquals(0.15D, cheat.checks.mouseStep(), 1e-5);
        assertEquals(30, cheat.checks.failures(CheckType.KNOCKBACK_DISPLACE_C), cheat.failures.toString());
        Client hand = flicks(protocol, true, false, 30);
        assertEquals(0, hand.checks.failures(CheckType.KNOCKBACK_DISPLACE_C), hand.failures.toString());
        Client smoothed = flicks(protocol, false, true, 30);
        assertEquals(0, smoothed.checks.failures(CheckType.KNOCKBACK_DISPLACE_C), smoothed.failures.toString());
    }

    /**
     * A release's mouse ({@code Protocols.mouseTurn}): {@code perEvent} counts per cursor event, more when a turn needs
     * more than the 8 events a millisecond of an 8000 Hz mouse, or one turn in each of {@code FRAMES} frames per tick.
     */
    private static final class ReleaseMouse {
        static final int FRAMES = 7;

        final int kind;
        final double factor;
        final int perEvent;
        float yaw;
        float pitch;

        ReleaseMouse(int protocol, double sensitivity, int perEvent, float yaw, float pitch) {
            double d = sensitivity * (double) 0.6F + (double) 0.2F;
            this.kind = Protocols.mouseTurn(protocol);
            this.factor = d * d * d * 8.0D;
            this.perEvent = perEvent;
            this.yaw = yaw;
            this.pitch = pitch;
        }

        void move(int dx, int dy) {
            move(dx, dy, 50);
        }

        void move(int dx, int dy, int millis) {
            if (kind == Protocols.MOUSE_FRAME_FLOAT || kind == Protocols.MOUSE_FRAME_FLOAT_F1) {
                for (int i = 0; i < FRAMES; i++) {
                    turn(dx * (i + 1) / FRAMES - dx * i / FRAMES, dy * (i + 1) / FRAMES - dy * i / FRAMES);
                }
                return;
            }
            int left = Math.max(Math.abs(dx), Math.abs(dy));
            int each = Math.max(perEvent, (left + 8 * millis - 1) / (8 * millis));
            while (left > 0) {
                int x = Math.min(each, Math.abs(dx)) * Integer.signum(dx);
                int y = Math.min(each, Math.abs(dy)) * Integer.signum(dy);
                turn(x, y);
                dx -= x;
                dy -= y;
                left = Math.max(Math.abs(dx), Math.abs(dy));
            }
        }

        private void turn(int dx, int dy) {
            if (kind == Protocols.MOUSE_FRAME_FLOAT_F1) {
                float f1 = (float) factor;
                yaw = (float) ((double) yaw + (double) ((float) dx * f1) * 0.15D);
                pitch = (float) ((double) pitch + (double) ((float) dy * f1) * 0.15D);
            } else if (kind == Protocols.MOUSE_EVENT_DOUBLE) {
                yaw = (float) ((double) yaw + (double) dx * factor * 0.15D);
                pitch = (float) ((double) pitch + (double) dy * factor * 0.15D);
            } else {
                yaw = yaw + (float) ((double) dx * factor) * 0.15F;
                pitch = pitch + (float) ((double) dy * factor) * 0.15F;
            }
        }

        double step() {
            return factor * 0.15D;
        }
    }

    /**
     * 30 flicks of 60-150 deg held 1-3 ticks before the hit, by hand or (cheat) added to the yaw for the hit, from a yaw
     * and pitch kept near where they began (on the target, or whole turns away). Some of the hand's come out of a stalled frame: its
     * events are polled after the tick it held up and sent by the next one, right behind.
     */
    private static Client flicksOnEveryMouse(int protocol, boolean hand, ReleaseMouse m, Random rnd) {
        Client c = new Client(protocol);
        float base = m.yaw;
        float level = m.pitch;
        for (int i = 0; i < 80; i++) {
            m.move(rnd.nextInt(30) * (m.yaw > base ? -1 : 1), rnd.nextInt(9) * (m.pitch > level ? -1 : 1));
            c.tick(m.yaw, m.pitch);
        }
        for (int i = 0; i < 30; i++) {
            for (int k = 0; k < 14; k++) {
                m.move(rnd.nextInt(9) * (m.yaw > base ? -1 : 1), rnd.nextInt(5) * (m.pitch > level ? -1 : 1));
                c.tick(m.yaw, m.pitch);
            }
            double flick = (60.0D + 90.0D * rnd.nextDouble()) * (rnd.nextBoolean() ? 1.0D : -1.0D);
            int counts = (int) Math.rint(flick / m.step());
            int held = 1 + rnd.nextInt(3);
            int stall = hand && rnd.nextInt(3) == 0 ? 50 + rnd.nextInt(400) : 0;
            if (stall > 0) {
                c.t += stall * MS;
                c.tick(m.yaw, m.pitch);
                c.t -= 49 * MS;
            }
            if (hand) {
                m.move(counts, 0, 50 + stall);
            }
            for (int k = 0; k < held; k++) {
                c.tick(hand ? m.yaw : m.yaw + (float) flick, m.pitch);
            }
            if (hand) {
                m.move(-counts + rnd.nextInt(5) - 2, 0);
            }
            c.attack();
            c.tick(m.yaw, m.pitch);
        }
        return c;
    }

    /**
     * Up to 1.12.2 and from 1.20.5 a client rounds every frame's turn, 1.13-1.20.4 every cursor event's: a hand's
     * hitflick never fails C, whatever the mouse reports per event, the sensitivity, the yaw's size and the pitch. At a
     * low sensitivity a flick is thousands of counts, and slow calm turns that all round the same way leave the learnt
     * step off by enough to fail it (1.8.9 too, 2026-12-22). Most angles added to the yaw do fail.
     */
    @ParameterizedTest(name = "protocol {0}")
    @ValueSource(ints = {47, 340, 393, 498, 754, 755, 763, 765, 766, 767})
    void addedAngleFailsKnockbackDisplaceCOnEveryMouse(int protocol) {
        Random rnd = new Random(protocol);
        long added = 0;
        long failed = 0;
        for (double sensitivity : new double[]{0.05D, 0.17D, 0.35D, 0.5D, 0.7331D, 1.0D}) {
            for (int perEvent : new int[]{1, 3, 40}) {
                for (float yaw : new float[]{0.0F, -360.0F, 1080.0F, 3600.0F, 36000.0F}) {
                    for (float pitch : new float[]{1.0F, 15.0F, -1.0F, 33.0F}) {
                        String name = String.format("sensitivity %.4f, %d per event, yaw %.0f, pitch %.0f: ", sensitivity,
                                perEvent, yaw, pitch);
                        Client hand = flicksOnEveryMouse(protocol, true,
                                new ReleaseMouse(protocol, sensitivity, perEvent, yaw, pitch), rnd);
                        assertEquals(0, hand.checks.failures(CheckType.KNOCKBACK_DISPLACE_C), name + hand.failures);
                        if (sensitivity > 0.3D && Math.abs(yaw) < 500.0F) {
                            added += 30;
                            failed += flicksOnEveryMouse(protocol, false,
                                    new ReleaseMouse(protocol, sensitivity, perEvent, yaw, pitch), rnd)
                                    .checks.failures(CheckType.KNOCKBACK_DISPLACE_C);
                        }
                    }
                }
            }
        }
        System.out.printf("KnockbackDisplaceC, protocol %d: %d of %d added angles failed%n", protocol, failed, added);
        assertTrue(failed >= added * 0.8D, failed + " of " + added);
    }

    /**
     * From 1.11 the client aims with the yaw it sends after the attack: a hand that looks away and snaps back to hit sends
     * a displacing client's yaws, so A and B do not judge it (1.8.9 and 1.9-1.10 aim with the flicked yaw: they do).
     */
    @Test
    void aAndBJudgeOnlyClientsThatAimWithTheHeadYaw() {
        for (int protocol : new int[]{Protocols.V1_8, 107, 316, 340, 754}) {
            Client c = new Client(protocol);
            for (int i = 0; i < 30; i++) {
                c.tick(0.0F);
                c.tick(60.0F);
                c.attack();
                c.tick(0.0F);
            }
            boolean head = Protocols.picksWithHeadYaw(protocol);
            assertEquals(head ? 30 : 0, c.checks.failures(), protocol + ": " + c.failures);
        }
    }

    /**
     * A 1.9 client (aims with the head yaw) that looks away for 6 ticks, 4 of them idle without a flying packet, and
     * snaps back to hit: a hold of 6 ticks in 3 packets, longer than B's longest, is not judged by B.
     */
    @Test
    void holdOverSkippedTicksCountsItsTicks() {
        Client c = new Client(107);
        for (int i = 0; i < 30; i++) {
            c.tick(0.0F);
            c.tick(90.0F);
            c.skip(2);
            c.tick(90.0F + 0.15F);
            c.skip(2);
            c.tick(90.0F + 0.3F);
            c.attack();
            c.tick(0.0F);
        }
        assertEquals(0, c.checks.failures(CheckType.KNOCKBACK_DISPLACE_B), c.failures.toString());
        Client held = new Client(107);
        for (int i = 0; i < 30; i++) {
            held.tick(0.0F);
            held.tick(90.0F);
            held.tick(90.0F + 0.15F);
            held.attack();
            held.tick(0.0F);
        }
        assertEquals(30, held.checks.failures(CheckType.KNOCKBACK_DISPLACE_B), held.failures.toString());
    }
}
