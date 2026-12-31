package com.rajozost.anticheat.core.check.vehicle;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckFamily;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.movement.PredictionWorld;
import com.rajozost.anticheat.core.movement.vehicle.VehiclePhysics;
import com.rajozost.anticheat.core.version.Protocols;

import java.util.function.Supplier;

/**
 * VehicleA-C: a boat, horse, pig or strider its rider moves as no client does. See {@code docs/checks/vehicle.md}. The
 * network thread judges the packets (VehicleC) and copies each move into a ring of {@value #QUEUE}, made with the first
 * ride; {@link VehicleJudge} takes them from there in {@link #drain}.
 */
public final class VehicleChecks extends CheckFamily implements PlayerContext.VehicleListener,
        PlayerContext.TickListener {

    static final int QUEUE = 64;
    /** {@code AbstractHorse.onPlayerJump}: a full jump from this power on, and what a key just tapped is of one. */
    private static final int FULL_JUMP = 90;
    private static final double TAPPED_JUMP = 0.4D;
    /**
     * Moves after which the last one is the vehicle's own motion: a client of 1.21.2+ still glides for three ticks to
     * where the server had the vehicle, while it steers already.
     */
    private static final int SETTLED = 4;
    /** The server repeats a sprint to who began it, which starts one that just ended again: at most this late. */
    private static final long ECHO_NANOS = 150_000_000L;
    /** {@code AbstractBoat.tick}: how far around its box it looks for others to push away from, and their box's rounding. */
    private static final double CROWD = 0.25D;

    private final SubCheck c = sub(CheckType.VEHICLE_C);
    private final VehicleJudge judge = new VehicleJudge(sub(CheckType.VEHICLE_A), sub(CheckType.VEHICLE_B), sink);
    private final BlockSpace space = new BlockSpace();

    // Network thread: the vehicle the server lets the client steer.
    private int vehicle = -1;
    private int kind = ConnectionEvents.VEHICLE_NONE;
    private float width;
    private float height;
    private double speed;
    private double step;
    private double jump;
    private double gravity;
    private long factsSeq = Long.MIN_VALUE;
    private double speedBefore;
    private double stepBefore;
    private double jumpBefore;
    private double jumpLeastBefore;
    private boolean gravityChanged;
    /** The client may still steer the vehicle before this one. */
    private long rideSeq = Long.MIN_VALUE;
    private final VehicleWords words = new VehicleWords();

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
    /** One writer. */
    private volatile long ridden;
    /** Of its flying packet: the blocks and the world border are noted by it. */
    private long tickNanos;
    private long ticks;
    /** The keys its rider holds since this tick, and since the one before; -1 if not known. */
    private int keys = -1;
    private int keysBefore = -1;
    /** When a tick last began in which it sprinted. */
    private long sprintNanos = Long.MIN_VALUE / 2;
    private int jumps;
    private double jumpScale;
    /** Of the jump sent in this tick, after the mount's move, and of the last tick's: 0 for none. */
    private double sentJump;
    private double dueJump;

    /** One writer (network thread) and one reader (main thread); made with the first ride. */
    private volatile VehicleMove[] ring;
    private volatile long written;
    private volatile long read;
    /** Moves went by while the ring was full: the next one has no past. */
    private boolean gap;

    public VehicleChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        super(config, sink, CheckType.VEHICLE_A, CheckType.VEHICLE_B, CheckType.VEHICLE_C);
    }

    // ---- network thread ---------------------------------------------------------------------------------------------

    @Override
    public void onServerVehicle(PlayerContext player, int entityId, int kind, float width, float height, float speed,
                                float step, float jump, double gravity) {
        long sent = player.latency().sentSequence();
        if (entityId != vehicle) {
            vehicle = entityId;
            rideSeq = sent;
            speedBefore = speed;
            stepBefore = step;
            jumpBefore = jump;
            jumpLeastBefore = jump;
            gravityChanged = false;
            words.left();
            known = 0;
        } else {
            if (kind != this.kind) {
                // What the server or another movement did with it in between is not the client's motion.
                known = 0;
            }
            boolean settled = player.latency().ackedSequence() > factsSeq;
            speedBefore = settled ? this.speed : Math.max(speedBefore, this.speed);
            stepBefore = settled ? this.step : Math.max(stepBefore, this.step);
            jumpBefore = settled ? this.jump : Math.max(jumpBefore, this.jump);
            jumpLeastBefore = settled ? this.jump : Math.min(jumpLeastBefore, this.jump);
            gravityChanged = !settled && gravityChanged || Double.compare(gravity, this.gravity) != 0;
        }
        this.kind = kind;
        this.width = width;
        this.height = height;
        this.speed = speed;
        this.step = step;
        this.jump = jump;
        this.gravity = gravity;
        factsSeq = sent;
    }

    @Override
    public void onServerVehicleMotion(PlayerContext player, int entityId, double x, double y, double z) {
        if (entityId == vehicle) {
            words.motion(player.latency().sentSequence(), x, y, z);
        }
    }

    @Override
    public void onServerVehicleMove(PlayerContext player, double x, double y, double z) {
        if (vehicle != -1) {
            words.back(player.latency().sentSequence(), x, y, z);
        }
    }

    @Override
    public void onServerVehicleTeleport(PlayerContext player, int entityId) {
        if (entityId == vehicle) {
            words.lose(player.latency().sentSequence());
            // Its first move after it may come with the proof that the client has it.
            known = 0;
        }
    }

    @Override
    public void onSteerVehicle(PlayerContext player, long nanos, float strafe, float forward, boolean jump,
                               boolean unmount) {
        // The vehicle's own moves tell what the keys did.
    }

    @Override
    public void onRidingJump(PlayerContext player, long nanos, int boost) {
        sentJump = boost >= FULL_JUMP ? 1.0D : TAPPED_JUMP + TAPPED_JUMP * Math.max(0, boost) / FULL_JUMP;
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        tickNanos = nanos;
        if (vehicle != -1) {
            ridden++;
        }
        ticks++;
        keysBefore = keys;
        keys = player.keys().inputReported() ? player.keys().inputKeys() : -1;
        if (player.self().sprinting()) {
            sprintNanos = nanos;
        }
        if (dueJump > 0.0D) {
            jumps++;
            jumpScale = dueJump;
        }
        dueJump = sentJump;
        sentJump = 0.0D;
        if (movesThisTick == 0 && kind != ConnectionEvents.VEHICLE_BOAT) {
            words.unsteered(player.latency().ackedSequence());
            if (kind == ConnectionEvents.VEHICLE_PIG || kind == ConnectionEvents.VEHICLE_STRIDER) {
                known = 0; // its rider holds no carrot on a stick: the server moves it
            }
        }
        movesThisTick = 0;
    }

    @Override
    public void onVehicleMove(PlayerContext player, long nanos, double toX, double toY, double toZ, float yaw,
                              float pitch) {
        long acked = player.latency().ackedSequence();
        int answered = words.answered(toX, toY, toZ, acked);
        if (answered >= 0 && movesThisTick == 0) {
            // The tick's own move comes right after its flying packet, an answer from a packet handler before the next
            // one. Only a client that did not steer in the last tick answers here: this may be either.
            words.seen(answered);
        } else if (answered >= 0) {
            words.dropBacks(answered + 1);
            // Moved by the server: the motion stays (Entity.absMoveTo).
            x = toX;
            y = toY;
            z = toZ;
            putBack = true;
            return;
        }
        if (words.lost(acked)) {
            known = 0;
            return;
        }
        CheckSettings s = settings(CheckType.VEHICLE_C);
        if (s.enabled) {
            judgePackets(player, s, acked);
        }
        movesThisTick++;
        if (vehicle == -1 || acked <= rideSeq) {
            // The client may still be on another vehicle, or on none.
            known = 0;
            return;
        }
        if (known > 0) {
            offer(player, known == SETTLED && !words.motionsLost(), toX, toY, toZ, yaw, pitch, acked);
            motionX = toX - x;
            motionY = toY - y;
            motionZ = toZ - z;
        }
        known = Math.min(known + 1, SETTLED);
        x = toX;
        y = toY;
        z = toZ;
        words.settle(acked);
    }

    private void judgePackets(PlayerContext player, CheckSettings s, long acked) {
        if (movesThisTick >= 1) {
            fail(player, s, "moved its vehicle twice in one tick");
        } else if (vehicle == -1 && acked > rideSeq && player.selfCertainlyNotRiding()) {
            fail(player, s, "moved a vehicle while certainly riding nothing");
        } else if (vehicle != -1 && kind == ConnectionEvents.VEHICLE_NONE && acked > rideSeq && acked > factsSeq) {
            fail(player, s, "moved a vehicle no rider steers");
        } else if (words.overdue(acked) && !words.excused() && acked > rideSeq) {
            words.dropBacks(1);
            fail(player, s, "ignored the server putting its vehicle back");
        } else {
            while (words.overdue(acked) && words.excused()) {
                words.dropBacks(1);
            }
            c.pass(s);
        }
    }

    private void fail(PlayerContext player, CheckSettings s, String detail) {
        c.failWeighted(player, s, sink, VehicleJudge.WEIGHT, 1.0D, detail);
    }

    private void offer(PlayerContext player, boolean judged, double toX, double toY, double toZ, float yaw, float pitch,
                       long acked) {
        VehicleMove[] moves = ring;
        if (moves == null) {
            moves = new VehicleMove[QUEUE];
            for (int i = 0; i < QUEUE; i++) {
                moves[i] = new VehicleMove();
            }
            ring = moves;
        }
        long at = written;
        if (at - read == QUEUE) {
            gap = true;
            return;
        }
        VehicleMove m = moves[(int) (at % QUEUE)];
        m.judged = judged && !gap && kind != ConnectionEvents.VEHICLE_NONE && kind != ConnectionEvents.VEHICLE_OTHER;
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
        words.copyTo(m, acked);
        m.yaw = yaw;
        m.pitch = pitch;
        m.keys = keysBefore;
        m.tick = ticks;
        m.sprinted = player.latency().answeredNanos(tickNanos) - sprintNanos <= ECHO_NANOS;
        facts(m, player, acked);
        m.crowded = m.judged && crowded(player, m);
        m.jumps = jumps;
        m.jumpScale = jumpScale;
        m.acked = acked;
        m.nanos = tickNanos;
        m.pingNanos = player.latency().medianRttNanos();
        m.player = player;
        written = at + 1;
    }

    /** What the vehicle is, as the client may know it by now. */
    private void facts(VehicleMove m, PlayerContext player, long acked) {
        boolean settled = acked > factsSeq;
        m.kind = kind;
        m.dragged = player.protocol() <= Protocols.V1_21_4;
        m.corners = Protocols.cornerKeepsX(player.protocol());
        m.width = width;
        m.height = height;
        m.speed = settled ? speed : Math.max(speed, speedBefore);
        m.airSpeed = kind == ConnectionEvents.VEHICLE_STRIDER && player.protocol() < Protocols.V1_19_4
                ? m.speed / VehiclePhysics.STRIDER : 0.0D;
        m.step = settled ? step : Math.max(step, stepBefore);
        m.jump = settled ? jump : Math.max(jump, jumpBefore);
        m.jumpLeast = settled ? jump : Math.min(jump, jumpLeastBefore);
        m.gravity = !settled && gravityChanged ? Double.NaN : gravity;
    }

    private boolean crowded(PlayerContext player, VehicleMove m) {
        double half = m.width / 2.0D + CROWD;
        return !player.bodies().freeBut(vehicle, Math.min(m.fromX, m.x) - half, Math.min(m.fromY, m.y) - CROWD,
                Math.min(m.fromZ, m.z) - half, Math.max(m.fromX, m.x) + half, Math.max(m.fromY, m.y) + m.height + CROWD,
                Math.max(m.fromZ, m.z) + half, player.latency().sentSequence());
    }

    // ---- main thread ------------------------------------------------------------------------------------------------

    public boolean hasQueued() {
        return written != read;
    }

    /** Judges the moves that arrived since the last call. Main thread, once per tick. */
    public void drain(PredictionWorld world) {
        BlockSpace blocks = space.of(world);
        if (blocks == null) {
            read = written; // a client whose blocks are not known
        } else {
            drain(blocks);
        }
    }

    void drain(VehicleWorld world) {
        VehicleMove[] moves = ring;
        long end = written;
        for (long at = read; at < end; at++) {
            VehicleMove m = moves[(int) (at % QUEUE)];
            if (!world.at(m.acked, m.nanos) && end - at < QUEUE / 2) {
                return; // its blocks are known with the next drain
            }
            judge.judge(m, world, settings(CheckType.VEHICLE_A), settings(CheckType.VEHICLE_B));
            m.player = null;
            read = at + 1;
        }
    }

    // ---- numbers for /ac info and tests -----------------------------------------------------------------------------

    /** The client's ticks on anything it sat on, whoever steered it. Any thread. */
    public long ridden() {
        return ridden;
    }

    /** Moves VehicleA and B judged. */
    public long judged() {
        return judge.judged();
    }

    /** Those of them in free air, judged exactly. */
    public long judgedAir() {
        return judge.judgedAir();
    }
}
