package com.rajozost.anticheat.core.movement;

import com.rajozost.anticheat.core.version.Protocols;

import java.util.Arrays;

/**
 * The geysers of 26.2+ ({@code PotentSulfurBlockEntity.LAUNCH_ENTITY_TICKER}): erupting potent sulfur under 1 to 4 blocks
 * of water throws up whatever is in the column over it, as high as 6 blocks for each block of water. The client does that
 * to its own player and to what it steers, in every tick after they moved; the server tells it nothing but the block's
 * state. One instance per user, kept for its counters.
 */
public final class Geysers {

    /** {@code GEYSER_LAUNCH_FORCE}: what each push adds to a motion. */
    public static final double FORCE = (double) 0.2F;
    /** {@code GEYSER_BASE_LAUNCH_SPEED} and what each block of water adds: no push from that speed on. */
    private static final double SPEED = (double) 0.3F;
    private static final double WATER_SPEED = 0.1D;
    private static final int MOST_WATER = 4;
    private static final int BLOCKS_PER_WATER = 6;
    /** So far under a player the geyser that throws it may be. */
    private static final int REACH = BLOCKS_PER_WATER * MOST_WATER + 1;
    /** This near a column's side, or the speed, a rounding may tell another way; not where the client told its place. */
    static final double HAIR = 1.0E-9D;
    /** {@link BlockTable#fluid} of a water source. */
    private static final int SOURCE = 8;
    /** {@link #stream}: no push at all. */
    private static final int NONE = -1;

    /** By how many blocks of water they have: the geysers that reach the box, and with those that may. */
    private final int[] surely = new int[MOST_WATER + 1];
    private final int[] maybe = new int[MOST_WATER + 1];
    /** All of them. */
    private int sure;
    private int all;
    /** The middle of the box's floor, its half width, and the least and the most its height may be. */
    private double x;
    private double y;
    private double z;
    private double half;
    private double low;
    private double high;
    /** How far from there it may be. */
    private double slack;

    /** Any other client, or a server without them. */
    static boolean none(BlockStates w, int protocol) {
        return protocol < Protocols.V26_2 || w.table() == null;
    }

    /** The box to {@link #find} them for. */
    Geysers at(double x, double y, double z, double half, double low, double high) {
        this.x = x;
        this.y = y;
        this.z = z;
        this.half = half;
        this.low = low;
        this.high = high;
        return this;
    }

    /**
     * Looks for those that reach the box, which is within {@code slack} of where {@link #at} has it. False: none may.
     */
    boolean find(BlockStates w, double slack) {
        this.slack = slack;
        sure = 0;
        all = 0;
        Arrays.fill(surely, 0);
        Arrays.fill(maybe, 0);
        double side = half + slack;
        int x1 = PlayerPhysics.floor(x + side);
        int z1 = PlayerPhysics.floor(z + side);
        for (int i = PlayerPhysics.floor(x - side); i <= x1; i++) {
            for (int k = PlayerPhysics.floor(z - side); k <= z1; k++) {
                column(w, i, k);
            }
        }
        return all > 0;
    }

    /** Down from the head, for as long as gas from below may come up to the feet. */
    private void column(BlockStates w, int i, int k) {
        int feet = PlayerPhysics.floor(y - slack);
        for (int j = PlayerPhysics.floor(y + high + slack); j > feet - REACH; j--) {
            int s = w.state(i, j, k);
            if (erupts(w, pick(s, true)) || erupts(w, pick(s, false))) {
                meet(w, i, j, k);
            }
            if (j <= feet && !passes(w, s, true) && !passes(w, s, false)) {
                return;
            }
        }
    }

    private static boolean erupts(BlockStates w, int s) {
        return BlockTable.holds(s) && w.table().kind(s) == BlockTable.GEYSER;
    }

    /** The geyser there, with either of the blocks the client may have ({@link BlockStates#twoStates}). */
    private void meet(BlockStates w, int i, int j, int k) {
        int one = stream(w, i, j, k, true);
        int other = stream(w, i, j, k, false);
        boolean mayOne = reaches(one, i, j, k, slack, high);
        boolean mayOther = reaches(other, i, j, k, slack, high);
        if (!mayOne && !mayOther) {
            return;
        }
        all++;
        maybe[Math.max(mayOne ? one >> 8 : 0, mayOther ? other >> 8 : 0)]++;
        if (reaches(one, i, j, k, -slack, low) && reaches(other, i, j, k, -slack, low)) {
            sure++;
            surely[Math.min(one >> 8, other >> 8)]++;
        }
    }

    /**
     * {@code findNoxiousGasSourceBlock} and {@code getUnobstructedBlockCount}: the blocks of water over a geyser, and in
     * bits 0 to 7 how many blocks from there on the gas passes; or {@link #NONE}. {@code first}: of two states the first,
     * and what is not known lets it through.
     */
    private static int stream(BlockStates w, int i, int j, int k, boolean first) {
        if (!erupts(w, pick(w.state(i, j, k), first))) {
            return NONE;
        }
        int water = 0;
        while (true) {
            int s = pick(w.state(i, j + 1 + water, k), first);
            if (!passes(w, s, first)) {
                return NONE;
            }
            if (!BlockTable.holds(s) || w.table().fluid(s) != SOURCE) {
                break;
            }
            if (++water > MOST_WATER) {
                return NONE;
            }
        }
        int height = water;
        while (height < BLOCKS_PER_WATER * water && passes(w, w.state(i, j + 1 + height, k), first)) {
            height++;
        }
        return water << 8 | height;
    }

    private static int pick(int s, boolean first) {
        return !BlockStates.twoStates(s) ? s : first ? BlockStates.first(s) : BlockStates.second(s);
    }

    /** {@code isGeyserPassableBlock}: seen from below, scaffolding and powder snow are not there either. */
    private static boolean passes(BlockStates w, int state, boolean first) {
        int s = pick(state, first);
        if (!BlockTable.holds(s)) {
            return s == 0 || first;
        }
        BlockTable table = w.table();
        int kind = table.kind(s);
        return kind == BlockTable.SCAFFOLDING || kind == BlockTable.POWDER_SNOW
                || (table.is(s, BlockTable.UNSURE) ? first : table.boxes(s).length == 0);
    }

    /** Whether the box, {@code tall} and {@code wider} on every side, is in the column of a {@link #stream}. */
    private boolean reaches(int stream, int i, int j, int k, double wider, double tall) {
        if (stream == NONE) {
            return false;
        }
        int height = stream & 0xFF;
        double side = half + wider;
        // With no water at all the column begins a block lower ({@code expandTowards} by one block down).
        double bottom = height == 0 ? (double) j : (double) (j + 1);
        double top = height == 0 ? (double) (j + 2) : (double) (j + 1 + height);
        return x - side < (double) (i + 1) && x + side > (double) i && z - side < (double) (k + 1)
                && z + side > (double) k && y - wider < top && y + tall + wider > bottom;
    }

    private static double limit(int water) {
        return SPEED + (double) water * WATER_SPEED;
    }

    /**
     * The motion {@code motionY} after those {@link #find} found pushed it: the {@code most} it may be, or the least. They
     * push one after the other, and which one comes first is not known: the most is with the slowest one first. {@code
     * unsure}: how far from {@code motionY} the client's may be.
     */
    double pushed(double motionY, boolean most, double unsure) {
        double m = motionY;
        for (int i = 0; i <= MOST_WATER; i++) {
            int water = most ? i : MOST_WATER - i;
            double limit = limit(water) + (most ? unsure + HAIR : -unsure - HAIR);
            for (int n = most ? maybe[water] : surely[water]; n > 0; n--) {
                m = m < limit ? m + FORCE : m;
            }
        }
        return m;
    }

    /** Whether there is one that may not reach the box. */
    boolean doubted() {
        return all > sure;
    }

    /** Whether several do. */
    boolean several() {
        return sure > 1;
    }

    /**
     * For a vehicle in this box: below which upward speed a geyser pushes it, 0 if there is none, NaN if that is not known
     * or several do.
     */
    public double speed(BlockStates w, double x, double y, double z, double half, double height) {
        if (none(w, w.protocol()) || !at(x, y, z, half, height, height).find(w, 0.0D)) {
            return 0.0D;
        }
        if (all != 1 || sure != 1) {
            return Double.NaN;
        }
        for (int water = 0; water < MOST_WATER; water++) {
            if (surely[water] != 0 || maybe[water] != 0) {
                return surely[water] == maybe[water] ? limit(water) : Double.NaN;
            }
        }
        return limit(MOST_WATER);
    }
}
