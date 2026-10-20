package com.rajozost.anticheat.core.check.velocity;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.combat.AttackListener;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.geometry.VanillaMath;

import java.util.ArrayDeque;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * VelocityA (vertical) and VelocityB (horizontal) for one player: the client must move by the velocity the server set
 * ({@code S12}) in the first tick after it applied it. See {@code docs/checks/velocity.md} and client reference V1-V8.
 *
 * <h2>The first tick</h2>
 * The client replaces its motion when it handles {@code S12} at the start of a frame (V1). In the next tick its
 * displacement is exactly that motion (components under 0.005 zeroed), times 0.6 on x/z for every attack it made in
 * that tick while it could knock back (V5), plus at most a jump (0.42 up and, sprinting, 0.2 along its yaw) and one
 * input acceleration along one of the eight directions its keys allow (V3, V4). Friction and gravity only apply after
 * the move, so nothing else changes the first tick in open air. Walls, ceilings, liquids, cobwebs, ladders and edge
 * sneaking do; those ticks are only judged when the platform's {@link MotionView} proves the space was clear.
 *
 * <h2>Timing</h2>
 * A velocity written after transaction s is applied at the earliest once s is acknowledged and certainly once a later
 * one is. Every tick in that window is tried; the first match passes. If none matched by the first tick at which it
 * was certainly applied, it fails, unless a later velocity may have replaced it before any tick ran.
 *
 * <h2>Threads</h2>
 * Judgements are made on the network thread and queued; {@link #drain} runs them through the {@link MotionView} and
 * the buffers on the main thread, in order.
 */
public final class VelocityChecks implements PlayerContext.TickListener, PlayerContext.MotionListener,
        AttackListener {

    /** Velocities smaller than this (blocks per tick) are not judged on that axis. */
    static final double MIN_VERTICAL = 0.1D;
    static final double MIN_HORIZONTAL = 0.1D;
    /** Float arithmetic in the client's movement code. */
    static final double EPSILON = 0.002D;
    /** {@code EntityLivingBase.getJumpUpwardsMotion()}. */
    static final double JUMP_MOTION = (double) 0.42F;
    static final double SPRINT_JUMP_BOOST = (double) 0.2F;
    /** Ground acceleration while sprinting at friction 0.6: 0.1 * 1.3 * 0.16277136 / (0.6 * 0.91)^3. */
    static final double GROUND_ACCEL = 0.13D * 1.0001D;
    /** {@code EntityPlayer.speedInAir} * 1.3 for sprinting. */
    static final double AIR_ACCEL = (double) 0.026F;
    static final int MAX_PENDING = 8;
    static final int MAX_QUEUED = 256;
    static final int MAX_ATTACK_SLOWDOWNS = 4;
    static final int SPEED = 1;
    static final int JUMP_BOOST = 8;
    /** Magnitude (blocks) at which a failure gets the full weight of 2. */
    static final double FULL_WEIGHT_AT = 0.2D;

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;

    private final ArrayDeque<Pending> pending = new ArrayDeque<>();
    private final ArrayDeque<Judgement> queue = new ArrayDeque<>();
    private final Effect speed = new Effect();
    private final Effect jump = new Effect();
    private long explosionSeq = -1;

    private boolean hasPrev;
    private double prevX;
    private double prevY;
    private double prevZ;
    private boolean prevExact;
    private boolean prevOnGround;
    private boolean prevSneaking;
    private long prevTeleportAnswers;
    private int attacksThisTick;

    // Main thread.
    private final Buffer[] buffers = {new Buffer(CheckType.VELOCITY_A), new Buffer(CheckType.VELOCITY_B)};
    private long judged;

    public VelocityChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
    }

    // ---- network thread ----------------------------------------------------------------------------------------

    @Override
    public void onServerVelocity(PlayerContext player, double x, double y, double z) {
        if (pending.size() == MAX_PENDING) {
            pending.removeFirst();
        }
        pending.addLast(new Pending(player.latency().sentSequence(), x, zeroSmall(y), z));
    }

    @Override
    public void onServerExplosion(PlayerContext player, double x, double y, double z) {
        // Added to a motion this check does not know exactly: velocities around it are not judged.
        explosionSeq = player.latency().sentSequence();
    }

    @Override
    public void onServerEffect(PlayerContext player, int effectId, int amplifier) {
        long seq = player.latency().sentSequence();
        if (effectId == SPEED) {
            speed.set(amplifier + 1, seq);
        } else if (effectId == JUMP_BOOST) {
            jump.set(amplifier + 1, seq);
        }
    }

    @Override
    public void onAttack(PlayerContext player, AttackResult attack) {
        attacksThisTick++;
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        SelfState self = player.self();
        long acked = player.latency().ackedSequence();
        int attacks = attacksThisTick;
        attacksThisTick = 0;
        boolean usable = hasPrev && self.hasPosition() && self.hasLook()
                && player.pendingTeleports() == 0 && player.teleportAnswers() == prevTeleportAnswers
                && !player.gameMode().possibly(GameModeTracker.CREATIVE)
                && !player.gameMode().possibly(GameModeTracker.SPECTATOR)
                && !(player.selfEntityId() != -1 && player.riding().possiblyRiding(player.selfEntityId(), acked))
                && !(explosionSeq >= 0 && explosionSeq <= acked);
        if (explosionSeq >= 0 && explosionSeq < acked) {
            explosionSeq = -1;
        }
        if (!pending.isEmpty()) {
            if (usable) {
                judge(player, self, acked, attacks);
            } else {
                // Cannot tell what moved the client: forget every velocity it may have applied.
                while (!pending.isEmpty() && pending.peekFirst().seq <= acked) {
                    pending.removeFirst();
                }
            }
        }
        speed.settle(acked);
        jump.settle(acked);
        hasPrev = self.hasPosition();
        prevX = self.x();
        prevY = self.y();
        prevZ = self.z();
        prevExact = self.positionExact();
        prevOnGround = self.onGround();
        prevSneaking = self.sneaking();
        prevTeleportAnswers = player.teleportAnswers();
    }

    private void judge(PlayerContext player, SelfState self, long acked, int attacks) {
        // Displacement of this tick, with the 0.03 the client may have left unreported at either end (M2).
        double slack = (prevExact ? 0.0D : SelfState.OMITTED_POSITION_RADIUS)
                + (self.positionExact() ? 0.0D : SelfState.OMITTED_POSITION_RADIUS) + EPSILON;
        double dx = self.x() - prevX;
        double dy = self.y() - prevY;
        double dz = self.z() - prevZ;
        boolean jumped = prevOnGround && dy >= JUMP_MOTION - slack;
        double accel = prevOnGround ? GROUND_ACCEL * (1.0D + 0.2D * speed.max()) : AIR_ACCEL;
        double jumpTop = JUMP_MOTION + 0.1D * jump.max();
        float yawRad = self.yaw() * (float) Math.PI / 180.0F;
        float sin = VanillaMath.sin(yawRad);
        float cos = VanillaMath.cos(yawRad);
        boolean edgeSneak = prevOnGround && (prevSneaking || self.sneaking());

        Pending last = null;
        for (Pending p : pending) {
            if (p.seq > acked) {
                break;
            }
            last = p;
            // Each tick in the window may be the first one with this velocity; keep the closest.
            double[] box = region(p, accel, jumpTop);
            if (p.vertical()) {
                double miss = p.vy - slack - dy;
                if (Math.abs(dy - p.vy) <= slack) {
                    p.verticalExact = true;
                }
                if (miss < p.verticalMiss) {
                    p.verticalMiss = miss;
                    p.verticalBox = box;
                    p.verticalDetail = String.format("moved %.3f up of %.3f velocity (%.0f%%)", dy, p.vy,
                            100.0D * dy / p.vy);
                }
            }
            if (p.horizontal()) {
                if (edgeSneak) {
                    // Sneaking on the ground stops at edges (Entity.moveEntity): cannot be judged.
                    p.horizontalUnknown = true;
                } else {
                    double miss = horizontalMiss(p, dx, dz, slack, jumped, accel, sin, cos, attacks);
                    if (miss < p.horizontalMiss) {
                        double h = Math.sqrt(p.vx * p.vx + p.vz * p.vz);
                        double taken = (dx * p.vx + dz * p.vz) / h;
                        p.horizontalMiss = miss;
                        p.horizontalBox = box;
                        p.horizontalDetail = String.format("moved %.3f along %.3f velocity (%.0f%%, %d attacks)",
                                taken, h, 100.0D * taken / h, attacks);
                    }
                }
            }
        }
        if (last == null) {
            return;
        }
        // Velocities the client has certainly applied by now are settled: passed, replaced or failed.
        while (!pending.isEmpty() && pending.peekFirst().seq < acked) {
            Pending p = pending.removeFirst();
            // Proof that this velocity moved the client: every judged axis matched (one axis alone may be the next
            // velocity's, and a higher climb may be the next one's too).
            boolean matched = (!p.vertical() || p.verticalExact)
                    && (!p.horizontal() || p.horizontalUnknown || p.horizontalMiss <= 0.0D);
            if (p != last && !matched) {
                // A later velocity may have replaced this one before any tick ran.
                continue;
            }
            if (p.vertical()) {
                enqueue(player, CheckType.VELOCITY_A, p.verticalMiss, p.verticalDetail, p.verticalBox, acked);
            }
            if (p.horizontal() && !p.horizontalUnknown) {
                enqueue(player, CheckType.VELOCITY_B, p.horizontalMiss, p.horizontalDetail, p.horizontalBox, acked);
            }
        }
    }


    /**
     * Distance from the displacement to the nearest one a vanilla client could have made with this velocity, minus
     * the slack: positive means no input explains it.
     */
    static double horizontalMiss(Pending p, double dx, double dz, double slack, boolean jumped, double accel,
                                 float sin, float cos, int attacks) {
        double best = Double.MAX_VALUE;
        double scale = 1.0D;
        for (int k = 0; k <= Math.min(attacks, MAX_ATTACK_SLOWDOWNS); k++, scale *= 0.6D) {
            for (int j = 0; j < (jumped ? 2 : 1); j++) {
                // EntityLivingBase.jump while sprinting: motionX -= sin * 0.2, motionZ += cos * 0.2.
                // Attacks slow x/z before onLivingUpdate zeroes small components (V3, V5).
                double rx = dx - zeroSmall(p.vx * scale) + (j == 1 ? sin * SPRINT_JUMP_BOOST : 0.0D);
                double rz = dz - zeroSmall(p.vz * scale) - (j == 1 ? cos * SPRINT_JUMP_BOOST : 0.0D);
                best = Math.min(best, Math.sqrt(rx * rx + rz * rz));
                for (int strafe = -1; strafe <= 1; strafe++) {
                    for (int forward = -1; forward <= 1; forward++) {
                        if (strafe == 0 && forward == 0) {
                            continue;
                        }
                        // Entity.moveFlying: the direction of (strafe, forward) turned by the yaw.
                        double ux = strafe * cos - forward * sin;
                        double uz = forward * cos + strafe * sin;
                        double len = Math.sqrt(ux * ux + uz * uz);
                        ux /= len;
                        uz /= len;
                        double t = Math.max(0.0D, Math.min(accel, rx * ux + rz * uz));
                        double ex = rx - t * ux;
                        double ez = rz - t * uz;
                        best = Math.min(best, Math.sqrt(ex * ex + ez * ez));
                    }
                }
            }
        }
        return best - slack;
    }

    /** The space the player's box may have swept through in the tick, from the previous position. */
    private double[] region(Pending p, double accel, double jumpTop) {
        double reach = accel + SPRINT_JUMP_BOOST + 0.05D;
        double up = Math.max(Math.max(p.vy, 0.0D), jumpTop) + 0.05D;
        return new double[]{
                prevX - 0.3D + Math.min(0.0D, p.vx) - reach, prevY + 0.001D, prevZ - 0.3D + Math.min(0.0D, p.vz) - reach,
                prevX + 0.3D + Math.max(0.0D, p.vx) + reach, prevY + 1.8D + up, prevZ + 0.3D + Math.max(0.0D, p.vz) + reach};
    }

    private void enqueue(PlayerContext player, CheckType type, double miss, String detail, double[] box, long acked) {
        Judgement j = new Judgement(type, miss <= 0.0D, Math.max(0.0D, miss), detail, box, acked, player.uuid(), player.name(),
                player.latency().medianRttNanos());
        synchronized (queue) {
            if (queue.size() == MAX_QUEUED) {
                queue.removeFirst();
            }
            queue.addLast(j);
        }
    }

    private static double zeroSmall(double v) {
        // EntityLivingBase.onLivingUpdate zeroes motion components under 0.005 before moving.
        return Math.abs(v) < 0.005D ? 0.0D : v;
    }

    // ---- main thread -------------------------------------------------------------------------------------------

    /** Judges the queued velocities against the blocks around the player. Main thread (or the replay thread). */
    public void drain(MotionView view) {
        CheckConfig cfg = config.get();
        while (true) {
            Judgement j;
            synchronized (queue) {
                j = queue.pollFirst();
            }
            if (j == null) {
                return;
            }
            CheckSettings s = cfg.get(j.type);
            Buffer b = buffers[j.type == CheckType.VELOCITY_A ? 0 : 1];
            if (!s.enabled) {
                continue;
            }
            judged++;
            if (j.passed || j.magnitude <= s.margin) {
                b.pass(s);
            } else if (view.clear(j.box[0], j.box[1], j.box[2], j.box[3], j.box[4], j.box[5], j.acked)) {
                b.fail(j, s, sink);
            }
            // Otherwise a block may explain it: neither pass nor fail.
        }
    }

    public boolean hasQueued() {
        synchronized (queue) {
            return !queue.isEmpty();
        }
    }

    public double buffer(CheckType type) {
        return buffers[index(type)].buffer;
    }

    public int violations(CheckType type) {
        return buffers[index(type)].violations;
    }

    public long failures(CheckType type) {
        return buffers[index(type)].failures;
    }

    /** Velocity judgements run through {@link #drain} (passed, failed or unclear). */
    public long judged() {
        return judged;
    }

    private static int index(CheckType type) {
        if (type == CheckType.VELOCITY_A) {
            return 0;
        }
        if (type == CheckType.VELOCITY_B) {
            return 1;
        }
        throw new IllegalArgumentException(type.id() + " is not a velocity check");
    }

    // ---- state -------------------------------------------------------------------------------------------------

    static final class Pending {
        final long seq;
        final double vx;
        final double vy;
        final double vz;
        double verticalMiss = Double.MAX_VALUE;
        boolean verticalExact;
        double[] verticalBox;
        String verticalDetail;
        double horizontalMiss = Double.MAX_VALUE;
        double[] horizontalBox;
        String horizontalDetail;
        boolean horizontalUnknown;

        Pending(long seq, double vx, double vy, double vz) {
            this.seq = seq;
            this.vx = vx;
            this.vy = vy;
            this.vz = vz;
        }

        boolean vertical() {
            return vy >= MIN_VERTICAL;
        }

        boolean horizontal() {
            return vx * vx + vz * vz >= MIN_HORIZONTAL * MIN_HORIZONTAL;
        }
    }

    /** A potion level the client may have, as the highest of the old and new level until the change is acked. */
    private static final class Effect {
        private int level;
        private int previous;
        private long seq = -1;

        void set(int newLevel, long sentSeq) {
            previous = Math.max(previous, level);
            level = Math.max(0, newLevel);
            seq = sentSeq;
        }

        void settle(long acked) {
            if (seq >= 0 && acked > seq) {
                previous = 0;
                seq = -1;
            }
        }

        int max() {
            return Math.max(level, previous);
        }
    }

    private static final class Judgement {
        final CheckType type;
        final boolean passed;
        final double magnitude;
        final String detail;
        final double[] box;
        final long acked;
        final UUID player;
        final String name;
        final long pingNanos;

        Judgement(CheckType type, boolean passed, double magnitude, String detail, double[] box, long acked,
                  UUID player, String name, long pingNanos) {
            this.type = type;
            this.passed = passed;
            this.magnitude = magnitude;
            this.detail = detail;
            this.box = box;
            this.acked = acked;
            this.player = player;
            this.name = name;
            this.pingNanos = pingNanos;
        }
    }

    /** Buffer rules of {@link CheckSettings}. Main thread only. */
    private static final class Buffer {
        final CheckType type;
        double buffer;
        int violations;
        long failures;

        Buffer(CheckType type) {
            this.type = type;
        }

        void pass(CheckSettings s) {
            buffer = Math.max(0.0D, buffer - s.decay);
        }

        void fail(Judgement j, CheckSettings s, ViolationSink sink) {
            failures++;
            double weight = 1.0D + Math.min(1.0D, j.magnitude / FULL_WEIGHT_AT);
            buffer = Math.min(2.0D * s.threshold, buffer + weight);
            boolean confirmed = buffer >= s.threshold;
            if (confirmed) {
                violations++;
            }
            sink.onViolation(new Violation(type, j.player, j.name, (int) failures, confirmed, buffer, j.magnitude,
                    j.detail, j.pingNanos));
        }
    }
}
