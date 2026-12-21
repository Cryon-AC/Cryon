// Copyright (C) GrimAC contributors (https://github.com/GrimAnticheat/Grim), GPL-3.0
package com.rajozost.anticheat.replay.grim;

import com.rajozost.anticheat.geometry.Aabb;

/**
 * One entity as GrimAC's {@code CompensatedEntities} holds it for a 1.7/1.8 client: the server position
 * ({@code TrackerData}, fixed point), and the client's possible positions as {@code LegacyEntityInterpolation} with
 * two {@code ReachInterpolationData} (the old packet location, until the transaction after the move proves the client
 * has it, and the new one). Living entities interpolate over 3 steps; a 1.8 client ticks reliably, so the low and high
 * bounds both advance by one per flying packet. For a client that may skip ticks (1.9+) a new interpolation starts with
 * its high bound at the last step, and every tick that is not reliable puts it there again.
 */
final class GrimEntity {

    /** {@code ReachInterpolationData}: a box interpolating from a start box to a target over {@code steps}. */
    static final class Interpolation {
        final Aabb start = new Aabb();
        final Aabb target = new Aabb();
        int low;
        int high;
        final int steps;
        boolean expandNonRelative;

        Interpolation(Aabb start, double tx, double ty, double tz, int steps) {
            this.start.copyFrom(start);
            this.target.set(tx, ty, tz, tx, ty, tz);
            this.steps = steps;
        }

        /** {@code getPossibleLocationCombined}: the union of the boxes at the low and the high step. */
        Aabb combined(Aabb out) {
            double sMinX = (target.minX - start.minX) / steps;
            double sMaxX = (target.maxX - start.maxX) / steps;
            double sMinY = (target.minY - start.minY) / steps;
            double sMaxY = (target.maxY - start.maxY) / steps;
            double sMinZ = (target.minZ - start.minZ) / steps;
            double sMaxZ = (target.maxZ - start.maxZ) / steps;
            return out.set(
                    Math.min(start.minX + low * sMinX, start.minX + high * sMinX),
                    Math.min(start.minY + low * sMinY, start.minY + high * sMinY),
                    Math.min(start.minZ + low * sMinZ, start.minZ + high * sMinZ),
                    Math.max(start.maxX + low * sMaxX, start.maxX + high * sMaxX),
                    Math.max(start.maxY + low * sMaxY, start.maxY + high * sMaxY),
                    Math.max(start.maxZ + low * sMaxZ, start.maxZ + high * sMaxZ));
        }

        /** {@code getPossibleHitboxCombined}: the combined location grown by the entity's dimensions. */
        Aabb hitbox(Aabb out, double halfWidth, double height) {
            combined(out);
            if (expandNonRelative) {
                out.minX -= 0.03125D;
                out.maxX += 0.03125D;
                out.minY -= 0.015625D;
                out.maxY += 0.015625D;
                out.minZ -= 0.03125D;
                out.maxZ += 0.03125D;
            }
            out.minX -= halfWidth;
            out.minZ -= halfWidth;
            out.maxX += halfWidth;
            out.maxZ += halfWidth;
            out.maxY += height;
            return out;
        }

        void tickMovement(boolean incrementLowBound, boolean tickingReliably) {
            if (!tickingReliably) {
                high = steps;
            }
            if (incrementLowBound) {
                low = Math.min(low + 1, steps);
            }
            high = Math.min(high + 1, steps);
        }

        /** {@code updatePossibleStartingLocation}: the start becomes the union with the old location. */
        void widenStart(Aabb other) {
            start.set(Math.min(start.minX, other.minX), Math.min(start.minY, other.minY),
                    Math.min(start.minZ, other.minZ), Math.max(start.maxX, other.maxX),
                    Math.max(start.maxY, other.maxY), Math.max(start.maxZ, other.maxZ));
        }
    }

    final int id;
    final double halfWidth;
    final double height;
    /** {@code trackedServerPosition} in 1/32 block. */
    int fixedX;
    int fixedY;
    int fixedZ;
    Interpolation oldLocation;
    Interpolation newLocation;
    boolean riding;
    private final Aabb scratch = new Aabb();
    private final Aabb scratch2 = new Aabb();
    private final Aabb result = new Aabb();

    GrimEntity(int id, int fixedX, int fixedY, int fixedZ, double halfWidth, double height) {
        this.id = id;
        this.fixedX = fixedX;
        this.fixedY = fixedY;
        this.fixedZ = fixedZ;
        this.halfWidth = halfWidth;
        this.height = height;
        double x = fixedX / 32.0D;
        double y = fixedY / 32.0D;
        double z = fixedZ / 32.0D;
        scratch.set(x, y, z, x, y, z);
        newLocation = new Interpolation(scratch, x, y, z, 3);
    }

    /**
     * {@code onFirstTransaction} / {@code LegacyEntityInterpolation.begin}, with the server position already set;
     * {@code unreliableTicking} as {@code ReachInterpolationData}'s constructor ({@code canSkipTicks}, not riding).
     */
    void begin(boolean relative, int packetX, int packetY, int packetZ, boolean unreliableTicking) {
        if (relative) {
            fixedX += packetX;
            fixedY += packetY;
            fixedZ += packetZ;
        } else {
            fixedX = packetX;
            fixedY = packetY;
            fixedZ = packetZ;
        }
        double x = fixedX / 32.0D;
        double y = fixedY / 32.0D;
        double z = fixedZ / 32.0D;
        oldLocation = newLocation;
        oldLocation.combined(scratch);
        newLocation = new Interpolation(scratch, x, y, z, 3);
        if (unreliableTicking) {
            newLocation.high = newLocation.steps;
        }
        // Before 1.16.2 a non-relative teleport this close does not move the entity on the client.
        if (!relative) {
            newLocation.combined(scratch);
            if (distance(scratch.minX, scratch.maxX, x) < 0.03125D
                    && distance(scratch.minY, scratch.maxY, y) < 0.015625D
                    && distance(scratch.minZ, scratch.maxZ, z) < 0.03125D) {
                newLocation.expandNonRelative = true;
            }
        }
    }

    /** {@code SimpleCollisionBox.distanceX}: how far a coordinate lies outside the box's range, 0 inside. */
    private static double distance(double min, double max, double v) {
        double a = min - v;
        double b = v - max;
        return Math.max(0.0D, Math.max(a, b));
    }

    /** {@code onSecondTransaction}: the client surely has the newest move. */
    void confirm() {
        oldLocation = null;
    }

    /** {@code onMovement}. */
    void tick(boolean tickingReliably) {
        newLocation.tickMovement(oldLocation == null, tickingReliably);
        if (oldLocation != null) {
            oldLocation.tickMovement(true, tickingReliably);
            newLocation.widenStart(oldLocation.combined(scratch));
        }
    }

    /** {@code getPossibleCollisionBoxes}: every box the client may show. Reused: copy what you keep. */
    Aabb hitbox() {
        newLocation.hitbox(result, halfWidth, height);
        if (oldLocation != null) {
            oldLocation.hitbox(scratch2, halfWidth, height);
            result.set(Math.min(result.minX, scratch2.minX), Math.min(result.minY, scratch2.minY),
                    Math.min(result.minZ, scratch2.minZ), Math.max(result.maxX, scratch2.maxX),
                    Math.max(result.maxY, scratch2.maxY), Math.max(result.maxZ, scratch2.maxZ));
        }
        return result;
    }
}
