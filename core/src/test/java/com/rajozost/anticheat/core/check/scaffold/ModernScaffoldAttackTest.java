package com.rajozost.anticheat.core.check.scaffold;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.PoseClicks;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.velocity.MotionView;
import com.rajozost.anticheat.core.version.SwimPose;
import com.rajozost.anticheat.geometry.LookVector;
import com.rajozost.anticheat.geometry.Vec3;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Scaffolds of 1.12.2 and 1.13+ clients (ViaVersion) that hide behind what such a client's packets do not tell: a
 * skipped tick, the look before a turn, the swimming pose.
 */
class ModernScaffoldAttackTest {

    /** How the client sends the flying packets of its ticks (each turns, so vanilla would send every one). */
    enum Packets { ALL, LEAVES_OUT, FILLED, PAIRS }

    private static final long MS = 1_000_000L;
    private static final long DELAY = 20 * MS;
    private static final double EYE = (double) 1.62F;
    private static final double SWIM_EYE = (double) 0.4F;
    private static final int START_SPRINTING = 3;
    private static final int STOP_SPRINTING = 4;
    private static final int V1_12_2 = 340;
    private static final int V1_13_2 = 404;

    private final List<Violation> raised = new ArrayList<>();
    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "p");
    private final ScaffoldChecks checks = new ScaffoldChecks(CheckConfig::defaults, raised::add);
    private long time = 1_000_000_000L;
    private long nanos;
    private int ticks;
    private short transaction = -1;
    private double px = 0.5D;
    /** The camera's own slow turn, so that no tick is idle. */
    private float drift;

    private void join(int protocol) {
        ctx.serverJoinGame(0L, 1);
        ctx.addPlaceListener(checks);
        ctx.addTickListener(checks);
        ctx.clientVersion(0L, protocol);
        nanos = time + DELAY;
        ctx.clientFlying(nanos, true, px, 64.0D, 0.5D, true, 0, 0, true);
        idle(Packets.ALL, 40);
    }

    private void tick(Packets how, float yaw, float pitch, Runnable actions) {
        ticks++;
        time += 50 * MS;
        long arrival = time + DELAY;
        if (how == Packets.PAIRS && ticks % 2 == 0) {
            arrival += 50 * MS;
        }
        nanos = Math.max(nanos + 1, arrival);
        ctx.serverTransaction(nanos - 2 * DELAY, 0, transaction, false);
        ctx.clientTransaction(nanos, 0, transaction, true);
        transaction = transaction == Short.MIN_VALUE ? -1 : (short) (transaction - 1);
        actions.run();
        if ((how == Packets.LEAVES_OUT || how == Packets.FILLED) && ticks % 18 == 0) {
            if (how == Packets.FILLED) {
                ctx.clientFlying(nanos, false, 0, 0, 0, false, 0, 0, true);
            }
            return;
        }
        ctx.clientFlying(nanos, true, px, 64.0D, 0.5D, true, yaw, pitch, true);
    }

    private void idle(Packets how, int count) {
        for (int i = 0; i < count; i++) {
            tick(how, drift += 0.13F, 10.0F, () -> { });
        }
    }

    /** Clicks the floor (y 64) where the ray from {@code eye} above the feet along the look meets it. */
    private void clickFloor(float yaw, float pitch, double eye) {
        Vec3 d = LookVector.vanilla(yaw, pitch, new Vec3());
        double t = -eye / d.y;
        double hx = px + d.x * t;
        double hz = 0.5D + d.z * t;
        click((int) Math.floor(hx), (int) Math.floor(hz), hx, hz);
    }

    private void click(int x, int z, double hx, double hz) {
        ctx.clientBlockPlace(nanos, 1);
        ctx.placeTarget(nanos, x, 63, z, (int) ((float) (hx - x) * 16.0F), 16, (int) ((float) (hz - z) * 16.0F));
        ctx.clientSwing(nanos);
    }

    /** The look of the tick before is on the block, the click's own tick already looks ahead again. */
    @ParameterizedTest
    @EnumSource(Packets.class)
    void clicksWithTheLookBeforeTheTurnFailB(Packets how) {
        join(V1_12_2);
        for (int i = 0; i < 60; i++) {
            idle(how, 2);
            float yaw = 180.0F + drift;
            tick(how, yaw, 75.0F, () -> { });
            tick(how, drift += 0.13F, 10.0F, () -> clickFloor(yaw, 75.0F, EYE));
        }
        assertTrue(checks.failures(CheckType.SCAFFOLD_B) >= 40, how + ": " + checks.failures(CheckType.SCAFFOLD_B));
    }

    @ParameterizedTest
    @EnumSource(Packets.class)
    void snapsForTheClickOnlyFailD(Packets how) {
        join(V1_12_2);
        for (int i = 0; i < 60; i++) {
            idle(how, 5);
            float yaw = 180.0F + drift;
            tick(how, yaw, 75.0F, () -> clickFloor(yaw, 75.0F, EYE));
        }
        assertTrue(checks.failures(CheckType.SCAFFOLD_D) >= 40, how + ": " + checks.failures(CheckType.SCAFFOLD_D));
    }

    @ParameterizedTest
    @EnumSource(Packets.class)
    void theSameTurnForEveryClickFailsG(Packets how) {
        join(V1_12_2);
        for (int i = 0; i < 60; i++) {
            idle(how, 3);
            float yaw = drift + 40.0F;
            tick(how, yaw, 50.0F, () -> clickFloor(yaw, 50.0F, EYE));
        }
        assertTrue(checks.failures(CheckType.SCAFFOLD_G) >= 40, how + ": " + checks.failures(CheckType.SCAFFOLD_G));
    }

    /** The aim is the centre of every new block. */
    private void bridge(Packets how, int blocks, double eye) {
        for (int i = 0; i < blocks; i++) {
            int bx = (int) Math.floor(px) - 1;
            double hx = bx + 8.5D / 16.0D;
            double hz = 8.5D / 16.0D;
            double dx = hx - px;
            double dz = hz - 0.5D;
            float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
            float pitch = (float) Math.toDegrees(Math.atan2(eye, Math.sqrt(dx * dx + dz * dz)));
            tick(how, yaw, pitch, () -> click(bx, 0, hx, hz));
            for (int k = 0; k < 3; k++) {
                px -= 0.23D + 0.02D * (i % 3);
                tick(how, yaw + 0.01F * k, pitch, () -> { });
            }
        }
    }

    @ParameterizedTest
    @EnumSource(Packets.class)
    void theSameCellOfEveryBlockFailsE(Packets how) {
        for (int protocol : new int[]{V1_12_2, V1_13_2}) {
            for (boolean sprinting : new boolean[]{false, true}) {
                ModernScaffoldAttackTest test = new ModernScaffoldAttackTest();
                test.join(protocol);
                if (sprinting) {
                    test.ctx.clientEntityAction(test.nanos, START_SPRINTING);
                }
                test.bridge(how, 60, EYE);
                long failures = test.checks.failures(CheckType.SCAFFOLD_E);
                assertTrue(failures >= 30, protocol + " " + sprinting + " " + how + ": " + failures);
                if (how == Packets.ALL || how == Packets.PAIRS) {
                    // The others leave out the packet of a click's own turn now and then, which ScaffoldB sees.
                    assertEquals(0, test.checks.failures(CheckType.SCAFFOLD_B));
                }
            }
        }
    }

    private static MotionView world(boolean upright) {
        return new MotionView() {
            @Override
            public boolean clear(double minX, double minY, double minZ, double maxX, double maxY, double maxZ,
                                 long ackedSequence) {
                return false;
            }

            @Override
            public boolean upright(double x, double y, double z, long ackedSequence) {
                return upright;
            }
        };
    }

    /** A sprinting 1.13+ client's clicks that only an eye at 0.4 explains: true in water, a cheat on dry ground. */
    @Test
    void swimmersClicksAreJudgedByTheWorld() {
        for (boolean dry : new boolean[]{false, true}) {
            ModernScaffoldAttackTest test = new ModernScaffoldAttackTest();
            test.join(V1_13_2);
            test.ctx.clientEntityAction(test.nanos, START_SPRINTING);
            for (int i = 0; i < 20; i++) {
                float yaw = 90.0F + 3.7F * i;
                test.tick(Packets.ALL, yaw, 21.0F, () -> test.clickFloor(yaw, 21.0F, SWIM_EYE));
                assertTrue(test.checks.hasQueued());
                assertEquals(0, test.checks.failures(CheckType.SCAFFOLD_B) - (dry ? i : 0));
                test.checks.drain(world(dry));
                assertFalse(test.checks.hasQueued());
                test.idle(Packets.ALL, 4);
            }
            assertEquals(dry ? 20 : 0, test.checks.failures(CheckType.SCAFFOLD_B), test.raised.toString());
            assertEquals(dry, test.checks.violations(CheckType.SCAFFOLD_B) > 0);
        }
    }

    /** The upright eye explains them as well: nothing to ask. */
    @Test
    void standingClicksAskNothing() {
        join(V1_13_2);
        ctx.clientEntityAction(nanos, START_SPRINTING);
        for (int i = 0; i < 20; i++) {
            float yaw = 90.0F + 3.7F * i;
            tick(Packets.ALL, yaw, 60.0F, () -> clickFloor(yaw, 60.0F, EYE));
            assertFalse(checks.hasQueued());
            idle(Packets.ALL, 4);
        }
        assertEquals(0, checks.failures(CheckType.SCAFFOLD_B));
    }

    /** Without a main thread answering, the clicks over the sixteen that wait pass; no flag, no exception. */
    @Test
    void unansweredClicksStayBounded() {
        join(V1_13_2);
        ctx.clientEntityAction(nanos, START_SPRINTING);
        for (int i = 0; i < 50; i++) {
            float yaw = 90.0F + 3.7F * i;
            tick(Packets.ALL, yaw, 21.0F, () -> clickFloor(yaw, 21.0F, SWIM_EYE));
            idle(Packets.ALL, 1);
        }
        assertEquals(0, checks.failures(CheckType.SCAFFOLD_B));
        checks.drain(world(true));
        idle(Packets.ALL, 1);
        assertEquals(PoseClicks.SIZE, checks.failures(CheckType.SCAFFOLD_B));
    }

    /** The lowest pose the blocks around the player leave room for. */
    private static MotionView room(int pose) {
        return new MotionView() {
            @Override
            public boolean clear(double minX, double minY, double minZ, double maxX, double maxY, double maxZ,
                                 long ackedSequence) {
                return false;
            }

            @Override
            public int lowestPose(double x, double y, double z, boolean maySwim, double slack, long ackedSequence) {
                return pose;
            }
        };
    }

    /**
     * Without shift and without a sprint: a 1.14+ client crouches (1.27) or lies (0.4) where it has no room, so its clicks
     * from that eye are judged by the world. A 1.13 one that swam in stays down (0.4), an older one has neither eye.
     */
    @ParameterizedTest
    @EnumSource(Packets.class)
    void clicksUnderALowBlockAreJudgedByTheWorld(Packets how) {
        for (int protocol : new int[]{V1_12_2, V1_13_2, 477, 774}) {
            for (int pose = SwimPose.OWN; pose <= SwimPose.LYING; pose++) {
                for (double eye : new double[]{SWIM_EYE, (double) 1.27F}) {
                    ModernScaffoldAttackTest test = new ModernScaffoldAttackTest();
                    test.join(protocol);
                    float pitch = eye == SWIM_EYE ? 21.0F : 40.0F;
                    test.ctx.clientEntityAction(test.nanos, STOP_SPRINTING);
                    for (int i = 0; i < 20; i++) {
                        float yaw = 90.0F + 3.7F * i;
                        test.tick(Packets.ALL, yaw, pitch, () -> test.clickFloor(yaw, pitch, eye));
                        test.checks.drain(room(pose));
                        test.idle(how, 4);
                    }
                    // A 1.13 client that swam in stays down until it can stand.
                    boolean own = protocol >= 477 ? pose >= (eye == SWIM_EYE ? SwimPose.LYING : SwimPose.CROUCHED)
                            : protocol == V1_13_2 && eye == SWIM_EYE && pose != SwimPose.OWN;
                    assertEquals(own ? 0 : 20, test.checks.failures(CheckType.SCAFFOLD_B),
                            protocol + " " + pose + " " + eye + test.raised);
                }
            }
        }
    }

    /** ScaffoldA: the bottom face of a block 1 up, below it only from the eye at 0.4. ScaffoldC: 4.49 from it, not 4.53. */
    @Test
    void facesAndReachFromTheLyingEye() {
        for (int pose = SwimPose.OWN; pose <= SwimPose.LYING; pose++) {
            ModernScaffoldAttackTest test = new ModernScaffoldAttackTest();
            test.join(774);
            for (int i = 0; i < 20; i++) {
                test.tick(Packets.ALL, test.drift += 0.13F, 10.0F, () -> {
                    test.ctx.clientBlockPlace(test.nanos, 0);
                    test.ctx.placeTarget(test.nanos, 1, 65, 0, 8, 0, 8);
                });
                test.checks.drain(room(pose));
                test.idle(Packets.ALL, 2);
            }
            assertEquals(pose == SwimPose.LYING ? 0 : 20, test.checks.failures(CheckType.SCAFFOLD_A), test.raised.toString());
            test.px = 0.505D;
            test.idle(Packets.ALL, 40);
            for (int i = 0; i < 20; i++) {
                test.tick(Packets.ALL, test.drift += 0.13F, 10.0F, () -> {
                    test.ctx.clientBlockPlace(test.nanos, 4);
                    test.ctx.placeTarget(test.nanos, 5, 64, 0, 0, 6, 8);
                });
                test.checks.drain(room(pose));
                test.idle(Packets.ALL, 2);
            }
            assertEquals(pose == SwimPose.LYING ? 0 : 20, test.checks.failures(CheckType.SCAFFOLD_C), test.raised.toString());
        }
    }
}
