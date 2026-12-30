package com.rajozost.anticheat.core.tracking;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.util.IntObjectMap;
import com.rajozost.anticheat.geometry.Aabb;

import java.util.Arrays;

/**
 * Where a client of a modern server may show the entities that push its own player or stand in its way: every living
 * entity but armor stands ({@code LivingEntity.pushEntities} runs on the client for each of them, and there it finds the
 * client's own player alone), boats, and what others ride. Each is a box around every place it may be shown at: the ones
 * it was sent to that the client has not surely reached, and what lies between.
 *
 * <p>Network thread only. An update costs a look-up, a tick one comparison for each entity in the client's sight.
 */
public final class Bodies {

    /**
     * Ticks after which no push of an entity from before it stood where the server put it is left in the player's motion:
     * others are 3 ticks on their way ({@code InterpolationHandler}), and a push moves the player in the next.
     */
    private static final int SETTLE_PLAYER = 4;
    /** Up to 1.21.4 a boat is 10 ticks on its way ({@code Boat.lerpTo}). */
    private static final int SETTLE_OTHER = 11;
    /**
     * The share of its way that one sent to a new place in every tick has left after those ticks (each takes a third of
     * the way, or a tenth): the client shows it that far behind, which is blocks after a far move.
     */
    private static final double LEFT_PLAYER = 8.0D / 27.0D;
    private static final double LEFT_OTHER = Math.pow(0.9D, 10.0D);
    /** Rounding. */
    private static final double MARGIN = 1.0D / 64.0D;
    /** A rider sits this close to its vehicle's middle, and is put down as far from it. */
    private static final double SEAT = 2.0D;
    /** More than a client is ever sent in practice; beyond it no place is known to be free until the next world. */
    static final int MOST = 4096;
    private static final int NONE = -1;
    private static final long NOT = Long.MIN_VALUE;
    /** Where it is on its way to is not known before it is sent anywhere again. */
    private static final long UNKNOWN_PLACE = Long.MAX_VALUE;

    private static final class Body {
        final int id;
        final boolean player;
        /** It only pushes, as a player does. */
        boolean pushes;
        /** It is on its way for {@link #SETTLE_PLAYER} ticks at most. */
        boolean quick;
        /** Half the width and the height, with its scale and {@link #MARGIN}: the least and the most it ever had. */
        double leastHalf = Double.POSITIVE_INFINITY;
        double mostHalf;
        double leastHeight = Double.POSITIVE_INFINITY;
        double mostHeight;
        /** Index in {@link #list}. */
        int index;
        double x;
        double y;
        double z;
        double halfWidth;
        double height;
        double scale = 1.0D;
        int vehicle = NONE;
        /**
         * Min x, y, z, max x, y, z of its places since {@link #since}, then of where it may have been shown before that:
         * it is shown somewhere between.
         */
        final double[] box = new double[12];
        /** The transaction last sent when the first box began. */
        long since;
        /** And when it was last sent to where it is now, or {@link #UNKNOWN_PLACE}. */
        long changed;
        /** The transaction last sent before its spawn. */
        long spawned;
        long destroyed = NOT;

        Body(int id, boolean player) {
            this.id = id;
            this.player = player;
            this.pushes = player;
            this.quick = player;
            clear(box, 0);
            clear(box, 6);
        }

        /** Written after transaction {@code sent}: the client may show it at a place, as large as it is now. */
        void at(double px, double py, double pz, long sent) {
            changed = sent;
            double half = halfWidth * scale + MARGIN;
            double top = height * scale + MARGIN;
            leastHalf = Math.min(leastHalf, half);
            mostHalf = Math.max(mostHalf, half);
            leastHeight = Math.min(leastHeight, top);
            mostHeight = Math.max(mostHeight, top);
            box[0] = Math.min(box[0], px - half);
            box[1] = Math.min(box[1], py - MARGIN);
            box[2] = Math.min(box[2], pz - half);
            box[3] = Math.max(box[3], px + half);
            box[4] = Math.max(box[4], py + top);
            box[5] = Math.max(box[5], pz + half);
        }

        /**
         * Once the client surely shows it at its place the boxes are that one, and they start over once the client has
         * surely been on its way to the newer one's places for long enough.
         */
        void settle(long settled, long sent) {
            if (settled > changed) {
                // It got there.
                clear(box, 0);
                at(x, y, z, changed);
                System.arraycopy(box, 0, box, 6, 6);
                since = sent;
            } else if (settled > since) {
                double left = quick ? LEFT_PLAYER : LEFT_OTHER;
                for (int i = 0; i < 6; i++) {
                    double behind = box[i + 6] - box[i];
                    box[i + 6] = box[i] + left * (i < 3 ? Math.min(0.0D, behind) : Math.max(0.0D, behind));
                }
                clear(box, 0);
                at(x, y, z, changed);
                since = sent;
            }
        }

        boolean overlaps(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
            double[] b = box;
            return (maxX > b[0] || maxX > b[6]) && (minX < b[3] || minX < b[9])
                    && (maxZ > b[2] || maxZ > b[8]) && (minZ < b[5] || minZ < b[11])
                    && (maxY > b[1] || maxY > b[7]) && (minY < b[4] || minY < b[10]);
        }

        private static void clear(double[] box, int from) {
            Arrays.fill(box, from, from + 3, Double.POSITIVE_INFINITY);
            Arrays.fill(box, from + 3, from + 6, Double.NEGATIVE_INFINITY);
        }
    }

    private final IntObjectMap<Body> bodies = new IntObjectMap<>(16);
    private Body[] list = new Body[16];
    private int size;
    /** Removed, but maybe still shown. */
    private int leaving;
    private boolean full;
    /** What the client had answered in its last ticks. */
    private final long[] answered = new long[SETTLE_OTHER];
    private int ticks;
    private long settledPlayer = NOT;
    private long settledOther = NOT;

    public Bodies() {
        Arrays.fill(answered, NOT);
    }

    /** An entity's spawn, or its new size, written after transaction {@code sent}. */
    public void put(int id, boolean player, double x, double y, double z, double halfWidth, double height, long sent) {
        Body b = bodies.get(id);
        if (b == null) {
            if (size == MOST) {
                full = true;
                return;
            }
            b = new Body(id, player);
            b.since = sent;
            b.spawned = sent;
            b.index = size;
            if (size == list.length) {
                list = Arrays.copyOf(list, size * 2);
            }
            list[size++] = b;
            bodies.put(id, b);
        } else if (b.destroyed != NOT) {
            b.destroyed = NOT;
            b.spawned = sent;
            leaving--;
            b.scale = 1.0D;
            b.vehicle = NONE;
        }
        b.x = x;
        b.y = y;
        b.z = z;
        b.halfWidth = halfWidth;
        b.height = height;
        b.pushes = player;
        b.quick = player;
        b.at(x, y, z, sent);
    }

    /** {@link ConnectionEvents#serverEntityPushes}. {@code quick}: the client shows a mob's moves in three ticks. */
    public void onlyPushes(int id, boolean quick) {
        Body b = bodies.get(id);
        if (b != null) {
            b.pushes = true;
            b.quick = quick;
        }
    }

    /**
     * Where the feet of one of the {@link #walkers} may be shown: min x, y, z, max x, y, z into {@code out}. False if it
     * is not followed.
     */
    public boolean feet(int id, double[] out) {
        Body b = bodies.get(id);
        if (b == null) {
            return false;
        }
        for (int i = 0; i < 3; i++) {
            out[i] = Math.min(b.box[i], b.box[i + 6]) + (i == 1 ? MARGIN : b.leastHalf);
            out[i + 3] = Math.max(b.box[i + 3], b.box[i + 9]) - (i == 1 ? b.leastHeight : b.leastHalf);
        }
        return true;
    }

    /** Half the width of one of the {@link #walkers}, the most it had. */
    public double halfWidth(int id) {
        return bodies.get(id).mostHalf;
    }

    /** The height of one of the {@link #walkers}, the most it had. */
    public double height(int id) {
        return bodies.get(id).mostHeight;
    }

    public boolean has(int id) {
        return bodies.get(id) != null;
    }

    /** Where the server has it now: x, y, z into {@code out}. False if it is not followed. */
    public boolean place(int id, double[] out) {
        Body b = bodies.get(id);
        if (b == null) {
            return false;
        }
        out[0] = b.x;
        out[1] = b.y;
        out[2] = b.z;
        return true;
    }

    /** {@code generic.scale}: its size at once when the client reads it. */
    public void scale(int id, double scale, long sent) {
        Body b = bodies.get(id);
        if (b != null && scale > 0.0D) {
            b.scale = scale;
            b.at(b.x, b.y, b.z, sent);
        }
    }

    /** {@link ConnectionEvents#serverEntityDelta}. */
    public void moved(int id, int dx, int dy, int dz, long sent) {
        Body b = bodies.get(id);
        if (b != null) {
            settle(b, sent);
            b.x = step(b.x, dx);
            b.y = step(b.y, dy);
            b.z = step(b.z, dz);
            b.at(b.x, b.y, b.z, sent);
        }
    }

    private static double step(double at, int delta) {
        return delta == 0 ? at : (Math.round(at * 4096.0D) + delta) / 4096.0D;
    }

    /** {@link ConnectionEvents#serverEntityPosition}. */
    public void placed(int id, double x, double y, double z, boolean base, long sent) {
        Body b = bodies.get(id);
        if (b == null) {
            return;
        }
        settle(b, sent);
        b.at(x, y, z, sent);
        if (base) {
            b.x = x;
            b.y = y;
            b.z = z;
        } else {
            b.changed = UNKNOWN_PLACE;
        }
    }

    /** It rides {@code vehicle} from now on, or nothing (-1): no place is sent for a rider. */
    public void rides(int id, int vehicle) {
        Body b = bodies.get(id);
        if (b == null || b.vehicle == vehicle) {
            return;
        }
        Body from = b.vehicle == NONE ? null : bodies.get(b.vehicle);
        if (from != null) {
            // Put down beside its vehicle, wherever that is shown.
            for (int i = 0; i < 12; i += 6) {
                if (from.box[i] <= from.box[i + 3]) {
                    seat(b, from.box, i);
                }
            }
        }
        b.vehicle = vehicle;
        b.changed = UNKNOWN_PLACE;
    }

    /** {@code b} may be on or beside a vehicle that {@code box} holds. */
    private static void seat(Body b, double[] box, int i) {
        double top = b.height * b.scale + SEAT;
        b.box[0] = Math.min(b.box[0], box[i] - SEAT);
        b.box[1] = Math.min(b.box[1], box[i + 1] - SEAT);
        b.box[2] = Math.min(b.box[2], box[i + 2] - SEAT);
        b.box[3] = Math.max(b.box[3], box[i + 3] + SEAT);
        b.box[4] = Math.max(b.box[4], box[i + 4] + top);
        b.box[5] = Math.max(b.box[5], box[i + 5] + SEAT);
    }

    /**
     * The box around every place the client, which has answered {@code acked}, may show a mob at, for a hit on it. Null
     * if it may not show it, or if this is none of the {@link #walkers}, or a player ({@link EntityTracker}).
     */
    public PickTarget mob(int id, long acked, long sent) {
        Body b = bodies.get(id);
        if (b == null || b.player || !b.pushes || b.vehicle != NONE || acked <= b.spawned
                || b.destroyed != NOT && acked > b.destroyed) {
            return null;
        }
        settle(b, sent);
        picked.body = b;
        return picked;
    }

    /** {@link #mob}: one branch, which no place is outside of. */
    private static final class Picked implements PickTarget {
        private Body body;

        @Override
        public int branchCount() {
            return 1;
        }

        @Override
        public Aabb branchBox(int index, Aabb out) {
            double[] b = body.box;
            return out.set(Math.min(b[0], b[6]), Math.min(b[1], b[7]), Math.min(b[2], b[8]), Math.max(b[3], b[9]),
                    Math.max(b[4], b[10]), Math.max(b[5], b[11]));
        }

        @Override
        public double branchRadius(int index) {
            return 0.0D;
        }

        @Override
        public boolean lowResolution() {
            return false;
        }
    }

    private final Picked picked = new Picked();

    /** Removed after transaction {@code sent}: the client may show it until it has read that. */
    public void destroyed(int id, long sent) {
        Body b = bodies.get(id);
        if (b != null && b.destroyed == NOT) {
            b.destroyed = sent;
            leaving++;
        }
    }

    /** The client's world is a new one once it reads what was written after transaction {@code sent}. */
    public void newWorld(long sent) {
        for (int i = 0; i < size; i++) {
            destroyed(list[i].id, sent);
        }
        full = false;
    }

    /** A tick of the client begins, which had answered {@code acked}. */
    public void tick(long acked) {
        settledOther = answered[ticks];
        settledPlayer = answered[(ticks + SETTLE_OTHER - SETTLE_PLAYER) % SETTLE_OTHER];
        answered[ticks] = acked;
        ticks = (ticks + 1) % SETTLE_OTHER;
        for (int i = 0; leaving > 0 && i < size; i++) {
            Body b = list[i];
            if (b.destroyed != NOT && settledPlayer > b.destroyed) {
                remove(b);
                i--;
            }
        }
    }

    private void settle(Body b, long sent) {
        b.settle(b.quick ? settledPlayer : settledOther, sent);
    }

    private void remove(Body b) {
        leaving--;
        bodies.remove(b.id);
        list[b.index] = list[--size];
        list[b.index].index = b.index;
        list[size] = null;
    }

    /**
     * Whether no entity can have been shown in the box in the ticks since the last call for a tick, not counting those
     * that only push, on their own feet ({@link #walkers}).
     */
    public boolean free(double minX, double minY, double minZ, double maxX, double maxY, double maxZ, long sent) {
        if (full) {
            return false;
        }
        for (int i = 0; i < size; i++) {
            Body b = list[i];
            if (b.vehicle != NONE && carried(b, minX, minY, minZ, maxX, maxY, maxZ)
                    || !(b.pushes && b.vehicle == NONE) && in(b, minX, minY, minZ, maxX, maxY, maxZ, sent)) {
                return false;
            }
        }
        return true;
    }

    /** How many that only push, on their own feet, can have been shown there, in {@code ids}; -1 if there is no room. */
    public int walkers(double minX, double minY, double minZ, double maxX, double maxY, double maxZ, long sent,
                       int[] ids) {
        int n = 0;
        for (int i = 0; i < size; i++) {
            Body b = list[i];
            if (b.pushes && b.vehicle == NONE && in(b, minX, minY, minZ, maxX, maxY, maxZ, sent)) {
                if (n == ids.length) {
                    return -1;
                }
                ids[n++] = b.id;
            }
        }
        return n;
    }

    private boolean in(Body b, double minX, double minY, double minZ, double maxX, double maxY, double maxZ,
                       long sent) {
        if (!b.overlaps(minX, minY, minZ, maxX, maxY, maxZ)) {
            return false;
        }
        settle(b, sent);
        return b.overlaps(minX, minY, minZ, maxX, maxY, maxZ);
    }

    /** Whether a rider may be in the box where its vehicle is shown. */
    private boolean carried(Body b, double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        double top = b.height * b.scale + SEAT;
        Body on = bodies.get(b.vehicle);
        for (int deep = 0; on != null && deep < 4; deep++) {
            if (on.overlaps(minX - SEAT, minY - top, minZ - SEAT, maxX + SEAT, maxY + SEAT, maxZ + SEAT)) {
                return true;
            }
            on = on.vehicle == NONE ? null : bodies.get(on.vehicle);
        }
        return false;
    }

    /** What a trace started now needs of those that are no players, whose spawns say the same. */
    public void write(ConnectionEvents out, long now, EntityTracker players) {
        for (int i = 0; i < size; i++) {
            Body b = list[i];
            if (b.destroyed != NOT || players.get(b.id) != null) {
                continue;
            }
            out.serverEntityBody(now, b.id, b.x, b.y, b.z, b.halfWidth, b.height);
            if (b.pushes) {
                out.serverEntityPushes(now, b.id);
            }
            if (b.scale != 1.0D) {
                out.serverEntityAttribute(now, b.id, ConnectionEvents.ATTRIBUTE_SCALE, b.scale);
            }
            if (b.vehicle != NONE) {
                out.serverAttachEntity(now, b.id, b.vehicle);
            }
        }
    }

    public int size() {
        return size;
    }
}
