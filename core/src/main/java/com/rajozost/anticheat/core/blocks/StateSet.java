package com.rajozost.anticheat.core.blocks;

import com.rajozost.anticheat.core.movement.BlockShapes;
import com.rajozost.anticheat.core.movement.BlockStates;

/** The few states a block may have. More than {@link #MAX} are one: {@link BlockStates#UNKNOWN}. */
final class StateSet {

    static final int MAX = 8;

    final int[] states = new int[MAX];
    int size;

    void add(int state) {
        for (int i = 0; i < size; i++) {
            if (states[i] == state) {
                return;
            }
        }
        if (size == MAX) {
            size = 0;
            state = BlockStates.UNKNOWN;
        }
        states[size++] = state;
    }

    boolean hasBlock(int id) {
        for (int i = 0; i < size; i++) {
            if (states[i] >>> 4 == id) {
                return true;
            }
        }
        return false;
    }

    void set(int state) {
        states[0] = state;
        size = 1;
    }

    void copyFrom(StateSet o) {
        size = o.size;
        System.arraycopy(o.states, 0, states, 0, size);
    }

    /**
     * As {@link BlockStates#state} gives it: one state or two, the older first, {@link BlockStates#UNKNOWN} if more. States
     * of one shape are one. The data is 0 where the movement does not read it.
     */
    int either() {
        int first = shape(states[0]);
        int second = first;
        for (int i = 0; i < size; i++) {
            int s = shape(states[i]);
            if (s == BlockStates.UNKNOWN || !alike(s, first) && second != first && !alike(s, second)) {
                return BlockStates.UNKNOWN;
            }
            second = second != first || alike(s, first) ? second : s;
        }
        return first == second ? first : second == 0 ? first | BlockStates.OR_AIR : first | BlockStates.OR_STATE | second << 16;
    }

    private static boolean alike(int a, int b) {
        return a == b || a >>> 4 == b >>> 4 && ShapedItems.shape(a) == ShapedItems.shape(b);
    }

    private static int shape(int state) {
        return state < 0 || BlockShapes.dataMatters(state >>> 4) ? state : state & ~15;
    }
}
