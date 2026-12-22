package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CameraWatch;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CombatChecks;
import com.rajozost.anticheat.core.check.HitValidator;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.autoblock.AutoBlockChecks;
import com.rajozost.anticheat.core.check.autoclicker.AutoClickerChecks;
import com.rajozost.anticheat.core.check.autofish.AutoFishChecks;
import com.rajozost.anticheat.core.check.autopot.AutoPotChecks;
import com.rajozost.anticheat.core.check.autorespawn.AutoRespawnChecks;
import com.rajozost.anticheat.core.check.autotool.AutoToolChecks;
import com.rajozost.anticheat.core.check.badpackets.BadPacketsChecks;
import com.rajozost.anticheat.core.check.blockhit.BlockHitChecks;
import com.rajozost.anticheat.core.check.cheststealer.ChestStealerChecks;
import com.rajozost.anticheat.core.check.client.ClientChecks;
import com.rajozost.anticheat.core.check.client.ClientRules;
import com.rajozost.anticheat.core.check.crasher.CrasherChecks;
import com.rajozost.anticheat.core.check.criticals.CriticalsChecks;
import com.rajozost.anticheat.core.check.fastbow.FastBowChecks;
import com.rajozost.anticheat.core.check.fastbreak.FastBreakChecks;
import com.rajozost.anticheat.core.check.fasteat.FastEatChecks;
import com.rajozost.anticheat.core.check.fastplace.FastPlaceChecks;
import com.rajozost.anticheat.core.check.fly.FlyChecks;
import com.rajozost.anticheat.core.check.hitselect.HitSelectChecks;
import com.rajozost.anticheat.core.check.antifireball.AntiFireballChecks;
import com.rajozost.anticheat.core.check.horsejump.HorseJumpChecks;
import com.rajozost.anticheat.core.check.interact.InteractChecks;
import com.rajozost.anticheat.core.check.inventory.InventoryChecks;
import com.rajozost.anticheat.core.check.keepsprint.KeepSprintChecks;
import com.rajozost.anticheat.core.check.killaura.AuraBaitChecks;
import com.rajozost.anticheat.core.check.killaura.GuardCloneChecks;
import com.rajozost.anticheat.core.check.killaura.KillAuraChecks;
import com.rajozost.anticheat.core.check.knockbackdelay.KnockbackDelayChecks;
import com.rajozost.anticheat.core.check.knockbackdisplace.KnockbackDisplaceChecks;
import com.rajozost.anticheat.core.check.lag.LagChecks;
import com.rajozost.anticheat.core.check.lagscore.LagScoreChecks;
import com.rajozost.anticheat.core.check.noslow.NoSlowChecks;
import com.rajozost.anticheat.core.check.nuker.NukerChecks;
import com.rajozost.anticheat.core.check.packetorder.PacketOrderChecks;
import com.rajozost.anticheat.core.check.phase.PhaseChecks;
import com.rajozost.anticheat.core.check.pingspoof.KnockbackOrderChecks;
import com.rajozost.anticheat.core.check.pingspoof.PingSpoofChecks;
import com.rajozost.anticheat.core.check.prediction.PredictionChecks;
import com.rajozost.anticheat.core.check.refill.ModernRefillChecks;
import com.rajozost.anticheat.core.check.refill.RefillChecks;
import com.rajozost.anticheat.core.check.regen.RegenChecks;
import com.rajozost.anticheat.core.check.scaffold.ScaffoldChecks;
import com.rajozost.anticheat.core.check.speed.SpeedChecks;
import com.rajozost.anticheat.core.check.tickbase.TickBaseChecks;
import com.rajozost.anticheat.core.check.timer.TimerChecks;
import com.rajozost.anticheat.core.check.tower.TowerChecks;
import com.rajozost.anticheat.core.check.velocity.MotionView;
import com.rajozost.anticheat.core.check.velocity.VelocityChecks;
import com.rajozost.anticheat.core.check.velocity.VelocityHitChecks;
import com.rajozost.anticheat.core.check.wall.EntityWallChecks;
import com.rajozost.anticheat.core.check.wall.WallChecks;
import com.rajozost.anticheat.core.check.wtap.WTapChecks;
import com.rajozost.anticheat.core.profile.CombatProfile;
import com.rajozost.anticheat.core.check.shift.ShiftChecks;
import com.rajozost.anticheat.core.check.jump.JumpChecks;
import com.rajozost.anticheat.core.check.inventory.InventoryWalkChecks;
import com.rajozost.anticheat.core.check.sprint.SprintChecks;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.check.lag.BacktrackSplitChecks;
import com.rajozost.anticheat.core.check.lag.BacktrackStepChecks;
import com.rajozost.anticheat.core.check.lag.BacktrackWaitChecks;
import com.rajozost.anticheat.core.check.lag.FlushChecks;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.function.Predicate;

/**
 * One connection for the JMH benchmarks: a trace replayed through the checks {@code CheckService.attach} registers for
 * a native 1.8 client, in its order (as {@code ServerLoadTest} wires them, plus ShiftA), and the main-thread drains
 * {@code WallService} runs, here once per client tick against the trace's blocks. {@code keep} picks which checks are
 * registered: all are built, so a check that reads another (FastEat/FastBow/Regen read TimerChecks) still works, and
 * the cost of one family is "keep only it" minus "keep none" (the context, trace decoding and the test's block world).
 */
final class BenchSession {

    static final CheckConfig CFG_VALUE = CheckConfig.defaults();
    private static final java.util.function.Supplier<CheckConfig> CFG = () -> CFG_VALUE;
    private static final MotionView PLAIN_OPEN_AIR = new MotionView() {
        @Override
        public boolean clear(double a, double b, double c, double d, double e, double f, long acked) {
            return true;
        }

        @Override
        public boolean plainFloor(double x, double y, double z, long acked) {
            return true;
        }
    };
    private static final MotionView CALM_NO_BLOCKS = new MotionView() {
        @Override
        public boolean clear(double a, double b, double c, double d, double e, double f, long acked) {
            return false;
        }

        @Override
        public boolean calm(double a, double b, double c, double d, double e, double f, long acked) {
            return true;
        }

        @Override
        public boolean plainFloor(double x, double y, double z, long acked) {
            return true;
        }
    };

    private BenchSession() {
    }

    /** Replays {@code trace}; returns its client ticks. {@code sink} receives every violation. */
    static long replay(byte[] trace, Predicate<Object> keep, ViolationSink sink) throws IOException {
        TraceReader reader = new TraceReader(new ByteArrayInputStream(trace));
        PlayerContext ctx = new PlayerContext(reader.uuid(), reader.playerName());
        long[] ticks = new long[1];
        ctx.addTickListener((pl, nanos) -> ticks[0]++);
        TraceWorld world = new TraceWorld();
        TraceBlockView wallView = new TraceBlockView(world);
        CrasherChecks crasher = wire(ctx, keep, sink, world, wallView);
        ConnectionEvents blocks = new NoOpConnectionEvents() {
            @Override
            public void traceBlock(long nanos, int x, int y, int z, int state) {
                world.block(x, y, z, state);
                wallView.written(nanos, x, y, z);
            }
        };
        reader.replay(crasher == null ? new ConnectionEventsTee(ctx, blocks)
                : new ConnectionEventsTee(ctx, new CrasherFeed(ctx, crasher) {
                    @Override
                    public void traceBlock(long nanos, int x, int y, int z, int state) {
                        blocks.traceBlock(nanos, x, y, z, state);
                    }
                }));
        return ticks[0];
    }

    /** Wires the kept checks and their drains; returns CrasherChecks if kept (InboundBridge feeds it), else null. */
    private static CrasherChecks wire(PlayerContext ctx, Predicate<Object> keep, ViolationSink sink, TraceWorld world,
                                      TraceBlockView wallView) {
        LagScoreChecks[] lagScore = new LagScoreChecks[1];
        ViolationSink out = v -> {
            sink.onViolation(v);
            if (lagScore[0] != null && LagScoreChecks.counts(v.check)) {
                lagScore[0].onViolation(v);
            }
        };
        CameraWatch camera = new CameraWatch();
        Object[] all = {
                new ClientChecks(CFG, () -> ClientRules.DEFAULTS, out, ClientChecks.PROTOCOL_1_8, "1.8.9"),
                lagScore[0] = new LagScoreChecks(CFG, out, ctx),
                new CombatChecks(CFG, out),
                new HitValidator(CFG),
                new CombatProfile(),
                null, // TimerChecks, below
        };
        TimerChecks timer = new TimerChecks(CFG, out);
        all[5] = timer;
        EntityWallChecks entityWalls = new EntityWallChecks(CFG, out, camera, EntityWallChecks.Occluders.PACKETS_ONLY);
        WallChecks walls = new WallChecks(CFG, out, camera);
        VelocityChecks velocity = new VelocityChecks(CFG, out);
        KeepSprintChecks keepSprint = new KeepSprintChecks(CFG, out);
        NoSlowChecks noSlow = new NoSlowChecks(CFG, out);
        SpeedChecks speed = new SpeedChecks(CFG, out);
        InteractChecks interact = new InteractChecks(CFG, out, EntityWallChecks.Occluders.PACKETS_ONLY);
        FlyChecks fly = new FlyChecks(CFG, out);
        PhaseChecks phase = new PhaseChecks(CFG, out);
        PredictionChecks prediction = new PredictionChecks(CFG, out);
        CrasherChecks crasher = new CrasherChecks(CFG, out);
        SprintChecks sprint = new SprintChecks(CFG, out);
        Object[] rest = {
                new TickBaseChecks(CFG, out),
                new BacktrackWaitChecks(CFG, out),
                new BacktrackStepChecks(CFG, out),
                new BacktrackSplitChecks(CFG, out),
                new FlushChecks(CFG, out),
                new KillAuraChecks(CFG, out, camera),
                new AuraBaitChecks(CFG, out),
                new InventoryChecks(CFG, out),
                new CriticalsChecks(CFG, out),
                new LagChecks(CFG, out),
                walls,
                entityWalls,
                new GuardCloneChecks(CFG, out, entityWalls, EntityWallChecks.Occluders.PACKETS_ONLY),
                velocity,
                keepSprint,
                noSlow,
                speed,
                new KnockbackDelayChecks(CFG, out),
                new KnockbackDisplaceChecks(CFG, out),
                new AutoClickerChecks(CFG, out),
                new FastBreakChecks(CFG, out),
                new AutoToolChecks(CFG, out),
                new FastPlaceChecks(CFG, out),
                new ScaffoldChecks(CFG, out),
                interact,
                fly,
                phase,
                prediction,
                new PingSpoofChecks(CFG, out),
                new KnockbackOrderChecks(CFG, out),
                new BadPacketsChecks(CFG, out),
                new AutoFishChecks(CFG, out),
                new NukerChecks(CFG, out),
                new PacketOrderChecks(CFG, out),
                new AutoBlockChecks(CFG, out),
                new ChestStealerChecks(CFG, out),
                crasher,
                new AutoPotChecks(CFG, out),
                new RefillChecks(CFG, out),
                new FastEatChecks(CFG, out, timer),
                new FastBowChecks(CFG, out, timer),
                new RegenChecks(CFG, out, timer),
                new TowerChecks(CFG, out),
                new HorseJumpChecks(CFG, out),
                new AntiFireballChecks(CFG, out),
                new AutoRespawnChecks(CFG, out),
                new WTapChecks(CFG, out),
                new BlockHitChecks(CFG, out),
                new HitSelectChecks(CFG, out),
                new VelocityHitChecks(CFG, out),
                new ShiftChecks(CFG, out),
                new JumpChecks(CFG, out),
                new InventoryWalkChecks(CFG, out),
                new ModernRefillChecks(CFG, out),
                sprint,
        };
        for (Object[] group : new Object[][] {all, rest}) {
            for (Object c : group) {
                if (keep.test(c)) {
                    ctx.addListeners(c);
                }
            }
        }
        boolean v = keep.test(velocity);
        boolean k = keep.test(keepSprint);
        boolean n = keep.test(noSlow);
        boolean s = keep.test(speed);
        boolean f = keep.test(fly);
        boolean ph = keep.test(phase);
        boolean pr = keep.test(prediction);
        boolean w = keep.test(walls);
        boolean in = keep.test(interact);
        boolean sp = keep.test(sprint);
        {
            // Always installed, so the test's block world (it allocates as it grows) costs the same in every family
            // and "none" subtracts it.
            MotionView view = CorpusTest.recorded(PLAIN_OPEN_AIR, world);
            MotionView calm = CorpusTest.recorded(CALM_NO_BLOCKS, world);
            long[] mark = {0};
            // The main-thread half, as WallService runs it (here after every client tick).
            ctx.addTickListener((p, nanos) -> {
                if (p.self().hasPosition() && p.self().positionExact()) {
                    world.position(p.self().x(), p.self().y(), p.self().z(), p.self().onGround());
                }
                wallView.at(nanos);
                if (v) {
                    velocity.drain(view);
                }
                if (k) {
                    keepSprint.drain(view);
                }
                if (n) {
                    noSlow.drain(view);
                }
                if (s) {
                    speed.drain(calm);
                }
                if (f) {
                    fly.drain(view);
                }
                if (sp) {
                    sprint.drain(view);
                }
                if (ph && phase.hasQueued()) {
                    phase.drain(wallView, false);
                }
                if (pr && prediction.hasQueued()) {
                    prediction.drain(world);
                }
                mark[0]++;
                // WallService asks first: an empty drain would only add the two iterators it makes to these rows.
                if (w && walls.hasQueued()) {
                    walls.drain(wallView, nanos, WallChecks.NEVER, mark[0], mark[0]);
                }
                if (in && interact.hasQueued()) {
                    interact.drain(wallView, nanos, WallChecks.NEVER, mark[0], mark[0]);
                }
            });
        }
        return keep.test(crasher) ? crasher : null;
    }
}
