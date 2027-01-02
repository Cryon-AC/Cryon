package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.tracking.MobSizes;
import com.rajozost.anticheat.core.version.Protocols;

/**
 * An entity as the server told a client of it, positions in 1/32 of a block, and the box the client may show it in: every
 * position since the last one it has certainly walked to ({@link SeenState#epoch}). A fixed size, however late the client is.
 */
public final class SeenEntity {

    static final int PLAYER = -1;
    /** Mobs have their type, 0-255. */
    static final int HANGING = -2;
    static final int FIREBALL = -3;
    static final int BOAT = -4;

    private static final int GROWN = Integer.MIN_VALUE;
    /** A teleport this near to the shown position leaves it there (in blocks; half of it in height). */
    private static final double NEAR = 0.03125D;

    final int id;
    final int kind;
    int x;
    int y;
    int z;
    int flags;
    boolean rides;
    private int size = GROWN;
    private boolean baby;
    /** A picture: its width, height and facing. */
    int width;
    int height;
    int facing;
    private boolean teleported;
    private long epoch;
    /** Min x, y, z, max x, y, z: of the epoch before {@link #epoch}, then of {@link #epoch}. */
    private final int[] box = new int[12];

    SeenEntity(int id, int kind, int x, int y, int z, long epoch) {
        this.id = id;
        this.kind = kind;
        this.x = x;
        this.y = y;
        this.z = z;
        this.epoch = epoch;
        point(0);
        point(6);
    }

    public boolean player() {
        return kind == PLAYER;
    }

    /** Its {@code S0F} type, or below 0. */
    public int mobType() {
        return kind;
    }

    /** Whether the client moves it by its velocity, which is worth recording then. */
    public boolean keepsMotion(int protocol) {
        return kind == FIREBALL || kind == BOAT || kind >= 0 && Protocols.legacy(protocol);
    }

    /** Horizontally, from the server's position. */
    public double distanceSq(double px, double pz) {
        double dx = x / 32.0D - px;
        double dz = z / 32.0D - pz;
        return dx * dx + dz * dz;
    }

    void moved(int toX, int toY, int toZ, boolean teleport, long now) {
        settle(now);
        x = toX;
        y = toY;
        z = toZ;
        teleported = teleport;
        grow(0, x);
        grow(1, y);
        grow(2, z);
    }

    void slimeSize(int value) {
        size = value;
    }

    void baby(boolean value) {
        baby = value;
    }

    /** What is older than the epoch before {@code now} is walked to: only the last position of it still counts. */
    private void settle(long now) {
        if (now == epoch) {
            return;
        }
        if (now == epoch + 1L) {
            System.arraycopy(box, 6, box, 0, 6);
        } else {
            point(0);
        }
        point(6);
        epoch = now;
    }

    private void point(int at) {
        box[at] = box[at + 3] = x;
        box[at + 1] = box[at + 4] = y;
        box[at + 2] = box[at + 5] = z;
    }

    private void grow(int axis, int value) {
        box[6 + axis] = Math.min(box[6 + axis], value);
        box[9 + axis] = Math.max(box[9 + axis], value);
    }

    /** Its records at the start of a trace. */
    void write(ConnectionEvents w, long nanos, long now) {
        if (kind == HANGING) {
            w.serverSpawnHanging(nanos, id, width, height, x, y, z, facing);
            return;
        }
        if (kind == PLAYER) {
            w.serverSpawnPlayer(nanos, id, x, y, z);
        } else if (kind >= 0) {
            w.serverSpawnMob(nanos, id, kind, x, y, z);
            if (MobSizes.slime(kind) && size != GROWN) {
                w.serverSlimeSize(nanos, id, size);
            } else if (baby) {
                w.serverMobBaby(nanos, id, true);
            }
        } else {
            return;
        }
        settle(now);
        double xz = teleported ? NEAR : 0.0D;
        double up = teleported ? NEAR / 2.0D : 0.0D;
        w.traceEntityView(nanos, id, low(0) - xz, low(1) - up, low(2) - xz, high(0) + xz, high(1) + up, high(2) + xz);
        if (flags != 0) {
            w.serverEntityFlags(nanos, id, flags);
        }
        if (rides) {
            w.serverAttachEntity(nanos, id, 0);
        }
    }

    private double low(int axis) {
        return Math.min(box[axis], box[axis + 6]) / 32.0D;
    }

    private double high(int axis) {
        return Math.max(box[axis + 3], box[axis + 9]) / 32.0D;
    }
}
