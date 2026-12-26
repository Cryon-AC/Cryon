package com.rajozost.anticheat.core.blocks;

import java.util.Arrays;

/**
 * Sections sent to a client while so much changed after the packet that the server no longer knew what it had sent. The
 * next tick sends those blocks again: until the client has answered past that tick, nothing in the section is known.
 */
final class LostSections {

    private static final long THIS_TICK = Long.MAX_VALUE;
    private static final long NEXT_TICK = THIS_TICK - 1L;

    private long[] sections = new long[8];
    private long[] until = new long[8];
    private int size;

    void add(long section) {
        for (int i = 0; i < size; i++) {
            if (sections[i] == section) {
                until[i] = THIS_TICK;
                return;
            }
        }
        if (size == sections.length) {
            sections = Arrays.copyOf(sections, 2 * size);
            until = Arrays.copyOf(until, 2 * size);
        }
        sections[size] = section;
        until[size++] = THIS_TICK;
    }

    /** The next tick begins with transaction {@code sequence}; {@code changes}: the tick before it, null if not known. */
    void tick(long sequence, TickChanges changes) {
        for (int i = 0; i < size; i++) {
            // Lost in the tick before, the next one's packets have yet to come; or they are written by now.
            boolean still = until[i] == NEXT_TICK && (changes == null || changes.isPendingSection(sections[i]));
            until[i] = until[i] == THIS_TICK || still ? NEXT_TICK : Math.min(until[i], sequence - 1L);
        }
    }

    /** Whether the cell's section was lost in the tick being taken over. */
    boolean next(long cell) {
        return has(cell, THIS_TICK);
    }

    /** Whether the cell is not known to a client that has answered {@code acked}. */
    boolean has(long cell, long acked) {
        for (int i = 0; i < size; i++) {
            if (acked <= until[i] && BlockKeys.x(cell) >> 4 == BlockKeys.x(sections[i])
                    && BlockKeys.y(cell) >> 4 == BlockKeys.y(sections[i])
                    && BlockKeys.z(cell) >> 4 == BlockKeys.z(sections[i])) {
                return true;
            }
        }
        return false;
    }

    void settle(long acked) {
        for (int i = size - 1; i >= 0; i--) {
            if (until[i] < acked) {
                size--;
                sections[i] = sections[size];
                until[i] = until[size];
            }
        }
    }

    void clear() {
        size = 0;
    }
}
