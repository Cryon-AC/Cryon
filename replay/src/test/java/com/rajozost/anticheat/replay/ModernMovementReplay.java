package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.sim.ModernMovementRig;
import com.rajozost.anticheat.core.sim.ModernMovementSimulation;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Map;
import java.util.TreeMap;

/**
 * Replays the trace of a {@link ModernMovementSimulation} run (a 1.9+ client; the trace carries its version) into the
 * movement checks the plugin registers for one ({@link ModernMovementRig}), drained against the run's arena, which its
 * seed rebuilds ({@link ModernMovementSimulation#arena}): {@link ModernClientReplay} has no world, so it leaves movement and knockback out.
 */
final class ModernMovementReplay {

    private ModernMovementReplay() {
    }

    /** Violations per check of the families in {@code scope} (null: every one registered). */
    static Map<String, Integer> flags(CheckConfig cfg, String[] scope, byte[] trace, long seed) throws IOException {
        Map<String, Integer> counts = new TreeMap<>();
        ViolationSink sink = v -> {
            if (scope == null) {
                counts.merge(v.check.id(), 1, Integer::sum);
                return;
            }
            for (String family : scope) {
                if (v.check.family().equals(family)) {
                    counts.merge(v.check.id(), 1, Integer::sum);
                    return;
                }
            }
        };
        TraceReader reader = new TraceReader(new ByteArrayInputStream(trace));
        PlayerContext ctx = new PlayerContext(reader.uuid(), reader.playerName());
        new ModernMovementRig(ctx, () -> cfg, sink, 0).arena(ModernMovementSimulation.arena(seed, 0, false));
        reader.replay(ctx);
        return counts;
    }
}
