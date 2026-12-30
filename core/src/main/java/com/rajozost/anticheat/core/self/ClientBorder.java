package com.rajozost.anticheat.core.self;

/**
 * The world border as the 1.8.9 client has it at each of its ticks, and whether it counts the player inside it.
 * {@code World.getCollidingBoundingBoxes} gives every block outside the border a stone box while the player counts
 * inside ({@code World.isInsideBorder}: the border grown by one block while {@code Entity.isOutsideBorder} is false,
 * shrunk by one while it is true, the flag set from the result each call), so the border is a wall the client walks
 * into, even where it has no chunk.
 *
 * <p>The client's border is what the {@code S44 WorldBorder} packets it has handled set ({@code
 * S44PacketWorldBorder.func_179788_a}): a size lerps on the client's own clock from when it handled the packet
 * ({@code WorldBorder.getDiameter}, {@code System.currentTimeMillis}). That time is bounded by the server's write
 * time and the client's ticks after its answer to the next transaction (at most ten ticks run in one frame, packets
 * are handled at its start), so the diameter is known as a range, exact while still. A packet the client may or may
 * not have handled (its transaction answered up to the one written just before it) gives the range of both.
 *
 * <p>{@link #tick} runs on the connection's netty thread for every client tick, in order, and keeps the
 * last {@value #RING} borders that differ (while it moves, one a tick), each with the ticks it held for; {@link #at}
 * reads them on the main thread by the tick's flying packet time, however late that thread comes. Not known
 * (the platform keeps its own fallback): before the first {@code INITIALIZE} after a join the session saw, after
 * too many packets at once, or for a tick too old.
 */
public final class ClientBorder {

    /** {@code S44} actions (1.8 protocol order). */
    public static final int SET_SIZE = 0;
    public static final int LERP_SIZE = 1;
    public static final int SET_CENTER = 2;
    public static final int INITIALIZE = 3;

    /** {@link #at}: the client counts the player inside; blocks outside the border are stone. */
    public static final int INSIDE = 1;
    /** {@link #at}: the client counts the player outside (or has no border: 1.7); every block is the world's. */
    public static final int OUTSIDE = 0;
    /** {@link #at}: not known whether it counts the player inside. */
    public static final int EITHER = -1;
    /** {@link #at}: the client's border is not known for that tick. */
    public static final int NOT_KNOWN = -2;

    /** A new client world: {@code WorldBorder}'s defaults. */
    static final double DEFAULT_DIAMETER = 6.0E7D;
    static final int DEFAULT_SIZE = 29999984;
    /** {@code Timer}: at most this many ticks run in one frame. */
    static final int TICKS_PER_FRAME = 10;
    static final long TICK_MILLIS = 50L;
    /** The client reports its position once it moved more than this from the last one it sent. */
    static final double UNSENT = 0.03D;
    /** Border packets the client may not have handled yet; beyond, the oldest merge (and the border is not known). */
    static final int MAX_PENDING = 16;
    /** Borders kept for {@link #at}: a border that stands still is one, for as long as it does. */
    public static final int RING = 32;

    private static final int HAS_CENTER = 1;
    private static final int HAS_SIZE = 2;
    private static final int HAS_WORLD_SIZE = 4;
    /** A respawn: the client may have a new world (a new border) until the next {@code INITIALIZE}. */
    private static final int MAYBE_NEW = 8;
    /** An {@code INITIALIZE}: the whole border is known from it. */
    private static final int KNOWN = 16;

    private static final int FLAG_IN = 0;
    private static final int FLAG_OUT = 1;
    private static final int FLAG_UNKNOWN = 2;

    // ---- the border the client has certainly handled (netty thread) ----
    private boolean known;
    private boolean maybeNew;
    private double centerX;
    private double centerZ;
    private int worldSize = DEFAULT_SIZE;
    private double from = DEFAULT_DIAMETER;
    private double to = DEFAULT_DIAMETER;
    /** Lerp time (ms) of the size; 0 once still. */
    private long millis;
    private long writeNanos;
    /** The first client tick after the client answered past the size packet. */
    private long answerTick;

    // ---- packets written that the client has not certainly handled, oldest first ----
    private final long[] pSeq = new long[MAX_PENDING];
    private final long[] pNanos = new long[MAX_PENDING];
    private final int[] pBits = new int[MAX_PENDING];
    private final double[] pCenterX = new double[MAX_PENDING];
    private final double[] pCenterZ = new double[MAX_PENDING];
    private final double[] pFrom = new double[MAX_PENDING];
    private final double[] pTo = new double[MAX_PENDING];
    private final long[] pMillis = new long[MAX_PENDING];
    private final int[] pWorldSize = new int[MAX_PENDING];
    private int pHead;
    private int pCount;
    /** Merged packets: not known while the client may not have handled this one. */
    private long mergedSeq = Long.MIN_VALUE;

    // ---- the player (netty thread) ----
    private long ticks;
    private int flag = FLAG_UNKNOWN;
    /** A respawn written after this transaction gives a new player entity (flag false) once handled. */
    private long respawnSeq = Long.MIN_VALUE;

    // ---- ticks in a row with the same border, read by the main thread (lock held) ----
    private final long[] rFirst = new long[RING];
    private final long[] rLast = new long[RING];
    private final byte[] rInside = new byte[RING];
    private final double[] rBounds = new double[RING * 8];
    private int rNext;
    private int rCount;

    // scratch for the bounds of one state (netty thread)
    private final double[] b = new double[8];
    private final double[] u = new double[8];

    /**
     * An {@code S44} written after transaction {@code sequence} at {@code nanos}: {@code centerX/Z} for {@link
     * #SET_CENTER} and {@link #INITIALIZE}, {@code oldDiameter} and {@code newDiameter} and {@code lerpMillis} for
     * {@link #LERP_SIZE} and {@link #INITIALIZE} ({@link #SET_SIZE}: {@code newDiameter}), {@code worldSize} for
     * {@link #INITIALIZE}. Warnings change nothing here.
     */
    public synchronized void border(int action, double centerX, double centerZ, double oldDiameter, double newDiameter,
            long lerpMillis, int worldSize, long sequence, long nanos) {
        int bits;
        switch (action) {
            case SET_SIZE:
                bits = HAS_SIZE;
                oldDiameter = newDiameter;
                lerpMillis = 0L;
                break;
            case LERP_SIZE:
                bits = HAS_SIZE;
                break;
            case SET_CENTER:
                bits = HAS_CENTER;
                break;
            case INITIALIZE:
                bits = HAS_CENTER | HAS_SIZE | HAS_WORLD_SIZE | KNOWN;
                if (lerpMillis <= 0L) {
                    oldDiameter = newDiameter;
                }
                break;
            default:
                return;
        }
        push(bits, centerX, centerZ, oldDiameter, newDiameter, Math.max(0L, lerpMillis), worldSize, sequence, nanos);
    }

    /**
     * A join written after transaction {@code sequence} (or the first packet of a session that missed it): the
     * client's border is not known until an {@code INITIALIZE} written after it, nor whether it counts the player
     * outside.
     */
    public synchronized void join(long sequence) {
        pCount = 0;
        mergedSeq = Long.MIN_VALUE;
        known = false;
        maybeNew = false;
        millis = 0L;
        flag = FLAG_UNKNOWN;
        respawnSeq = Long.MIN_VALUE;
    }

    /**
     * A respawn written after transaction {@code sequence}: a new player entity (counted inside until a tick says
     * otherwise) and perhaps a new world, whose border is the default until the {@code INITIALIZE} the server sends
     * after it.
     */
    public synchronized void respawn(long sequence) {
        push(MAYBE_NEW, 0.0D, 0.0D, 0.0D, 0.0D, 0L, 0, sequence, 0L);
        respawnSeq = sequence;
    }

    private void push(int bits, double cx, double cz, double from, double to, long millis, int worldSize,
            long sequence, long nanos) {
        if (pCount == MAX_PENDING) {
            // Merge the two oldest: every packet sets its parts absolutely, so the merged one is exact once handled;
            // only the state between them is lost.
            int a = pHead;
            int c = (pHead + 1) % MAX_PENDING;
            int cb = pBits[c];
            if ((cb & HAS_CENTER) == 0 && (pBits[a] & HAS_CENTER) != 0) {
                pCenterX[c] = pCenterX[a];
                pCenterZ[c] = pCenterZ[a];
            }
            if ((cb & HAS_SIZE) == 0 && (pBits[a] & HAS_SIZE) != 0) {
                pFrom[c] = pFrom[a];
                pTo[c] = pTo[a];
                pMillis[c] = pMillis[a];
                pNanos[c] = pNanos[a];
            }
            if ((cb & HAS_WORLD_SIZE) == 0 && (pBits[a] & HAS_WORLD_SIZE) != 0) {
                pWorldSize[c] = pWorldSize[a];
            }
            int ab = pBits[a];
            pBits[c] = (cb & KNOWN) != 0 ? cb : cb | ab;
            mergedSeq = Math.max(mergedSeq, pSeq[c]);
            pHead = c;
            pCount--;
        }
        int i = (pHead + pCount) % MAX_PENDING;
        pSeq[i] = sequence;
        pNanos[i] = nanos;
        pBits[i] = bits;
        pCenterX[i] = cx;
        pCenterZ[i] = cz;
        pFrom[i] = from;
        pTo[i] = to;
        pMillis[i] = millis;
        pWorldSize[i] = worldSize;
        pCount++;
    }

    /** Applies pending packet {@code i} to the handled border, the client having answered past it by tick {@link #ticks}. */
    private void apply(int i) {
        int bits = pBits[i];
        if ((bits & KNOWN) != 0) {
            known = true;
            maybeNew = false;
        }
        if ((bits & MAYBE_NEW) != 0) {
            // A merged packet holds both only for a respawn after the INITIALIZE.
            maybeNew = true;
        }
        if ((bits & HAS_CENTER) != 0) {
            centerX = pCenterX[i];
            centerZ = pCenterZ[i];
        }
        if ((bits & HAS_WORLD_SIZE) != 0) {
            worldSize = pWorldSize[i];
        }
        if ((bits & HAS_SIZE) != 0) {
            from = pFrom[i];
            to = pTo[i];
            millis = pMillis[i];
            writeNanos = pNanos[i];
            answerTick = ticks;
        }
    }

    /**
     * A client tick (its flying packet read at {@code nanos}, the client having answered up to {@code ackedSequence}),
     * {@code x, z} where the tick starts (the last position it reported; {@code hasPosition} false if none yet);
     * {@code noBorder} for a client without one (1.7). Netty thread, every tick in order.
     */
    public synchronized void tick(long nanos, long ackedSequence, boolean hasPosition, double x, double z,
            boolean noBorder) {
        ticks++;
        while (pCount > 0 && pSeq[pHead] < ackedSequence) {
            apply(pHead);
            pHead = (pHead + 1) % MAX_PENDING;
            pCount--;
        }
        if (respawnSeq != Long.MIN_VALUE && respawnSeq < ackedSequence) {
            flag = FLAG_IN;
            respawnSeq = Long.MIN_VALUE;
        }
        keep(nanos, noBorder ? OUTSIDE : insideAt(nanos, ackedSequence, hasPosition, x, z));
    }

    /** What {@link #at} gives for the tick at {@code nanos}, with the bounds in {@link #u}; and the client's flag after it. */
    private int insideAt(long nanos, long ackedSequence, boolean hasPosition, double x, double z) {
        if (!bounds(nanos, ackedSequence)) {
            flag = FLAG_UNKNOWN;
            return NOT_KNOWN;
        }
        int inside;
        if (!hasPosition || respawnSeq == ackedSequence) {
            // No position yet, or the old player entity's flag or the new one's (false).
            inside = EITHER;
        } else if (flag != FLAG_UNKNOWN) {
            inside = test(x, z, flag == FLAG_OUT ? 1.0D : -1.0D);
        } else {
            inside = test(x, z, 1.0D) == INSIDE ? INSIDE : test(x, z, -1.0D) == OUTSIDE ? OUTSIDE : EITHER;
        }
        flag = inside == INSIDE ? FLAG_IN : inside == OUTSIDE ? FLAG_OUT : FLAG_UNKNOWN;
        return inside;
    }

    /** One more tick of the newest border, or the first of another. */
    private void keep(long nanos, int inside) {
        int newest = (rNext - 1 + RING) % RING;
        if (rCount > 0 && rInside[newest] == inside && (!hasBounds(inside) || sameBounds(newest))) {
            rLast[newest] = nanos;
            return;
        }
        rFirst[rNext] = nanos;
        rLast[rNext] = nanos;
        rInside[rNext] = (byte) inside;
        System.arraycopy(u, 0, rBounds, rNext * 8, 8);
        rNext = (rNext + 1) % RING;
        rCount = Math.min(rCount + 1, RING);
    }

    private static boolean hasBounds(int inside) {
        return inside != OUTSIDE && inside != NOT_KNOWN;
    }

    private boolean sameBounds(int slot) {
        for (int i = 0; i < 8; i++) {
            if (rBounds[slot * 8 + i] != u[i]) {
                return false;
            }
        }
        return true;
    }

    /**
     * {@code World.isInsideBorder} with the border moved in by {@code in} blocks (1 shrunk, -1 grown) for a position
     * within {@link #UNSENT} of {@code x, z}, over the bounds in {@link #u}.
     */
    private int test(double x, double z, double in) {
        double m = UNSENT;
        if (x - m > u[1] + in && x + m < u[2] - in && z - m > u[5] + in && z + m < u[6] - in) {
            return INSIDE;
        }
        if (x + m <= u[0] + in || x - m >= u[3] - in || z + m <= u[4] + in || z - m >= u[7] - in) {
            return OUTSIDE;
        }
        return EITHER;
    }

    /**
     * The range of the client's border bounds at this tick into {@link #u}: minX low, minX high, maxX low, maxX high,
     * then the same for z. False if not known.
     */
    private boolean bounds(long nanos, long ackedSequence) {
        if (!known || mergedSeq >= ackedSequence) {
            return false;
        }
        handledBounds(nanos, u);
        if (maybeNew) {
            defaultBounds(b);
            union();
        }
        // Packets the client may have handled (it answered up to the transaction just before them): each prefix.
        if (pCount > 0 && pSeq[pHead] == ackedSequence) {
            boolean mn = maybeNew;
            double cx = centerX;
            double cz = centerZ;
            int ws = worldSize;
            double f = from;
            double t = to;
            long ms = millis;
            long w = writeNanos;
            long at = answerTick;
            boolean lerpUnknown = false;
            for (int n = 0; n < pCount; n++) {
                int i = (pHead + n) % MAX_PENDING;
                if (pSeq[i] != ackedSequence) {
                    break;
                }
                int bits = pBits[i];
                if ((bits & KNOWN) != 0) {
                    mn = false;
                }
                if ((bits & MAYBE_NEW) != 0) {
                    mn = true;
                }
                if ((bits & HAS_CENTER) != 0) {
                    cx = pCenterX[i];
                    cz = pCenterZ[i];
                }
                if ((bits & HAS_WORLD_SIZE) != 0) {
                    ws = pWorldSize[i];
                }
                if ((bits & HAS_SIZE) != 0) {
                    f = pFrom[i];
                    t = pTo[i];
                    ms = pMillis[i];
                    w = pNanos[i];
                    lerpUnknown = true;
                }
                diameterBounds(cx, cz, ws, f, t, ms, w, at, lerpUnknown, nanos, b);
                union();
                if (mn) {
                    defaultBounds(b);
                    union();
                }
            }
        }
        return true;
    }

    private void handledBounds(long nanos, double[] out) {
        if (millis > 0L && lowMillis(answerTick) >= millis) {
            // The lerp ended on the client (WorldBorder.getDiameter sets the end size then).
            from = to;
            millis = 0L;
        }
        diameterBounds(centerX, centerZ, worldSize, from, to, millis, writeNanos, answerTick, false, nanos, out);
    }

    /** Least time (ms) the client may have counted since handling a packet answered before tick {@code answerTick}. */
    private long lowMillis(long answerTick) {
        return Math.max(0L, (ticks - answerTick - TICKS_PER_FRAME - 1) * TICK_MILLIS - 1L);
    }

    private void diameterBounds(double cx, double cz, int ws, double f, double t, long ms, long w, long at,
            boolean handledUnknown, long nanos, double[] out) {
        double dLow;
        double dHigh;
        if (ms <= 0L || f == t) {
            dLow = t;
            dHigh = t;
        } else {
            long high = Math.max(0L, (nanos - w) / 1_000_000L + 1L);
            long low = handledUnknown ? 0L : Math.min(lowMillis(at), high);
            double d1 = diameter(f, t, ms, low);
            double d2 = diameter(f, t, ms, high);
            dLow = Math.min(d1, d2);
            dHigh = Math.max(d1, d2);
        }
        double s = ws;
        out[0] = Math.max(cx - dHigh / 2.0D, -s);
        out[1] = Math.max(cx - dLow / 2.0D, -s);
        out[2] = Math.min(cx + dLow / 2.0D, s);
        out[3] = Math.min(cx + dHigh / 2.0D, s);
        out[4] = Math.max(cz - dHigh / 2.0D, -s);
        out[5] = Math.max(cz - dLow / 2.0D, -s);
        out[6] = Math.min(cz + dLow / 2.0D, s);
        out[7] = Math.min(cz + dHigh / 2.0D, s);
    }

    /** {@code WorldBorder.getDiameter} {@code elapsed} ms into a lerp of {@code ms} from {@code f} to {@code t}. */
    static double diameter(double f, double t, long ms, long elapsed) {
        double d0 = (double) ((float) elapsed / (float) ms);
        return d0 < 1.0D ? f + (t - f) * d0 : t;
    }

    private static void defaultBounds(double[] out) {
        double s = DEFAULT_SIZE;
        double h = Math.min(DEFAULT_DIAMETER / 2.0D, s);
        out[0] = -h;
        out[1] = -h;
        out[2] = h;
        out[3] = h;
        out[4] = -h;
        out[5] = -h;
        out[6] = h;
        out[7] = h;
    }

    /** {@link #u} grown to cover {@link #b}. */
    private void union() {
        for (int k = 0; k < 8; k += 2) {
            u[k] = Math.min(u[k], b[k]);
            u[k + 1] = Math.max(u[k + 1], b[k + 1]);
        }
    }

    /**
     * Main thread: the border of the client tick whose flying packet was read at {@code tickNanos}: {@link #INSIDE},
     * {@link #OUTSIDE}, {@link #EITHER} (bounds in {@code bounds}, 8 values as for the ranges of minX, maxX, minZ, maxZ)
     * or {@link #NOT_KNOWN} (also for a tick no longer kept).
     */
    public synchronized int at(long tickNanos, double[] bounds) {
        for (int n = 1; n <= rCount; n++) {
            int i = (rNext - n + RING) % RING;
            if (rLast[i] < tickNanos) {
                return NOT_KNOWN;
            }
            if (rFirst[i] <= tickNanos) {
                int inside = rInside[i];
                if (hasBounds(inside)) {
                    System.arraycopy(rBounds, i * 8, bounds, 0, 8);
                }
                return inside;
            }
        }
        return NOT_KNOWN;
    }

    /**
     * The wall {@code World.getCollidingBoundingBoxes} builds at the block column {@code x, z} for a tick that
     * {@link #at} gave {@code inside} (not {@link #NOT_KNOWN}) and {@code bounds}: 1 stone (outside the border, the
     * player counted inside), 0 the column's own blocks, -1 not known ({@code BlockStates.borderWall}).
     */
    public static int wall(int inside, double[] bounds, int x, int z) {
        if (inside == OUTSIDE) {
            return 0;
        }
        int contains = contains(bounds, x, z);
        if (contains == 1) {
            return 0;
        }
        return contains == 0 && inside == INSIDE ? 1 : -1;
    }

    /**
     * {@code WorldBorder.contains(BlockPos)} for the block column {@code x, z} over bounds from {@link #at}: 1 inside
     * for every border in the range, 0 outside for every one, -1 either.
     */
    public static int contains(double[] bounds, int x, int z) {
        if (x + 1 > bounds[1] && x < bounds[2] && z + 1 > bounds[5] && z < bounds[6]) {
            return 1;
        }
        if (x + 1 <= bounds[0] || x >= bounds[3] || z + 1 <= bounds[4] || z >= bounds[7]) {
            return 0;
        }
        return -1;
    }
}
