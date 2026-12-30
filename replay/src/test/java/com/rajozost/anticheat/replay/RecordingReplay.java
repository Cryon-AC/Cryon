package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CameraWatch;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSet;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.CombatChecks;
import com.rajozost.anticheat.core.check.ModernCheckSet;
import com.rajozost.anticheat.core.check.ModernGates;
import com.rajozost.anticheat.core.check.RuleSource;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.client.ClientRules;
import com.rajozost.anticheat.core.check.interact.InteractChecks;
import com.rajozost.anticheat.core.check.phase.PhaseChecks;
import com.rajozost.anticheat.core.check.prediction.PredictionChecks;
import com.rajozost.anticheat.core.check.scaffold.ScaffoldChecks;
import com.rajozost.anticheat.core.check.wall.EntityWallChecks;
import com.rajozost.anticheat.core.check.wall.WallChecks;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.movement.MotionView;
import com.rajozost.anticheat.core.sight.LowPose;
import com.rajozost.anticheat.core.sight.Occluders;
import com.rajozost.anticheat.core.sim.ModernHost;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.core.version.SwimPose;
import com.rajozost.anticheat.core.version.SwordBlocking;
import com.rajozost.anticheat.core.version.ViaSettings;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/**
 * One recording through the checks the plugin gives its client ({@link CheckSet}), with the default settings. Rules the
 * recording has no facts for ({@link RecordingRules}) are not judged; what the server flagged itself while it recorded is
 * kept beside the replay's own flags.
 */
final class RecordingReplay {

    /** Attacks on players at most this far apart are one fight; the time between them is time spent fighting. */
    static final long FIGHT_GAP_NANOS = 5_000_000_000L;

    /** One flag, by the replay or by the server that recorded. */
    static final class Flag {
        final String rule;
        /** Since the recording's first packet. */
        final long atNanos;
        final boolean confirmed;

        Flag(String rule, long atNanos, boolean confirmed) {
            this.rule = rule;
            this.atNanos = atNanos;
            this.confirmed = confirmed;
        }
    }

    /** Reach and Hitbox of a modern server's client ({@link ModernCheckSet.Host#addFights}). */
    private static final Set<CheckType> MODERN_FIGHTS = EnumSet.of(CheckType.REACH_A, CheckType.REACH_B,
            CheckType.HITBOX_A, CheckType.HITBOX_B, CheckType.BACKTRACK_E);

    final TraceFile trace;
    /** The rules that were judged; empty when the recording could not be replayed ({@link #skipped}). */
    final Set<CheckType> judged = EnumSet.noneOf(CheckType.class);
    final List<Flag> flags = new ArrayList<>();
    final List<Flag> serverFlags = new ArrayList<>();
    /** Why no rule was judged, or null. */
    String skipped;
    long onlineNanos;
    long fightNanos;
    int attacks;

    private final CheckConfig config = CheckConfig.defaults();
    private final Map<Class<?>, Object> checks = new HashMap<>();
    private final TraceWorld world = new TraceWorld();
    /** The blocks a 1.8 client had, as the plugin follows them; null without blocks and for 1.9+ clients. */
    private ReplayBlocks own;
    private TraceBlockView view;
    private PlayerContext player;
    private long firstNanos = Long.MIN_VALUE;
    private long lastNanos;
    private long lastAttackNanos = Long.MIN_VALUE;
    private long mark;
    private int worlds;

    private RecordingReplay(TraceFile trace) {
        this.trace = trace;
    }

    static RecordingReplay run(TraceFile trace) throws IOException {
        RecordingReplay replay = new RecordingReplay(trace);
        replay.run();
        return replay;
    }

    private void run() throws IOException {
        player = new PlayerContext(trace.uuid, trace.player);
        if (trace.script != null) {
            own = new ReplayBlocks(trace.script, world, player);
        }
        view = new TraceBlockView(world, own);
        if (trace.protocol == Protocols.UNKNOWN) {
            skipped = "unknown client version";
        } else if (trace.serverProtocol == Protocols.V1_8) {
            register();
        } else if (trace.serverProtocol >= Protocols.V1_20) {
            registerModern();
        } else {
            skipped = "recorded on a " + Protocols.name(trace.serverProtocol) + " server";
        }
        player.addAttackListener((p, a) -> attack(a));
        ConnectionEvents feed = new ConnectionEventsTee(player, new Blocks());
        if (own != null) {
            feed = new ConnectionEventsTee(own.before, new ConnectionEventsTee(feed, own.after));
        }
        feed = new ConnectionEventsTee(feed, new Drains());
        try (InputStream in = TraceFile.open(trace.file)) {
            TraceReader reader = new TraceReader(in);
            for (long nanos = reader.peekNanos(); nanos != Long.MAX_VALUE; nanos = reader.peekNanos()) {
                if (firstNanos == Long.MIN_VALUE) {
                    firstNanos = nanos;
                }
                lastNanos = nanos;
                reader.step(feed);
            }
        } catch (IOException | RuntimeException e) {
            if (trace.damage == null) {
                throw e; // the file is whole: the replay failed
            }
        }
        onlineNanos = firstNanos == Long.MIN_VALUE ? 0L : lastNanos - firstNanos;
    }

    /** On a modern server. The blocks are not rebuilt: no rule that needs them. */
    private void registerModern() {
        new ModernCheckSet(new ModernHost(player) {
            @Override
            public void add(Object check) {
                RecordingReplay.this.add(check);
            }

            @Override
            public void addFights(CombatChecks fights) {
                judged.addAll(MODERN_FIGHTS);
                checks.put(CombatChecks.class, fights);
                super.addFights(fights);
            }
        }, new ModernGates(trace.protocol, trace.serverProtocol, false, true, false), () -> config, this::judge)
                .add(trace.protocol);
    }

    private void judge(Violation v) {
        if (judged.contains(v.check)) {
            flags.add(new Flag(v.check.id(), lastNanos - firstNanos, v.confirmed));
        }
    }

    private void register() {
        CameraWatch camera = new CameraWatch();
        CheckSet set = new CheckSet(new CheckSet.Host() {
            @Override
            public void add(Object check) {
                RecordingReplay.this.add(check);
            }

            @Override
            public CameraWatch camera() {
                return camera;
            }

            @Override
            public Occluders occluders() {
                return Occluders.PACKETS_ONLY;
            }

            @Override
            public PredictionChecks.FallDebt fallDebt() {
                return (damage, fallen, jumpBoost) -> { };
            }

            @Override
            public Supplier<ClientRules> clientRules() {
                return () -> ClientRules.DEFAULTS;
            }
        }, () -> config, this::judge);
        set.everyClient(trace.protocol, Protocols.name(trace.protocol));
        if (Protocols.newerThan18(trace.protocol)) {
            set.via(trace.protocol, 0, swordBlocks());
        } else {
            set.native18();
        }
        player.addTickListener((p, nanos) -> position());
    }

    /** Without the record a proxy translated, as far as anyone knows: then a sword block is nothing to rely on. */
    private int swordBlocks() {
        if (trace.viaSettings < 0) {
            return 0;
        }
        return SwordBlocking.SWORD_ITEM
                | ((trace.viaSettings & ViaSettings.SHIELD_BLOCKING) != 0 ? SwordBlocking.SHIELD_PATCH : 0);
    }

    /** Registers a check with at least one rule the recording can answer. */
    private void add(Object check) {
        if (check instanceof RuleSource) {
            EnumSet<CheckType> rules = EnumSet.noneOf(CheckType.class);
            ((RuleSource) check).rules(rule -> {
                if (config.get(rule.type).enabled && !RecordingRules.needsServer(rule.type)
                        && RecordingRules.hasBlocks(trace, rule.type)) {
                    rules.add(rule.type);
                }
            });
            if (rules.isEmpty()) {
                return;
            }
            judged.addAll(rules);
        }
        checks.put(check.getClass(), check);
        player.addListeners(check);
    }

    private <T> T check(Class<T> type) {
        return type.cast(checks.get(type));
    }

    private void attack(AttackResult a) {
        if (a.mob || a.status == AttackResult.Status.UNKNOWN_TARGET) {
            return;
        }
        attacks++;
        if (lastAttackNanos != Long.MIN_VALUE && a.arrivalNanos - lastAttackNanos <= FIGHT_GAP_NANOS) {
            fightNanos += a.arrivalNanos - lastAttackNanos;
        }
        lastAttackNanos = a.arrivalNanos;
    }

    private void position() {
        if (player.newEntities() != worlds) {
            worlds = player.newEntities();
            world.newWorldWithoutChunks();
        }
        if (player.self().hasPosition() && player.self().positionExact()) {
            world.position(player.self().x(), player.self().y(), player.self().z(), player.self().onGround());
        }
    }

    /** What the plugin's main thread does for the session each server tick, right after its transaction. */
    private final class Drains extends NoOpConnectionEvents {
        @Override
        public void serverTransaction(long nanos, int windowId, short actionId, boolean accepted) {
            if (skipped == null) {
                drain(nanos);
            }
        }
    }

    /** In {@code WallService}'s order. */
    private void drain(long nanos) {
        view.at(nanos);
        world.at(player.latency().ackedSequence());
        if (own != null) {
            own.tick(nanos);
        }
        drainPoses();
        InteractChecks interact = check(InteractChecks.class);
        if (!trace.blocks || trace.serverProtocol != Protocols.V1_8) {
            if (interact != null) {
                interact.clear();
            }
            return;
        }
        PhaseChecks phase = check(PhaseChecks.class);
        if (phase != null) {
            phase.drain(view, own, false);
        }
        PredictionChecks prediction = check(PredictionChecks.class);
        if (prediction != null) {
            prediction.drain(own);
        }
        WallChecks walls = check(WallChecks.class);
        mark++;
        if (walls != null) {
            walls.drain(view, nanos, WallChecks.NEVER, mark, mark);
        }
        if (interact != null) {
            interact.drain(view, nanos, InteractChecks.NEVER, mark, mark);
        }
    }

    /** Swimming and crawling 1.13+ clients: without blocks nobody knows, and they may have been. */
    private void drainPoses() {
        CombatChecks combat = check(CombatChecks.class);
        if (combat != null && combat.hasQueued()) {
            combat.drain(poses);
        }
        ScaffoldChecks scaffold = check(ScaffoldChecks.class);
        if (scaffold != null && scaffold.hasQueued()) {
            scaffold.drain(poses);
        }
        EntityWallChecks covers = check(EntityWallChecks.class);
        if (covers != null && covers.hasQueued()) {
            covers.drain(poses::lowestPose);
        }
    }

    private final MotionView poses = new MotionView() {
        @Override
        public boolean clear(double minX, double minY, double minZ, double maxX, double maxY, double maxZ, long acked) {
            return false;
        }

        @Override
        public int lowestPose(double x, double y, double z, boolean maySwim, double slack, long acked) {
            return world.recorded() && trace.serverProtocol == Protocols.V1_8 ? LowPose.lowest(view, x, y, z, maySwim, slack, acked) : SwimPose.LYING;
        }
    };

    /** The trace's own records: how it starts, the blocks, and the flags of the server that wrote it. */
    private final class Blocks extends NoOpConnectionEvents {
        @Override
        public void traceSelfState(long nanos, double x, double y, double z, float yaw, float pitch, boolean onGround) {
            if (trace.sprintsUntold) {
                player.clientEntityAction(nanos, ACTION_START_SPRINTING);
            }
        }

        @Override
        public void traceBlock(long nanos, int x, int y, int z, int state) {
            TraceBlockView.block(world, view, nanos, x, y, z, state);
        }

        @Override
        public void traceChunk(long nanos, int kind, int chunkX, int chunkZ) {
            world.chunk(kind, chunkX, chunkZ, player.latency().sentSequence());
        }

        @Override
        public void traceScan(long nanos, boolean reset, int x0, int y0, int z0, int x1, int y1, int z1) {
            TraceBlockView.scan(world, view, nanos, reset, x0, y0, z0, x1, y1, z1);
        }

        @Override
        public void digTarget(long nanos, int x, int y, int z, int blockId, int itemId, int efficiency) {
            if (own == null) {
                view.written(nanos, x, y, z); // the client may have broken it before the server's answer
            }
        }

        @Override
        public void traceFlag(long nanos, String check, boolean confirmed, int count, float magnitude, int pingMillis,
                              String detail) {
            serverFlags.add(new Flag(check, nanos - firstNanos, confirmed));
        }
    }
}
