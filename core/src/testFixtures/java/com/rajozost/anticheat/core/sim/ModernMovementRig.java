package com.rajozost.anticheat.core.sim;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.badpackets.BadPacketsChecks;
import com.rajozost.anticheat.core.check.fly.FlyChecks;
import com.rajozost.anticheat.core.check.knockbackdelay.KnockbackDelayChecks;
import com.rajozost.anticheat.core.check.packetorder.PacketOrderChecks;
import com.rajozost.anticheat.core.check.phase.PhaseChecks;
import com.rajozost.anticheat.core.check.prediction.PredictionChecks;
import com.rajozost.anticheat.core.check.speed.SpeedChecks;
import com.rajozost.anticheat.core.check.timer.TimerChecks;
import com.rajozost.anticheat.core.check.velocity.MotionView;
import com.rajozost.anticheat.core.check.velocity.VelocityChecks;
import com.rajozost.anticheat.core.check.velocity.VelocityHitChecks;
import com.rajozost.anticheat.core.check.wall.BlockView;
import com.rajozost.anticheat.core.movement.BlockShapes;
import com.rajozost.anticheat.core.sim.ModernClientSimulation.Arena;

import java.util.function.Supplier;

/**
 * The movement checks the plugin registers for a 1.9+ client ({@code CheckService.attach}, the branch without
 * {@code Session.fullChecks}: Timer, Velocity, VelocityHit, KnockbackDelay, Phase, PredictionA, Speed, Fly, BadPackets
 * and PacketOrder, in that order) on one {@link PlayerContext}, drained between client ticks as {@code WallService} drains them (Phase,
 * PredictionA, then Velocity, Speed and Fly) against an {@link Arena}: a {@link ModernMovementSimulation} run end to
 * end, or its trace replayed.
 */
public final class ModernMovementRig {

    public final PlayerContext context;
    public final TimerChecks timer;
    public final VelocityChecks velocity;
    public final VelocityHitChecks velocityHit;
    public final PhaseChecks phase;
    public final PredictionChecks prediction;
    public final SpeedChecks speed;
    public final FlyChecks fly;
    public final KnockbackDelayChecks knockbackDelay;
    private Arena arena;
    private MotionView motion;
    private BlockView view;

    /** {@code via}: what is known of ViaVersion on the server ({@code ModernBlocks.of}). */
    public ModernMovementRig(PlayerContext context, Supplier<CheckConfig> cfg, ViolationSink sink, int via) {
        this.context = context;
        context.setTrackMobs(false);
        timer = new TimerChecks(cfg, sink);
        velocity = new VelocityChecks(cfg, sink);
        velocityHit = new VelocityHitChecks(cfg, sink);
        phase = new PhaseChecks(cfg, sink);
        prediction = new PredictionChecks(cfg, sink);
        prediction.setVia(via);
        prediction.setMoveOwner(phase);
        speed = new SpeedChecks(cfg, sink);
        fly = new FlyChecks(cfg, sink);
        knockbackDelay = new KnockbackDelayChecks(cfg, sink);
        context.addListeners(timer);
        context.addListeners(velocity);
        context.addListeners(velocityHit);
        context.addListeners(knockbackDelay);
        context.addListeners(phase);
        context.addListeners(prediction);
        context.addListeners(speed);
        context.addListeners(fly);
        context.addListeners(new BadPacketsChecks(cfg, sink));
        context.addListeners(new PacketOrderChecks(cfg, sink));
        // The main thread's drain between two client ticks, in WallService's order.
        context.addTickListener((p, nanos) -> {
            if (arena == null) {
                return;
            }
            phase.drain(view, arena, false);
            prediction.drain(arena);
            velocity.drain(motion);
            speed.drain(motion);
            fly.drain(motion);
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
            private boolean soulSand(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
                for (int x = floor(minX); x <= floor(maxX); x++) {
                    for (int z = floor(minZ); z <= floor(maxZ); z++) {
                        for (int y = floor(minY); y <= floor(maxY); y++) {
                            if (arena.state(x, y, z) >>> 4 == 88) {
                                return true;
                            }
                        }
                    }
                }
                return false;
            }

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

            @Override
            public boolean calm(double a, double b, double c, double d, double e, double f, long acked) {
                return !soulSand(a, b, c, d, e, f); // no liquid or cobweb in the arena
            }

            @Override
            public boolean plainFloor(double x, double y, double z, long acked) {
                return arena.state(floor(x), floor(y) - 1, floor(z)) >>> 4 != 79;
            }

            @Override
            public boolean soulSandUnder(double x, double y, double z, long acked) {
                double by = y - 0.5000001D;
                return soulSand(x - 0.33D, by, z - 0.33D, x + 0.33D, by, z + 0.33D);
            }

            @Override
            public boolean stuck(double x, double y, double z, long acked) {
                int by = floor(y + 0.5D);
                for (int i = 0; i < 4; i++) {
                    int bx = floor(x + ((i & 1) == 0 ? -0.21D : 0.21D));
                    int bz = floor(z + ((i & 2) == 0 ? -0.21D : 0.21D));
                    if (arena.state(bx, by, bz) != 0 || arena.state(bx, by + 1, bz) != 0) {
                        return true;
                    }
                }
                return false;
            }

            @Override
            public boolean unsupported(double a, double c, double d, double f, double minFeet, double maxFeet,
                                       long acked) {
                return air(a, floor(minFeet) - 1, c, d, maxFeet, f);
            }
        };
    }

    private static int floor(double v) {
        return (int) Math.floor(v);
    }
}
