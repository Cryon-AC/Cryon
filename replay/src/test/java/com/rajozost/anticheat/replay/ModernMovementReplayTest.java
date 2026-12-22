package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.sim.ModernMovementRig;
import com.rajozost.anticheat.core.sim.ModernMovementSimulation;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The red team's 1.9+ velocity rows judge a run's trace ({@link ModernMovementReplay}) instead of the run itself: the
 * replay must flag exactly what the run flags through the same checks, in the same arena, and a legit fight nothing.
 */
class ModernMovementReplayTest {

    private static Map<String, Integer> direct(int protocol, long seed, Consumer<ModernMovementSimulation> tweak) {
        CheckConfig cfg = CheckConfig.defaults();
        Map<String, Integer> counts = new TreeMap<>();
        PlayerContext ctx = new PlayerContext(new UUID(protocol, seed), "sim");
        ModernMovementRig rig = new ModernMovementRig(ctx, () -> cfg, v -> counts.merge(v.check.id(), 1, Integer::sum),
                0);
        ModernMovementSimulation sim = new ModernMovementSimulation(protocol, seed, 3_000,
                ModernMovementSimulation.Cheat.NONE, false, 0, 0, ctx);
        rig.arena(sim.arena);
        tweak.accept(sim);
        sim.run();
        return counts;
    }

    private static Map<String, Integer> replayed(int protocol, long seed, Consumer<ModernMovementSimulation> tweak)
            throws IOException {
        byte[] trace = RedTeam.trace("replay-" + protocol, out -> {
            ModernMovementSimulation sim = new ModernMovementSimulation(protocol, seed, 3_000,
                    ModernMovementSimulation.Cheat.NONE, false, 0, 0, out);
            tweak.accept(sim);
            sim.run();
        });
        return ModernMovementReplay.flags(CheckConfig.defaults(), null, trace, seed);
    }

    @Test
    void theReplayFlagsWhatTheRunFlags() throws IOException {
        for (int protocol : new int[] {340, 767}) {
            Consumer<ModernMovementSimulation> legit = RedTeam::modernFight;
            assertEquals(new TreeMap<>(), replayed(protocol, 101, legit), protocol + " legit");
            Consumer<ModernMovementSimulation> cheat = legit.andThen(sim -> {
                sim.velocityHorizontal = 0.7D;
                sim.kbHoldMs = 200.0D;
                sim.kbHoldChance = 0.3D;
            });
            Map<String, Integer> run = direct(protocol, 101, cheat);
            assertTrue(!run.isEmpty(), protocol + " cheat not flagged");
            assertEquals(run, replayed(protocol, 101, cheat), protocol + " cheat");
        }
    }
}
