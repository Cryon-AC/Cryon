package com.rajozost.anticheat.core.blocks;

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
}
