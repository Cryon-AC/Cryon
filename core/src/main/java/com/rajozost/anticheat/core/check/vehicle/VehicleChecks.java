package com.rajozost.anticheat.core.check.vehicle;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.movement.vehicle.VehiclePhysics;
import com.rajozost.anticheat.core.version.Protocols;

import java.util.Locale;
import java.util.function.Supplier;

/**
 * VehicleA-C: a boat, horse, pig or strider its rider moves as no client does. See {@code docs/checks/vehicle.md}.
 *
 * <p>On a modern server the client that steers a vehicle runs its movement and sends where it ended
 * ({@code ServerboundMoveVehiclePacket}), once a tick; the server only refuses moves of more than ten blocks or into
 * blocks. On a 1.8.8 server the server moves every vehicle, so these checks never get a move there.
 * <ul>
 *   <li><b>VehicleA</b>, flight: with nothing but air around it for some ticks in a row, a vehicle's fall follows from the
 *       last one exactly. A boat over land also never rises: it takes no step, and nothing but water lifts it.</li>
 *   <li><b>VehicleB</b>, speed: in that same free air the horizontal move is the last one with its drag plus one push,
 *       a boat's exactly along its look. Elsewhere no move is longer than the last one allows on the slipperiest block
 *       around, and where the client's blocks are not certain on blue ice.</li>
 *   <li><b>VehicleC</b>, packets: more than one move in a tick (what a vehicle timer or teleport splits its way into), a
 *       move while the client certainly rides nothing, and a move after the server put the vehicle back that the client
 *       never answered.</li>
 * </ul>
 * <p>Not judged: a tick near something that pushes or bounces ({@link VehicleWorld#ODD}, {@link VehicleWorld#CROWDED}),
 * the first moves of a ride, and vehicles whose movement is not modelled. A motion the server sends counts as well as the
 * vehicle's own until the client has certainly taken it.
 *
 * <p>The network thread copies each move into a ring of {@value #QUEUE} (made with the first ride); VehicleA and B are
 * judged in {@link #drain}. No allocation unless something is reported.
 */
public final class VehicleChecks implements PlayerContext.VehicleListener, PlayerContext.TickListener {

    static final int QUEUE = 64;
    /** Server motions not certainly handled yet; with more the next moves are not judged. */
    private static final int PENDING = 4;
    /** Corrections not answered yet: the server may send one for each move, all through a round trip. */
    private static final int BACKS = 40;
    private static final double WEIGHT = 2.0D;
    /** The client answers a correction with the position it was given; within this it does not move at all (1.21.2+). */
    private static final double ANSWER_SLACK = 1.0E-5D;
    /** Per axis the client may stop a motion of a mount below 0.003 before or after its drag, by release. */
    private static final double MOUNT_SLACK = 0.0045D;
    /** {@code LocalPlayer.aiStep}: a rider's jump key does nothing for ten ticks after a jump. */
    private static final int JUMP_TICKS = 10;
    /**
     * Moves after which the last one is the vehicle's own motion: a client of 1.21.2+ still glides for three ticks to
     * where the server had the vehicle, while it steers already.
     */
    private static final int SETTLED = 4;
    /** A mount's move this far from its free fall was stopped. */
    private static final double HELD = 1.0E-3D;
    /** Around the box: what touches it; and below: a fence's box reaches half a block out of its cell. */
    private static final double SIDE = 0.1D;
    private static final double BELOW = 0.55D;

    /** One move, from the network thread to the main thread. */
    private static final class Move {
        /** False for the first moves of a ride: its place only. */
        boolean judged;
        /** The server moved the vehicle right before: it still counts as standing where it last stood. */
        boolean putBack;
        double fromX;
        double fromY;
        double fromZ;
        double x;
        double y;
        double z;
        /** Motions it may have started from, x y z each: the last displacement, then motions the server sent. */
        final double[] motions = new double[(PENDING + 1) * 3];
        int count;
        float yaw;
        int kind;
        /** The client takes a mob's drag from its mount too (up to 1.21.4). */
        boolean dragged;
        float width;
        float height;
        double speed;
        double gravity;
        /** Jumps the rider had sent so far. */
        int jumps;
        long acked;
        long pingNanos;
        PlayerContext player;
    }

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;
    private final SubCheck a = new SubCheck(CheckType.VEHICLE_A);
    private final SubCheck b = new SubCheck(CheckType.VEHICLE_B);
    private final SubCheck c = new SubCheck(CheckType.VEHICLE_C);

    // Network thread: the vehicle the server let the client steer.
    private int vehicle = -1;
    private int kind = ConnectionEvents.VEHICLE_NONE;
    private float width;
    private float height;
    private double speed;
    private double gravity;
    private long factsSeq = Long.MIN_VALUE;
    private double speedBefore;
    private boolean gravityChanged;
    /** The client may still steer the vehicle before this one. */
    private long rideSeq = Long.MIN_VALUE;

    /** Moves seen since the ride began or the server teleported the vehicle, up to {@link #SETTLED}. */
    private int known;
    /** The server moved the vehicle since its last move. */
    private boolean putBack;
    private double x;
    private double y;
    private double z;
    private double motionX;
    private double motionY;
    private double motionZ;
    private int movesThisTick;
    private int jumps;
    private long ticks;
    private long lastJumpTick = -JUMP_TICKS;

    private final long[] motionSeq = new long[PENDING];
    private final double[] motion = new double[PENDING * 3];
    private int motions;
    /** Motions up to here did not fit: no move is judged until one after the client certainly had them. */
    private long motionLostSeq = Long.MIN_VALUE;
    private final long[] backSeq = new long[BACKS];
    private final double[] back = new double[BACKS * 3];
    /** Perhaps answered by a tick's own move, or dropped by a client that did not steer: no answer need follow. */
    private final boolean[] backSeen = new boolean[BACKS];
    private int backs;
    /** Corrections up to here did not fit, or the server teleported the vehicle: no move is judged before the client
     * has had them all. */
    private long backsLostSeq = Long.MIN_VALUE;

    /** One writer (network thread) and one reader (main thread); made with the first ride. */
    private volatile Move[] ring;
    private volatile long written;
    private volatile long read;
    /** Moves went by while the ring was full: the next one has no past. */
    private boolean gap;

    // Main thread.
    /** The boat may have been in free air when the last move began. */
    private boolean aloftBefore = true;
    /** Moves in a row with nothing but air around, up to this one. */
    private int airMoves;
    private int flagsBefore;
    private double slipBefore;
    /** Of the move before that: the block a mount stands on is remembered a tick after it left it. */
    private double slipOnce;
    private int jumpsUsed;
    /** The mount certainly stood on a block after the last move, and after the one before it. */
    private boolean stood;
    private boolean stoodBefore;
    /** Rises put down to the last jump: the landing it waited for may step up first. */
    private int rises;
    private int risesOf;
    private long judgedMoves;
    private long judgedAir;

    public VehicleChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
    }

    public static boolean judges(CheckType type) {
        return type == CheckType.VEHICLE_A || type == CheckType.VEHICLE_B || type == CheckType.VEHICLE_C;
    }

    // ---- network thread ---------------------------------------------------------------------------------------------

    @Override
    public void onServerVehicle(PlayerContext player, int entityId, int kind, float width, float height, float speed,
                                double gravity) {
        long sent = player.latency().sentSequence();
        if (entityId != vehicle) {
            vehicle = entityId;
            rideSeq = sent;
            speedBefore = speed;
            gravityChanged = false;
            motions = 0;
            motionLostSeq = Long.MIN_VALUE;
            backs = 0;
            backsLostSeq = Long.MIN_VALUE;
            forget();
        } else {
            if (kind != this.kind) {
                // What the server or another movement did with it in between is not the client's motion.
                forget();
            }
            boolean settled = player.latency().ackedSequence() > factsSeq;
            speedBefore = settled ? this.speed : Math.max(speedBefore, this.speed);
            gravityChanged = (!settled && gravityChanged) || Double.compare(gravity, this.gravity) != 0;
        }
        this.kind = kind;
        this.width = width;
        this.height = height;
        this.speed = speed;
        this.gravity = gravity;
        factsSeq = sent;
    }

    /** The next move is the first of a ride again. */
    private void forget() {
        known = 0;
    }

    @Override
    public void onServerVehicleTeleport(PlayerContext player, int entityId) {
        if (entityId == vehicle) {
            backs = 0;
            backsLostSeq = player.latency().sentSequence();
            // Its first move after it may come with the proof that the client has it.
            forget();
        }
    }

    @Override
    public void onServerVehicleMotion(PlayerContext player, int entityId, double x, double y, double z) {
        if (entityId != vehicle) {
            return;
        }
        if (motions == PENDING) {
            motionLostSeq = player.latency().sentSequence();
            return;
        }
        motionSeq[motions] = player.latency().sentSequence();
        motion[motions * 3] = x;
        motion[motions * 3 + 1] = y;
        motion[motions * 3 + 2] = z;
        motions++;
    }

    @Override
    public void onServerVehicleMove(PlayerContext player, double x, double y, double z) {
        if (vehicle == -1) {
            return;
        }
        if (backs == BACKS) {
            backs = 0;
            backsLostSeq = player.latency().sentSequence();
            return;
        }
        backSeq[backs] = player.latency().sentSequence();
        back[backs * 3] = x;
        back[backs * 3 + 1] = y;
        back[backs * 3 + 2] = z;
        backSeen[backs] = false;
        backs++;
    }

    private void dropBacks(int n) {
        backs -= n;
        System.arraycopy(backSeq, n, backSeq, 0, backs);
        System.arraycopy(backSeen, n, backSeen, 0, backs);
        System.arraycopy(back, n * 3, back, 0, backs * 3);
    }

    @Override
    public void onSteerVehicle(PlayerContext player, long nanos, float strafe, float forward, boolean jump,
                               boolean unmount) {
        // The vehicle's own moves tell what the keys did.
    }

    @Override
    public void onRidingJump(PlayerContext player, long nanos, int boost) {
        if (ticks - lastJumpTick >= JUMP_TICKS) {
            jumps++;
            lastJumpTick = ticks;
        }
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        ticks++;
        if (backs > 0 && movesThisTick == 0 && kind != ConnectionEvents.VEHICLE_BOAT) {
            // A tick it did not steer in (a pig's rider without the carrot on a stick): the client then drops the
            // server's corrections unanswered.
            long acked = player.latency().ackedSequence();
            for (int i = 0; i < backs && acked >= backSeq[i]; i++) {
                backSeen[i] = true;
            }
        }
        movesThisTick = 0;
    }

    @Override
    public void onVehicleMove(PlayerContext player, long nanos, double toX, double toY, double toZ, float yaw,
                              float pitch) {
        long acked = player.latency().ackedSequence();
        int answered = answered(toX, toY, toZ, acked);
        if (answered >= 0 && movesThisTick == 0) {
            // The tick's own move comes right after its flying packet, an answer from a packet handler before the next
            // one. Only a client that did not steer in the last tick answers here: this may be either.
            backSeen[answered] = true;
        } else if (answered >= 0) {
            dropBacks(answered + 1);
            // Moved by the server: the motion stays (Entity.absMoveTo).
            x = toX;
            y = toY;
            z = toZ;
            putBack = true;
            return;
        }
        if (acked <= backsLostSeq) {
            forget();
            return;
        }
        CheckSettings s = config.get().get(CheckType.VEHICLE_C);
        if (s.enabled) {
            judgePackets(player, s, acked);
        }
        movesThisTick++;
        if (vehicle == -1 || acked <= rideSeq) {
            // The client may still be on another vehicle, or on none.
            forget();
            return;
        }
        if (known > 0) {
            offer(player, known < SETTLED || motionLostSeq != Long.MIN_VALUE, toX, toY, toZ, yaw, acked);
            motionX = toX - x;
            motionY = toY - y;
            motionZ = toZ - z;
        }
        known = Math.min(known + 1, SETTLED);
        x = toX;
        y = toY;
        z = toZ;
        settleMotions(acked);
    }

    /** The correction this move may be the answer to, or -1. */
    private int answered(double toX, double toY, double toZ, long acked) {
        for (int i = 0; i < backs && acked >= backSeq[i]; i++) {
            if (Math.abs(back[i * 3] - toX) <= ANSWER_SLACK && Math.abs(back[i * 3 + 1] - toY) <= ANSWER_SLACK
                    && Math.abs(back[i * 3 + 2] - toZ) <= ANSWER_SLACK) {
                return i;
            }
        }
        return -1;
    }

    private void judgePackets(PlayerContext player, CheckSettings s, long acked) {
        if (movesThisTick >= 1) {
            fail(c, player, s, 1.0D, "moved its vehicle twice in one tick");
        } else if (vehicle == -1 && acked > rideSeq && player.selfCertainlyNotRiding()) {
            fail(c, player, s, 1.0D, "moved a vehicle while certainly riding nothing");
        } else if (vehicle != -1 && kind == ConnectionEvents.VEHICLE_NONE && acked > rideSeq && acked > factsSeq) {
            fail(c, player, s, 1.0D, "moved a vehicle no rider steers");
        } else if (backs > 0 && acked > backSeq[0] && !backSeen[0] && acked > rideSeq) {
            dropBacks(1);
            fail(c, player, s, 1.0D, "ignored the server putting its vehicle back");
        } else {
            if (backs > 0 && acked > backSeq[0] && backSeen[0]) {
                dropBacks(1);
            }
            c.pass(s);
        }
    }

    private void fail(SubCheck check, PlayerContext player, CheckSettings s, double magnitude, String detail) {
        check.failWeighted(player, s, sink, WEIGHT, magnitude, detail);
    }

    /** Motions the client certainly had handled before this tick are part of its displacement now. */
    private void settleMotions(long acked) {
        int n = 0;
        while (n < motions && acked > motionSeq[n]) {
            n++;
        }
        if (n > 0) {
            motions -= n;
            System.arraycopy(motionSeq, n, motionSeq, 0, motions);
            System.arraycopy(motion, n * 3, motion, 0, motions * 3);
        }
        if (acked > motionLostSeq) {
            motionLostSeq = Long.MIN_VALUE;
        }
    }

    private void offer(PlayerContext player, boolean first, double toX, double toY, double toZ, float yaw, long acked) {
        Move[] moves = ring;
        if (moves == null) {
            moves = new Move[QUEUE];
            for (int i = 0; i < QUEUE; i++) {
                moves[i] = new Move();
            }
            ring = moves;
        }
        long at = written;
        if (at - read == QUEUE) {
            gap = true;
            return;
        }
        Move m = moves[(int) (at % QUEUE)];
        m.judged = !first && !gap && kind != ConnectionEvents.VEHICLE_NONE && kind != ConnectionEvents.VEHICLE_OTHER;
        gap = false;
        m.putBack = putBack;
        putBack = false;
        m.fromX = x;
        m.fromY = y;
        m.fromZ = z;
        m.x = toX;
        m.y = toY;
        m.z = toZ;
        m.motions[0] = motionX;
        m.motions[1] = motionY;
        m.motions[2] = motionZ;
        m.count = 1;
        for (int i = 0; i < motions && acked >= motionSeq[i]; i++) {
            System.arraycopy(motion, i * 3, m.motions, m.count * 3, 3);
            m.count++;
        }
        m.yaw = yaw;
        m.kind = kind;
        m.dragged = player.protocol() <= Protocols.V1_21_4;
        m.width = width;
        m.height = height;
        boolean settled = acked > factsSeq;
        m.speed = settled ? speed : Math.max(speed, speedBefore);
        m.gravity = !settled && gravityChanged ? Double.NaN : gravity;
        m.jumps = jumps;
        m.acked = acked;
        m.pingNanos = player.latency().medianRttNanos();
        m.player = player;
        written = at + 1;
    }

    // ---- main thread ------------------------------------------------------------------------------------------------

    /** Judges the moves that arrived since the last call. Main thread, once per tick. */
    public void drain(VehicleWorld world) {
        Move[] moves = ring;
        if (moves == null) {
            return;
        }
        long at = read;
        for (long end = written; at < end; at++) {
            Move m = moves[(int) (at % QUEUE)];
            judge(m, world);
            m.player = null;
            read = at + 1;
        }
    }

    private void judge(Move m, VehicleWorld world) {
        double half = m.width / 2.0D + SIDE;
        int flags = world.look(Math.min(m.fromX, m.x) - half, Math.min(m.fromY, m.y) - BELOW,
                Math.min(m.fromZ, m.z) - half, Math.max(m.fromX, m.x) + half,
                Math.max(m.fromY, m.y) + m.height + SIDE, Math.max(m.fromZ, m.z) + half, m.acked);
        double slip = world.slip();
        int around = flags | flagsBefore;
        double slippery = Math.max(slip, Math.max(slipBefore, slipOnce));
        airMoves = flags == 0 && !m.putBack ? airMoves + 1 : 0;
        flagsBefore = flags;
        slipOnce = slipBefore;
        slipBefore = slip;
        boolean stoodThen = stoodBefore;
        stoodBefore = stood;
        stood = false;
        boolean aloft = aloftBefore;
        aloftBefore = true;
        if (!m.judged) {
            // What the last motion went through is not known: the next tick is the first with a past.
            airMoves = 0;
            return;
        }
        if ((around & (VehicleWorld.ODD | VehicleWorld.CROWDED)) != 0) {
            return;
        }
        // A strider stands on lava as on a block, and is still then; what floats it up in lava is no ground.
        int soft = m.kind == ConnectionEvents.VEHICLE_STRIDER ? VehicleWorld.WATER
                : VehicleWorld.WATER | VehicleWorld.LAVA;
        boolean certain = (around & (soft | VehicleWorld.UNKNOWN)) == 0;
        boolean grounded;
        if (m.kind == ConnectionEvents.VEHICLE_BOAT) {
            // A boat takes its drag where the tick starts: held up at once, it lay on a block there.
            aloftBefore = aloft(m, (flags & VehicleWorld.SOLID) != 0);
            grounded = certain && m.count == 1 && m.y == m.fromY && m.motions[1] <= 0.0D;
        } else {
            stood = (around & soft) == 0
                    && ((around & VehicleWorld.LAVA) == 0 || m.y == m.fromY && m.motions[1] == 0.0D) && heldUp(m);
            grounded = certain && stoodThen;
        }
        CheckConfig cfg = config.get();
        // A mount's drag is of what it stood on when the move before began, which it knows from the one before that.
        boolean air = airMoves > (m.kind == ConnectionEvents.VEHICLE_BOAT ? 1 : 2);
        judgedMoves++;
        if (air) {
            judgedAir++;
        }
        judgeFall(m, cfg.get(CheckType.VEHICLE_A), air, around);
        judgeSpeed(m, cfg.get(CheckType.VEHICLE_B), air, around, slippery, grounded, aloft);
    }

    /** True if something certainly stopped the mount's fall in this move: then it stands ({@code Entity.onGround}). */
    private boolean heldUp(Move m) {
        double dy = m.y - m.fromY;
        // From rest too: a step or a ceiling took the motion.
        if (m.count > 1 || m.gravity != m.gravity
                || VehiclePhysics.mountFallMiss(m.motions[1], m.gravity, false, m.dragged, dy) <= HELD
                || VehiclePhysics.mountFallMiss(0.0D, m.gravity, false, m.dragged, dy) <= HELD) {
            return false;
        }
        if (m.jumps != risesOf) {
            risesOf = m.jumps;
            rises = 0;
        }
        if (dy > 0.0D && m.jumps > 0 && rises < 2) {
            rises++;
            return false;
        }
        return true;
    }

    /**
     * False if the boat certainly was in no free air when the move began: then it would have fallen freely, or onto a
     * block. {@code floatBoat} takes no drag in the tick a boat comes from free air into water.
     */
    private static boolean aloft(Move m, boolean solid) {
        double dy = m.y - m.fromY;
        return m.count > 1 || m.gravity != m.gravity || Math.abs(dy - m.motions[1] + m.gravity) <= HELD
                || Math.abs(dy + m.gravity) <= HELD || solid && dy < 0.0D;
    }

    private void judgeFall(Move m, CheckSettings s, boolean air, int around) {
        boolean boat = m.kind == ConnectionEvents.VEHICLE_BOAT;
        // Over land a mount steps and jumps; a boat only falls and lies.
        boolean land = boat && (around & (VehicleWorld.WATER | VehicleWorld.LAVA | VehicleWorld.UNKNOWN)) == 0;
        if (!s.enabled || m.gravity != m.gravity || !air && !land) {
            return;
        }
        double dy = m.y - m.fromY;
        double miss = Double.MAX_VALUE;
        for (int i = 0; i < m.count; i++) {
            double from = m.motions[i * 3 + 1];
            double off;
            if (!boat) {
                off = VehiclePhysics.mountFallMiss(from, m.gravity, i > 0, m.dragged, dy);
            } else {
                double fall = VehiclePhysics.boatFall(from, m.gravity);
                // On land it may be held up, never lifted, and never falls faster (a ceiling
                // takes the motion up).
                off = air ? Math.abs(dy - fall) : dy > 0.0D ? dy - Math.max(0.0D, fall)
                        : VehiclePhysics.boatFall(Math.min(0.0D, from), m.gravity) - dy;
            }
            miss = Math.min(miss, off);
        }
        if (miss <= s.margin) {
            a.pass(s);
            return;
        }
        report(a, m, s, miss, String.format(Locale.ROOT, "%s moved %+.4f up or down %s, %.4f from vanilla", name(m), dy,
                air ? "in free air" : "over land", miss));
    }

    private void judgeSpeed(Move m, CheckSettings s, boolean air, int around, double slip,
                            boolean grounded, boolean aloft) {
        if (!s.enabled) {
            return;
        }
        boolean boat = m.kind == ConnectionEvents.VEHICLE_BOAT;
        boolean unknown = (around & VehicleWorld.UNKNOWN) != 0;
        boolean solid = unknown || (around & VehicleWorld.SOLID) != 0;
        boolean fluid = unknown || (around & (VehicleWorld.WATER | VehicleWorld.LAVA)) != 0;
        // Only water keeps more of a motion than air, and no lava lets a mount swim faster than it walks.
        boolean water = unknown || (around & VehicleWorld.WATER) != 0;
        boolean splash = boat && water && aloft;
        double dx = m.x - m.fromX;
        double dz = m.z - m.fromZ;
        double length = Math.sqrt(dx * dx + dz * dz);
        double over = Double.MAX_VALUE;
        for (int i = 0; i < m.count; i++) {
            double mx = m.motions[i * 3];
            double mz = m.motions[i * 3 + 2];
            double miss;
            if (air) {
                miss = boat ? VehiclePhysics.boatMiss(mx, mz, dx, dz, m.yaw)
                        : VehiclePhysics.mountMiss(mx, mz, dx, dz, m.speed, i > 0, m.dragged);
            } else {
                miss = length - VehiclePhysics.reach(boat, Math.sqrt(mx * mx + mz * mz), m.speed, solid,
                        unknown ? VehiclePhysics.MAX_SLIP : slip, fluid, water,
                        boat ? splash : i > 0, grounded, m.dragged);
            }
            over = Math.min(over, miss);
        }
        double margin = s.margin + (boat ? 0.0D : MOUNT_SLACK);
        if (over > margin && !boat && !air && m.jumps > jumpsUsed) {
            // The jump's push; one waits until the mount stands, and a new one replaces it.
            jumpsUsed = m.jumps;
            over -= VehiclePhysics.JUMP_PUSH;
        }
        if (over <= margin) {
            b.pass(s);
            return;
        }
        report(b, m, s, over, String.format(Locale.ROOT, "%s moved %.4f, %.4f more than vanilla %s", name(m), length,
                over, air ? "in free air" : unknown ? "on any block" : "there"));
    }

    private static String name(Move m) {
        return m.kind == ConnectionEvents.VEHICLE_BOAT ? "boat" : "mount";
    }

    private void report(SubCheck check, Move m, CheckSettings s, double magnitude, String detail) {
        check.failWeighted(m.player.uuid(), m.player.name(), m.pingNanos, s, sink, WEIGHT, magnitude, detail);
    }

    // ---- numbers for /ac info and tests -----------------------------------------------------------------------------

    /** Moves VehicleA and B judged. */
    public long judged() {
        return judgedMoves;
    }

    /** Those of them in free air, judged exactly. */
    public long judgedAir() {
        return judgedAir;
    }

    private SubCheck of(CheckType type) {
        return type == CheckType.VEHICLE_A ? a : type == CheckType.VEHICLE_B ? b : c;
    }

    public long failures(CheckType type) {
        return of(type).failures();
    }

    public int violations(CheckType type) {
        return of(type).violations();
    }

    public double buffer(CheckType type) {
        return of(type).buffer();
    }
}
