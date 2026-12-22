package com.rajozost.anticheat.core.check.prediction;

import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.prediction.ModernMovementChecksTest.Outcome;
import com.rajozost.anticheat.core.sim.ModernMovementSimulation.Cheat;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static com.rajozost.anticheat.core.check.prediction.ModernMovementChecksTest.RELEASES;
import static com.rajozost.anticheat.core.check.prediction.ModernMovementChecksTest.TICKS;
import static com.rajozost.anticheat.core.check.prediction.ModernMovementChecksTest.run;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** NoSlowA and NoSlowB for 1.9+ clients that use bows, food and sword blocks through ViaVersion. */
class ModernItemUseTest {

    /** By the keys and by the server's flag byte (ViaVersion's hand state). */
    @Test
    void legitItemUseOfEveryReleaseFailsNothing() {
        List<String> failures = new ArrayList<>();
        for (int protocol : RELEASES) {
            for (boolean tickEnd : new boolean[] {false, true}) {
                if (tickEnd && !Protocols.sendsTickEnd(protocol)) {
                    continue;
                }
                for (long seed = 1; seed <= 4; seed++) {
                    boolean screens = seed > 2;
                    Outcome o = run(protocol, seed, Cheat.NONE, tickEnd, sim -> {
                        sim.itemUse = true;
                        sim.screens = screens;
                    });
                    assertTrue(o.noSlow.judged() > TICKS / 50, protocol + " NoSlowA judged " + o.noSlow.judged());
                    assertTrue(o.prediction.noSlowJudged() > TICKS / 50,
                            protocol + " NoSlowB judged " + o.prediction.noSlowJudged());
                    if (!o.flags.isEmpty()
                            || o.noSlow.failures() + o.prediction.noSlowFailures() > 0) {
                        failures.add(protocol + (tickEnd ? "+end" : "") + " seed " + seed + " NoSlow fails "
                                + o.noSlow.failures() + "/" + o.prediction.noSlowFailures() + " " + o.flags + " "
                                + o.details);
                    }
                }
            }
        }
        assertTrue(failures.isEmpty(), String.join("\n", failures));
    }

    @Test
    void noSlowIsNoSlowA() {
        ModernMovementChecksTest.expect(Cheat.NO_SLOW, CheckType.NOSLOW_A, sim -> sim.itemUse = true);
    }

    @Test
    void noSlowIsNoSlowB() {
        ModernMovementChecksTest.expect(Cheat.NO_SLOW, CheckType.NOSLOW_B, sim -> sim.itemUse = true);
    }
}
