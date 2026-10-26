package com.rajozost.anticheat.core.check;

import com.rajozost.anticheat.core.combat.AttackResult;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SteadyTickGateTest {

    private static final long TICK = 50_000_000L;

    @Test
    void passesOnlyWhileEveryTickWasSent() {
        int[] judged = {0};
        SteadyTickGate gate = new SteadyTickGate((p, a) -> judged[0]++);
        long t = 0;
        for (int i = 0; i < SteadyTickGate.WINDOW_TICKS; i++) {
            gate.onClientTick(null, t += TICK);
        }
        gate.onAttack(null, attackAt(t + TICK - 1_000_000L));
        assertEquals(1, judged[0], "steady ticks");

        // One idle tick without a flying packet (1.9+ client standing still).
        t += TICK;
        gate.onClientTick(null, t += TICK);
        gate.onAttack(null, attackAt(t + TICK - 1_000_000L));
        assertEquals(1, judged[0], "a skipped tick closes the gate");

        for (int i = 0; i < SteadyTickGate.WINDOW_TICKS; i++) {
            gate.onClientTick(null, t += TICK);
        }
        gate.onAttack(null, attackAt(t + TICK - 1_000_000L));
        assertEquals(2, judged[0], "open again a window later");
        assertEquals(1, gate.droppedAttacks());
    }

    @Test
    void dropsUntilTheWindowIsFull() {
        SteadyTickGate gate = new SteadyTickGate((p, a) -> { });
        gate.onClientTick(null, TICK);
        gate.onAttack(null, attackAt(2 * TICK));
        assertEquals(0, gate.passedAttacks());
    }

    private static AttackResult attackAt(long nanos) {
        AttackResult a = new AttackResult();
        a.arrivalNanos = nanos;
        return a;
    }
}
