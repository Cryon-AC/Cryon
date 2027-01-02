package com.rajozost.anticheat.core.blocks;

import java.util.Arrays;

/**
 * What happened to one player's blocks, in the client's order: written on the connection's network thread, taken over by
 * the main thread once a tick ({@link PlayerBlocks#drain}). Each entry is {@link #STRIDE} longs, so nothing is allocated
 * per packet.
 */
final class BlockLog {

    /** The server's tick {@code value} begins: what is written before the next one is of this tick. */
    static final int TICK = 0;
    /** The block was sent as state {@code value}. */
    static final int BLOCK = 1;
    /** Sections (mask {@code value}) of the chunk with the cell {@code key} were sent. */
    static final int SECTIONS = 2;
    static final int DIG_START = 3;
    static final int DIG_FINISH = 4;
    /** The client starts over with an empty world. */
    static final int WORLD = 6;
    /** The client looked along this yaw and pitch (the high half) in the tick of the clicks before it. */
    static final int LOOK = 7;
    /** An item used in the air with the feet in the cell, {@link #parts} into it. */
    static final int USE = 8;
    /** A click on the block; {@link #face}, {@link #item}, {@link #sneaking}, the hit's height and {@link OwnBody#at}. */
    static final int CLICK = 5;
    /** A falling block of id {@code value} was spawned in the cell. */
    static final int FALL = 9;

    static final int STRIDE = 5;
    private static final int MAX = 1 << 15;
    private static final int KEEP = 1024;

    private long[] in = new long[STRIDE * 64];
    private int size;
    private boolean lost;
    /** The main thread's. */
    long[] taken = new long[STRIDE * 64];
    int takenSize;
    /** Entries were dropped before {@link #taken}'s: the client's blocks are not known until it answers. */
    boolean takenLost;
    /** The client's ticks up to this time have all their own actions noted: the network thread's, and as taken. */
    private long looked = Long.MIN_VALUE;
    long takenLooked = Long.MIN_VALUE;
    private boolean clicked;

    synchronized void add(int kind, int face, int item, boolean sneaking, long key, long value, long sequence, long nanos) {
        if (size == MAX) {
            size = 0;
            lost = true;
        }
        clicked |= kind == CLICK || kind == USE;
        int at = size * STRIDE;
        if (at == in.length) {
            in = Arrays.copyOf(in, 2 * at);
        }
        in[at] = kind | face << 4 | (sneaking ? 128L : 0L) | (long) item << 8;
        in[at + 1] = key;
        in[at + 2] = value;
        in[at + 3] = sequence;
        in[at + 4] = nanos;
        size++;
    }

    /** A client tick at {@code nanos} was read, looking along {@code yaw} and {@code pitch}. */
    synchronized void look(float yaw, float pitch, long nanos) {
        if (clicked) {
            clicked = false;
            add(LOOK, 0, 0, false, 0L,
                    Float.floatToRawIntBits(yaw) & 0xFFFFFFFFL | (long) Float.floatToRawIntBits(pitch) << 32, 0L, nanos);
        }
        looked = nanos;
    }

    /** Moves what was written so far to {@link #taken}. */
    synchronized void take() {
        long[] free = taken.length > STRIDE * KEEP ? new long[STRIDE * 64] : taken;
        taken = in;
        takenSize = size;
        takenLost = lost;
        takenLooked = looked;
        in = free;
        size = 0;
        lost = false;
    }

    /** Whether it is something the client did itself; its sequence is what the client had answered. */
    static boolean own(int kind) {
        return kind == DIG_START || kind == DIG_FINISH || kind == CLICK || kind == USE;
    }

    /** How far into its cell a position is, a millionth of a block apart. */
    static long parts(double x, double y, double z) {
        return part(x) | part(y) << 20 | part(z) << 40;
    }

    private static long part(double v) {
        return (long) ((v - Math.floor(v)) * 0xFFFFF);
    }

    /** {@link #parts}' {@code axis}. */
    static double part(long parts, int axis) {
        return (parts >> 20 * axis & 0xFFFFF) / (double) 0xFFFFF;
    }

    static int kind(long head) {
        return (int) head & 15;
    }

    static int face(long head) {
        return (int) head >> 4 & 7;
    }

    static boolean sneaking(long head) {
        return (head & 128L) != 0L;
    }

    static int item(long head) {
        return (int) (head >> 8);
    }
}
