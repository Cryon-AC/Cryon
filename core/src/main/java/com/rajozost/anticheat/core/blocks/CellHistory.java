package com.rajozost.anticheat.core.blocks;

import com.rajozost.anticheat.core.movement.BlockStates;

/**
 * What one client may hold at one block: the states it may have had, and what happened to the block since, in the
 * client's order. The client has handled a packet written after transaction {@code n} once it has answered a later one;
 * when it has answered exactly {@code n} it may have. Its own actions come where it did them: after the packets it had
 * handled by then. {@link #fold} plays that up to a tick.
 */
final class CellHistory {

    /** A packet with the block's state; the others are {@link OwnClicks}'. */
    static final int SENT = 0;
    /**
     * A packet that spawns a falling block (its id the state) here. {@code EntityFallingBlock.onUpdate} takes that block
     * away in its first tick, after the player's move and before the server sends the change; until then it may be there.
     */
    static final int FALLS = -1;

    private static final int MAX_EVENTS = 16;

    long cell;
    /** What it may have been before the first event. */
    final StateSet base = new StateSet();
    /** {@link #base} is what the client made of the block itself, not what the server sent last. */
    boolean own;
    int size;
    private final byte[] kinds = new byte[MAX_EVENTS];
    private final byte[] faces = new byte[MAX_EVENTS];
    private final int[] states = new int[MAX_EVENTS];
    private final long[] sequences = new long[MAX_EVENTS];
    /** An own action's or a packet's time. */
    private final long[] stamps = new long[MAX_EVENTS];
    /** An own action that came with a packet the client may have handled before it or after it. */
    private final boolean[] ties = new boolean[MAX_EVENTS];

    void begin(long cell, int state) {
        this.cell = cell;
        base.set(state);
        own = false;
        size = 0;
    }

    /** What was sent so far is not known, only when. */
    void forget() {
        base.set(BlockStates.UNKNOWN);
        for (int i = 0; i < size; i++) {
            states[i] = BlockStates.UNKNOWN;
        }
    }

    void sent(int state, long sequence, long packet) {
        insert(size, SENT, 0, state, sequence, packet, false);
    }

    void falls(int id, long sequence, long packet) {
        insert(size, FALLS, 0, id, sequence, packet, false);
    }

    private boolean isPacket(int event) {
        return kinds[event] <= SENT;
    }

    /** Whether a packet sent after {@code sequence} came after all the client did up to {@code nanos}. */
    static boolean later(long sequence, long packet, long acked, long nanos) {
        return sequence > acked || sequence == acked && packet - nanos > 0L;
    }

    /** The client did {@code kind} having answered {@code acked}. */
    void own(int kind, int face, int state, long acked, long nanos) {
        int at = size;
        while (at > 0 && isPacket(at - 1) && later(sequences[at - 1], stamps[at - 1], acked, nanos)) {
            at--;
        }
        boolean tie = false;
        for (int i = 0; i < at; i++) {
            tie |= kinds[i] == SENT && sequences[i] == acked;
        }
        insert(at, kind, face, state, acked, nanos, tie);
    }

    private void insert(int at, int kind, int face, int state, long sequence, long stamp, boolean tie) {
        if (size == MAX_EVENTS) {
            mergeOldest();
            at = Math.max(0, at - 1);
        }
        int after = size - at;
        System.arraycopy(kinds, at, kinds, at + 1, after);
        System.arraycopy(faces, at, faces, at + 1, after);
        System.arraycopy(states, at, states, at + 1, after);
        System.arraycopy(sequences, at, sequences, at + 1, after);
        System.arraycopy(stamps, at, stamps, at + 1, after);
        System.arraycopy(ties, at, ties, at + 1, after);
        kinds[at] = (byte) kind;
        faces[at] = (byte) face;
        states[at] = state;
        sequences[at] = sequence;
        stamps[at] = stamp;
        ties[at] = tie;
        size++;
    }

    /** Too much at one block: {@link #base} is what it may have been before the oldest event or after it. */
    private void mergeOldest() {
        for (int s = 0, before = base.size; s < before && s < base.size; s++) {
            if (kinds[0] == SENT) {
                base.add(states[0]);
            } else if (kinds[0] != FALLS) {
                OwnClicks.apply(kinds[0], faces[0], states[0], base.states[s], base);
            } else if (base.hasBlock(states[0])) {
                base.add(0);
            }
        }
        own |= kinds[0] != SENT;
        drop(1);
    }

    private void drop(int events) {
        int left = size - events;
        System.arraycopy(kinds, events, kinds, 0, left);
        System.arraycopy(faces, events, faces, 0, left);
        System.arraycopy(states, events, states, 0, left);
        System.arraycopy(sequences, events, sequences, 0, left);
        System.arraycopy(stamps, events, stamps, 0, left);
        System.arraycopy(ties, events, ties, 0, left);
        size = left;
    }

    /**
     * What the block may be in a client tick at {@code nanos} that had answered {@code acked}, left in {@code out}, after
     * the first {@code events} events. {@code next} is scratch.
     */
    void fold(int events, long acked, long nanos, StateSet out, StateSet next) {
        out.copyFrom(base);
        int lastSent = BlockStates.UNKNOWN;
        for (int i = 0; i < events; i++) {
            if (kinds[i] == SENT) {
                if (later(sequences[i], stamps[i], acked, nanos)) {
                    continue;
                }
                lastSent = states[i];
                if (sequences[i] < acked) {
                    out.set(lastSent);
                } else {
                    out.add(lastSent);
                }
            } else if (kinds[i] == FALLS) {
                if (!later(sequences[i], stamps[i], acked, nanos) && out.hasBlock(states[i])) {
                    out.add(0);
                }
            } else if (stamps[i] - nanos <= 0L) {
                next.size = 0;
                for (int s = 0; s < out.size; s++) {
                    OwnClicks.apply(kinds[i], faces[i], states[i], out.states[s], next);
                }
                if (ties[i]) {
                    next.add(lastSent);
                }
                out.copyFrom(next);
            }
        }
    }

    /** Folds into {@link #base} what every tick still to be read (from {@code acked} and {@code nanos} on) is after. */
    void settle(long acked, long nanos, StateSet out, StateSet next) {
        int done = 0;
        while (done < size) {
            if (isPacket(done) ? sequences[done] >= acked : stamps[done] - nanos > 0L) {
                break;
            }
            // A packet and the own actions that may have come before or after it go together.
            int run = done + 1;
            while (run < size && ties[run]) {
                run++;
            }
            if (run > done + 1 && stamps[run - 1] - nanos > 0L) {
                break;
            }
            done = run;
        }
        if (done > 0) {
            fold(done, acked, nanos, out, next);
            base.copyFrom(out);
            own = kinds[done - 1] != SENT;
            drop(done);
        }
    }

    /** {@link BlockStates#decidedBy} in that tick: the one packet or own action that is in doubt, else the cell itself. */
    long decidedBy(long acked, long nanos) {
        long alone = Long.MIN_VALUE | cell;
        long by = base.size > 1 ? alone : 0L;
        for (int i = 0; i < size; i++) {
            long event;
            if (kinds[i] == SENT) {
                if (sequences[i] != acked || later(acked, stamps[i], acked, nanos)) {
                    continue;
                }
                event = stamps[i];
            } else if (kinds[i] == FALLS) {
                if (later(sequences[i], stamps[i], acked, nanos)) {
                    continue;
                }
                event = stamps[i];
            } else if (stamps[i] - nanos <= 0L) {
                // A used item changed one of the cells it may have met, not all of them.
                event = kinds[i] == OwnClicks.POUR || kinds[i] == OwnClicks.SCOOP ? alone
                        : Long.MIN_VALUE / 2L + stamps[i];
            } else {
                continue;
            }
            by = by == 0L || by == event ? event : alone;
        }
        return by;
    }

    @Override
    public String toString() {
        StringBuilder b = new StringBuilder("base");
        for (int i = 0; i < base.size; i++) {
            b.append(' ').append(Integer.toHexString(base.states[i]));
        }
        for (int i = 0; i < size; i++) {
            b.append("; ").append(kinds[i]).append(' ').append(Integer.toHexString(states[i])).append(" at ")
                    .append(sequences[i]).append(ties[i] ? " or before" : "");
        }
        return b.toString();
    }
}
