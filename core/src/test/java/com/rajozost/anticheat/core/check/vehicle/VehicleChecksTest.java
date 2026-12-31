package com.rajozost.anticheat.core.check.vehicle;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.timer.TimerChecks;
import com.rajozost.anticheat.core.movement.vehicle.VehiclePhysics;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A boat over a stone floor, moved by the client's own formulas, and what cheats make of it. Mojang's own vehicles on
 * every ground run against the same checks in {@code :live-test:clientOracleTest}.
 */
class VehicleChecksTest {

    private static final long TICK = 50_000_000L;
    private static final int BOAT = 7;
    private static final double FLOOR = 64.0D;
    private static final CheckConfig CONFIG = CheckConfig.defaults();

    private final List<Violation> violations = new ArrayList<>();
    private final PlayerContext player = new PlayerContext(UUID.randomUUID(), "test");
    private final VehicleChecks checks = new VehicleChecks(() -> CONFIG, violations::add);
    private final TimerChecks timer = new TimerChecks(() -> CONFIG, violations::add);
    private final Random random = new Random(18);

    private long now = TICK;
    private short action;
    private double x;
    private double y = 200.0D;
    private double z;
    private double mx;
    private double my;
    private double mz;
    private float yaw;
    private boolean unknown;
    /** A wall that touches the boat's side, for whoever looks further than its box. */
    private boolean wall;
    /** Water up to here. */
    private double surface = Double.NEGATIVE_INFINITY;

    /** The floor is a lily pad. */
    private boolean pad;
    private double ceiling = Double.POSITIVE_INFINITY;
    /** The tick whose blocks were asked for last. */
    private long asked;

    private final VehicleWorld world = new VehicleWorld() {
        @Override
        public boolean at(long acked, long nanos) {
            asked = nanos;
            return true;
        }

        @Override
        public int look(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
            return (minY < FLOOR || wall && maxX > x + 0.6875D || maxY > ceiling ? SOLID : 0) | (unknown ? UNKNOWN : 0)
                    | (minY < surface ? WATER : 0) | (pad && minY < FLOOR ? PAD : 0);
        }

        @Override
        public double slip() {
            return pad ? VehiclePhysics.BOAT_AIR : VehiclePhysics.PLAIN_SLIP;
        }
    };

    VehicleChecksTest() {
        player.addListeners(checks);
        player.addTickListener(timer);
        player.clientVersion(0L, 767);
        player.serverJoinGame(0L, 1);
    }

    private void mount() {
        player.serverVehicle(now, BOAT, ConnectionEvents.VEHICLE_BOAT, 1.375F, 0.5625F, 0.0F, 0.0F, 0.0F, 0.04D);
        answer();
    }

    /** A transaction the client answers at once. */
    private void answer() {
        short id = --action;
        player.serverTransaction(now, 0, id, false);
        player.clientTransaction(now, 0, id, false);
    }

    private void look() {
        now += TICK;
        player.clientFlying(now, false, 0.0D, 0.0D, 0.0D, true, yaw, 0.0F, false);
    }

    private void send() {
        player.clientVehicleMove(now + 50_000L, x, y, z, yaw, 0.0F);
    }

    /** The boat's own tick: drag, gravity, a push along its look, and the floor. */
    private void move(boolean forward) {
        yaw += (float) random.nextGaussian() * 3.0F;
        double drag = y == FLOOR && !pad ? VehiclePhysics.PLAIN_SLIP : VehiclePhysics.BOAT_AIR;
        double push = forward ? 0.04F : 0.0D;
        mx = mx * drag - Math.sin(Math.toRadians(yaw)) * push;
        mz = mz * drag + Math.cos(Math.toRadians(yaw)) * push;
        my -= 0.04D;
        x += mx;
        z += mz;
        if (y + my < FLOOR) {
            y = FLOOR;
            my = 0.0D;
        } else {
            y += my;
        }
    }

    private void ride(int ticks) {
        for (int i = 0; i < ticks; i++) {
            answer();
            look();
            move(random.nextInt(5) != 0);
            send();
            checks.drain(world);
        }
    }

    private void none() {
        assertEquals(0L, checks.failures(CheckType.VEHICLE_A) + checks.failures(CheckType.VEHICLE_B)
                + checks.failures(CheckType.VEHICLE_C), () -> violations.toString());
    }

    private void caught(CheckType type) {
        assertTrue(checks.violations(type) > 0, () -> type.id() + " " + violations);
    }

    @Test
    void vanillaBoatPassesInAirAndOnLand() {
        mount();
        ride(1000);
        none();
        assertTrue(checks.judgedAir() > 50, "in free air " + checks.judgedAir());
        assertEquals(996L, checks.judged());
    }

    /** The client's world border is not known for a time after its last tick. */
    @Test
    void aMoveIsJudgedInTheBlocksOfItsTick() {
        mount();
        ride(10);
        assertEquals(now, asked);
    }

    @Test
    void serverMotionAndCorrectionPass() {
        mount();
        for (int i = 0; i < 200; i++) {
            ride(random.nextInt(8) + 1);
            if (random.nextBoolean()) {
                mx = random.nextInt(4000) / 8000.0D;
                my = random.nextInt(4000) / 8000.0D;
                mz = 0.0D;
                player.serverVehicleMotion(now, BOAT, mx, my, mz);
            } else {
                x -= 0.5D;
                player.serverVehicleMove(now, x, y, z, yaw, 0.0F);
                send();
            }
        }
        none();
    }

    @Test
    void hoveringBoatIsVehicleA() {
        mount();
        ride(10);
        for (int i = 0; i < 20; i++) {
            my = 0.04D;
            ride(1);
        }
        caught(CheckType.VEHICLE_A);
    }

    @Test
    void slowFallIsVehicleA() {
        mount();
        ride(10);
        for (int i = 0; i < 20; i++) {
            my = 0.0D;
            ride(1);
        }
        caught(CheckType.VEHICLE_A);
    }

    @Test
    void boatThatJumpsOffLandIsVehicleA() {
        y = FLOOR;
        mount();
        ride(20);
        for (int i = 0; i < 4; i++) {
            my = 0.5D;
            ride(40);
        }
        assertTrue(checks.failures(CheckType.VEHICLE_A) >= 4L, violations.toString());
    }

    /** Beside a wall it falls as in free air. */
    @Test
    void hoveringBesideAWallIsVehicleA() {
        wall = true;
        mount();
        ride(40);
        none();
        for (int i = 0; i < 20; i++) {
            my = 0.04D;
            ride(1);
        }
        caught(CheckType.VEHICLE_A);
    }

    /** Water lifts a boat that comes into it to its surface, once, and then only a little a tick. */
    @Test
    void waterLiftsABoatAndDoesNotThrowIt() {
        y = 80.0D;
        surface = 81.0D;
        mount();
        ride(8);
        surface = Double.NEGATIVE_INFINITY;
        y = 90.0D;
        player.serverVehicleTeleport(now, BOAT);
        mx = my = mz = 0.0D;
        ride(12);
        surface = y + 0.7D;
        my = 0.9D;
        ride(1);
        none();
        my = 0.04D;
        ride(1);
        none();
        for (int i = 0; i < 5; i++) {
            my = 0.9D;
            ride(1);
            surface = y + 0.5D;
        }
        caught(CheckType.VEHICLE_A);
    }

    /** A boat on a lily pad has only air under it: it slides on, and the water beside it lifts it. */
    @Test
    void aLilyPadIsNoGround() {
        pad = true;
        y = FLOOR;
        mount();
        ride(40);
        surface = FLOOR + 0.4D;
        my = 0.37D;
        ride(1);
        none();
    }

    /** A mount thrown against a ceiling does not stand on anything. */
    @Test
    void aCeilingIsNoGround() {
        player.serverVehicle(now, BOAT, ConnectionEvents.VEHICLE_HORSE, 1.4F, 1.6F, 0.0F, 1.0F, 0.7F, 0.08D);
        answer();
        ceiling = 202.0D;
        double[] dy = {-0.075D, -0.147D, 0.4D, 0.305D, 0.05D, -0.0753D, -0.1476D};
        for (int i = 0; i < dy.length; i++) {
            answer();
            if (i == 2) {
                player.serverVehicleMotion(now, BOAT, 0.4D, 0.4D, 0.0D);
                answer();
                mx = 0.4D;
            }
            look();
            x += mx;
            y += dy[i];
            mx *= 0.91D * 0.98D;
            send();
            checks.drain(world);
        }
        assertEquals(0L, checks.failures(CheckType.VEHICLE_B), violations.toString());
    }

    /** A horse that jumps right below a ceiling stays where it is, and is in the air for a tick all the same. */
    @Test
    void aJumpBelowACeilingLeavesTheGround() {
        y = FLOOR;
        ceiling = FLOOR + 1.6D;
        player.serverVehicle(now, BOAT, ConnectionEvents.VEHICLE_HORSE, 1.4F, 1.6F, 0.2F, 1.0F, 0.7F, 0.08D);
        answer();
        double walk = 0.2D * 0.98F;
        double[] dx = {0.0D, 0.0D, 0.0D, 0.0D, 0.0D, 0.0D, walk + 0.4D, walk * 0.1D, walk, walk, 0.0D};
        for (int i = 0; i < dx.length; i++) {
            answer();
            if (i == 5) {
                player.clientRidingJump(now, 100);
            }
            look();
            x += mx + dx[i];
            mx = (mx + dx[i]) * 0.91D * (i == 7 ? 1.0D : 0.6F);
            send();
            checks.drain(world);
        }
        none();
    }

    /** A horse goes up a block at a time, or as high as it jumps where its rider let go of the jump key. */
    @Test
    void aHorseJumpsNoHigherThanItCan() {
        y = FLOOR;
        player.serverVehicle(now, BOAT, ConnectionEvents.VEHICLE_HORSE, 1.4F, 1.6F, 0.2F, 1.0F, 1.2F, 0.08D);
        answer();
        leap(1.0D, -1);
        leap(1.2D, 100);
        leap(1.2D * (0.4D + 0.4D * 45 / 90), 45);
        leap(1.2D, 90);
        none();
        leap(1.2D, -1);
        leap(1.2D, 45);
        leap(1.5D, 100);
        assertEquals(3L, checks.failures(CheckType.VEHICLE_A), violations.toString());
    }

    /** Up from the ground and down again, with the jump key let go at this power before it if not -1. */
    private void leap(double motion, int power) {
        for (int i = 0; i < 60; i++) {
            answer();
            if (i == 1 && power >= 0) {
                player.clientRidingJump(now, power);
            }
            look();
            my = i == 2 ? motion : my;
            y = Math.max(FLOOR, y + my);
            my = y == FLOOR ? 0.0D : (my - 0.08D) * 0.98F * 0.98D;
            my = Math.abs(my) < 0.003D ? 0.0D : my;
            send();
            checks.drain(world);
        }
    }

    /** The push of a jump is only there once, for a mount that goes up as its jump does. */
    @Test
    void aJumpPushesOnce() {
        y = FLOOR;
        player.serverVehicle(now, BOAT, ConnectionEvents.VEHICLE_HORSE, 1.4F, 1.6F, 0.2F, 1.0F, 0.7F, 0.08D);
        answer();
        for (int i = 0; i < 40; i++) {
            answer();
            player.clientRidingJump(now, 100);
            look();
            x += 0.5D;
            send();
            checks.drain(world);
        }
        caught(CheckType.VEHICLE_B);
    }

    @Test
    void speedInAirIsVehicleB() {
        mount();
        ride(10);
        for (int i = 0; i < 20; i++) {
            mx = 0.8D;
            ride(1);
        }
        caught(CheckType.VEHICLE_B);
    }

    @Test
    void speedOnLandIsVehicleBAndSoIsReachingItSlowly() {
        y = FLOOR;
        mount();
        ride(20);
        for (int i = 0; i < 60; i++) {
            // Vanilla ends at 0.1 a tick on stone; this gains a hundredth a tick.
            mx = (0.1D + i * 0.01D) / VehiclePhysics.PLAIN_SLIP;
            mz = 0.0D;
            ride(1);
        }
        caught(CheckType.VEHICLE_B);
    }

    /** A corner takes only the z motion of a 1.14-1.18.1 client's mount: past it, it has the speed it walked there with. */
    @Test
    void aCornerKeepsTheMotionAlongXOfAnOlderClient() {
        assertEquals(0L, pastACorner(Protocols.V1_18));
        assertEquals(1L, pastACorner(Protocols.V1_21));
    }

    private long pastACorner(int protocol) {
        player.clientVersion(0L, protocol);
        y = FLOOR;
        x = 0.25D;
        z = 0.25D;
        player.serverVehicle(now, BOAT, ConnectionEvents.VEHICLE_HORSE, 1.5F, 1.6F, 0.2F, 1.0F, 0.7F, 0.08D);
        answer();
        wall = true;
        push(0.0D, 20);
        wall = false;
        long before = checks.failures(CheckType.VEHICLE_B);
        push(0.4D, 1);
        return checks.failures(CheckType.VEHICLE_B) - before;
    }

    /** On flat ground nothing stops it along two axes, and an older client's mount is judged as any other. */
    @Test
    void aMountOfAnOlderClientIsJudgedOnFlatGround() {
        player.clientVersion(0L, Protocols.V1_18);
        y = FLOOR;
        player.serverVehicle(now, BOAT, ConnectionEvents.VEHICLE_HORSE, 1.4F, 1.6F, 0.2F, 1.0F, 0.7F, 0.08D);
        answer();
        gallop(1.0D);
        none();
        gallop(1.05D);
        caught(CheckType.VEHICLE_B);
    }

    private void gallop(double times) {
        for (int i = 0; i < 60; i++) {
            mz = mz * 0.6F * 0.91F + 0.2D * 0.98F * Math.sqrt(0.5D) * times;
            z += mz;
            push(mz, 1);
        }
    }

    private void push(double dx, int ticks) {
        for (int i = 0; i < ticks; i++) {
            answer();
            look();
            x += dx;
            send();
            checks.drain(world);
        }
    }

    @Test
    void uncertainBlocksJudgeOnlyWhatNoBlockAllows() {
        y = FLOOR;
        unknown = true;
        mount();
        ride(20);
        for (int i = 0; i < 20; i++) {
            mx = 0.3D;
            ride(1);
        }
        assertEquals(0L, checks.failures(CheckType.VEHICLE_A));
        for (int i = 0; i < 6; i++) {
            mx = 2.0D + i;
            ride(1);
        }
        caught(CheckType.VEHICLE_B);
    }

    @Test
    void twoMovesInATickAreVehicleC() {
        mount();
        ride(10);
        for (int i = 0; i < 3; i++) {
            ride(1);
            move(true);
            send();
        }
        caught(CheckType.VEHICLE_C);
    }

    /** A faster game sends its look with every tick: Timer counts those, riding or not. */
    @Test
    void fasterTicksAreTimerA() {
        mount();
        ride(220); // the game has warmed up
        assertEquals(0, timer.violations(CheckType.TIMER_A));
        for (int i = 0; i < 200; i++) {
            ride(1);
            now -= TICK / 4;
        }
        none();
        assertTrue(timer.violations(CheckType.TIMER_A) > 0);
    }

    @Test
    void ignoredCorrectionIsVehicleC() {
        mount();
        ride(10);
        for (int i = 0; i < 3; i++) {
            player.serverVehicleMove(now, x - 5.0D, y, z, yaw, 0.0F);
            ride(3);
        }
        caught(CheckType.VEHICLE_C);
    }

    /** A pig's rider who lowers the stick steers nothing, and drops the corrections of that time. */
    @Test
    void correctionWhileNotSteeringNeedsNoAnswer() {
        player.serverVehicle(now, BOAT, ConnectionEvents.VEHICLE_PIG, 0.9F, 0.9F, 0.12F, 1.0F, 0.0F, 0.08D);
        answer();
        unknown = true;
        for (int i = 0; i < 50; i++) {
            answer();
            look();
            send();
            answer();
            look();
            player.serverVehicleMove(now, x - 5.0D, y, z, yaw, 0.0F);
            answer();
            look();
        }
        assertEquals(0L, checks.failures(CheckType.VEHICLE_C), violations.toString());
    }

    /** Put back and taken off while the client is a round trip away: it answers each place before it gets off, or none. */
    @Test
    void answersAfterItsRideEndedPass() {
        for (int ride = 0; ride < 20; ride++) {
            mount();
            ride(10);
            double[] told = {x, y, z};
            for (int i = 1; i <= 3; i++) {
                player.serverVehicleMove(now, told[0] - i, told[1], told[2], yaw, 0.0F);
            }
            player.serverVehicle(now, -1, ConnectionEvents.VEHICLE_NONE, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 0.0D);
            look();
            move(true);
            send();
            for (int i = 1; i <= 3 && ride % 2 == 0; i++) {
                player.clientVehicleMove(now + 60_000L + i, told[0] - i, told[1], told[2], yaw, 0.0F);
            }
        }
        none();
    }

    @Test
    void moveOfAMinecartIsVehicleC() {
        player.serverVehicle(now, BOAT, ConnectionEvents.VEHICLE_NONE, 0.98F, 0.7F, 0.0F, 0.0F, 0.0F, 0.04D);
        answer();
        ride(3);
        caught(CheckType.VEHICLE_C);
    }

    @Test
    void moveOnFootIsVehicleC() {
        mount();
        player.serverAttachEntity(now, 1, BOAT);
        answer();
        ride(10);
        none();
        player.serverAttachEntity(now, 1, -1);
        player.serverVehicle(now, -1, ConnectionEvents.VEHICLE_NONE, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 0.0D);
        // Still on its way: the client may not have dismounted yet.
        look();
        move(true);
        send();
        none();
        answer();
        ride(3);
        caught(CheckType.VEHICLE_C);
    }

    @Test
    void switchingVehiclesStartsOver() {
        mount();
        ride(20);
        for (int i = 0; i < 50; i++) {
            player.serverVehicle(now, BOAT + 1 + i, ConnectionEvents.VEHICLE_BOAT, 1.375F, 0.5625F, 0.0F, 0.0F, 0.0F, 0.04D);
            // The old one until the client knows.
            look();
            move(true);
            send();
            x += 30.0D;
            y = 200.0D;
            mx = my = mz = 0.0D;
            ride(5);
        }
        none();
    }

    /** A 1.21.5+ client glides to a teleport for three ticks while it steers, and answers a far one at once. */
    @Test
    void teleportIsNotJudged() {
        mount();
        ride(20);
        for (int i = 0; i < 50; i++) {
            player.serverVehicleTeleport(now, BOAT);
            if (i % 3 != 0) {
                // The old place until the client knows; or it has the teleport before its next tick.
                look();
                move(true);
                send();
            }
            boolean far = i % 2 == 0;
            mx = my = mz = 0.0D;
            if (far) {
                x += 100.0D;
                y = 200.0D;
                send();
            }
            for (int glide = 0; glide < 3; glide++) {
                x += far ? 0.0D : 3.0D;
                y += far ? 0.0D : 2.0D;
                ride(1);
            }
            ride(5);
        }
        none();
        long before = checks.judged();
        ride(20);
        assertEquals(before + 20L, checks.judged());
    }

    /** What happened to a pig while its rider did not hold the stick is not the rider's doing. */
    @Test
    void steeringAgainStartsOver() {
        for (int i = 0; i < 20; i++) {
            player.serverVehicle(now, BOAT, ConnectionEvents.VEHICLE_BOAT, 1.375F, 0.5625F, 0.0F, 0.0F, 0.0F, 0.04D);
            ride(10);
            player.serverVehicle(now, BOAT, ConnectionEvents.VEHICLE_NONE, 1.375F, 0.5625F, 0.0F, 0.0F, 0.0F, 0.04D);
            answer();
            look();
            x += 5.0D;
        }
        none();
    }

    /** A client up to 1.21.4 takes a mob's drag from its mount too, a newer one does not. */
    @Test
    void mountFallsAsItsRelease() {
        for (int protocol : new int[]{769, 770}) {
            for (int moved : new int[]{769, 770}) {
                VehicleChecks own = new VehicleChecks(() -> CONFIG, violations::add);
                PlayerContext rider = new PlayerContext(UUID.randomUUID(), "test");
                rider.addListeners(own);
                rider.clientVersion(0L, protocol);
                rider.serverJoinGame(0L, 1);
                rider.serverVehicle(now, BOAT, ConnectionEvents.VEHICLE_HORSE, 1.4F, 1.6F, 0.2F, 1.0F, 0.7F, 0.08D);
                double height = 300.0D;
                double motion = 0.0D;
                for (int i = 0; i < 40; i++) {
                    short id = --action;
                    rider.serverTransaction(now, 0, id, false);
                    rider.clientTransaction(now, 0, id, false);
                    rider.clientFlying(now, false, 0.0D, 0.0D, 0.0D, true, 0.0F, 0.0F, false);
                    motion = (motion - 0.08D) * 0.98F * (moved == 769 ? 0.98D : 1.0D);
                    height += motion;
                    rider.clientVehicleMove(now, 0.0D, height, 0.0D, 0.0F, 0.0F);
                    own.drain(world);
                }
                assertEquals(protocol == moved, own.failures(CheckType.VEHICLE_A) == 0L, protocol + " " + moved);
            }
        }
    }

    @Test
    void mainThreadThatStandsStillLosesMovesNotJudgement() {
        mount();
        for (int i = 0; i < VehicleChecks.QUEUE * 3; i++) {
            answer();
            look();
            move(true);
            send();
        }
        checks.drain(world);
        ride(20);
        none();
        assertFalse(checks.judged() > VehicleChecks.QUEUE + 20);
    }

    @Test
    void judgingAllocatesNothing() {
        mount();
        ride(3000);
        com.sun.management.ThreadMXBean threads =
                (com.sun.management.ThreadMXBean) java.lang.management.ManagementFactory.getThreadMXBean();
        long id = Thread.currentThread().getId();
        long used = 0L;
        for (int i = 0; i < 2000; i++) {
            answer();
            look();
            move(true);
            long before = threads.getThreadAllocatedBytes(id);
            checks.onVehicleMove(player, now, x, y, z, yaw, 0.0F);
            checks.drain(world);
            used += threads.getThreadAllocatedBytes(id) - before;
        }
        none();
        assertTrue(used < 2000L, "allocated " + used + " bytes in 2000 moves");
    }
}
