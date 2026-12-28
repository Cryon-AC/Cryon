package com.rajozost.anticheat.core.check;

import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.movement.MotionView;
import com.rajozost.anticheat.core.sight.BlockView;
import com.rajozost.anticheat.core.sight.Stance;
import com.rajozost.anticheat.core.version.SwimPose;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;

/**
 * Hits of a 1.9+ client that only the eye of a lower pose explains ({@link AttackResult#swimEye}). Its packets do not
 * tell it: from 1.13 any sprinting client may swim, and one without room for its box crouches or lies by itself (1.14+) or
 * stays as low as it was. The blocks do, so such a hit waits here until the main thread has looked around the attacker
 * ({@link MotionView#lowestPose}), at most a tick, and is then judged without the eyes of the poses there was no cause for.
 *
 * <p>One writer (the network thread: {@link #add}, {@link #take}) and one answering thread ({@link #answer}, the main
 * thread's drains). A slot belongs to the network thread until it is {@link #ASKED}, then to the main thread until it is
 * answered; the state's volatile writes hand its values over. No allocation after the constructor.
 */
final class SwimHits {

    /** {@link SwimPose#lowest} for the attacker of a hit. */
    private interface Poses {
        int lowest(AttackResult hit);
    }

    /** Hits waiting at once; one more is judged with the swimming eye (no detection, never a false flag). */
    static final int SIZE = 16;
    private static final int FREE = 0;
    private static final int ASKED = 1;
    /** Answered: this and the lowest pose there was room for ({@link SwimPose}). */
    private static final int ANSWERED = 2;

    private final AttackResult[] hits = new AttackResult[SIZE];
    private final AtomicIntegerArray states = new AtomicIntegerArray(SIZE);
    private final AtomicInteger asked = new AtomicInteger();
    private int first;
    private int count;

    SwimHits() {
        for (int i = 0; i < SIZE; i++) {
            hits[i] = new AttackResult();
        }
    }

    /** Network thread: keeps a copy of {@code hit} until it is answered. False when {@link #SIZE} already wait. */
    boolean add(AttackResult hit) {
        if (count == SIZE) {
            return false;
        }
        int i = (first + count++) % SIZE;
        hits[i].copyFrom(hit);
        states.set(i, ASKED);
        asked.incrementAndGet();
        return true;
    }

    /**
     * Network thread: the oldest hit if it is answered, or null; judged on the eyes the client can have had there
     * ({@link AttackResult#standUp}). Valid until the next {@link #add}.
     */
    AttackResult take() {
        if (count == 0) {
            return null;
        }
        int state = states.get(first);
        if (state == ASKED) {
            return null;
        }
        AttackResult hit = hits[first];
        states.set(first, FREE);
        first = (first + 1) % SIZE;
        count--;
        hit.standUp(state - ANSWERED);
        return hit;
    }

    /** Any thread: whether some hit waits for {@link #answer}. */
    boolean waiting() {
        return asked.get() > 0;
    }

    /** Main thread: answers every waiting hit. */
    void answer(MotionView world) {
        answer((Poses) a -> world.lowestPose(a.eyeX, a.eyeY, a.eyeZ, a.maySwim, a.eyeSlack, a.ackedSequenceAtArrival));
    }

    /** {@link #answer(MotionView)} on a modern server. */
    void answer(BlockView blocks) {
        answer((Poses) a -> blocks.lowestPose(new Stance(a)));
    }

    private void answer(Poses poses) {
        for (int i = 0; i < SIZE; i++) {
            if (states.get(i) != ASKED) {
                continue;
            }
            AttackResult hit = hits[i];
            int lowest = SwimPose.LYING;
            try {
                lowest = poses.lowest(hit);
            } finally {
                asked.decrementAndGet();
                states.set(i, ANSWERED + lowest);
            }
        }
    }
}
