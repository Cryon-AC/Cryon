// Copyright (C) 2021 DefineOutside
package com.rajozost.anticheat.replay.grim;

import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.geometry.Aabb;
import com.rajozost.anticheat.geometry.Intersections;
import com.rajozost.anticheat.geometry.LookVector;
import com.rajozost.anticheat.geometry.Vec3;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * GrimAC's {@code Reach} and {@code Hitboxes} for a 1.7/1.8 client on a 1.8.8 server, ported to the trace's events
 * (benchmark only, see {@code docs/GRIM-BENCHMARK.md} and {@code CREDITS.md}).
 * <ul>
 *   <li>An attack or entity interaction queues the attacker's position for its entity (one per entity, at most 10).</li>
 *   <li>The next flying packet or transaction answer measures it: rays from both 1.8 eye heights along the current
 *   look and along (last yaw, current pitch) (1.7: the current look only), {@code maxReach + 3} long, against the
 *   entity's possible box ({@link GrimEntity#hitbox}) grown by the threshold (0.0005), the 1.7/1.8 collision border
 *   ({@code 0.1f}) and 0.03 when the movement before last carried no position.</li>
 *   <li>No ray hits: {@code Hitboxes}. Nearest hit beyond 3.0: {@code Reach}.</li>
 * </ul>
 * Grim picks the client's trig table from its movement ({@code TrigHandler}); the port takes the better of vanilla and
 * OptiFine fast math (1.7: Grim's legacy table), which is the table a correct {@code TrigHandler} would have chosen.
 * A 1.9+ client ({@link GrimReference#modelModern}): no border, the move threshold always ({@code canSkipTicks}), a third
 * look (last yaw, last pitch) and the release's eye heights ({@code getPossibleEyeHeights}: standing, sneaking 1.54 or
 * from 1.14 1.27, and 0.4).
 */
final class GrimReach {

    /** {@code Reach.threshold} default. */
    static final double THRESHOLD = 0.0005D;
    /** {@code ENTITY_INTERACTION_RANGE} of a survival player. */
    static final double MAX_REACH = 3.0D;
    private static final double[] EYES_1_8 = {(double) 1.62F, (double) (1.62F - 0.08F)};
    private static final double[] EYES_1_9 = {1.62D, 1.54D, 0.4D};
    private static final double[] EYES_1_14 = {1.62D, 1.27D, 0.4D};

    private static final class Interaction {
        final double x;
        final double y;
        final double z;

        Interaction(double x, double y, double z) {
            this.x = x;
            this.y = y;
            this.z = z;
        }
    }

    private final GrimReference grim;
    /** {@code playerAttackQueue}: insertion order, one per entity. */
    private final Map<Integer, Interaction> queue = new LinkedHashMap<>();
    private final Vec3 look = new Vec3();
    /** Largest reach measured so far on a hit (for the report), NaN before one. */
    double maxMeasured = Double.NaN;

    GrimReach(GrimReference grim) {
        this.grim = grim;
    }

    /** {@code onInteract}: an attack or an entity interaction. */
    void onInteract(int entityId) {
        GrimEntity entity = grim.entity(entityId);
        if (entity == null) {
            return;
        }
        if (grim.creativeOrSpectator() || grim.inVehicle() || entity.riding) {
            return;
        }
        if (queue.size() <= 10) {
            queue.put(entityId, new Interaction(grim.x, grim.y, grim.z));
        }
    }

    /** {@code tickBetterReachCheckWithAngle}: on every flying packet and transaction answer. */
    void onUpdate(long nanos) {
        for (Map.Entry<Integer, Interaction> attack : queue.entrySet()) {
            GrimEntity entity = grim.entity(attack.getKey());
            if (entity == null) {
                continue;
            }
            Interaction at = attack.getValue();
            double d = minDistance(entity, at.x, at.y, at.z);
            if (d == Double.MAX_VALUE) {
                grim.flag(nanos, "Hitboxes", "no ray hit");
            } else if (d > MAX_REACH) {
                grim.flag(nanos, "Reach", String.format(java.util.Locale.ROOT, "%.5f blocks", d));
            }
            if (d != Double.MAX_VALUE) {
                maxMeasured = Double.isNaN(maxMeasured) ? d : Math.max(maxMeasured, d);
            }
        }
        queue.clear();
    }

    /** {@code checkReach}: the nearest ray hit, {@link Double#MAX_VALUE} when every ray misses. */
    double minDistance(GrimEntity entity, double x, double y, double z) {
        boolean modern = grim.canSkipTicks();
        double margin = THRESHOLD + (modern ? 0.0D : (double) 0.1F);
        if (!grim.didLastLastMovementIncludePosition || modern) {
            margin += grim.movementThreshold();
        }
        Aabb box = entity.hitbox();
        box.minX -= margin;
        box.minY -= margin;
        box.minZ -= margin;
        box.maxX += margin;
        box.maxY += margin;
        box.maxZ += margin;
        double distance = MAX_REACH + 3.0D;
        double min = Double.MAX_VALUE;
        int dirs = grim.legacyClient() ? 1 : modern ? 3 : 2;
        double[] eyes = !modern ? EYES_1_8 : grim.protocol >= Protocols.V1_14 ? EYES_1_14 : EYES_1_9;
        for (int dir = 0; dir < dirs; dir++) {
            float yaw = dir == 0 ? grim.yaw : grim.lastYaw;
            float pitch = dir == 2 ? grim.lastPitch : grim.pitch;
            for (int trig = 0; trig < 2; trig++) {
                lookVector(trig, yaw, pitch);
                for (double eye : eyes) {
                    double eyeY = y + eye;
                    if (box.contains(x, eyeY, z)) {
                        return 0.0D;
                    }
                    double t = Intersections.rayEntryDistance(x, eyeY, z, look.x, look.y, look.z, box);
                    if (t == Intersections.MISS || t > distance) {
                        continue;
                    }
                    // The look vector is the client's, not quite unit length: the intercept lies at t times it.
                    double len = Math.sqrt(look.x * look.x + look.y * look.y + look.z * look.z);
                    min = Math.min(min, t * len);
                }
            }
        }
        return min;
    }

    private void lookVector(int trig, float yaw, float pitch) {
        if (trig == 0) {
            LookVector.vanilla(yaw, pitch, look);
        } else if (grim.legacyClient()) {
            LookVector.fastMath(yaw, pitch, look);
        } else {
            LookVector.modernFastMath(yaw, pitch, look);
        }
    }

    void reset() {
        queue.clear();
    }
}
