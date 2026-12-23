package com.rajozost.anticheat.core.check.crystalaura;

import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.geometry.LookVector;
import com.rajozost.anticheat.geometry.Vec3;

/**
 * The clicks of one mouse button in the running tick, and which end crystal spots they may have been meant for: the spot
 * they hit, or any the crosshair was on, a crystal there or not. A click on something else, with the crosshair off the
 * spot, would have been the same whatever the client saw there, so it says nothing about it.
 */
final class TickClicks {

    private static final int KEYS = 8;
    /** Growth of the crystal's box: the pick is at most one tick of movement and a sneak away from the look sent. */
    private static final double MARGIN = 0.4D;
    private static final double REACH = 6D;
    /** ... and for a look that is on the crystal for certain: well inside its box, within an attack's reach. */
    private static final double INSIDE = 0.1D;
    private static final double NEAR = 2.8D;

    private final long[] keys = new long[KEYS];
    private int count;
    private boolean other;

    static final class Look {
        private final Vec3 now = new Vec3();
        private final Vec3 before = new Vec3();
        private double x = Double.NaN;
        private double y;
        private double z;
        private double beforeX = Double.NaN;
        private double beforeY;
        private double beforeZ;

        /**
         * Takes the look and eye the tick ended with; the ones before stay for a client that picks with them. An idle
         * tick has those of the one before.
         */
        void tick(SelfState self, int protocol, boolean idle) {
            before.x = now.x;
            before.y = now.y;
            before.z = now.z;
            beforeX = x;
            beforeY = y;
            beforeZ = z;
            if (idle) {
                return;
            }
            LookVector.variant(Protocols.lookFormula(protocol), 0, self.yaw(), self.pitch(), now);
            x = self.baseX();
            y = self.baseY() + 1.62D;
            z = self.baseZ();
        }

        /**
         * Which looks may have been on the crystal spot above block {@code key}: 1 the one sent in this tick, 2 the one
         * before. The pick's eye is the one the last tick ended with.
         */
        int on(long key) {
            if (beforeX != beforeX) {
                return 3;
            }
            double cx = (key >> 38) + 0.5D - beforeX;
            double cy = (key << 52 >> 52) + 2D - beforeY;
            double cz = (key << 26 >> 38) + 0.5D - beforeZ;
            return (meets(cx, cy, cz, now, 1D + MARGIN, REACH) ? 1 : 0)
                    | (meets(cx, cy, cz, before, 1D + MARGIN, REACH) ? 2 : 0);
        }

        /** Both looks were on it, wherever in the tick the client picked. */
        boolean surely(long key) {
            if (beforeX != beforeX) {
                return false;
            }
            double cx = (key >> 38) + 0.5D - beforeX;
            double cy = (key << 52 >> 52) + 2D - beforeY;
            double cz = (key << 26 >> 38) + 0.5D - beforeZ;
            return meets(cx, cy, cz, now, 1D - INSIDE, NEAR) && meets(cx, cy, cz, before, 1D - INSIDE, NEAR);
        }

        /** The ray from the origin meets the box of half width {@code r} around the centre given, within {@code reach}. */
        private static boolean meets(double cx, double cy, double cz, Vec3 d, double r, double reach) {
            double from = 0D;
            double to = reach;
            for (int axis = 0; axis < 3; axis++) {
                double c = axis == 0 ? cx : axis == 1 ? cy : cz;
                double v = axis == 0 ? d.x : axis == 1 ? d.y : d.z;
                if (Math.abs(v) < 1.0E-9D) {
                    if (Math.abs(c) > r) {
                        return false;
                    }
                    continue;
                }
                double a = (c - r) / v;
                double b = (c + r) / v;
                from = Math.max(from, Math.min(a, b));
                to = Math.min(to, Math.max(a, b));
            }
            return from <= to;
        }
    }

    private final Look look;

    TickClicks(Look look) {
        this.look = look;
    }

    /** A click on something else than a crystal or a block, or on nothing. */
    void click() {
        other = true;
    }

    /** A click on the crystal above, or the top of, the block {@code key}. */
    void click(long key) {
        if (count < KEYS) {
            keys[count++] = key;
        } else {
            other = true;
        }
    }

    boolean meant(long key) {
        if (count == 0 && !other) {
            return false;
        }
        for (int i = 0; i < count; i++) {
            if (keys[i] == key) {
                return true;
            }
        }
        int on = look.on(key);
        if (on == 0 || other) {
            return on != 0;
        }
        for (int i = 0; i < count; i++) {
            // The look that hit the other spot is the one the click was made with; a hit no look explains is a module's.
            if ((look.on(keys[i]) & on) != 0) {
                return true;
            }
        }
        return false;
    }

    void clear() {
        other = false;
        count = 0;
    }
}
