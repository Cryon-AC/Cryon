package com.rajozost.anticheat.core.check.lag.lift;

import com.rajozost.anticheat.core.util.MinWindow;

import java.util.Arrays;

/**
 * Whether packets wait longer right after the player's own hits, or right before them, than in the rest of the same
 * seconds, and longer among its hits than in a break of a second or two. A Backtrack that holds from a hit on does the
 * first, a FakeLag that lets go for its hits the second, and one that holds while it fights the third. Whatever the line
 * does, it does to all of them alike, seconds apart, so no calm play is needed.
 *
 * <p>When a packet reached the client, by the client's own hits: sent + the usual round trip - the hit's arrival. The way
 * down and the way up are both in the round trip, so it does not matter which is the longer. A hit that a jam on the way
 * up kept is put back to when the client's clock ({@link OwnClock}) says its tick was.
 *
 * <p>Reads {@value #BLOCK_MS} ms at a time. O(1) per packet, a few sorts per block, no allocation after start.
 */
final class HitPhases {

    static final int KEEP_ALIVES = 0;
    static final int ANSWERS = 1;
    static final int TICKS = 2;
    private static final int KINDS = 3;

    /** At the client at most {@value #AFTER_MS} ms after an own hit. */
    static final int AFTER = 0;
    /** At most {@value #BEFORE_MS} ms before one that follows {@value #PAUSE_MS} ms without. */
    static final int BEFORE = 1;
    /** Among its hits, those two included, against a break. */
    static final int DURING = 2;
    static final int PHASES = 3;
    private static final int BETWEEN = 2;
    private static final int BREAK = 3;
    private static final byte ALL = 0xF;

    static final long BLOCK_MS = 20_000L;
    private static final float AFTER_MS = 50.0F;
    private static final float BEFORE_MS = 100.0F;
    private static final float PAUSE_MS = 200.0F;
    /** This long after the last hit the fight is over, and this long before the next one it may be on again. */
    private static final float FIGHT_MS = 1_000.0F;
    private static final float CLOSE_MS = 300.0F;
    /** So much calm play before the first hit is kept, up to twice as much; and so much after the last. */
    private static final long QUIET_MS = 5_000L;
    private static final long OVER_MS = 3_500L;
    private static final double MS = 1e6;
    /** One a tick, and some more after a stall. */
    static final int CAPACITY = (int) (BLOCK_MS + 2 * QUIET_MS) / 50 * 5 / 4;
    /** Fewer say nothing of a phase, or of the rest. */
    private static final int MIN_IN_PHASE = 3;
    private static final int MIN_REST = 4;
    /** No difference is known better than this (ms). */
    private static final double LEAST_ERROR = 0.5D;
    /** This many values in a row stray alike. */
    private static final double ALIKE = 2.0D;
    /** A tick is late by the earliest of this long, if the clock has run for {@value #CLOCK_TICKS} ticks. */
    private static final long FLOOR_NANOS = 2_000_000_000L;
    private static final int CLOCK_TICKS = 10;
    /** How late a hit was is not known. */
    private static final float UNKNOWN = -1.0F;

    private final Stamped[] kinds = new Stamped[KINDS];
    private final Stamped hits = new Stamped(CAPACITY);
    /** Hits that wait for their tick to say how late it was. */
    private int unplaced;
    /** Ticks of the client's clock since it started over. */
    private int ran;
    private final MinWindow floor = new MinWindow(FLOOR_NANOS);
    /** Everything is kept from here on. */
    private boolean started;
    private long start;
    private long firstHit;
    private long lastHit;

    /** The phase of each value of the kind that is read, as one bit, and those of the phases that are measured. */
    private final byte[] phases = new byte[CAPACITY];
    private final Samples some;
    private final Samples.Level inPhase = new Samples.Level();
    private final Samples.Level rest = new Samples.Level();

    /** The last block, per kind and phase: ms above the rest, its standard error squared, negative if not known. */
    final double[][] lift = new double[KINDS][PHASES];
    final double[][] errorSq = new double[KINDS][PHASES];

    /** {@code scratch}: as in {@link Samples}, at least {@link #CAPACITY} long. */
    HitPhases(float[] scratch) {
        some = new Samples(CAPACITY, scratch);
        for (int kind = 0; kind < KINDS; kind++) {
            kinds[kind] = new Stamped(CAPACITY);
        }
    }

    /** An answer of {@code kind} to something written at {@code sent}. */
    void answer(int kind, long sent, float ms) {
        if (started && sent - start >= 0L) {
            kinds[kind].add((float) ((sent - start) / MS), ms);
        }
    }

    void hit(long nanos) {
        if (!started) {
            return;
        }
        if (hits.size == 0) {
            firstHit = nanos;
        }
        lastHit = nanos;
        if (hits.add((float) ((nanos - start) / MS), 0.0F)) {
            unplaced++;
        }
    }

    /**
     * A tick that came {@code late} ms by the client's clock; {@code runs}: the clock did not start over with it; {@code
     * sure}: it counted the last ticks right.
     */
    void tick(long nanos, float late, boolean runs, boolean sure) {
        ran++;
        if (!runs) {
            floor.restart(FLOOR_NANOS);
            ran = 0;
        }
        floor.add(nanos, (long) (late * MS));
        float over = late - (float) (floor.min(nanos) / MS);
        for (; unplaced > 0; unplaced--) {
            hits.at[hits.size - unplaced] -= over;
            hits.ms[hits.size - unplaced] = ran < CLOCK_TICKS || !sure ? UNKNOWN : over;
        }
        if (!started) {
            started = true;
            start = nanos;
        } else if (hits.size == 0 && nanos - start > 2 * QUIET_MS * 1_000_000L) {
            forget(QUIET_MS);
        }
        if (runs) {
            // By the clock itself: the earliest of the last seconds would follow a hold that lasts as long.
            kinds[TICKS].add((float) ((nanos - start) / MS) - over, late);
        } else {
            kinds[TICKS].size = 0;
        }
    }

    /** True once the block has all it takes: {@value #BLOCK_MS} ms with hits, or the fight is over. */
    boolean full(long nanos) {
        return started && hits.size > 0
                && (nanos - firstHit > BLOCK_MS * 1_000_000L || nanos - lastHit > OVER_MS * 1_000_000L);
    }

    /** Reads the block into {@link #lift} and starts the next one. */
    void settle() {
        for (int kind = 0; kind < KINDS; kind++) {
            settle(kind);
            kinds[kind].size = 0;
        }
        hits.size = 0;
        unplaced = 0;
        started = false;
    }

    /** No hit yet: the oldest {@code ms} are too long ago for the next one. */
    private void forget(long ms) {
        start += ms * 1_000_000L;
        for (Stamped kind : kinds) {
            kind.forget(ms);
        }
    }

    private void settle(int kind) {
        Stamped values = kinds[kind];
        float usual = 0.0F;
        if (kind != TICKS) {
            Arrays.fill(phases, 0, values.size, ALL);
            measure(values, ALL, rest);
            usual = (float) rest.ms[Samples.MIDDLE];
        }
        int next = 0;
        for (int i = 0; i < values.size; i++) {
            float at = values.at[i] + usual;
            while (next < hits.size && hits.at[next] <= at) {
                next++;
            }
            int phase = phase(next == 0 ? Float.MAX_VALUE : at - hits.at[next - 1],
                    next == hits.size ? Float.MAX_VALUE : hits.at[next] - at);
            // What a jam brings together with a hit looks as if it came before it, unless the hit is put back too.
            phases[i] = phase == BEFORE && hits.ms[next] == UNKNOWN ? 0 : (byte) (1 << phase);
        }
        compare(kind, AFTER, 1 << AFTER, 1 << BEFORE | 1 << BETWEEN);
        compare(kind, BEFORE, 1 << BEFORE, 1 << AFTER | 1 << BETWEEN);
        compare(kind, DURING, 1 << AFTER | 1 << BEFORE | 1 << BETWEEN, 1 << BREAK);
    }

    private void measure(Stamped values, int in, Samples.Level level) {
        some.clear();
        for (int i = 0; i < values.size; i++) {
            if ((phases[i] & in) != 0) {
                some.add(values.ms[i]);
            }
        }
        some.measure(level);
    }

    private static int phase(float since, float until) {
        if (since > PAUSE_MS && until < BEFORE_MS) {
            return BEFORE;
        }
        return since < AFTER_MS ? AFTER : since < FIGHT_MS || until < CLOSE_MS ? BETWEEN : BREAK;
    }

    /** The values of the phases {@code in} against those of {@code out}. */
    private void compare(int kind, int phase, int in, int out) {
        measure(kinds[kind], in, inPhase);
        measure(kinds[kind], out, rest);
        int least = phase != DURING ? MIN_IN_PHASE : kind == KEEP_ALIVES ? FightLift.KEEP_ALIVES : FightLift.ANSWERS;
        if (inPhase.count < least || rest.count < MIN_REST) {
            errorSq[kind][phase] = -1.0D;
            return;
        }
        int band = Samples.MIDDLE;
        lift[kind][phase] = inPhase.ms[band] - rest.ms[band];
        // A few values do not show how they stray: they do as the others do.
        double inside = Math.max(inPhase.errorSq[band], rest.errorSq[band] * rest.count / inPhase.count);
        double outside = Math.max(rest.errorSq[band], inPhase.errorSq[band] * inPhase.count / rest.count);
        errorSq[kind][phase] = LEAST_ERROR * LEAST_ERROR + ALIKE * (inside + outside);
    }

    /** Values by when they were taken (ms since the block began). */
    private static final class Stamped {
        final float[] at;
        final float[] ms;
        int size;

        Stamped(int capacity) {
            at = new float[capacity];
            ms = new float[capacity];
        }

        void forget(float before) {
            int kept = 0;
            for (int i = 0; i < size; i++) {
                if (at[i] >= before) {
                    at[kept] = at[i] - before;
                    ms[kept++] = ms[i];
                }
            }
            size = kept;
        }

        /** False if there are too many already. */
        boolean add(float at, float ms) {
            if (size == this.at.length) {
                return false;
            }
            this.at[size] = at;
            this.ms[size++] = ms;
            return true;
        }
    }
}
