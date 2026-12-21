package com.rajozost.anticheat.core.movement;

/**
 * What the client may hold of the piston moves around the player ({@link PredictionWorld#pistonMoves}), for
 * {@link MovementPredictor}. The server knows each move's three events ({@code S24}, its echo, its end) only to within
 * the transactions around them, so each tick has a few variants: for every hypothesis kept from the last tick, every
 * way the events the client may have handled before this tick can have fallen. A variant is that hypothesis'
 * {@link PistonMotion} with the last tick's tile entity updates (the pushes, onto the tick's start) and the events
 * applied. After the tick only the variants that explain the client's position are kept; with none, the closest.
 *
 * <p>The head's shared bounds ({@link PistonMotion#headBounds}) are taken as the full cube; a tick whose result
 * another of them would change is reported ({@link #headSensitive}) so that a miss there is not judged.
 *
 * <p>Fixed capacity, allocated at the first piston, then no allocation. Not thread-safe.
 */
final class PistonHypotheses {

    /** Listed moves followed at once; more and the ticks are not judged until they end. */
    static final int MAX_MOVES = 4;
    /** Hypotheses kept between ticks. */
    static final int MAX_HYPOTHESES = 16;
    /** Variants tried in one tick. */
    static final int MAX_VARIANTS = 32;
    /** Events per move ({@link PredictionWorld#PISTON_START}, {@code ECHO}, {@code END}); a stage counts them. */
    private static final int EVENTS = 3;

    private PistonMotion[] motion;
    private PistonMove[][] moves;
    private int[][] stages;
    private int[] moveCount;
    private int count;
    /** A tick the moves could not be followed through: no tick is judged until no move is listed. */
    private boolean lost;

    private final PistonMove[] listed = new PistonMove[MAX_MOVES];
    private final int[] status = new int[MAX_MOVES * EVENTS];
    private int listedCount;
    private PredictionWorld world;

    private int[] varHyp;
    private int[][] varTarget;
    private PistonMotion[] varMotion;
    private double[] varScore;
    private int variants;
    /** Each hypothesis' stage per listed move (scratch of {@link #begin}). */
    private int[][] aligned;
    private final int[] radix = new int[MAX_MOVES];
    private final int[] digit = new int[MAX_MOVES];

    // The next tick's hypotheses (built by end, swapped in).
    private PistonMotion[] nextMotion;
    private PistonMove[][] nextMoves;
    private int[][] nextStages;
    private int[] nextMoveCount;

    private void allocate() {
        motion = new PistonMotion[MAX_HYPOTHESES];
        nextMotion = new PistonMotion[MAX_HYPOTHESES];
        moves = new PistonMove[MAX_HYPOTHESES][MAX_MOVES];
        nextMoves = new PistonMove[MAX_HYPOTHESES][MAX_MOVES];
        stages = new int[MAX_HYPOTHESES][MAX_MOVES];
        nextStages = new int[MAX_HYPOTHESES][MAX_MOVES];
        moveCount = new int[MAX_HYPOTHESES];
        nextMoveCount = new int[MAX_HYPOTHESES];
        aligned = new int[MAX_HYPOTHESES][MAX_MOVES];
        for (int i = 0; i < MAX_HYPOTHESES; i++) {
            motion[i] = new PistonMotion();
            nextMotion[i] = new PistonMotion();
        }
        varHyp = new int[MAX_VARIANTS];
        varTarget = new int[MAX_VARIANTS][MAX_MOVES];
        varMotion = new PistonMotion[MAX_VARIANTS];
        varScore = new double[MAX_VARIANTS];
        for (int i = 0; i < MAX_VARIANTS; i++) {
            varMotion[i] = new PistonMotion();
        }
    }

    /** Forgets every move (a new world, a respawn): the client's piston moves there are not this world's. */
    void forget() {
        count = 0;
        lost = false;
        variants = 0;
    }

    /** The tick could not be followed (not predicted): the moves are lost until none is listed. */
    void lose(BlockStates w) {
        variants = 0;
        if (count > 0 || w instanceof PredictionWorld && ((PredictionWorld) w).pistonMoves() > 0) {
            lostWhy = "not predicted";
            lost = true;
        }
        count = 0;
    }

    /**
     * Sets up this tick's variants from the world's listed moves. Returns their number: 0 when no move is listed or
     * followed (the tick is predicted in the world as it is), -1 when the moves cannot be followed in this tick (the
     * tick is predicted in the world as it is and must not be judged).
     */
    int begin(BlockStates w, double px, double py, double pz) {
        variants = 0;
        if (!(w instanceof PredictionWorld)) {
            count = 0;
            return 0;
        }
        PredictionWorld pw = (PredictionWorld) w;
        int n = pw.pistonMoves();
        if (lost) {
            if (n == 0) {
                // Every move has ended on the client: its cells are the world's again. The tile entity updates after
                // the last tick may still have pushed this tick's start, so this tick is not judged either.
                lost = false;
            }
            return -1;
        }
        if (n == 0 && count == 0) {
            return 0;
        }
        if (n > MAX_MOVES) {
            return lose("moves");
        }
        if (motion == null) {
            allocate();
        }
        world = pw;
        listedCount = n;
        for (int j = 0; j < n; j++) {
            listed[j] = pw.pistonMove(j);
            for (int e = 0; e < EVENTS; e++) {
                status[j * EVENTS + e] = pw.pistonEvent(j, e);
            }
        }
        // A move the world no longer lists has ended on the client: every event it has not applied yet was handled
        // before this tick (the last tick's tile entity updates still pushed first).
        for (int h = 0; h < count; h++) {
            for (int k = 0; k < moveCount[h]; k++) {
                PistonMove m = moves[h][k];
                if (stages[h][k] >= EVENTS || indexOf(m) >= 0) {
                    continue;
                }
                if (listedCount == MAX_MOVES) {
                    return lose("carried");
                }
                listed[listedCount] = m;
                for (int e = 0; e < EVENTS; e++) {
                    status[listedCount * EVENTS + e] = PredictionWorld.PISTON_YES;
                }
                listedCount++;
            }
        }
        n = listedCount;
        if (n == 0) {
            boolean active = false;
            for (int h = 0; h < count && !active; h++) {
                active = motion[h].active();
            }
            if (!active) {
                // Every move has ended in every hypothesis: the cells are the world's.
                count = 0;
                return 0;
            }
        }
        if (count == 0) {
            // The first tick with a listed move: one hypothesis, nothing handled yet.
            motion[0].reset(pw);
            moveCount[0] = 0;
            count = 1;
        }
        for (int h = 0; h < count; h++) {
            for (int j = 0; j < n; j++) {
                int s = 0;
                for (int k = 0; k < moveCount[h]; k++) {
                    if (moves[h][k] == listed[j]) {
                        s = stages[h][k];
                        break;
                    }
                }
                aligned[h][j] = s;
            }
        }
        for (int h = 0; h < count; h++) {
            // Mixed radix over the moves: each move's possible stages after this tick's packets.
            long combos = 1L;
            for (int j = 0; j < n; j++) {
                int lo = lowest(j, aligned[h][j]);
                int hi = highest(j, aligned[h][j]);
                if (hi >= lo && far(listed[j], px, py, pz)) {
                    // Too far for any of its moving blocks to reach the player before it ends: when the client
                    // handled it changes nothing the prediction sees, so one way is followed.
                    lo = hi;
                }
                radix[j] = hi < lo ? 0 : hi - lo + 1;
                digit[j] = lo;
                combos *= radix[j];
            }
            if (combos == 0L) {
                continue; // an event this hypothesis cannot have handled is certain: it is not the client's
            }
            if (variants + combos > MAX_VARIANTS) {
                return lose("variants");
            }
            for (long c = 0; c < combos; c++) {
                int v = variants++;
                varHyp[v] = h;
                long rest = c;
                for (int j = 0; j < n; j++) {
                    varTarget[v][j] = digit[j] + (int) (rest % radix[j]);
                    rest /= radix[j];
                }
                varScore[v] = Double.MAX_VALUE;
            }
        }
        if (variants == 0) {
            return lose("none");
        }
        return variants;
    }

    /**
     * Blocks between the player and a move's nearest cell beyond which its timing cannot matter: a move ends within
     * three ticks of its {@code S24}, and nothing but a knockback moves a player two blocks a tick.
     */
    static final double FAR = 8.0D;

    private static boolean far(PistonMove m, double px, double py, double pz) {
        double best = Double.MAX_VALUE;
        for (int i = -1; i < m.cells(); i++) {
            double x = i < 0 ? m.x : m.cellX(i);
            double y = i < 0 ? m.y : m.cellY(i);
            double z = i < 0 ? m.z : m.cellZ(i);
            double dx = Math.max(0.0D, Math.abs(px - (x + 0.5D)) - 0.5D);
            double dy = Math.max(0.0D, Math.abs(py + 0.9D - (y + 0.5D)) - 1.4D);
            double dz = Math.max(0.0D, Math.abs(pz - (z + 0.5D)) - 0.5D);
            best = Math.min(best, Math.max(dx, Math.max(dy, dz)));
        }
        return best > FAR;
    }

    private int indexOf(PistonMove m) {
        for (int j = 0; j < listedCount; j++) {
            if (listed[j] == m) {
                return j;
            }
        }
        return -1;
    }

    /** Tests: why the moves were last lost. */
    String lostWhy = "";

    private int lose(String why) {
        lostWhy = why;
        lost = true;
        count = 0;
        variants = 0;
        return -1;
    }

    /** The lowest stage move {@code j} can reach from stage {@code s}: every certainly handled event applied. */
    private int lowest(int j, int s) {
        int lo = s;
        for (int e = s; e < EVENTS; e++) {
            if (status[j * EVENTS + e] == PredictionWorld.PISTON_YES) {
                lo = e + 1;
            }
        }
        return lo;
    }

    /** The highest stage move {@code j} can reach from stage {@code s}: events applied while each may be handled. */
    private int highest(int j, int s) {
        int hi = s;
        while (hi < EVENTS && status[j * EVENTS + hi] != PredictionWorld.PISTON_NO) {
            hi++;
        }
        return hi;
    }

    /**
     * Variant {@code v} for a tick starting from {@code start}: the last tick's tile entity updates push the start,
     * then the events this variant handled before the tick are applied. Returns the world the tick moves in.
     */
    PistonMotion apply(int v, PlayerPhysics start) {
        PistonMotion m = varMotion[v];
        int h = varHyp[v];
        m.copyFrom(motion[h]);
        m.wrap(world);
        m.tickAfter(start);
        // Packets in write order: the S24s first, then the echoes, then the ends (each a later server tick).
        for (int e = 0; e < EVENTS; e++) {
            for (int j = 0; j < listedCount; j++) {
                if (aligned[h][j] <= e && varTarget[v][j] > e) {
                    PistonMove move = listed[j];
                    if (e == 0) {
                        m.start(move);
                    } else if (e == 1) {
                        m.echo(move);
                    } else {
                        m.placed(move);
                    }
                }
            }
        }
        return m;
    }

    private int[] alias;
    private double[] startState;

    /**
     * After {@link #apply} of every variant from the same start: a variant whose world and pushed start equal an
     * earlier one's ends where that one does, so it is not searched again ({@link #alias}, -1 for none).
     */
    int aliasOf(int v, PlayerPhysics start) {
        if (alias == null) {
            alias = new int[MAX_VARIANTS];
            startState = new double[MAX_VARIANTS * 7];
        }
        int o = v * 7;
        startState[o] = start.x;
        startState[o + 1] = start.y;
        startState[o + 2] = start.z;
        startState[o + 3] = start.motionX;
        startState[o + 4] = start.motionY;
        startState[o + 5] = start.motionZ;
        startState[o + 6] = (start.onGround ? 1 : 0) + (start.collidedHorizontally ? 2 : 0) + (start.inWeb ? 4 : 0);
        alias[v] = -1;
        for (int u = 0; u < v; u++) {
            if (alias[u] >= 0) {
                continue;
            }
            int q = u * 7;
            boolean same = true;
            for (int k = 0; k < 7 && same; k++) {
                same = startState[q + k] == startState[o + k];
            }
            if (same && varMotion[u].headSensitive == varMotion[v].headSensitive && varMotion[u].sameAs(varMotion[v])) {
                alias[v] = u;
                return u;
            }
        }
        return -1;
    }

    /** Every aliased variant takes the score of the one it equals (after a start's search). */
    void resolveAliases() {
        if (alias == null) {
            return;
        }
        for (int v = 0; v < variants; v++) {
            if (alias[v] >= 0) {
                score(v, varScore[alias[v]]);
            }
        }
    }

    /** The closest variant {@code v} ended to the client in this tick (the predictor's score). */
    void score(int v, double score) {
        if (score < varScore[v]) {
            varScore[v] = score;
        }
    }

    double scoreOf(int v) {
        return varScore[v];
    }

    boolean uncertain(int v) {
        return varMotion[v].uncertain;
    }

    /** True if any variant's pushes or collisions depended on the head's shared bounds in this tick. */
    boolean headSensitive() {
        for (int v = 0; v < variants; v++) {
            if (varMotion[v].headSensitive) {
                return true;
            }
        }
        return false;
    }

    /**
     * Keeps the variants that ended within {@code keep} of the client (and {@code best} always) as the next tick's
     * hypotheses; equal ones once. More than {@link #MAX_HYPOTHESES}: the moves are lost.
     */
    void end(double keep, int best) {
        int n = 0;
        for (int v = 0; v < variants; v++) {
            if (v != best && !(varScore[v] <= keep)) {
                continue;
            }
            boolean seen = false;
            for (int k = 0; k < n && !seen; k++) {
                seen = nextMotion[k].sameAs(varMotion[v]) && sameStages(k, v);
            }
            if (seen) {
                continue;
            }
            if (n == MAX_HYPOTHESES) {
                lostWhy = "hypotheses";
                lost = true;
                count = 0;
                variants = 0;
                return;
            }
            nextMotion[n].copyFrom(varMotion[v]);
            nextMoveCount[n] = listedCount;
            for (int j = 0; j < listedCount; j++) {
                nextMoves[n][j] = listed[j];
                nextStages[n][j] = varTarget[v][j];
            }
            n++;
        }
        PistonMotion[] m = motion;
        motion = nextMotion;
        nextMotion = m;
        PistonMove[][] mv = moves;
        moves = nextMoves;
        nextMoves = mv;
        int[][] st = stages;
        stages = nextStages;
        nextStages = st;
        int[] mc = moveCount;
        moveCount = nextMoveCount;
        nextMoveCount = mc;
        count = n;
        variants = 0;
    }

    private boolean sameStages(int k, int v) {
        for (int j = 0; j < listedCount; j++) {
            if (nextStages[k][j] != varTarget[v][j]) {
                return false;
            }
        }
        return true;
    }

    /** Hypotheses kept for the next tick. */
    int hypotheses() {
        return count;
    }

    boolean lost() {
        return lost;
    }
}
