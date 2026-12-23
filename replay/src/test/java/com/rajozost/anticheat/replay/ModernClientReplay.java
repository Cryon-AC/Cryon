package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CombatChecks;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.autoclicker.AutoClickerChecks;
import com.rajozost.anticheat.core.check.killaura.KillAuraChecks;
import com.rajozost.anticheat.core.check.lag.BacktrackStepChecks;
import com.rajozost.anticheat.core.check.lag.BacktrackWaitChecks;
import com.rajozost.anticheat.core.check.lag.FlushChecks;
import com.rajozost.anticheat.core.check.lag.LagChecks;
import com.rajozost.anticheat.core.check.pingspoof.KnockbackOrderChecks;
import com.rajozost.anticheat.core.check.pingspoof.PingSpoofChecks;
import com.rajozost.anticheat.core.check.tickbase.TickBaseChecks;
import com.rajozost.anticheat.core.check.timer.TimerChecks;
import com.rajozost.anticheat.core.check.velocity.MotionView;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.Map;
import java.util.TreeMap;

/**
 * Replays the trace of a 1.9+ client (it carries the client's version) into the checks the plugin registers for one
 * ({@code CheckRegistry.attach}, the branch without {@code Session.fullChecks}): {@link SimulatorTest} and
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
        replay(cfg, scope, trace, v -> counts.merge(v.check.id(), 1, Integer::sum));
        return counts;
    }

    /** Replays {@code trace} through a 1.9+ client's combat and lag checks. */
    static void replay(CheckConfig cfg, String[] scope, byte[] trace, ViolationSink out) throws IOException {
        ViolationSink sink = v -> {
            if (scope == null || Arrays.asList(scope).contains(v.check.family())) {
                out.onViolation(v);
            }
        };
        TraceReader reader = new TraceReader(new ByteArrayInputStream(trace));
        PlayerContext ctx = new PlayerContext(reader.uuid(), reader.playerName());
        CombatChecks combat = new CombatChecks(() -> cfg, sink);
        ctx.addTickListener(combat);
        ctx.addListeners(new TimerChecks(() -> cfg, sink));
        ctx.addListeners(new TickBaseChecks(() -> cfg, sink));
        ctx.addListeners(new BacktrackWaitChecks(() -> cfg, sink));
        ctx.addListeners(new BacktrackStepChecks(() -> cfg, sink));
        ctx.addListeners(new FlushChecks(() -> cfg, sink));
        ctx.addListeners(new LagChecks(() -> cfg, sink));
        ctx.addListeners(new PingSpoofChecks(() -> cfg, sink));
        ctx.addListeners(new KnockbackOrderChecks(() -> cfg, sink));
        ctx.addAttackListener(combat);
        ctx.addListeners(new KillAuraChecks(() -> cfg, sink));
        ctx.addListeners(new AutoClickerChecks(() -> cfg, sink));
        // The main thread's drain, between two client ticks (WallService).
        ctx.addTickListener((p, nanos) -> combat.drain(DRY));
        reader.replay(ctx);
    }
}
