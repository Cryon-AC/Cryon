package com.rajozost.anticheat.core.check.prediction;

import com.rajozost.anticheat.core.check.prediction.ModernMovementChecksTest.Outcome;
import com.rajozost.anticheat.core.sim.ModernMovementSimulation.Cheat;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static com.rajozost.anticheat.core.check.prediction.ModernMovementChecksTest.MOVEMENT;
import static com.rajozost.anticheat.core.check.prediction.ModernMovementChecksTest.RELEASES;
import static com.rajozost.anticheat.core.check.prediction.ModernMovementChecksTest.TICKS;
import static com.rajozost.anticheat.core.check.prediction.ModernMovementChecksTest.run;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Legit 1.9+ clients of every release against the movement checks (a class of its own, so the test forks share the runs
 * with {@link ModernMovementChecksTest}): knockback, hunger, edges, ceilings and skipped idle ticks.
 */
class ModernMovementLegitTest {

    @Test
    void legitClientOfEveryReleaseFailsNothing() {
        List<String> failures = new ArrayList<>();
        for (int protocol : RELEASES) {
            for (boolean tickEnd : new boolean[] {false, true}) {
                if (tickEnd && !Protocols.sendsTickEnd(protocol)) {
                    continue;
                }
                for (long seed = 1; seed <= 4; seed++) {
                    // Seeds 3 and 4 hold the jump key (bunny hops; 4 under a ceiling everywhere): the delay every time.
                    long s = seed;
                    Outcome o = run(protocol, seed, Cheat.NONE, tickEnd, sim -> {
                        sim.holdJump = s >= 3;
                        sim.ceilingAll = s == 4;
                    });
                    assertTrue(o.prediction.judged() > TICKS / 4, protocol + " judged " + o.prediction.judged());
                    assertTrue(o.speed.judged() > TICKS / 10, protocol + " speed judged " + o.speed.judged());
                    assertTrue(o.fly.judged() > TICKS / 10, protocol + " fly judged " + o.fly.judged());
                    if (o.flags.keySet().stream().anyMatch(MOVEMENT::contains)) {
                        failures.add(protocol + (tickEnd ? "+end" : "") + " seed " + seed + " " + o.flags + " "
                                + o.details);
                    }
                }
            }
        }
        assertTrue(failures.isEmpty(), String.join("\n", failures));
    }
}
