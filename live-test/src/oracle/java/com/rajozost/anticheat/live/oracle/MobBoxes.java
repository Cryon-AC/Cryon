package com.rajozost.anticheat.live.oracle;

import com.rajozost.anticheat.core.tracking.MobSizes;

import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The boxes vanilla's own mobs had on the client, against {@link MobSizes}: none may be larger, and the largest kind of
 * every type must be exactly as large, so no number is too small (false flags) or larger than needed.
 */
final class MobBoxes {

    /** Rounding of a position plus half a width. */
    private static final double ROUNDING = 1.0e-9D;

    private final int protocol;
    /** By type: the furthest reach from the position before and after its first update, and the greatest height. */
    private final Map<Integer, double[]> largest = new TreeMap<>();

    MobBoxes(int protocol) {
        this.protocol = protocol;
    }

    /** One box, relative to the mob's position; {@code moved}: the client has set its position since the spawn. */
    void add(MobVariant kind, boolean moved, double minX, double minY, double minZ, double maxX, double maxY,
             double maxZ) {
        double[] most = largest.computeIfAbsent(kind.type, t -> new double[3]);
        double reach = Math.max(Math.max(-minX, maxX), Math.max(-minZ, maxZ));
        int at = moved ? 1 : 0;
        most[at] = Math.max(most[at], reach);
        most[2] = Math.max(most[2], maxY - minY);
        if (MobSizes.tracked(kind.type, protocol)) {
            double half = moved ? MobSizes.halfWidth(kind.type, protocol)
                    : MobSizes.spawnHalfWidth(kind.type, protocol);
            double height = MobSizes.height(kind.type, protocol);
            assertTrue(reach <= half + ROUNDING, kind + (moved ? "" : ", not moved yet") + ": reaches " + reach
                    + " from its position, MobSizes says " + half);
            assertTrue(maxY - minY <= height + ROUNDING, kind + ": " + (maxY - minY) + " high, MobSizes says " + height);
        }
    }

    /** Every tracked type was seen as large as {@link MobSizes} says; the rest are {@code untracked}. */
    void check(String untracked) {
        StringBuilder rest = new StringBuilder();
        for (Map.Entry<Integer, double[]> e : largest.entrySet()) {
            int type = e.getKey();
            double[] most = e.getValue();
            if (!MobSizes.tracked(type, protocol)) {
                rest.append(rest.length() == 0 ? "" : " ").append(type);
                continue;
            }
            assertEquals(MobSizes.spawnHalfWidth(type, protocol), most[0], ROUNDING, type + ": half width at the spawn");
            assertEquals(MobSizes.halfWidth(type, protocol), most[1], ROUNDING, type + ": half width");
            assertEquals(MobSizes.height(type, protocol), most[2], ROUNDING, type + ": height");
        }
        assertEquals(untracked, rest.toString(), "types without a size");
    }
}
