package com.rajozost.anticheat.core.check.prediction;

import com.rajozost.anticheat.core.check.prediction.ModernMovementChecksTest.Outcome;
import com.rajozost.anticheat.core.movement.InputRule;
import com.rajozost.anticheat.core.sim.ModernMovementSimulation.Cheat;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static com.rajozost.anticheat.core.check.prediction.ModernMovementChecksTest.RELEASES;
import static com.rajozost.anticheat.core.check.prediction.ModernMovementChecksTest.TICKS;
import static com.rajozost.anticheat.core.check.prediction.ModernMovementChecksTest.run;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** PredictionA for 1.9+ clients that use bows, food and sword blocks through ViaVersion. */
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
                    assertTrue(o.prediction.judged(InputRule.ITEM) > TICKS / 50,
                            protocol + " PredictionA judged " + o.prediction.judged(InputRule.ITEM));
                    if (!o.flags.isEmpty()) {
                        failures.add(protocol + (tickEnd ? "+end" : "") + " seed " + seed + " " + o.flags + " "
                                + o.details);
                    }
                }
            }
        }
        assertTrue(failures.isEmpty(), String.join("\n", failures));
    }

    @Test
    void noSlowIsPredictionA() {
        ModernMovementChecksTest.expect(Cheat.NO_SLOW, InputRule.ITEM, sim -> sim.itemUse = true);
    }

    /** What a shield in the other hand does on a server of the client's own release, or of the newest one. */
    private static final int[][] SERVERS = {{Protocols.V1_20, Protocols.V1_20}, {Protocols.V1_21, Protocols.V1_21},
        {Protocols.V1_21_4, Protocols.V1_21_4}, {Protocols.V1_21_11, Protocols.V1_21_11},
        {Protocols.V1_21_11, Protocols.V1_18_2}, {Protocols.V1_21_11, Protocols.V1_20}};

    /**
     * The client stops eating with the status that ends its meal, clicks on, full now, and walks at full speed a tick
     * before the server's flags of the meal are cleared.
     */
    @Test
    void aMealThatFillsAndTheClickAfterItFailNothing() {
        List<String> failures = new ArrayList<>();
        for (int[] pair : SERVERS) {
            for (long seed = 1; seed <= 4; seed++) {
                Outcome o = run(pair[1], seed, Cheat.NONE, Protocols.sendsTickEnd(pair[1]), sim -> {
                    sim.server = pair[0];
                    sim.itemUse = true;
                    sim.fills = true;
                });
                assertTrue(o.prediction.judged(InputRule.ITEM) > TICKS / 50,
                        pair[1] + " PredictionA judged " + o.prediction.judged(InputRule.ITEM));
                if (!o.flags.isEmpty()) {
                    failures.add(pair[1] + " on " + pair[0] + " seed " + seed + " " + o.flags + " " + o.details);
                }
            }
        }
        assertTrue(failures.isEmpty(), String.join("\n", failures));
    }

    private static Outcome guard(int[] pair, long seed, Cheat cheat) {
        return run(pair[1], seed, cheat, Protocols.sendsTickEnd(pair[1]), sim -> {
            sim.server = pair[0];
            sim.itemUse = true;
            sim.guards = true;
            sim.screens = seed % 2 == 0;
        });
    }

    /** Hits wear the shield, and an axe disables it: the client goes on clicking while it is on cooldown. */
    @Test
    void aShieldOnAModernServerFailsNothing() {
        List<String> failures = new ArrayList<>();
        for (int[] pair : SERVERS) {
            int refused = 0;
            for (long seed = 1; seed <= 4; seed++) {
                Outcome o = guard(pair, seed, Cheat.NONE);
                refused += o.sim.refused;
                if (!o.flags.isEmpty()) {
                    failures.add(pair[1] + " on " + pair[0] + " seed " + seed + " " + o.flags + " " + o.details);
                }
            }
            assertTrue(refused > 20, pair[1] + ": " + refused + " uses during a cooldown");
        }
        assertTrue(failures.isEmpty(), String.join("\n", failures));
    }

    /** A shield that slows its owner less, more or not at all. */
    @Test
    void anItemOfAnotherPaceFailsNothing() {
        for (int pace : new int[] {7, 35, 50, 100}) {
            for (long seed = 1; seed <= 2; seed++) {
                Outcome o = run(Protocols.V1_21_11, seed, Cheat.NONE, true, sim -> {
                    sim.server = Protocols.V1_21_11;
                    sim.itemUse = true;
                    sim.guards = true;
                    sim.usePace = pace;
                });
                assertTrue(o.sim.usingTicks > 500 && o.flags.isEmpty(), pace + " %: " + o.flags + " " + o.details);
            }
        }
    }

    @Test
    void noSlowBehindAShieldIsPredictionA() {
        for (int[] pair : SERVERS) {
            long cheated = 0;
            long broken = 0;
            for (long seed = 1; seed <= 4; seed++) {
                Outcome o = guard(pair, seed, Cheat.NO_SLOW);
                cheated += o.sim.cheatTicks;
                broken += o.prediction.broken(InputRule.ITEM);
            }
            System.out.printf("NoSlow behind a shield, %d on %d: %d of %d ticks%n", pair[1], pair[0], broken, cheated);
            assertTrue(broken * 4 > cheated, pair[1] + " on " + pair[0] + ": " + broken + " of " + cheated);
        }
    }
}
