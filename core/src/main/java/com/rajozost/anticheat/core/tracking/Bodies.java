package com.rajozost.anticheat.core.tracking;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.movement.PlayerPhysics;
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
    static final int SETTLE_PLAYER = 4;
    /** Up to 1.21.4 a boat is 10 ticks on its way ({@code Boat.lerpTo}). */
    private static final int SETTLE_OTHER = 11;
    /** A rider's feet are no further than this above its vehicle's box, or below it and half the rider's own height. */
    private static final double SEAT = 0.5D;
    /** Boxes no deeper in each other than this only touch. */
    private static final double TOUCH = 1.0E-5D;
    /** More than a client is ever sent in practice; beyond it no place is known to be free until the next world. */
    static final int MOST = 4096;

    private final IntObjectMap<ShownBody> bodies = new IntObjectMap<>(16);
    private ShownBody[] list = new ShownBody[16];
    private int size;
    /** Removed, but maybe still shown. */
    private int leaving;
    private boolean full;
    private final RestingBoats resting = new RestingBoats(this);
    /** What the client had answered in its last ticks. */
    private final long[] answered = new long[SETTLE_OTHER];
    private int ticks;
    private long settledPlayer = ShownBody.NOT;
    private long settledOther = ShownBody.NOT;
    /** Where the client last steered what it rides, if it {@code steers}. */
    private boolean steers;
    private double steeredX;
    private double steeredY;
    private double steeredZ;
    /** What it got off after transaction {@code leftAt}, until it has surely read that; or null. */
    private ShownBody left;
    private long leftAt;

    public Bodies() {
        Arrays.fill(answered, ShownBody.NOT);
    }

    /** An entity's spawn, or its new size, written after transaction {@code sent}. */
    public void put(int id, boolean player, double x, double y, double z, double halfWidth, double height, long sent) {
        ShownBody b = bodies.get(id);
        if (b == null) {
            if (size == MOST) {
                full = true;
                return;
            }
            b = new ShownBody(id, player);
            b.since = sent;
            b.spawned = sent;
            b.index = size;
            if (size == list.length) {
                list = Arrays.copyOf(list, size * 2);
            }
            list[size++] = b;
            bodies.put(id, b);
        } else if (b.destroyed != ShownBody.NOT) {
            b.destroyed = ShownBody.NOT;
            b.spawned = sent;
            leaving--;
            b.scale = 1.0D;
            b.vehicle = ShownBody.NONE;
        }
        b.x = x;
        b.y = y;
        b.z = z;
        b.halfWidth = halfWidth;
        b.height = height;
        b.pushes = player;
        b.quick = player;
        noBoat(b);
        b.at(x, y, z, sent);
    }

    /** {@link ConnectionEvents#serverEntityBoat}. */
    public void boat(int id, double halfWidth) {
        ShownBody b = bodies.get(id);
        if (b != null && b.solid == 0.0D) {
            b.solid = halfWidth;
            resting.boats++;
        }
    }

    private void noBoat(ShownBody b) {
        if (b.solid > 0.0D) {
            b.solid = 0.0D;
            resting.boats--;
        }
    }

    /** The boats the client surely shows at rest, where the server has them. */
    public SolidBoxes restingBoats() {
        return resting;
    }

    /** Whether one of those stands in the box of a player with its feet there, by more than {@code slack}. */
    public boolean inBoat(double x, double y, double z, double slack) {
        double half = PlayerPhysics.HALF_WIDTH - slack - TOUCH;
        for (int i = 0; resting.boats > 0 && i < size; i++) {
            ShownBody b = list[i];
            if (b.solid > 0.0D && Math.abs(b.x - x) < b.solid + half && Math.abs(b.z - z) < b.solid + half
                    && b.y + b.height > y + slack + TOUCH && b.y < y + PlayerPhysics.HEIGHT && rests(b)) {
                return true;
            }
        }
        return false;
    }

    boolean rests(ShownBody b) {
        return b.rests(settledOther);
    }

    ShownBody at(int index) {
        return list[index];
    }

    /**
     * The client's own player got off {@code id} (-1: off none) after transaction {@code sent}, or on another: until it is
     * sent somewhere it is where the client steered it.
     */
    public void left(int id, long sent) {
        ShownBody b = bodies.get(id);
        left = b;
        leftAt = sent;
        if (b != null) {
            b.changed = ShownBody.UNKNOWN_PLACE;
            if (steers) {
                b.onlyAt(steeredX, steeredY, steeredZ); // the client that steers it heeds no place it is sent
            }
        }
        steers = false;
    }

    /** It got off {@code id}, which it steered without a word of where: that may be anywhere until it is sent somewhere. */
    public void astray(int id) {
        ShownBody b = bodies.get(id);
        if (b != null) {
            b.anywhere();
        }
    }

    /** The client, which has answered {@code acked}, steered its vehicle there: also the one it does not know it has left. */
    public void steered(double x, double y, double z, long acked) {
        if (left != null && acked <= leftAt) {
            left.shown(x, y, z);
            return;
        }
        left = null;
        steers = true;
        steeredX = x;
        steeredY = y;
        steeredZ = z;
    }

    /** A piston moved there: the client pushes the boats beside it itself, before the server tells where they went. */
    public void piston(int x, int y, int z) {
        for (int i = 0; resting.boats > 0 && i < size; i++) {
            ShownBody b = list[i];
            if (b.solid > 0.0D && Math.abs(b.x - x) < Boats.PISTON_REACH && Math.abs(b.y - y) < Boats.PISTON_REACH
                    && Math.abs(b.z - z) < Boats.PISTON_REACH) {
                b.changed = ShownBody.UNKNOWN_PLACE;
            }
        }
    }

    /** {@link ConnectionEvents#serverEntityPushes}. {@code quick}: the client shows a mob's moves in three ticks. */
    public void onlyPushes(int id, boolean quick) {
        ShownBody b = bodies.get(id);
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
        ShownBody b = bodies.get(id);
        if (b == null) {
            return false;
        }
        for (int i = 0; i < 3; i++) {
            out[i] = Math.min(b.box[i], b.box[i + 6]) + (i == 1 ? ShownBody.MARGIN : b.leastHalf);
            out[i + 3] = Math.max(b.box[i + 3], b.box[i + 9]) - (i == 1 ? b.leastHeight : b.leastHalf);
        }
        return true;
    }

    /** Half the width of one of the {@link #walkers}, the most it had. */
    public double halfWidth(int id) {
        return bodies.get(id).mostHalf;
    }

    /** The height of one of the {@link #walkers}, the most it had: a boat only pushes who is no higher than its feet. */
    public double height(int id) {
        ShownBody b = bodies.get(id);
        return b.solid > 0.0D ? 0.0D : b.mostHeight;
    }

    public boolean has(int id) {
        return bodies.get(id) != null;
    }

    /** Where the server has it now: x, y, z into {@code out}. False if it is not followed. */
    public boolean place(int id, double[] out) {
        ShownBody b = bodies.get(id);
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
        ShownBody b = bodies.get(id);
        if (b != null && scale > 0.0D) {
            b.scale = scale;
            b.at(b.x, b.y, b.z, sent);
        }
    }

    /** {@link ConnectionEvents#serverEntityDelta}. */
    public void moved(int id, int dx, int dy, int dz, long sent) {
        ShownBody b = bodies.get(id);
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
        ShownBody b = bodies.get(id);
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
            b.changed = ShownBody.UNKNOWN_PLACE;
        }
    }

    /** It rides {@code vehicle} from now on, or nothing (-1): no place is sent for a rider. */
    public void rides(int id, int vehicle, long sent) {
        ShownBody b = bodies.get(id);
        if (b == null || b.vehicle == vehicle) {
            return;
        }
        settle(b, sent);
        b.vehicle = vehicle;
        for (ShownBody on = vehicle(b); on != null; on = vehicle(on)) {
            if (on == b) {
                b.vehicle = ShownBody.NONE; // the client does not let it on either (Entity.startRiding)
            }
        }
        b.since = sent;
        b.changed = b.vehicle == ShownBody.NONE ? ShownBody.UNKNOWN_PLACE : sent;
    }

    /** What {@code b} rides, null if nothing or not followed. */
    private ShownBody vehicle(ShownBody b) {
        return b.vehicle == ShownBody.NONE ? null : bodies.get(b.vehicle);
    }

    /** Whether it does no more than push from where it is known to be: on its feet, or a mob on what is followed. */
    private boolean walks(ShownBody b) {
        return b.pushes && (b.vehicle == ShownBody.NONE || !b.player && bodies.get(b.vehicle) != null);
    }

    /**
     * The box around every place the client, which has answered {@code acked}, may show a mob at, for a hit on it. Null
     * if it may not show it, or if this is none of the {@link #walkers}, or a player ({@link EntityTracker}).
     */
    public PickTarget mob(int id, long acked, long sent) {
        ShownBody b = bodies.get(id);
        if (b == null || b.player || !b.pushes || b.vehicle != ShownBody.NONE || acked <= b.spawned
                || b.destroyed != ShownBody.NOT && acked > b.destroyed) {
            return null;
        }
        settle(b, sent);
        picked.body = b;
        return picked;
    }

    /** {@link #mob}: one branch, which no place is outside of. */
    private static final class Picked implements PickTarget {
        private ShownBody body;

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
        ShownBody b = bodies.get(id);
        if (b != null && b.destroyed == ShownBody.NOT) {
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
            ShownBody b = list[i];
            if (b.destroyed != ShownBody.NOT && settledPlayer > b.destroyed) {
                remove(b);
                i--;
            }
        }
    }

    private void settle(ShownBody b, long sent) {
        ShownBody on = vehicle(b);
        if (on != null) {
            settle(on, sent);
            b.sits(on.box, settledOther, SEAT);
        } else if (b.vehicle == ShownBody.NONE) {
            b.settle(b.quick ? settledPlayer : settledOther, sent);
        }
    }

    private void remove(ShownBody b) {
        leaving--;
        noBoat(b);
        bodies.remove(b.id);
        list[b.index] = list[--size];
        list[b.index].index = b.index;
        list[size] = null;
    }

    /**
     * Whether no entity can have been shown in the box in the ticks since the last call for a tick, not counting those
     * that only push ({@link #walkers}), nor the {@link #restingBoats} that lie below {@code top}.
     */
    public boolean free(double minX, double minY, double minZ, double maxX, double maxY, double maxZ, double top,
                        long sent) {
        if (full) {
            return false;
        }
        for (int i = 0; i < size; i++) {
            ShownBody b = list[i];
            if (!walks(b) && !(b.y < top && rests(b)) && in(b, minX, minY, minZ, maxX, maxY, maxZ, sent)) {
                return false;
            }
        }
        return true;
    }

    /** Whether nothing but {@code vehicle} and those who ride it can have been shown in the box, not even one that rests. */
    public boolean freeBut(int vehicle, double minX, double minY, double minZ, double maxX, double maxY, double maxZ,
                           long sent) {
        for (int i = 0; i < size; i++) {
            ShownBody b = list[i];
            if (b.id != vehicle && b.vehicle != vehicle && in(b, minX, minY, minZ, maxX, maxY, maxZ, sent)) {
                return false;
            }
        }
        return !full;
    }

    /**
     * How many that only push, or boats at rest can have been shown there, in {@code ids}; -1 if there is
     * no room.
     */
    public int walkers(double minX, double minY, double minZ, double maxX, double maxY, double maxZ, long sent,
                       int[] ids) {
        int n = 0;
        for (int i = 0; i < size; i++) {
            ShownBody b = list[i];
            if ((walks(b) || rests(b)) && in(b, minX, minY, minZ, maxX, maxY, maxZ, sent)) {
                if (n == ids.length) {
                    return -1;
                }
                ids[n++] = b.id;
            }
        }
        return n;
    }

    private boolean in(ShownBody b, double minX, double minY, double minZ, double maxX, double maxY, double maxZ,
                       long sent) {
        if (!near(b, minX, minY, minZ, maxX, maxY, maxZ)) {
            return false;
        }
        settle(b, sent);
        return b.overlaps(minX, minY, minZ, maxX, maxY, maxZ);
    }

    /** Whether {@link #settle} may leave it in the box: at one of its places, or on its vehicle at one of those. */
    private boolean near(ShownBody b, double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        ShownBody on = vehicle(b);
        double half = b.mostHalf;
        return b.overlaps(minX, minY, minZ, maxX, maxY, maxZ) || on != null && near(on, minX - half,
                minY - SEAT - b.mostHeight, minZ - half, maxX + half, maxY + SEAT + b.mostHeight, maxZ + half);
    }

    /** What a trace started now needs of those that are no players, whose spawns say the same. */
    public void write(ConnectionEvents out, long now, EntityTracker players) {
        for (int i = 0; i < size; i++) {
            ShownBody b = list[i];
            if (b.destroyed != ShownBody.NOT || players.get(b.id) != null) {
                continue;
            }
            out.serverEntityBody(now, b.id, b.x, b.y, b.z, b.halfWidth, b.height);
            if (b.pushes) {
                out.serverEntityPushes(now, b.id);
            }
            if (b.solid > 0.0D) {
                out.serverEntityBoat(now, b.id, b.solid);
            }
            if (b.scale != 1.0D) {
                out.serverEntityAttribute(now, b.id, ConnectionEvents.ATTRIBUTE_SCALE, b.scale);
            }
            if (b.vehicle != ShownBody.NONE) {
                out.serverAttachEntity(now, b.id, b.vehicle);
            }
        }
    }

    public int size() {
        return size;
    }
}
