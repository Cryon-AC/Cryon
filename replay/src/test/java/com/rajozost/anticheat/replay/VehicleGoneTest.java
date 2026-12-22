package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.inventory.InventoryChecks;
import com.rajozost.anticheat.core.sim.MovementSimulation;
import com.rajozost.anticheat.core.sim.MovementSimulation.Cheat;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Rides that end because the vehicle leaves the client's world ({@code S13} and nothing else), through every movement
 * check: the ticks after them are judged like any others (before 2026-12-22 the player counted as riding from then on),
 * and the jump from where it mounted to where it is put off flags no legit client.
 */
class VehicleGoneTest {

    private static final int TICKS = 6_000;
    /** The families that skip a riding player. BadPacketsR: steering without a vehicle. */
    private static final String[] FAMILIES = {"Speed", "Fly", "Step", "NoSlow", "KeepSprint", "Criticals", "Tower"};

    @Test
    void legitRidersFailNothing() throws IOException {
        for (int every : new int[]{20, 60}) {
            for (long seed = 1; seed <= 6; seed++) {
                String run = "seed " + seed + ", a ride after " + every + " ticks: ";
                Map<CheckType, Integer> flags = predicted(seed, Cheat.NONE, every);
                assertTrue(flags.isEmpty(), run + flags);
                Map<String, Integer> replayed = replayed(seed, Cheat.NONE, every, FAMILIES);
                assertTrue(replayed.isEmpty(), run + replayed);
                Map<String, Integer> steering = replayed(seed, Cheat.NONE, every, "BadPackets");
                assertTrue(!steering.containsKey(CheckType.BADPACKETS_R.id()), run + steering);
                Map<String, Integer> inventory = inventory(seed, every);
                assertTrue(inventory.isEmpty(), run + inventory);
            }
        }
    }

    /** Every run starts with a ride, so what is flagged is flagged after one. */
    @Test
    void cheatsAreFlaggedAfterARide() throws IOException {
        predicted(Cheat.SPEED, CheckType.PREDICTION_A);
        predicted(Cheat.FLY, CheckType.PREDICTION_A);
        predicted(Cheat.NOSLOW, CheckType.NOSLOW_B);
        predicted(Cheat.VELOCITY, CheckType.VELOCITY_D);
        predicted(Cheat.NOFALL, CheckType.GROUNDSPOOF_A);
        predicted(Cheat.INVMOVE, CheckType.INVENTORY_WALK_C);
        predicted(Cheat.OMNI_SPRINT, CheckType.SPRINT_A);
        replayed(Cheat.SPEED, CheckType.SPEED_A);
        replayed(Cheat.FLY, CheckType.FLY_A);
        replayed(Cheat.NOSLOW, CheckType.NOSLOW_A);
        replayed(Cheat.VELOCITY, CheckType.VELOCITY_A);
    }

    private static void predicted(Cheat cheat, CheckType type) {
        int seen = 0;
        for (long seed = 11; seed <= 13; seed++) {
            seen += predicted(seed, cheat, 20).getOrDefault(type, 0);
        }
        assertTrue(seen > 0, cheat + " after a ride not flagged by " + type);
    }

    private static void replayed(Cheat cheat, CheckType type) throws IOException {
        int seen = 0;
        for (long seed = 11; seed <= 13; seed++) {
            seen += replayed(seed, cheat, 20, type.family()).getOrDefault(type.id(), 0);
        }
        assertTrue(seen > 0, cheat + " after a ride not flagged by " + type);
    }

    /** PredictionA and the checks on its prediction, Phase and Timer. */
    private static Map<CheckType, Integer> predicted(long seed, Cheat cheat, int every) {
        MovementSimulation[] held = new MovementSimulation[1];
        Map<CheckType, Integer> flags = MovementSimulationTest.run(seed, cheat, false, sim -> {
            held[0] = sim;
            sim.rideEvery = every;
        });
        assertTrue(held[0].rides >= 50, "rides " + held[0].rides);
        return flags;
    }

    /** The checks the corpus runs, for {@code families}. */
    private static Map<String, Integer> replayed(long seed, Cheat cheat, int every, String... families)
            throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (TraceWriter w = new TraceWriter(out, "sim", new UUID(0, seed), "")) {
            MovementSimulation sim = new MovementSimulation(seed, TICKS, cheat, w);
            sim.rideEvery = every;
            sim.run();
        }
        byte[] trace = out.toByteArray();
        return SimulatorTest.replay("ride " + seed, "legit", "-", "-", families, CheckConfig.defaults(),
                () -> new ByteArrayInputStream(trace)).counts;
    }

    private static Map<String, Integer> inventory(long seed, int every) {
        Map<String, Integer> flags = new TreeMap<>();
        PlayerContext ctx = new PlayerContext(new UUID(0, seed), "sim");
        ctx.addListeners(new InventoryChecks(CheckConfig::defaults, v -> flags.merge(v.check.id(), 1, Integer::sum)));
        MovementSimulation sim = new MovementSimulation(seed, TICKS, Cheat.NONE, ctx);
        sim.rideEvery = every;
        sim.run();
        return flags;
    }
}
