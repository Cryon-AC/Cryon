package com.rajozost.anticheat.core.movement;

/**
 * The starts {@link ShiftedStart} tries around {@link InputSearch#start}, which is only known to within {@link
 * ClientState#posSlack}: points on the edge of the slack, and where a block is in the way the place against its side,
 * its top or its underside.
 */
final class StartsAround {

    /**
     * Points on the unit sphere: eight around, one above and one below, then the eight halfway up and the eight halfway
     * down. x at {@code d}, y and z in the same row.
     */
    static final double[] AROUND_X = new double[26];
    static final double[] AROUND_Y = new double[26];
    static final double[] AROUND_Z = new double[26];
    private static final int ABOVE = 8;
    private static final int BELOW = 9;
    private static final int HALFWAY = 10;

    static {
        double half = Math.sqrt(0.5D);
        double[] circle = {1.0D, half, 0.0D, -half, -1.0D, -half, 0.0D, half};
        for (int a = 0; a < 8; a++) {
            for (int up = 0; up < 3; up++) {
                int d = up == 0 ? a : HALFWAY + a + 8 * (up - 1);
                double flat = up == 0 ? 1.0D : half;
                AROUND_X[d] = flat * circle[a];
                AROUND_Y[d] = up == 0 ? 0.0D : up == 1 ? half : -half;
                AROUND_Z[d] = flat * circle[(a + 6) % 8];
            }
        }
        AROUND_Y[ABOVE] = 1.0D;
        AROUND_Y[BELOW] = -1.0D;
    }

    private final PlayerPhysics start;
    private final ClientState client;

    /** The middle: the start itself, and the motion the starts are given. */
    double x;
    double y;
    double z;
    double motionX;
    double motionY;
    double motionZ;
    private boolean web;
    private boolean ground;
    private int strider;
    private double ownX;
    private double ownY;
    private double ownZ;

    /** How far each start is from the middle; bits: the starts to try, and those in a block that is not known. */
    final double[] shiftX = new double[AROUND_X.length];
    final double[] shiftY = new double[AROUND_X.length];
    final double[] shiftZ = new double[AROUND_X.length];
    private int tried;
    private int unknown;
    /** The middle is inside a block, or may have been, of blocks that changed since: the others may be too. */
    boolean inBlock;

    /** A cobweb is near them: the one a start stands in caught the client. */
    boolean nearWeb;
    /**
     * The cobwebs of the last move's end are taken the other way: not those there now, but the one the middle was held
     * by, and where none is near now, one that went ({@link TickStart#webUnsure}).
     */
    boolean otherWeb;
    /** Whether that is another start for any of them. */
    private boolean websDiffer;

    StartsAround(PlayerPhysics start, ClientState client) {
        this.start = start;
        this.client = client;
    }

    /** Takes {@link InputSearch#start} as the middle, with the motion {@code (mx, my, mz)}, and finds the starts. */
    void begin(BlockStates w, TickStart from, double mx, double my, double mz) {
        web = start.inWeb;
        ground = start.onGround;
        strider = start.depthStrider;
        ownX = start.motionX;
        ownY = start.motionY;
        ownZ = start.motionZ;
        x = start.x;
        y = start.y;
        z = start.z;
        motionX = mx;
        motionY = my;
        motionZ = mz;
        inBlock = from.blocksChanged || !free(w);
        nearWeb = start.inside.webNear(w, client.posSlack + Margins.LANDED);
        websDiffer = !nearWeb && from.webUnsure;
        tried = 0;
        unknown = 0;
        int open = 0;
        for (int a = 0; a < AROUND_X.length; a++) {
            shiftX[a] = client.posSlack * AROUND_X[a];
            shiftY[a] = client.posSlack * AROUND_Y[a];
            shiftZ[a] = client.posSlack * AROUND_Z[a];
            place(w, shiftX[a], shiftY[a], shiftZ[a], 0.0D, 0.0D, 0.0D);
            int beside = 1 << (a - HALFWAY & 7);
            int straight = 1 << (a < HALFWAY + 8 ? ABOVE : BELOW);
            if (a >= HALFWAY && (open & beside) != 0 && (open & straight) != 0 && floorFar(w, a)) {
                continue; // no block's edge between the two it lies between, nor a floor or ceiling it moves to
            }
            if (inBlock || free(w)) {
                open |= 1 << a;
                tried |= 1 << a;
            } else if (a < HALFWAY || (open & beside) == 0) {
                against(w, a, a < HALFWAY || (open & straight) == 0);
            }
        }
    }

    /** {@code start} moves to no floor or ceiling on its way up or down. */
    private boolean floorFar(BlockStates w, int a) {
        return start.walls.sweepFree(w, start.x, start.y + (a < HALFWAY + 8
                ? Math.max(0.0D, motionY + client.motionSlack) : Math.min(0.0D, motionY - client.motionSlack)),
                start.z, -Margins.LANDED);
    }

    /**
     * A start inside a block the middle is outside of: the client was at most against it, on it or under it.
     * {@code near}: tried though it moves to no floor or ceiling.
     */
    private void against(BlockStates w, int a, boolean near) {
        start.x = x;
        start.y = y;
        start.z = z;
        start.walls.slide(w, shiftX[a], shiftZ[a]);
        if (a >= HALFWAY) {
            // What the side leaves of the slack goes up or down: into the corner with a floor, from which it steps up.
            double slid = (start.x - x) * (start.x - x) + (start.z - z) * (start.z - z);
            double rest = Math.sqrt(Math.max(shiftY[a] * shiftY[a], client.posSlack * client.posSlack - slid));
            shiftY[a] = shiftY[a] < 0.0D ? -rest : rest;
        }
        start.walls.rise(w, shiftY[a]);
        if (!near && floorFar(w, a)) {
            return;
        }
        boolean known = free(w);
        shiftX[a] = known ? start.x - x : 0.0D;
        shiftY[a] = known ? start.y - y : 0.0D;
        shiftZ[a] = known ? start.z - z : 0.0D;
        if (a < ABOVE || known && Math.abs(shiftY[a]) > Margins.LANDED) {
            tried |= 1 << a;
            unknown |= known ? 0 : 1 << a;
        }
    }

    /** The {@code a}th is one the client can have been at. */
    boolean tries(int a) {
        return (tried & 1 << a) != 0;
    }

    /** It is in a block that is not known: how far that way the client was is not either. */
    boolean unknown(int a) {
        return (unknown & 1 << a) != 0;
    }

    /** {@link #otherWeb} gives other starts than before. */
    boolean websDiffer() {
        return websDiffer;
    }

    /** The start moved from the middle by {@code (dx, dy, dz)}, with {@code (kx, ky, kz)} more motion. */
    void place(BlockStates w, double dx, double dy, double dz, double kx, double ky, double kz) {
        start.x = x + dx;
        start.y = y + dy;
        start.z = z + dz;
        start.motionX = motionX + kx;
        start.motionY = motionY + ky;
        start.motionZ = motionZ + kz;
        start.inWeb = web != (otherWeb && !nearWeb);
        if (nearWeb && !otherWeb) {
            int now = start.inside.webAt(w);
            websDiffer |= now == (web ? 0 : 1);
            start.inWeb = now < 0 ? web : now == 1;
        }
    }

    /** No block within the box at the start (one it only touches does not count). */
    boolean free(BlockStates w) {
        return start.walls.sweepFree(w, start.x, start.y, start.z, -Margins.LANDED);
    }

    /** The start is the middle again, as it was. */
    void end() {
        nearWeb = false;
        start.x = x;
        start.y = y;
        start.z = z;
        start.motionX = ownX;
        start.motionY = ownY;
        start.motionZ = ownZ;
        start.inWeb = web;
        start.onGround = ground;
        start.depthStrider = strider;
    }
}
