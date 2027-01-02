package com.rajozost.anticheat.core.check.prediction;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.movement.PlayerPhysics;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;

import java.util.function.Consumer;

/**
 * On a modern server: how far other players and mobs may have pushed the client's own since its last move ({@code
 * Entity.push}). Each does so once in a tick of its own ({@code LivingEntity.pushEntities}, whose client only pushes its
 * own player), from where that tick shows it: right after the client's player, or before it once a respawn put the
 * player behind the others in the same world. The push is given as a range, which always holds none at all: teams may
 * turn it off. Network thread.
 */
final class Pushers {

    /** More than that at once are not told apart. */
    static final int MOST = 64;
    /** So many have a place from the start. */
    private static final int USUAL = 4;
    private static final double PUSH = (double) 0.05F;
    /** Who is this near may push in the next tick. */
    private static final double NEAR = 3.0D;
    /** Further than that around its feet the client's player touches nobody's feet. */
    private static final double BESIDE = 2.0D;

    /** Who was shown near the client's player after a tick, and where. */
    private static final class Near implements Consumer<TrackedPlayer> {
        int[] ids;
        /** Min x, y, z, max x, y, z of the places each may be shown at. */
        double[] box;
        double[] halfWidth;
        double[] height;
        private final double[] place = new double[6];
        /** Whoever was near in it is among them. */
        private final double[] around = new double[6];
        /** -1 if somebody's place was not known. */
        int count;

        Near() {
            room(USUAL);
        }

        private void room(int most) {
            ids = new int[most];
            box = new double[6 * most];
            halfWidth = new double[most];
            height = new double[most];
        }

        void read(PlayerContext player, double[] way) {
            for (int i = 0; i < 6; i++) {
                around[i] = way[i] + (i < 3 ? -NEAR : NEAR);
            }
            count = walkers(player);
            while (count < 0 && ids.length < MOST) {
                room(2 * ids.length);
                count = walkers(player);
            }
            for (int k = 0; k < count; k++) {
                TrackedPlayer other = player.entities().get(ids[k]);
                other = other != null ? other : player.decoys().get(ids[k]);
                if (player.riding().unplaced(ids[k]) || other == null && !player.bodies().feet(ids[k], place)) {
                    count = -1;
                    return;
                }
                if (other != null) {
                    other.positionBox(false, place);
                }
                System.arraycopy(place, 0, box, 6 * k, 6);
                // While it changes its size the larger of both, which pushes wherever the smaller does.
                halfWidth[k] = other != null ? other.halfWidth() : player.bodies().halfWidth(ids[k]);
                height[k] = other != null ? other.height() : player.bodies().height(ids[k]);
            }
        }

        private int walkers(PlayerContext player) {
            count = player.bodies().walkers(around[0], around[1], around[2], around[3], around[4], around[5],
                    player.latency().sentSequence(), ids);
            if (player.decoys().size() > 0) {
                player.decoys().forEach(this);
            }
            return count;
        }

        /** One that only this client is shown pushes it, too. */
        @Override
        public void accept(TrackedPlayer decoy) {
            if (count < 0 || decoy.branchCount() == 0) {
                return;
            }
            decoy.positionBox(false, place);
            for (int i = 0; i < 3; i++) {
                if (place[i] > around[i + 3] || place[i + 3] < around[i]) {
                    return;
                }
            }
            if (count == ids.length) {
                count = -1;
            } else {
                ids[count++] = decoy.entityId();
            }
        }

        /** Whether somebody may have been shown in {@code way}. */
        boolean in(double[] way) {
            for (int k = 0; k < count; k++) {
                int b = 6 * k;
                if (box[b] - halfWidth[k] < way[3] && box[b + 3] + halfWidth[k] > way[0] && box[b + 1] < way[4]
                        && box[b + 4] + height[k] > way[1] && box[b + 2] - halfWidth[k] < way[5]
                        && box[b + 5] + halfWidth[k] > way[2]) {
                    return true;
                }
            }
            return count < 0;
        }

        /** Where {@code id} is in the arrays, or -1. */
        int index(int id) {
            for (int k = 0; k < count; k++) {
                if (ids[k] == id) {
                    return k;
                }
            }
            return -1;
        }

        /**
         * {@code out} also holds where {@code id} was shown. False if that is not known, and it may have been beside
         * {@code at}, {@code height} being its own.
         */
        boolean add(int id, double[] at, double height, double[] out) {
            int k = index(id);
            if (k >= 0) {
                for (int i = 0; i < 3; i++) {
                    out[i] = Math.min(out[i], box[6 * k + i]);
                    out[i + 3] = Math.max(out[i + 3], box[6 * k + i + 3]);
                }
                return true;
            }
            boolean far = false;
            for (int i = 0; i < 3; i++) {
                if (count < 0 || at[i] - BESIDE < around[i] || at[i] + BESIDE > around[i + 3]) {
                    return false;
                }
                far |= out[i] > at[i] + BESIDE || out[i + 3] < at[i] - height - 1.0D;
            }
            return far; // else it was put there at once
        }
    }

    private Near now;
    private Near last;
    private final double[] box = new double[6];

    double minX;
    double maxX;
    double minZ;
    double maxZ;
    /** Whether the way of the last tick may have led through somebody. */
    boolean passed;

    /** Whether anyone may have pushed. */
    boolean any() {
        return minX != maxX || minZ != maxZ;
    }

    /**
     * After the client's tick, whose way lies in the given box: what others may have pushed it by before that tick,
     * when it stood within {@code v} of {@code at}, or of {@code put}, where the server has put it since (or null).
     * False if it is not known.
     */
    boolean tick(PlayerContext player, double[] at, double[] put, double v, double[] way) {
        if (now == null) {
            now = new Near();
            last = new Near();
        }
        Near n = last;
        last = now;
        now = n;
        now.read(player, way);
        passed = now.in(way) || last.in(way);
        minX = 0.0D;
        maxX = 0.0D;
        minZ = 0.0D;
        maxZ = 0.0D;
        boolean known = last.count >= 0 && now.count >= 0;
        for (int k = 0; k < last.count; k++) {
            known &= pushes(last, k, now, at, put, v);
        }
        for (int k = 0; k < now.count; k++) {
            if (last.index(now.ids[k]) < 0) {
                known &= pushes(now, k, last, at, put, v);
            }
        }
        return known;
    }

    /**
     * One of {@code shown}, from there or from where the {@code other} tick showed it, as large as in either. False if
     * that is not known.
     */
    private boolean pushes(Near shown, int k, Near other, double[] at, double[] put, double v) {
        System.arraycopy(shown.box, 6 * k, box, 0, 6);
        int j = other.index(shown.ids[k]);
        double halfWidth = j < 0 ? shown.halfWidth[k] : Math.max(shown.halfWidth[k], other.halfWidth[j]);
        double height = j < 0 ? shown.height[k] : Math.max(shown.height[k], other.height[j]);
        boolean known = other.add(shown.ids[k], at, height, box);
        push(halfWidth, height, at[0], at[1], at[2], v);
        if (put != null) {
            push(halfWidth, height, put[0], put[1], put[2], v);
        }
        return known;
    }

    private void push(double halfWidth, double height, double x, double y, double z, double v) {
        double reach = halfWidth + PlayerPhysics.HALF_WIDTH + v;
        double x0 = Math.max(-reach, box[0] - x - v);
        double x1 = Math.min(reach, box[3] - x + v);
        double z0 = Math.max(-reach, box[2] - z - v);
        double z1 = Math.min(reach, box[5] - z + v);
        if (x0 > x1 || z0 > z1 || box[1] > y + PlayerPhysics.HEIGHT + v || box[4] + height < y - v) {
            return;
        }
        minX -= most(x1);
        maxX += most(-x0);
        minZ -= most(z1);
        maxZ += most(-z0);
    }

    /** The longest push along an axis on which the other is {@code d} away: d / sqrt(the longer axis), at most 1. */
    private static double most(double d) {
        return d <= 0.0D ? 0.0D : PUSH * Math.min(1.0D, Math.sqrt(d));
    }
}
