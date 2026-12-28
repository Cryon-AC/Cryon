package com.rajozost.anticheat.core.sim;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.badpackets.BadPacketsChecks;
import com.rajozost.anticheat.core.check.jump.JumpChecks;
import com.rajozost.anticheat.core.check.knockbackdelay.KnockbackDelayChecks;
import com.rajozost.anticheat.core.check.packetorder.PacketOrderChecks;
import com.rajozost.anticheat.core.check.phase.PhaseChecks;
import com.rajozost.anticheat.core.check.prediction.PredictionChecks;
import com.rajozost.anticheat.core.check.timer.TimerChecks;
import com.rajozost.anticheat.core.check.velocity.MotionView;
import com.rajozost.anticheat.core.check.velocity.JumpResetChecks;
import com.rajozost.anticheat.core.check.velocity.VelocityHitChecks;
import com.rajozost.anticheat.core.check.wall.BlockView;
import com.rajozost.anticheat.core.movement.BlockShapes;
import com.rajozost.anticheat.core.sim.ModernClientSimulation.Arena;

import java.util.function.Supplier;

/**
 * The movement checks the plugin registers for a 1.9+ client ({@code CheckRegistry.attach}, the branch without
 * {@code Session.fullChecks}: Timer, Velocity, VelocityHit, Jump, KnockbackDelay, Phase, PredictionA, BadPackets
 * and PacketOrder, in that order) on one {@link PlayerContext}, drained between client ticks as {@code WallService} drains them (Phase,
 * then PredictionA) against an {@link Arena}: a {@link ModernMovementSimulation} run end to
 * end, or its trace replayed.
 */
public final class ModernMovementRig {

    public final PlayerContext context;
    public final TimerChecks timer;
    public final JumpResetChecks velocity;
    public final VelocityHitChecks velocityHit;
    public final JumpChecks jump;
    public final PhaseChecks phase;
    public final PredictionChecks prediction;
    public final KnockbackDelayChecks knockbackDelay;
    private Arena arena;
    private MotionView motion;
    private BlockView view;

    /** {@code via}: what is known of ViaVersion on the server ({@code ModernBlocks.of}). */
    public ModernMovementRig(PlayerContext context, Supplier<CheckConfig> cfg, ViolationSink sink, int via) {
        this.context = context;
        timer = new TimerChecks(cfg, sink);
        velocity = new JumpResetChecks(cfg, sink);
        velocityHit = new VelocityHitChecks(cfg, sink);
        jump = new JumpChecks(cfg, sink);
        phase = new PhaseChecks(cfg, sink);
        prediction = new PredictionChecks(cfg, sink);
        prediction.setVia(via);
        prediction.setMoveOwner(phase);
        knockbackDelay = new KnockbackDelayChecks(cfg, sink);
        context.addListeners(timer);
        context.addListeners(velocity);
        context.addListeners(velocityHit);
        context.addListeners(jump);
        context.addListeners(knockbackDelay);
        context.addListeners(phase);
        context.addListeners(prediction);
        context.addListeners(new BadPacketsChecks(cfg, sink));
        context.addListeners(new PacketOrderChecks(cfg, sink));
        // The main thread's drain between two client ticks, in WallService's order.
        context.addTickListener((p, nanos) -> {
            if (arena == null) {
                return;
            }
            phase.drain(view, arena, false);
            prediction.drain(arena);
        });
    }

    /** The world the drains judge in (before the first client tick). */
    public ModernMovementRig arena(Arena arena) {
        this.arena = arena;
        this.motion = motionView(arena);
        // Full cubes through WallA's view (farmland, whose ray box is lower, is no wall in BukkitBlockView).
        this.view = (x, y, z, acked) -> {
            int id = arena.state(x, y, z) >>> 4;
            return id != 60 && BlockShapes.fullCube(id);
        };
        return this;
    }

    /**
     * The arena's blocks as BukkitMotionView judges them: only air is clear, every other cell may stop or hold, and so
     * may a fence or wall in the layer below (1.5 high).
     */
    public static MotionView motionView(Arena arena) {
        return new MotionView() {
            private boolean air(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
                for (int x = floor(minX); x <= floor(maxX); x++) {
                    for (int z = floor(minZ); z <= floor(maxZ); z++) {
                        int below = arena.state(x, floor(minY) - 1, z) >>> 4;
                        if (below == 85 || below == 113 || below == 139 || below >= 188 && below <= 192) {
                            return false;
                        }
                        for (int y = floor(minY); y <= floor(maxY); y++) {
                            if (arena.state(x, y, z) != 0) {
                                return false;
                            }
                        }
                    }
                }
                return true;
            }

            @Override
            public boolean clear(double a, double b, double c, double d, double e, double f, long acked) {
                return air(a, b, c, d, e, f);
            }
        };
    }

    private static int floor(double v) {
        return (int) Math.floor(v);
    }
}
