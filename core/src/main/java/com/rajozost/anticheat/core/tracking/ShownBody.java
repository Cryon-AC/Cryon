package com.rajozost.anticheat.core.tracking;

import java.util.Arrays;

/** An entity of {@link Bodies}: every place the client may show it at. */
final class ShownBody {

    /**
     * The share of its way that one sent to a new place in every tick has left after those ticks (each takes a third of
     * the way, or a tenth): the client shows it that far behind, which is blocks after a far move.
     */
    private static final double LEFT_PLAYER = 8.0D / 27.0D;
    private static final double LEFT_OTHER = Math.pow(0.9D, 10.0D);
    /** Rounding. */
    static final double MARGIN = 1.0D / 64.0D;
    /** How far a client may have steered its boat from the server's. */
    private static final double FAR = 1024.0D;
    static final int NONE = -1;
    static final long NOT = Long.MIN_VALUE;
    /** Where it is on its way to is not known before it is sent anywhere again. */
    static final long UNKNOWN_PLACE = Long.MAX_VALUE;

    final int id;
    final boolean player;
    /** It only pushes, as a player does. */
    boolean pushes;
    /** A boat, which stands in the way: half the width of its box ({@link #halfWidth} is how far it pushes), else 0. */
    double solid;
    /** It is on its way for {@link Bodies#SETTLE_PLAYER} ticks at most. */
    boolean quick;
    /** Half the width and the height, with its scale and {@link #MARGIN}: the least and the most it ever had. */
    double leastHalf = Double.POSITIVE_INFINITY;
    double mostHalf;
    double leastHeight = Double.POSITIVE_INFINITY;
    double mostHeight;
    /** Index in {@link Bodies}'s list. */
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

    ShownBody(int id, boolean player) {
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
        shown(px, py, pz);
    }

    /** The client shows it there, and showed it nowhere else. */
    void onlyAt(double px, double py, double pz) {
        clear(box, 0);
        clear(box, 6);
        shown(px, py, pz);
    }

    /** The client may show it at any place it could have steered it to, until it is sent somewhere again. */
    void anywhere() {
        changed = UNKNOWN_PLACE;
        shown(x - FAR, y - FAR, z - FAR);
        shown(x + FAR, y + FAR, z + FAR);
    }

    /** The client may show it there, too. */
    void shown(double px, double py, double pz) {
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
     * surely been on its way to the newer one's places for long enough. It is on no way from an {@link #UNKNOWN_PLACE}.
     */
    void settle(long settled, long sent) {
        if (settled > changed) {
            // It got there.
            clear(box, 0);
            at(x, y, z, changed);
            System.arraycopy(box, 0, box, 6, 6);
            since = sent;
        } else if (settled > since && changed != UNKNOWN_PLACE) {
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

    /**
     * It rides what is shown somewhere in {@code on}, and its middle is within that one's box: every vehicle seats its
     * riders there ({@code Entity.positionRider}). Until it has surely got on it may still be where it was.
     */
    void sits(double[] on, long settled, double seat) {
        if (settled > changed) {
            clear(box, 0);
            clear(box, 6);
        }
        for (int i = 0; i < 3; i++) {
            double down = i == 1 ? seat + mostHeight / 2.0D : mostHalf;
            double up = i == 1 ? seat + mostHeight : mostHalf;
            box[i] = Math.min(box[i], Math.min(on[i], on[i + 6]) - down);
            box[i + 3] = Math.max(box[i + 3], Math.max(on[i + 3], on[i + 9]) + up);
        }
    }

    /**
     * A boat of which nothing the client has not {@code settled} has moved it or put it there, and that nobody rides or
     * destroyed: the client shows it where the server has it, and does not move it itself ({@code AbstractBoat.tick}).
     */
    boolean rests(long settled) {
        return solid > 0.0D && settled > changed && settled > spawned && vehicle == NONE && destroyed == NOT;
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
