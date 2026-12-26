package com.rajozost.anticheat.core.blocks;

import com.rajozost.anticheat.core.util.LongIntMap;

import java.util.Arrays;

/** What one server tick changed in the copied sections of a world ({@link WorldBlocks}). */
final class TickChanges {

    /** Not changed in this tick ({@link #before}). */
    static final int SAME = -2;

    private final LongIntMap index = new LongIntMap();
    private long[] cells = new long[64];
    private int[] states = new int[64];
    private int count;
    /** Changed after the tick's packets were written, or still to be sent: a section sent in this tick may hold either. */
    private long[] pending = new long[16];
    private int pendingCount;
    /** Sections with any block {@link #pending}. */
    private long[] pendingSections = new long[16];
    private int pendingSectionCount;

    void clear() {
        if (count > 0) {
            index.clear();
        }
        count = 0;
        pendingCount = 0;
        pendingSectionCount = 0;
    }

    void changed(long cell, int before) {
        if (count == cells.length) {
            cells = Arrays.copyOf(cells, 2 * count);
            states = Arrays.copyOf(states, 2 * count);
        }
        cells[count] = cell;
        states[count++] = before;
        index.put(cell, before, SAME);
    }

    void pending(long cell) {
        if (pendingCount == pending.length) {
            pending = Arrays.copyOf(pending, 2 * pendingCount);
        }
        pending[pendingCount++] = cell;
    }

    void pendingSection(long section) {
        if (pendingSectionCount == pendingSections.length) {
            pendingSections = Arrays.copyOf(pendingSections, 2 * pendingSectionCount);
        }
        pendingSections[pendingSectionCount++] = section;
    }

    int pendingSectionCount() {
        return pendingSectionCount;
    }

    long pendingSection(int i) {
        return pendingSections[i];
    }

    boolean isPendingSection(long section) {
        for (int i = 0; i < pendingSectionCount; i++) {
            if (pendingSections[i] == section) {
                return true;
            }
        }
        return false;
    }

    boolean isPending(long cell) {
        for (int i = 0; i < pendingCount; i++) {
            if (pending[i] == cell) {
                return true;
            }
        }
        return false;
    }

    /** The state before this tick, or {@link #SAME}. */
    int before(long cell) {
        return count == 0 ? SAME : index.get(cell, SAME);
    }
}
