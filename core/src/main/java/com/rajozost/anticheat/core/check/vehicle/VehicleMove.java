package com.rajozost.anticheat.core.check.vehicle;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;

/** One move of a steered vehicle, on its way from the network thread ({@link VehicleChecks}) to {@link VehicleJudge}. */
final class VehicleMove {

    /** Motions it may have begun with: the last displacement, then what the server sent. */
    static final int MOTIONS = 1 + VehicleWords.PENDING;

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

    boolean falls() {
        return gravity == gravity;
    }

    /** The least a jump lifts it, unless a ceiling stops it. */
    double leap() {
        return jumpLeast * jumpScale;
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
}
