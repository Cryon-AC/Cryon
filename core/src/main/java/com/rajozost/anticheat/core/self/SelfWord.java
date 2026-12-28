package com.rajozost.anticheat.core.self;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.movement.Body;

/**
 * What a modern server's entity data says of the client's own player: that it sprints and swims, and its pose. The
 * server follows the client by a trip and answers a trip later, but its word replaces what the client has until the
 * client's next tick works it out again: the box, the sprint and the swim which that tick starts with ({@link #tick}).
 *
 * <p>Network thread. A state is one int, 0 for no word: which of the two it names, and what it says.
 */
public final class SelfWord {

    /** The bits of one state. */
    public static final int BITS = 6;
    private static final int FLAGS = 1;
    private static final int SPRINTS = 2;
    private static final int SWIMS = 4;
    private static final int POSED = 8;
    private static final int POSE = 4;

    /** {@code Entity.FLAG_SPRINTING} and {@code FLAG_SWIMMING}, of the own flag byte. */
    private static final int SPRINT_FLAG = 8;
    private static final int SWIM_FLAG = 16;
    private static final int MAX = 32;
    private static final int ONE = (1 << BITS) - 1;

    private final long[] sent = new long[MAX];
    private final int[] said = new int[MAX];
    private int head;
    private int count;
    /** What the client had answered at the last {@link #tick}. */
    private long before = Long.MIN_VALUE;

    void onFlags(int flags, long seqBefore) {
        add(FLAGS | ((flags & SPRINT_FLAG) != 0 ? SPRINTS : 0) | ((flags & SWIM_FLAG) != 0 ? SWIMS : 0), seqBefore);
    }

    void onPose(int pose, long seqBefore) {
        // Any other has a box the engine does not play.
        int body = pose == ConnectionEvents.POSE_CROUCHING ? Body.CROUCHING
                : pose == ConnectionEvents.POSE_SWIMMING ? Body.SWIMMING : Body.STANDING;
        add(POSED | body << POSE, seqBefore);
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
        int kept = ((later & FLAGS) != 0 ? 0 : first & (FLAGS | SPRINTS | SWIMS))
                | ((later & POSED) != 0 ? 0 : first & ~(FLAGS | SPRINTS | SWIMS));
        return kept | later;
    }

    /**
     * At the end of a client tick, once: what may have come right before it, of a client that has answered
     * {@code acked}. Up to four different states of {@link #BITS} each, the first in the lowest: the word written after
     * the last answer may still be on its way, and one written after the answer the tick before ended with may have come
     * before that tick.
     */
    public int tick(long acked) {
        int first = 0;
        int sure = 0;
        int last = 0;
        for (int i = 0; i < count; i++) {
            int slot = (head + i) % MAX;
            if (sent[slot] == acked) {
                last = said[slot];
            } else if (sent[slot] == before) {
                first = said[slot];
            } else if (sent[slot] < acked) {
                sure = then(sure, said[slot]);
            }
        }
        while (count > 0 && sent[head] < acked) {
            head = (head + 1) % MAX;
            count--;
        }
        before = acked;
        int states = sure;
        states = with(states, then(first, sure));
        states = with(states, then(sure, last));
        return with(states, then(then(first, sure), last));
    }

    /** {@code states} and {@code state}, unless it is one of them or says nothing. */
    private static int with(int states, int state) {
        if (state == 0) {
            return states;
        }
        int at = 0;
        for (int rest = states; rest != 0; rest >>>= BITS) {
            if ((rest & ONE) == state) {
                return states;
            }
            at += BITS;
        }
        return states | state << at;
    }

    /** Whether the state's word is on the flags: on its sprint and its swim. */
    public static boolean flags(int state) {
        return (state & FLAGS) != 0;
    }

    public static boolean sprints(int state) {
        return (state & SPRINTS) != 0;
    }

    /** {@code body} ({@link Body}) with the state's swim and pose. */
    public static int body(int state, int body) {
        int b = flags(state) ? body & ~Body.SWIMS | ((state & SWIMS) != 0 ? Body.SWIMS : 0) : body;
        return (state & POSED) != 0 ? b & ~Body.POSE | state >> POSE & Body.POSE : b;
    }
}
