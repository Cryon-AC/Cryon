package com.rajozost.anticheat.core.tracking;

/**
 * The updates of one tracked entity that some branch has not applied yet, in wire order, indexed by absolute update
 * number modulo the (power of two) length.
 */
final class UpdateQueue {

    static final byte KIND_MOVE = 0;
    static final byte KIND_TELEPORT = 1;
    /** A rotation-only packet ({@code S16}, its own event from 2026-12-22; older traces carry it as a move of 0). */
    static final byte KIND_ROTATION = 2;
    /**
     * The rotation-only packet ViaVersion 5.13+ may add right after a teleport to a 1.9-1.14.4 client
     * ({@link UpdateRules#teleportMayAddRotation}): both the client that got it and the one that did not are kept.
     */
    static final byte KIND_MAYBE_ROTATION = 3;
    /** The first teleport after the client put the entity off a vehicle no model follows ({@link TrackedPlayer#onPutOff}). */
    static final byte KIND_PLACED = 4;
    /**
     * How far from that teleport the client may show it when it handles it: both that vehicle and the teleport's place
     * are in view, so more than any two such places are apart. Not a margin: gone after 3 interpolation steps.
     */
    static final double PUT_OFF_RADIUS = 1024.0D;
    /** Ticks ViaVersion gives a move or a position sync of an older server ({@code EntityPacketRewriter26_3}). */
    static final float VIA_TICKS = 3.0F;
    /** In {@link #ticks}: the update after it is of the same packet, so the client handles both at once. */
    static final int MORE = 0x80;
    /** In {@link #ticks}: the first step of a packet that starts at once ({@link #onStartsAtOnce}). */
    static final int AT_ONCE = 0x40;
    /** A server states no more than the ticks between two updates. */
    static final int TICKS = 0x3F;
    private static final int CAPACITY = 256;
    /** Most entities have a few updates queued: the arrays double up to {@link #CAPACITY} only when one needs it. */
    private static final int INITIAL_CAPACITY = 16;

    /** How the viewer's release applies updates. */
    UpdateRules rules = UpdateRules.V1_8;
    byte[] kinds = new byte[INITIAL_CAPACITY];
    double[] x = new double[INITIAL_CAPACITY];
    double[] y = new double[INITIAL_CAPACITY];
    double[] z = new double[INITIAL_CAPACITY];
    long[] seqBefore = new long[INITIAL_CAPACITY];
    /**
     * The ticks a 26.3+ server gave each update ({@link #onStep}), or'd with {@link #MORE} and {@link #AT_ONCE}; null
     * before any did.
     */
    byte[] ticks;
    private int mask = INITIAL_CAPACITY - 1;
    /** Lowest retained absolute index. */
    long head;
    /** Next absolute index. */
    long tail;
    /** {@link #onStep}: what the next update of this entity says of itself. */
    private byte nextTicks;
    private boolean nextAtOnce;

    /** No room for another update: the client is far behind. */
    boolean full() {
        return tail - head == CAPACITY;
    }

    /** Queues an update ({@link #full} is false); {@code queued}: the viewer walks a queue of steps. */
    void add(byte kind, double x, double y, double z, long seq, boolean queued) {
        byte step = queued ? nextTicks : 0;
        nextTicks = 0;
        if (step != 0 && ticks == null) {
            ticks = new byte[kinds.length];
        }
        if (tail - head == kinds.length) {
            grow();
        }
        int slot = slot(tail);
        kinds[slot] = kind;
        this.x[slot] = x;
        this.y[slot] = y;
        this.z[slot] = z;
        seqBefore[slot] = seq;
        if (ticks != null) {
            ticks[slot] = step;
        }
        tail++;
    }

    /** The updates of {@code from}, whose viewer walks no queue of steps. */
    void copyFrom(UpdateQueue from) {
        rules = from.rules;
        if (kinds.length != from.kinds.length) {
            kinds = new byte[from.kinds.length];
            x = new double[from.kinds.length];
            y = new double[from.kinds.length];
            z = new double[from.kinds.length];
            seqBefore = new long[from.kinds.length];
            mask = from.mask;
        }
        head = from.head;
        tail = from.tail;
        for (long u = head; u < tail; u++) {
            int slot = slot(u);
            kinds[slot] = from.kinds[slot];
            x[slot] = from.x[slot];
            y[slot] = from.y[slot];
            z[slot] = from.z[slot];
            seqBefore[slot] = from.seqBefore[slot];
        }
    }

    /** The first update from {@code u} on that was written after transaction {@code seq} (or {@link #tail}). */
    long writtenThrough(long u, long seq) {
        long[] written = seqBefore;
        long end = tail;
        int m = mask;
        while (u < end && written[(int) u & m] <= seq) {
            u++;
        }
        return u;
    }

    /** The slot of update {@code u} in the arrays. */
    int slot(long u) {
        return (int) u & mask;
    }

    /**
     * The next move or position of this entity is a step of {@code ticks} ticks of a 26.3+ server, and with {@code more}
     * the one after it is of the same packet. A viewer that queues steps ({@link UpdateRules#queued}) walks each; every
     * other goes to the last one, as ViaBackwards tells it.
     */
    void onStep(int ticks, boolean more) {
        nextTicks = (byte) (Math.max(1, Math.min(TICKS, ticks)) | (more ? MORE : 0) | (nextAtOnce ? AT_ONCE : 0));
        nextAtOnce = false;
    }

    /** The next {@link #onStep} is the first of a packet that starts at once ({@link #startsAtOnce}). */
    void onStartsAtOnce() {
        nextAtOnce = true;
    }

    /** For a viewer without a queue of steps: whether the update at hand is a step it goes past, as more follow. */
    boolean goesPast() {
        if ((nextTicks & MORE) == 0) {
            return false;
        }
        nextTicks = 0;
        return true;
    }

    /**
     * The height the client moves towards for queued update {@code slot}: the server's, plus a 1.7.10
     * client's 1/64 on a teleport ({@link UpdateRules#teleportLift}).
     */
    double shownY(int slot) {
        double server = y[slot];
        return kinds[slot] == KIND_TELEPORT || kinds[slot] == KIND_PLACED ? server + rules.teleportLift : server;
    }

    /** How far from the target of queued update {@code slot} the client may show the entity until it has handled it. */
    double radius(int slot) {
        return kinds[slot] == KIND_PLACED ? PUT_OFF_RADIUS : 0.0D;
    }

    /** Whether queued update {@code u} only turns the entity. */
    boolean turnsOnly(long u) {
        byte kind = kinds[slot(u)];
        return kind == KIND_ROTATION || kind == KIND_MAYBE_ROTATION;
    }

    /** Update {@code u} is the first teleport after {@link TrackedPlayer#onPutOff}. */
    boolean placedAgain(long u) {
        return kinds[slot(u)] == KIND_PLACED;
    }

    /** The ticks update {@code u} is walked in, 0 for the type's update interval. */
    float updateTicks(long u) {
        int stated = ticks == null ? 0 : ticks[slot(u)] & TICKS;
        return stated != 0 || rules.statedSteps ? stated : VIA_TICKS;
    }

    /**
     * Whether a client drops what it has not walked yet for the packet that starts with update {@code u}, and goes on
     * from where it shows the entity. A 26.3 client is not told ({@code EntityPacketRewriter26_4} of ViaBackwards).
     */
    boolean startsAtOnce(long u) {
        return rules.weighted && ticks != null && (ticks[slot(u)] & AT_ONCE) != 0;
    }

    /** The last step of the packet that starts with update {@code u}: {@code u} itself if it is the only one. */
    long lastOfPacket(long u) {
        while (ticks != null && (ticks[slot(u)] & MORE) != 0 && u + 1L < tail) {
            u++;
        }
        return u;
    }

    /** Whether updates {@code count - 1} and {@code count} are of one packet, so no client has applied only the first. */
    boolean withinPacket(long count) {
        return ticks != null && count > head && (ticks[slot(count - 1L)] & MORE) != 0;
    }

    double updateX(long u) {
        return x[slot(u)];
    }

    double updateY(long u) {
        return shownY(slot(u));
    }

    double updateZ(long u) {
        return z[slot(u)];
    }

    /** Doubles the queue; every retained update moves to its slot under the new mask. */
    private void grow() {
        int capacity = kinds.length * 2;
        int mask = capacity - 1;
        byte[] k = new byte[capacity];
        double[] x = new double[capacity];
        double[] y = new double[capacity];
        double[] z = new double[capacity];
        long[] q = new long[capacity];
        byte[] t = ticks == null ? null : new byte[capacity];
        for (long u = head; u < tail; u++) {
            int from = slot(u);
            int to = (int) u & mask;
            if (t != null) {
                t[to] = ticks[from];
            }
            k[to] = kinds[from];
            x[to] = this.x[from];
            y[to] = this.y[from];
            z[to] = this.z[from];
            q[to] = seqBefore[from];
        }
        kinds = k;
        this.x = x;
        this.y = y;
        this.z = z;
        seqBefore = q;
        ticks = t;
        this.mask = mask;
    }
}
