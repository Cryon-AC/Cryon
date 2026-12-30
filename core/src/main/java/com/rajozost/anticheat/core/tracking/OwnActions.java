package com.rajozost.anticheat.core.tracking;

/**
 * The client's own digs and clicks the server's answer to which it may not have handled, oldest first (a ring): what
 * {@link ClientBlocks} knows of each. Under its monitor.
 */
final class OwnActions {

    static final int MAX = 128;
    /** For {@link #behind}. */
    static final long NOT_YET = Long.MAX_VALUE;
    /** The {@code y} of a dig begun that broke nothing, or of a {@link ClientBlocks#LATE} that was not: near no cell. */
    static final int NOWHERE = 1 << 20;
    /** The cells a change reaches at once through its neighbours' shapes: fences, stairs, the other half of a door. */
    static final int NEIGHBOURS = 2;
    /** Vines and walls hand it on down their column. */
    static final int CHAIN = 64;

    final int[] x = new int[MAX];
    final int[] y = new int[MAX];
    final int[] z = new int[MAX];
    final int[] kind = new int[MAX];
    final int[] number = new int[MAX];
    final int[] prior = new int[MAX];
    final int[] predicted = new int[MAX];
    final long[] nanos = new long[MAX];
    /** The last transaction the client had answered and the last one the server had sent when the action arrived. */
    final long[] answered = new long[MAX];
    final long[] sequence = new long[MAX];
    /** What was sent up to then may have been so before the server handled the action; {@link #NOT_YET} known. */
    final long[] behind = new long[MAX];
    /** The server did as the client, and the world shows it: not one of several it handled in the same tick. */
    final boolean[] done = new boolean[MAX];
    final boolean[] seen = new boolean[MAX];
    /** What the blocks around it joined on the server need not be what they joined on the client. */
    final boolean[] apart = new boolean[MAX];
    /** The block of which it set a state ({@link ClientBlocks#stateOf}), or -1. */
    final int[] block = new int[MAX];
    /** How much had been sent as the action arrived, in {@link ClientBlocks}' order. */
    final long[] order = new long[MAX];
    /** The sequence of the server's answer, {@link Long#MAX_VALUE} until it is written. */
    final long[] answer = new long[MAX];
    /** Where the player stood at the action. */
    private final double[] stood = new double[3 * MAX];
    private final double[] stands = new double[3];
    private int first;
    private int size;

    int size() {
        return size;
    }

    /** Where the {@code i}th is in the arrays, the oldest first. */
    int at(int i) {
        return first + i & MAX - 1;
    }

    void clear() {
        size = 0;
    }

    /** Where the player stands as it does what follows. */
    void stands(double x, double y, double z) {
        stands[0] = x;
        stands[1] = y;
        stands[2] = z;
    }

    /** Another one; its {@link #kind}, {@link #prior}, {@link #predicted} and {@link #block} are the caller's to set. */
    int add(int x, int y, int z, int number, long nanos, long answered, long sequence, long order) {
        if (size == MAX) {
            removeFirst();
        }
        int a = at(size++);
        this.x[a] = x;
        this.y[a] = y;
        this.z[a] = z;
        this.number[a] = number;
        this.nanos[a] = nanos;
        this.answered[a] = answered;
        this.sequence[a] = sequence;
        this.order[a] = order;
        System.arraycopy(stands, 0, stood, 3 * a, 3);
        behind[a] = NOT_YET;
        answer[a] = Long.MAX_VALUE;
        seen[a] = false;
        apart[a] = false;
        return a;
    }

    private void removeFirst() {
        first = at(1);
        size--;
    }

    /** The server answered all up to {@code number} after transaction {@code sequence}. */
    void answered(int number, long sequence) {
        for (int i = 0; i < size; i++) {
            int a = at(i);
            if (this.number[a] <= number && answer[a] == Long.MAX_VALUE) {
                answer[a] = sequence;
            }
        }
    }

    /** The server handles them in their order, and answers with the number of the last. */
    boolean isHandled(int a, int handled) {
        return number[a] <= handled || answer[a] != Long.MAX_VALUE;
    }

    /** True if the server handled another action beside the {@code i}th's in the same tick before it. */
    boolean follows(int i, int handled) {
        int a = at(i);
        for (int k = 0; k < i; k++) {
            int b = at(k);
            if (!seen[b] && kind[b] != ClientBlocks.LATE && isHandled(b, handled)
                    && away(b, x[a], y[a], z[a]) <= NEIGHBOURS) {
                return true;
            }
        }
        return false;
    }

    /** True if one that the server has not answered may have changed the cell as well. */
    boolean near(int x, int y, int z) {
        for (int i = 0; i < size; i++) {
            if (away(at(i), x, y, z) <= NEIGHBOURS + 1) {
                return true;
            }
        }
        return false;
    }

    /** See {@link ClientBlocks#broken}. */
    void broken(int x, int y, int z) {
        for (int i = 0; i < size; i++) {
            int a = at(i);
            if (kind[a] == ClientBlocks.START && !seen[a] && this.x[a] == x && this.y[a] == y && this.z[a] == z) {
                kind[a] = ClientBlocks.MAYBE;
            }
        }
    }

    int away(int a, int x, int y, int z) {
        return Math.abs(x - this.x[a]) + Math.abs(y - this.y[a]) + Math.abs(z - this.z[a]);
    }

    /** True if vines or walls may hand the action on down to the cell. */
    boolean chained(int a, int x, int y, int z) {
        return y <= this.y[a] && this.y[a] - y <= CHAIN && Math.abs(x - this.x[a]) + Math.abs(z - this.z[a]) <= 1;
    }

    /** See {@link ClientBlocks#returns}. */
    int returns(long since, long answered, long tick, double[] out) {
        int n = 0;
        int before = -1;
        for (int i = size - 1; i >= 0; i--) {
            int a = at(i);
            if (y[a] != NOWHERE && nanos[a] < tick && goesBack(i, since, answered)
                    && (before < 0 || !sameStand(a, before))) {
                if (3 * n < out.length) {
                    System.arraycopy(stood, 3 * a, out, 3 * n, 3);
                }
                before = a;
                n++;
            }
        }
        return n;
    }

    private boolean sameStand(int a, int b) {
        return stood[3 * a] == stood[3 * b] && stood[3 * a + 1] == stood[3 * b + 1]
                && stood[3 * a + 2] == stood[3 * b + 2];
    }

    /**
     * True if the client may have dropped what the {@code i}th action set after {@code since} and by {@code answered}: with
     * the answer to it, or to a later one of the same cells that it made before that came. The later one holds the cell
     * on, but the client still knows where it stood at the first ({@code BlockStatePredictionHandler}).
     */
    private boolean goesBack(int i, long since, long answered) {
        int a = at(i);
        long until = answer[a];
        for (int k = i + 1; k < size && until < since; k++) {
            int b = at(k);
            if (until >= this.answered[b] && away(b, x[a], y[a], z[a]) <= 2 * NEIGHBOURS) {
                until = Math.max(until, answer[b]);
            }
        }
        return until >= since && until <= answered;
    }

    /** Those whose answer the client had handled in a tick that had answered {@code ticked}. */
    void drop(long ticked) {
        while (size > 0 && answer[first] < ticked) {
            // The later ones that a cell it changed may be held on by, see ClientBlocks.near.
            long until = answer[first];
            for (int i = 1; i < size; i++) {
                int b = at(i);
                if (until >= answered[b] && away(b, x[first], y[first], z[first]) <= 2 * NEIGHBOURS) {
                    until = Math.max(until, answer[b]);
                }
            }
            if (until >= ticked) {
                return;
            }
            removeFirst();
        }
    }
}
