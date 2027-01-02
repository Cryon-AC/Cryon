package com.rajozost.anticheat.core.check.vehicle;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.movement.vehicle.FreePhysics;
import com.rajozost.anticheat.core.movement.vehicle.VehiclePhysics;

/** One move of a steered vehicle, on its way from the network thread ({@link VehicleChecks}) to {@link VehicleJudge}. */
final class VehicleMove {

    /** Motions it may have begun with: the last displacement, then what the server sent. */
    static final int MOTIONS = 1 + VehicleWords.PENDING;

    /** {@code dashCooldown}; a dash into a wall may only show a tick or two later. */
    private static final int CAMEL_REST = 55 - 2;
    private static final int NAUTILUS_REST = 40 - 2;

    /** {@code jumpInLiquid}. */
    private static final double FLOATS = 0.04F;

    /** False for the first moves of a ride: its place only. */
    boolean judged;
    /** The server moved the vehicle right before: it still counts as standing where it last stood. */
    boolean putBack;
    /** Another entity may have pushed it or stood in its way. */
    boolean crowded;
    double fromX;
    double fromY;
    double fromZ;
    double x;
    double y;
    double z;
    /** x, y, z of each. */
    final double[] motions = new double[MOTIONS * 3];
    int count;
    float yaw;
    float pitch;
    /** The keys ({@code InputKeys}) its rider held at the end of the tick before, which move it; -1 if not known. */
    int keys;
    /** Its rider may have sprinted in the tick before. */
    boolean sprinted;
    /** Of the client. */
    long tick;
    int kind;
    /** The client takes a mob's drag from its mount too (up to 1.21.4). */
    boolean dragged;
    /** The client's motion along x may outlast a corner that stopped it ({@code Protocols.cornerKeepsX}). */
    boolean corners;
    float width;
    float height;
    double speed;
    /** What its push in the air is a tenth of, 0 if that is its speed: the client of a strider before 1.19.4. */
    double airSpeed;
    double step;
    /** The speed of a horse's full jump: the most and the least it may be. */
    double jump;
    double jumpLeast;
    /** NaN if it is not known. */
    double gravity;
    /** Jumps the rider had sent before this tick, and how much of a full jump the last of them was. */
    int jumps;
    double jumpScale;
    long acked;
    long nanos;
    long pingNanos;
    PlayerContext player;

    boolean boat() {
        return kind == ConnectionEvents.VEHICLE_BOAT;
    }

    /** {@code getRiddenSpeed}: the speed it may have on land. */
    double pace() {
        return kind == ConnectionEvents.VEHICLE_CAMEL ? sprinted ? speed + VehiclePhysics.CAMEL_SPRINT : speed
                : kind == ConnectionEvents.VEHICLE_NAUTILUS ? speed * FreePhysics.NAUTILUS_LAND_SPEED : speed;
    }

    /** How much its rider's look takes it up or down, in the air or from a block. */
    double climb(boolean air) {
        return kind != ConnectionEvents.VEHICLE_NAUTILUS ? 0.0D : air ? pace() * VehiclePhysics.AIR_SPEED : pace();
    }

    /** {@code executeRidersJump}: how much farther its jump, or dash, takes it. */
    double leapPush() {
        return jumpScale * (kind == ConnectionEvents.VEHICLE_CAMEL ? VehiclePhysics.CAMEL_DASH * speed
                : kind == ConnectionEvents.VEHICLE_NAUTILUS ? FreePhysics.NAUTILUS_LAND_DASH * speed
                : VehiclePhysics.JUMP_PUSH);
    }

    /** Ticks from one dash to the next. */
    int rest() {
        return kind == ConnectionEvents.VEHICLE_CAMEL ? CAMEL_REST : kind == ConnectionEvents.VEHICLE_NAUTILUS
                ? NAUTILUS_REST : 0;
    }

    boolean falls() {
        return gravity == gravity;
    }

    /** The most a jump lifts it: a camel's dash comes on top of what it has, and of how it floats up in a fluid. */
    double leapMost(boolean wet) {
        return jump * jumpScale + (kind != ConnectionEvents.VEHICLE_CAMEL ? 0.0D : upward() + (wet ? FLOATS : 0.0D));
    }

    /** The least a jump lifts it, unless a ceiling stops it. A camel falls a little on its feet too. */
    double leap() {
        return jumpLeast * jumpScale - (kind != ConnectionEvents.VEHICLE_CAMEL ? 0.0D : falls() ? gravity : 1.0D);
    }

    double dy() {
        return y - fromY;
    }

    /** The most of its motions' upward parts, at least 0. */
    double upward() {
        double most = 0.0D;
        for (int i = 0; i < count; i++) {
            most = Math.max(most, motions[i * 3 + 1]);
        }
        return most;
    }

    /** The least of them, which takes it down the farthest. */
    double downward() {
        double least = motions[1];
        for (int i = 1; i < count; i++) {
            least = Math.min(least, motions[i * 3 + 1]);
        }
        return least;
    }
}
