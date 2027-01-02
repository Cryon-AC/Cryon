package com.rajozost.anticheat.core.check.vehicle;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.movement.vehicle.FreePhysics;
import com.rajozost.anticheat.core.self.InputKeys;
import com.rajozost.anticheat.core.version.Protocols;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A camel on stone, a happy ghast in the air and a nautilus in the sea. Mojang's own run against the same checks in
 * {@code :live-test:clientOracleTest}.
 */
class MountsTest {

    private static final long TICK = 50_000_000L;
    private static final int MOUNT = 7;
    private static final CheckConfig CONFIG = CheckConfig.defaults();

    private final List<Violation> violations = new ArrayList<>();
    private final PlayerContext player = new PlayerContext(UUID.randomUUID(), "test");
    private final VehicleChecks checks = new VehicleChecks(() -> CONFIG, violations::add);
    private long now = TICK;
    private short action;
    private double x;
    private double y = 64.0D;
    private double z;
    private float yaw = 30.0F;
    private float pitch;
    private final double[] motion = new double[3];
    /** Of the last tick, and of the one before it, which move the mount in this one. */
    private int keys;
    private int keysBefore;
    /** What is everywhere, but above y = 64 for a floor. */
    private int around;
    /** Where a wall stops a happy ghast. */
    private double wall = Double.MAX_VALUE;
    /** A block beside the way, its underside a block above the floor. */
    private boolean hanging;
    /** Ice under the floor's blocks. */
    private boolean iced;

    private final VehicleWorld world = new VehicleWorld() {
        @Override
        public boolean at(long acked, long nanos) {
            return true;
        }

        private double slip;

        @Override
        public int look(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
            slip = iced && minY <= 63.0D ? 0.98F : 0.6F;
            if (maxX > wall + 2.0D || hanging && maxX > 0.5D && minY < 66.0D && maxY > 65.0D) {
                return SOLID;
            }
            return around == SOLID && minY >= 64.0D ? 0 : around;
        }

        @Override
        public double slip() {
            return slip;
        }
    };

    MountsTest() {
        player.addListeners(checks);
        player.clientVersion(0L, 774);
        player.serverJoinGame(0L, 1);
        player.clientInput(0L, InputKeys.STATE);
    }

    private void mount(int kind, float size, float speed, float step, float lift) {
        player.serverVehicle(now, MOUNT, kind, size, size, speed, step, lift, 0.08D);
        tick(0.0D, 0.0D, 0.0D);
    }

    private void tick(double dx, double dy, double dz) {
        short id = --action;
        now += TICK;
        player.serverTransaction(now, 0, id, false);
        player.clientTransaction(now, 0, id, false);
        player.clientFlying(now, false, 0.0D, 0.0D, 0.0D, true, yaw, pitch, false);
        x += dx;
        y += dy;
        z += dz;
        player.clientVehicleMove(now + 50_000L, x, y, z, yaw, pitch);
        keysBefore = keys;
        checks.drain(world);
    }

    private void press(int keys) {
        this.keys = keys;
        player.clientInput(now + 60_000L, keys);
    }

    /** So many ticks of a mount that goes where its rider looks, {@code times} as fast as it does. */
    private void fly(boolean ghast, double speed, double times, int ticks) {
        double[] push = new double[3];
        for (int i = 0; i < ticks; i++) {
            yaw += 2.0F;
            pitch = (float) Math.sin(i * 0.1D) * 20.0F;
            FreePhysics.push(ghast, speed * times, keysBefore, yaw, pitch, push);
            for (int axis = 0; axis < 3; axis++) {
                double left = motion[axis] * (ghast ? 0.91F : 0.9D);
                motion[axis] = (Math.abs(left) < 0.003D ? 0.0D : left) + push[axis];
            }
            boolean stopped = x + motion[0] > wall;
            tick(stopped ? wall - x : motion[0], motion[1], motion[2]);
            motion[0] = stopped ? 0.0D : motion[0];
            press(i % 40 < 20 ? InputKeys.FORWARD : i % 40 < 30 ? InputKeys.FORWARD | InputKeys.LEFT | InputKeys.JUMP
                    : InputKeys.BACKWARD);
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
    void aGhastFliesWhereItsRiderLooks() {
        mount(ConnectionEvents.VEHICLE_GHAST, 4.0F, 0.05F, 1.0F, 0.0F);
        fly(true, 0.05D, 1.0D, 200);
        none();
        assertTrue(checks.judged() > 190, "judged " + checks.judged());
        fly(true, 0.05D, 1.03D, 100);
        caught(CheckType.VEHICLE_B);
    }

    /** What stopped its last move is not around the place the server put it back to. */
    @Test
    void aGhastPutBackFromAWallStartsWithoutTheMotionItLost() {
        mount(ConnectionEvents.VEHICLE_GHAST, 4.0F, 0.05F, 1.0F, 0.0F);
        for (int i = 0; i < 20; i++) {
            yaw = -100.0F;
            wall = x + 0.5D + i * 0.01D;
            do {
                fly(true, 0.05D, 1.0D, 1);
            } while (motion[0] != 0.0D);
            x -= 20.0D;
            player.serverVehicleMove(now, x, y, z, yaw, pitch);
            player.clientVehicleMove(now + 60_000L, x, y, z, yaw, pitch);
            fly(true, 0.05D, 1.0D, 5);
        }
        none();
    }

    @Test
    void aNautilusSwimsWhereItsRiderLooks() {
        around = VehicleWorld.WATER;
        mount(ConnectionEvents.VEHICLE_NAUTILUS, 0.9F, 1.0F, 1.0F, 0.5F);
        fly(false, 1.0D, 1.0D, 200);
        none();
        fly(false, 1.0D, 1.05D, 100);
        caught(CheckType.VEHICLE_B);
    }

    /** Its dash is forty ticks from the next. */
    @Test
    void aNautilusDashesOnceInAWhile() {
        around = VehicleWorld.WATER;
        mount(ConnectionEvents.VEHICLE_NAUTILUS, 0.9F, 1.0F, 1.0F, 0.5F);
        fly(false, 1.0D, 1.0D, 20);
        for (int i = 0; i < 3; i++) {
            dash(false);
            fly(false, 1.0D, 1.0D, 40);
        }
        none();
        dash(false);
        fly(false, 1.0D, 1.0D, 20);
        none();
        dash(false);
        assertEquals(1L, checks.failures(CheckType.VEHICLE_B), violations.toString());
    }

    /** The key is let go in one tick, and the next one dashes. */
    private void dash(boolean ghast) {
        player.clientRidingJump(now + 70_000L, 100);
        fly(ghast, 1.0D, 1.0D, 1);
        motion[0] += 0.8D;
        motion[2] += 0.8D;
        fly(ghast, 1.0D, 1.0D, 1);
    }

    /** It walks at 0.09, and at 0.1 more while its rider sprints and it does not rest from a dash. */
    @Test
    void aCamelIsFasterWhileItsRiderSprints() {
        around = VehicleWorld.SOLID;
        mount(ConnectionEvents.VEHICLE_CAMEL, 1.7F, 0.09F, 1.5F, 0.6F);
        walk(0.09D, 60);
        player.clientEntityAction(now + 60_000L, ConnectionEvents.ACTION_START_SPRINTING);
        walk(0.19D, 60);
        none();
        player.clientEntityAction(now + 60_000L, ConnectionEvents.ACTION_STOP_SPRINTING);
        walk(0.09D, 20);
        none();
        walk(0.12D, 20);
        caught(CheckType.VEHICLE_B);
    }

    private void walk(double pace, int ticks) {
        for (int i = 0; i < ticks; i++) {
            motion[2] = motion[2] * 0.6F * 0.91F + pace * 0.98F;
            tick(0.0D, 0.0D, motion[2]);
        }
    }

    /** Up to 1.14.4 a mount slides on what is a block below its feet: ice under the cactus it stands on. */
    @Test
    void iceUnderTheFloorIsSlipperyUpTo1144() {
        iced = true;
        slide(Protocols.V1_14_4);
        none();
        slide(Protocols.V1_15);
        caught(CheckType.VEHICLE_B);
    }

    /** A horse that the server pushes, and that keeps its motion as on ice. */
    private void slide(int protocol) {
        player.clientVersion(now, protocol);
        around = VehicleWorld.SOLID;
        mount(ConnectionEvents.VEHICLE_HORSE, 1.4F, 0.2F, 1.0F, 0.7F);
        motion[2] = 0.0D;
        walk(0.2D, 20);
        player.serverVehicleMotion(now + 60_000L, MOUNT, 0.0D, 0.0D, 1.0D);
        motion[2] = 1.0D;
        for (int i = 0; i < 20; i++) {
            tick(0.0D, 0.0D, motion[2]);
            motion[2] *= 0.98F * 0.91F;
        }
    }

    @Test
    void aCamelRestsBetweenItsDashes() {
        around = VehicleWorld.SOLID;
        mount(ConnectionEvents.VEHICLE_CAMEL, 1.7F, 0.09F, 1.5F, 0.6F);
        walk(0.09D, 20);
        leap();
        walk(0.09D, 40);
        leap();
        none();
        walk(0.09D, 10);
        leap();
        assertEquals(1L, checks.failures(CheckType.VEHICLE_B), violations.toString());
    }

    /** From stone and back to it: up by its lift less what it fell on its feet. */
    private void leap() {
        player.clientRidingJump(now + 70_000L, 100);
        walk(0.09D, 1);
        motion[1] = 0.6D - 0.0784D;
        motion[2] = motion[2] * 0.6F * 0.91F + 2.0D;
        double drag = 0.6F * 0.91F;
        do {
            tick(0.0D, motion[1], motion[2]);
            motion[1] = Math.max(64.0D - y, (motion[1] - 0.08D) * 0.98F);
            motion[2] = motion[2] * drag;
            drag = 0.91F;
        } while (y > 64.0D);
    }

    /** Since 1.21 a step takes the height of any edge it meets, also a block's underside, and then hangs in the air. */
    @Test
    void aStepMayEndAtTheUndersideOfABlockOnce() {
        hanging = true;
        stand();
        tick(0.0D, 1.0D, 0.0D);
        assertEquals(0, violations.size(), violations::toString);
        tick(0.0D, -0.0784D, 0.0D);
        tick(0.0D, 1.0D, 0.0D);
        assertTrue(violations.stream().anyMatch(v -> v.check == CheckType.VEHICLE_A), "climbs on nothing");
    }

    @Test
    void noStepEndsInTheAirWithoutABlockOrBefore121() {
        stand();
        tick(0.0D, 1.0D, 0.0D);
        assertEquals(1, violations.size(), violations::toString);
        violations.clear();
        player.clientVersion(now, 766);
        hanging = true;
        y = 64.0D;
        stand();
        tick(0.0D, 1.0D, 0.0D);
        assertEquals(1, violations.size(), violations::toString);
    }

    /** A strider that stands on the floor. */
    private void stand() {
        around = VehicleWorld.SOLID;
        mount(ConnectionEvents.VEHICLE_STRIDER, 0.9F, 0.1F, 1.0F, 0.0F);
        for (int i = 0; i < 6; i++) {
            tick(0.0D, 0.0D, 0.0D);
        }
    }
}
