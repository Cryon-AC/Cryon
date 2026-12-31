package com.rajozost.anticheat.core.movement;

/** A reusable list of axis-aligned boxes (six doubles each: minX, minY, minZ, maxX, maxY, maxZ). No per-box objects. */
public final class BoxList {

    /** {@link #grazes}: more than any rounding, less than any motion. */
    private static final double TOUCHING = 1.0E-7D;

    /** Room for a few: a player has some sixty lists, and most never hold more. */
    private double[] v = new double[6 * 4];
    private int size;
    /** Set when a box in the query could not be modelled exactly (an unknown block or shape). */
    private boolean uncertain;
    /** Some of them move: where one ends up is only known but for rounding. */
    private boolean moving;
    /** Whose move asks for them: scaffolding and powder snow stop a player by where and how it is. Null: not known. */
    PlayerPhysics asker;
    /** {@link BlockShapes}' scratch for the boxes it adds here. */
    final BlockShapes.Adder adder = new BlockShapes.Adder();

    public void clear() {
        size = 0;
        uncertain = false;
        moving = false;
    }

    public int size() {
        return size;
    }

    public boolean uncertain() {
        return uncertain;
    }

    public void markMoving() {
        moving = true;
    }

    void markUncertain() {
        uncertain = true;
    }

    public void add(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        if ((size + 1) * 6 > v.length) {
            double[] bigger = new double[v.length * 2];
            System.arraycopy(v, 0, bigger, 0, size * 6);
            v = bigger;
        }
        int i = size * 6;
        v[i] = minX;
        v[i + 1] = minY;
        v[i + 2] = minZ;
        v[i + 3] = maxX;
        v[i + 4] = maxY;
        v[i + 5] = maxZ;
        size++;
    }

    /** Adds those of {@code others} (may be null) that meet the query box. */
    void addMeeting(BoxList others, double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        if (others == null) {
            return;
        }
        for (int i = 0; i < others.size; i++) {
            if (others.maxX(i) > minX && others.minX(i) < maxX && others.maxY(i) > minY && others.minY(i) < maxY
                    && others.maxZ(i) > minZ && others.minZ(i) < maxZ) {
                add(others.minX(i), others.minY(i), others.minZ(i), others.maxX(i), others.maxY(i), others.maxZ(i));
            }
        }
    }

    /**
     * True if a side is so near the player's box at {@code x, y, z} that rounding decides whether it stops it: a boat
     * that rose by a hair under the player lets it fall through.
     */
    boolean grazes(double x, double y, double z) {
        for (int k = 0; k < size * 6; k += 6) {
            if (graze(v[k], x + PlayerPhysics.HALF_WIDTH) || graze(v[k + 1], y + PlayerPhysics.HEIGHT)
                    || graze(v[k + 2], z + PlayerPhysics.HALF_WIDTH) || graze(v[k + 3], x - PlayerPhysics.HALF_WIDTH)
                    || graze(v[k + 4], y) || graze(v[k + 5], z - PlayerPhysics.HALF_WIDTH)) {
                return true;
            }
        }
        return false;
    }

    private boolean graze(double side, double player) {
        double d = Math.abs(side - player);
        return d < TOUCHING && (moving || d != 0.0D);
    }

    /** Takes box {@code i} out (the last box takes its place). */
    void remove(int i) {
        size--;
        if (i != size) {
            System.arraycopy(v, size * 6, v, i * 6, 6);
        }
    }

    /** True if box {@code i} is a whole block. */
    boolean cube(int i) {
        int k = i * 6;
        return v[k + 3] - v[k] == 1.0D && v[k + 4] - v[k + 1] == 1.0D && v[k + 5] - v[k + 2] == 1.0D;
    }

    /**
     * True if the boxes cover the side {@code d} (0 north, 1 east, 2 south, 3 west) of the block at {@code x, y, z}
     * together. Each quarter by one box: no block's side is split finer.
     */
    boolean coversSide(double x, double y, double z, int d) {
        boolean north = d == 0 || d == 2;
        for (int q = 0; q < 4; q++) {
            double u = (north ? x : z) + ((q & 1) == 0 ? 0.0D : 0.5D);
            double h = y + ((q & 2) == 0 ? 0.0D : 0.5D);
            boolean covered = false;
            for (int i = 0; i < size && !covered; i++) {
                int k = i * 6;
                boolean there = d == 0 ? v[k + 2] <= z : d == 1 ? v[k + 3] >= x + 1.0D
                        : d == 2 ? v[k + 5] >= z + 1.0D : v[k] <= x;
                covered = there && v[k + 1] <= h && v[k + 4] >= h + 0.5D && v[north ? k : k + 2] <= u
                        && v[north ? k + 3 : k + 5] >= u + 0.5D;
            }
            if (!covered) {
                return false;
            }
        }
        return true;
    }

    public double minX(int i) {
        return v[i * 6];
    }

    public double minY(int i) {
        return v[i * 6 + 1];
    }

    public double minZ(int i) {
        return v[i * 6 + 2];
    }

    public double maxX(int i) {
        return v[i * 6 + 3];
    }

    public double maxY(int i) {
        return v[i * 6 + 4];
    }

    public double maxZ(int i) {
        return v[i * 6 + 5];
    }
}
