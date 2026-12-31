package com.rajozost.anticheat.core.self;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.movement.Body;

/**
 * What a modern server's entity data says of the client's own player: that it sprints, swims, glides and spins, and its
 * pose. The server follows the client by a trip and answers a trip later, but its word replaces what the client has until the
 * client's next tick works it out again: the box, the sprint and the swim which that tick starts with ({@link #tick}).
 * A glide ends with that word alone, and so does the pose of a spin.
 *
 * <p>Network thread. A state is some bits, 0 for no word: which of the three it names, and what it says.
 */
public final class SelfWord {

    /** The bits of one state. */
    private static final int BITS = 10;
    private static final int FLAGS = 1;
    private static final int SPRINTS = 1 << 1;
    private static final int SWIMS = 1 << 2;
    private static final int GLIDES = 1 << 3;
    private static final int ALL_FLAGS = FLAGS | SPRINTS | SWIMS | GLIDES;
    private static final int USED = 1 << 4;
    private static final int SPINS = 1 << 5;
    private static final int ALL_USE = USED | SPINS;
    private static final int POSED = 1 << 6;
    private static final int SPUN = 1 << 7;
    /** Where {@link Body#POSE} is. */
    private static final int POSE = 8;
    private static final int ALL_POSE = POSED | SPUN | Body.POSE << POSE;
    /**
     * The first state came before this tick for certain; and none of them can have come before the last one. A word that
     * waits for its proof is new only in the first tick that may have it.
     */
    private static final long CERTAIN = 1L << 62;
    private static final long NEW = 1L << 61;
    private static final long STATES = (1L << 4 * BITS) - 1L;
    /** Where the state is that a word which came for certain took the place of ({@link #passed}). */
    private static final int PASSED = 4 * BITS;

    /** {@code Entity.FLAG_SPRINTING}, of the own flag byte. */
    private static final int SPRINT_FLAG = 8;
    private static final int MAX = 32;
    private static final int ONE = (1 << BITS) - 1;

    private final long[] sent = new long[MAX];
    private final int[] said = new int[MAX];
    private int head;
    private int count;
    /** What the client had answered at the last {@link #tick}. */
    private long before = Long.MIN_VALUE;

    /** {@link ConnectionEvents#serverSelfFlags}, written after the own transaction {@code seqBefore}. */
    public void onFlags(int flags, long seqBefore) {
        add(FLAGS | ((flags & SPRINT_FLAG) != 0 ? SPRINTS : 0)
                | ((flags & ConnectionEvents.FLAG_SWIMMING) != 0 ? SWIMS : 0)
                | ((flags & ConnectionEvents.FLAG_GLIDING) != 0 ? GLIDES : 0), seqBefore);
    }

    /** {@link ConnectionEvents#serverSelfUse}. */
    void onUse(int flags, long seqBefore) {
        add(USED | ((flags & ConnectionEvents.USE_FLAG_SPIN) != 0 ? SPINS : 0), seqBefore);
    }

    void onPose(int pose, long seqBefore) {
        // Any other has a box the engine does not play.
        int body = pose == ConnectionEvents.POSE_CROUCHING ? Body.CROUCHING
                : pose == ConnectionEvents.POSE_SWIMMING ? Body.SWIMMING
                : pose == ConnectionEvents.POSE_FALL_FLYING || pose == ConnectionEvents.POSE_SPIN_ATTACK ? Body.LYING
                : Body.STANDING;
        add(POSED | (pose == ConnectionEvents.POSE_SPIN_ATTACK ? SPUN : 0) | body << POSE, seqBefore);
    }

    private void add(int word, long seqBefore) {
        int last = (head + count - 1) % MAX;
        if (count > 0 && sent[last] == seqBefore) {
            said[last] = then(said[last], word);
            return;
        }
        if (count == MAX) {
            head = (head + 1) % MAX;
            count--;
        }
        int slot = (head + count++) % MAX;
        sent[slot] = seqBefore;
        said[slot] = word;
    }

    /** Both, the later one last. */
    private static int then(int first, int later) {
        return ((later & FLAGS) != 0 ? 0 : first & ALL_FLAGS) | ((later & USED) != 0 ? 0 : first & ALL_USE)
                | ((later & POSED) != 0 ? 0 : first & ALL_POSE) | later;
    }

    /**
     * At the end of a client tick, once: what may have come right before it, of a client that has answered
     * {@code acked}. Up to four different states, the first of them {@link #state}: the word written after the last
     * answer may still be on its way, and one written after the answer the tick before ended with may have come before
     * that tick.
     */
    public long tick(long acked) {
        int first = 0;
        int sure = 0;
        int last = 0;
        int passed = 0;
        for (int i = 0; i < count; i++) {
            int slot = (head + i) % MAX;
            if (sent[slot] == acked) {
                last = said[slot];
            } else if (sent[slot] == before) {
                first = said[slot];
            } else if (sent[slot] < acked) {
                sure = then(sure, said[slot]);
            }
            passed = passed == 0 && sent[slot] < acked ? said[slot] : passed;
        }
        while (count > 0 && sent[head] < acked) {
            head = (head + 1) % MAX;
            count--;
        }
        // The same answer as in the last tick: what waits for the next one may have come before that tick already.
        boolean fresh = first == 0 && (last == 0 || before != acked);
        before = acked;
        int certain = then(first, sure);
        long states = with(with(with(with(0L, certain), sure), then(sure, last)), then(certain, last));
        states |= passed != certain ? (long) passed << PASSED : 0L;
        return states | (certain != 0 ? CERTAIN : 0L) | (fresh ? NEW : 0L) & (states != 0L ? -1L : 0L);
    }

    /** Whether {@code states} wait for their proof, as in the last tick: they may have come before it. */
    public static boolean waits(long states) {
        return states != 0L && (states & (CERTAIN | NEW)) == 0L;
    }

    /** Whether the first of {@code states}, which came for certain, says if it glides ({@link #settled}). */
    public static boolean tellsGlide(long states, boolean started, boolean ended) {
        int state = state(states);
        return (states & CERTAIN) != 0L && flags(state)
                && ((states & NEW) != 0L || !((state & GLIDES) != 0 ? ended : started));
    }

    /** Whether one of {@code states} says that a client with {@code body} glides and it does not, or the other way. */
    public static boolean turnsGlide(long states, int body) {
        for (long rest = states; state(rest) != 0; rest = rest(rest)) {
            if (((body(state(rest), body) ^ body) & Body.GLIDES) != 0) {
                return true;
            }
        }
        return false;
    }

    /** The first state of {@code states}, 0 none. */
    public static int state(long states) {
        return (int) states & ONE;
    }

    /**
     * The state the client had for certain before the first of {@code states}, 0 none: no more in the tick that sent a
     * packet, but in one before it that sent none.
     */
    public static int passed(long states) {
        return (int) (states >>> PASSED) & ONE;
    }

    /** {@code states} without the first. */
    public static long rest(long states) {
        return (states & STATES) >>> BITS;
    }

    /** {@code states} and {@code state}, unless it is one of them or says nothing. */
    private static long with(long states, int state) {
        if (state == 0) {
            return states;
        }
        int at = 0;
        for (long rest = states; rest != 0L; rest >>>= BITS) {
            if (state(rest) == state) {
                return states;
            }
            at += BITS;
        }
        return states | (long) state << at;
    }

    /** Whether the state's word is on the flags: on its sprint and its swim. */
    public static boolean flags(int state) {
        return (state & FLAGS) != 0;
    }

    /** Whether one of {@code states} names a pose. */
    public static boolean poses(long states) {
        for (long rest = states; state(rest) != 0; rest = rest(rest)) {
            if ((state(rest) & POSED) != 0) {
                return true;
            }
        }
        return false;
    }

    public static boolean sprints(int state) {
        return (state & SPRINTS) != 0;
    }

    /** {@code body} ({@link Body}) with what the state says of it. */
    public static int body(int state, int body) {
        int b = flags(state) ? body & ~(Body.SWIMS | Body.GLIDES) | ((state & SWIMS) != 0 ? Body.SWIMS : 0)
                | ((state & GLIDES) != 0 ? Body.GLIDES : 0) : body;
        b = flags(state) ? Body.dry(b) : b;
        b = (state & USED) != 0 ? b & ~Body.SPINS | ((state & SPINS) != 0 ? Body.SPINS : 0) : b;
        return (state & POSED) != 0 ? b & ~(Body.POSE | Body.SPUN) | state >> POSE & Body.POSE
                | ((state & SPUN) != 0 ? Body.SPUN : 0) : b;
    }

    /**
     * {@code body} of a client that has the first of {@code states} for certain, in what no tick of its own works out
     * again: a glide, and a spin. {@code started}: it began a glide since the word may have come, {@code ended}: it may
     * have ended one since.
     */
    public static int settled(long states, int body, boolean started, boolean ended) {
        if ((states & CERTAIN) == 0L) {
            return body;
        }
        int state = state(states);
        int b = (state & USED) != 0 ? body(state & ALL_USE, body) : body;
        return !tellsGlide(states, started, ended) ? b : (state & GLIDES) != 0 ? b | Body.GLIDES : b & ~Body.GLIDES;
    }

    /** {@link #settled} of a tick that was not played: whether it glides is what the server said last. */
    public static int skipped(long states, int body) {
        return (states & CERTAIN) == 0L ? body
                : body(state(states) & (ALL_USE | ALL_FLAGS), body) & ~Body.SWIMS | body & Body.SWIMS;
    }
}
