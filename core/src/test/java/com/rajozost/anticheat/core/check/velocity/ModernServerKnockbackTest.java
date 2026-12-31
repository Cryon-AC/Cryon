package com.rajozost.anticheat.core.check.velocity;

import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.sim.ModernMovementSimulation;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The rules that time the own knockback (KnockbackDelayB to E, VelocityE, G and I) on modern servers: the server's
 * release writes the push, at its own precision, to the releases that join it.
 */
class ModernServerKnockbackTest {

    /** The server's release and the client's. */
    static final int[][] PAIRS = {
        {Protocols.V1_20_5, Protocols.V1_18_2}, {Protocols.V1_20_5, Protocols.V1_20_5},
        {Protocols.V1_21, Protocols.V1_20}, {Protocols.V1_21, Protocols.V1_21}, {Protocols.V1_21, Protocols.V1_21_11},
        {Protocols.V1_21_4, Protocols.V1_21_4}, {Protocols.V1_21_11, Protocols.V1_20_5},
        {Protocols.V1_21_11, Protocols.V1_21_11}, {Protocols.V1_21_11, Protocols.V26_4},
        {Protocols.V26_4, Protocols.V26_4}};

    private static ModernVelocityTest.Outcome run(int[] pair, long seed, Consumer<ModernMovementSimulation> tweak) {
        return ModernVelocityTest.run(pair[1], seed, Protocols.sendsTickEnd(pair[1]), sim -> {
            sim.server = pair[0];
            ModernVelocityTest.legit(sim, seed);
            tweak.accept(sim);
        });
    }

    private static String name(int[] pair) {
        return pair[1] + " on " + pair[0];
    }

    @Test
    void honestFightersFailNothing() {
        List<String> failures = new ArrayList<>();
        for (int[] pair : PAIRS) {
            for (long seed = 1; seed <= 6; seed++) {
                // Seeds 5 and 6: fights on a line that loses packets.
                boolean lossy = seed >= 5;
                ModernVelocityTest.Outcome o = run(pair, seed, sim -> sim.lossyLine = lossy);
                assertTrue(o.sim.knockbacksTaken > 40, name(pair) + " knockbacks " + o.sim.knockbacksTaken);
                if (!o.flags.isEmpty()) {
                    failures.add(name(pair) + " seed " + seed + " " + o.flags + " " + o.details);
                }
            }
        }
        assertTrue(failures.isEmpty(), String.join("\n", failures));
    }

    private static void expect(String family, Consumer<ModernMovementSimulation> cheat, String what) {
        List<String> missed = new ArrayList<>();
        for (int[] pair : PAIRS) {
            ModernVelocityTest.Outcome o = run(pair, 3, cheat);
            if (o.family(family) == 0) {
                missed.add(name(pair) + " " + o.flags);
            }
        }
        assertTrue(missed.isEmpty(), what + " not flagged by " + family + " on " + missed);
    }

    @Test
    void heldKnockbackIsFlagged() {
        expect("KnockbackDelay", sim -> sim.kbHoldMs = 100.0D, "100 ms on every knockback");
        expect("KnockbackDelay", sim -> {
            sim.kbHoldMs = 300.0D;
            sim.kbHoldChance = 0.1D;
        }, "300 ms on one in ten");
    }

    /** By the jump key, on the releases that send their keys. */
    @Test
    void jumpResetModulesAreFlagged() {
        for (int[] pair : PAIRS) {
            if (pair[1] < Protocols.V1_21_2) {
                continue;
            }
            ModernVelocityTest.Outcome o = run(pair, 3, sim -> sim.jumpResetChance = 1.0D);
            assertTrue(o.flags(CheckType.VELOCITY_I) >= 3, name(pair) + " " + o.flags);
        }
    }
}
