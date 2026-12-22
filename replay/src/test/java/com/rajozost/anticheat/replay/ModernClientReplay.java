package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CombatChecks;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.autoclicker.AutoClickerChecks;
import com.rajozost.anticheat.core.check.killaura.KillAuraChecks;
import com.rajozost.anticheat.core.check.timer.TimerChecks;
import com.rajozost.anticheat.core.check.velocity.MotionView;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Map;
import java.util.TreeMap;

/**
 * Replays the trace of a 1.9+ client (it carries the client's version) into the checks the plugin registers for one
 * ({@code CheckService.attach}, the branch without {@code Session.fullChecks}): {@link SimulatorTest} and
 * {@link CorpusTest} wire every trace as a 1.8.9 client's. Velocity is left out: it needs a world.
 */
final class ModernClientReplay {

    /** The simulator's ground: open and dry, so no client of it swims or crawls. */
    static final MotionView DRY = new MotionView() {
        @Override
        public boolean clear(double minX, double minY, double minZ, double maxX, double maxY, double maxZ,
                             long ackedSequence) {
            return true;
        }

        @Override
        public boolean upright(double x, double y, double z, long ackedSequence) {
            return true;
        }
    };

    private ModernClientReplay() {
    }

    /** Violations per check of the families in {@code scope} (null: every one registered). */
    static Map<String, Integer> flags(CheckConfig cfg, String[] scope, byte[] trace) throws IOException {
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
        ctx.setTrackMobs(false);
        CombatChecks combat = new CombatChecks(() -> cfg, sink, false);
        ctx.addTickListener(combat);
        ctx.addListeners(new TimerChecks(() -> cfg, sink));
        ctx.addAttackListener(combat);
        ctx.addListeners(new KillAuraChecks(() -> cfg, sink));
        ctx.addListeners(new AutoClickerChecks(() -> cfg, sink));
        // The main thread's drain, between two client ticks (WallService).
        ctx.addTickListener((p, nanos) -> combat.drain(DRY));
        reader.replay(ctx);
        return counts;
    }
}
