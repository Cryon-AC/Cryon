package com.rajozost.anticheat.core.check;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.velocity.MotionView;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.core.version.SwimPose;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Hits of a sprinting 1.21.4 client that only the swimming pose's eye explains: its crosshair passes 0.6 above the
 * target's head for the standing eye and hits its chest from 0.4. They wait for the main thread's look at the blocks.
 */
class SwimHitsTest {

    private static final int TARGET = 7;
    private static final int START_SPRINTING = 3;
    private static final int STOP_SPRINTING = 4;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<Violation> flags = new ArrayList<>();
    private final CombatChecks checks = new CombatChecks(CheckConfig::defaults, flags::add);
    private short nextTx = -1;
    private long now = 1;
    private float pitch = -20F;

    /** Tells the blocks around the attacker: {@code true} is dry ground with room to stand. */
    private static MotionView world(boolean upright, List<double[]> asked) {
        return new MotionView() {
            @Override
            public boolean clear(double minX, double minY, double minZ, double maxX, double maxY, double maxZ,
                                 long ackedSequence) {
                return false;
            }

            @Override
            public boolean upright(double x, double y, double z, long ackedSequence) {
                asked.add(new double[]{x, y, z, ackedSequence});
                return upright;
            }
        };
    }

    private void start() {
        start(769, START_SPRINTING);
    }

    private void start(int protocol, int action) {
        ctx.clientVersion(0, protocol);
        ctx.clientTickEnd(0);
        ctx.addAttackListener(checks);
        ctx.addTickListener(checks);
        ctx.serverJoinGame(now++, 1);
        ctx.serverSpawnPlayer(now++, TARGET, 80, 64 * 32, 0);
        ctx.clientEntityAction(now++, action);
        for (int i = 0; i < 3; i++) {
            short id = nextTx--;
            ctx.serverTransaction(now++, 0, id, false);
            ctx.clientTransaction(now++, 0, id, true);
            tick();
        }
    }

    private void tick() {
        ctx.clientFlying(now++, true, 0, 64, 0, true, -90F, pitch, true);
    }

    private void attack() {
        ctx.clientAttack(now++, TARGET);
        ctx.clientSwing(now++);
        tick();
    }

    @Test
    void onDryGroundTheHitMissesTheBox() {
        start();
        List<double[]> asked = new ArrayList<>();
        for (int i = 1; i <= 20; i++) {
            attack();
            assertTrue(checks.hasQueued());
            assertEquals(i - 1, checks.failedAttacks(CheckType.HITBOX_A), "judged once the world has answered");
            checks.drain(world(true, asked));
            assertFalse(checks.hasQueued());
            tick();
            assertEquals(i, checks.failedAttacks(CheckType.HITBOX_A));
        }
        assertEquals(20, asked.size());
        assertEquals(64.0D, asked.get(0)[1]);
        assertTrue(flags.stream().anyMatch(v -> v.check == CheckType.HITBOX_A && v.confirmed), flags.toString());
    }

    @Test
    void aSwimmerIsJudgedWithItsEye() {
        start();
        for (int i = 0; i < 20; i++) {
            attack();
            checks.drain(world(false, new ArrayList<>()));
        }
        tick();
        assertEquals(0, checks.failedAttacks(CheckType.HITBOX_A));
        assertEquals(20, checks.evaluatedAttacks());
        assertTrue(flags.isEmpty(), flags.toString());
    }

    /**
     * Neither sprinting nor sneaking: from 1.14 a client under a low block crouches, or lies where that does not fit, and a
     * 1.13 one that swam there stays down, so the world is asked, without its water. An older one only keeps the sneaking
     * eye. Only the lying one reaches this target.
     */
    @Test
    void aClientWithoutRoomIsJudgedWithItsEye() {
        for (int protocol : new int[]{340, 404, 477, 769}) {
            for (int pose = SwimPose.OWN; pose <= SwimPose.LYING; pose++) {
                int lowest = pose;
                SwimHitsTest test = new SwimHitsTest();
                test.start(protocol, STOP_SPRINTING);
                for (int i = 0; i < 20; i++) {
                    test.attack();
                    assertTrue(test.checks.hasQueued(), protocol + " " + pose);
                    test.checks.drain(new MotionView() {
                        @Override
                        public boolean clear(double minX, double minY, double minZ, double maxX, double maxY, double maxZ,
                                             long ackedSequence) {
                            return false;
                        }

                        @Override
                        public int lowestPose(double x, double y, double z, boolean maySwim, double slack, long acked) {
                            assertFalse(maySwim);
                            return lowest;
                        }
                    });
                    test.tick();
                }
                boolean lies = protocol >= Protocols.V1_14 ? pose == SwimPose.LYING : protocol == 404 && pose != SwimPose.OWN;
                assertEquals(lies ? 0 : 20, test.checks.failedAttacks(CheckType.HITBOX_A),
                        protocol + " " + pose);
            }
        }
    }

    /** 1.9-1.13.2: under a low block the sneaking eye stays without the shift key. Aimed over the target's head from 1.62 only. */
    @Test
    void theSneakingEyeStaysUnderALowBlock() {
        for (int protocol : new int[]{107, 340, 404}) {
            for (boolean room : new boolean[]{true, false}) {
                SwimHitsTest test = new SwimHitsTest();
                test.start(protocol, STOP_SPRINTING);
                test.pitch = -5.7F;
                test.tick();
                for (int i = 0; i < 20; i++) {
                    test.attack();
                    assertTrue(test.checks.hasQueued(), protocol + ", room " + room);
                    test.checks.drain(world(room, new ArrayList<>()));
                    test.tick();
                }
                assertEquals(room ? 20 : 0, test.checks.failedAttacks(CheckType.HITBOX_A),
                        protocol + ", room " + room);
            }
        }
    }

    /** Nobody looked at the world: nothing is known, so nothing fails, and the queue stays bounded. */
    @Test
    void unansweredHitsFailNothing() {
        start();
        for (int i = 0; i < 100; i++) {
            attack();
        }
        assertEquals(0, checks.failedAttacks(CheckType.HITBOX_A));
        assertEquals(100 - SwimHits.SIZE, checks.evaluatedAttacks(), "the rest wait");
        checks.drain(world(true, new ArrayList<>()));
        tick();
        assertEquals(SwimHits.SIZE, checks.failedAttacks(CheckType.HITBOX_A));
    }

    /** A modern server's blocks are not looked up: its hits are judged with the swimming eye and never wait. */
    @Test
    void onAModernServerNothingWaits() {
        ctx.serverVersion(0, 774);
        start();
        for (int i = 0; i < 20; i++) {
            attack();
            assertFalse(checks.hasQueued());
        }
        assertEquals(20, checks.evaluatedAttacks());
        assertEquals(0, checks.failedAttacks(CheckType.HITBOX_A));
    }

    /** A hit the standing eye explains does not wait. */
    @Test
    void otherHitsAreJudgedAtOnce() {
        start();
        ctx.clientAttack(now++, TARGET);
        ctx.clientSwing(now++);
        ctx.clientFlying(now++, true, 0, 64, 0, true, -90F, 0F, true);
        assertFalse(checks.hasQueued());
        assertEquals(1, checks.evaluatedAttacks());
        assertEquals(0, checks.failedAttacks(CheckType.HITBOX_A));
    }

    @Test
    void hitsComeBackInOrderAndOnce() {
        SwimHits hits = new SwimHits();
        AttackResult hit = new AttackResult();
        assertNull(hits.take());
        for (int i = 0; i < SwimHits.SIZE; i++) {
            hit.reset();
            hit.serial = i;
            assertTrue(hits.add(hit));
        }
        assertFalse(hits.add(hit), "full");
        assertNull(hits.take(), "not answered");
        hits.answer(world(true, new ArrayList<>()));
        assertFalse(hits.waiting());
        for (int i = 0; i < SwimHits.SIZE; i++) {
            assertEquals(i, hits.take().serial);
        }
        assertNull(hits.take());
        hit.serial = 99;
        assertTrue(hits.add(hit));
        assertTrue(hits.waiting());
    }

    /** The network thread adds and takes while the main thread answers. */
    @Test
    void twoThreadsLoseAndRepeatNothing() throws InterruptedException {
        SwimHits hits = new SwimHits();
        long total = 200_000L;
        Thread main = new Thread(() -> {
            // Dry where the serial is even.
            MotionView view = new MotionView() {
                @Override
                public boolean clear(double minX, double minY, double minZ, double maxX, double maxY, double maxZ,
                                     long ackedSequence) {
                    return false;
                }

                @Override
                public boolean upright(double x, double y, double z, long ackedSequence) {
                    return ackedSequence % 2 == 0;
                }
            };
            while (!Thread.currentThread().isInterrupted()) {
                hits.answer(view);
            }
        });
        main.start();
        try {
            AttackResult hit = new AttackResult();
            long sent = 0;
            long next = 0;
            while (next < total) {
                if (sent < total) {
                    hit.reset();
                    hit.minRayDistance = Double.POSITIVE_INFINITY;
                    hit.setFresh(4.0D, 4.0D, 3.0D, 3.0D, 2.0D, 2.0D);
                    hit.serial = sent;
                    hit.ackedSequenceAtArrival = sent;
                    if (hits.add(hit)) {
                        sent++;
                    }
                }
                for (AttackResult a = hits.take(); a != null; a = hits.take()) {
                    assertEquals(next, a.serial);
                    assertEquals(next % 2 != 0, a.swimEye, "hit " + next);
                    assertEquals(next % 2 == 0 ? 4.0D : 2.0D, a.freshRayDistance);
                    next++;
                }
            }
        } finally {
            main.interrupt();
            main.join();
        }
        assertFalse(hits.waiting());
    }
}
