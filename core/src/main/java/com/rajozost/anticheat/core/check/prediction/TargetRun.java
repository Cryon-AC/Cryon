package com.rajozost.anticheat.core.check.prediction;

import com.rajozost.anticheat.core.movement.MovementPredictor;
import com.rajozost.anticheat.core.movement.PlayerPhysics;
import com.rajozost.anticheat.core.movement.PredictionWorld;

/** A setback target after a knockback, run on without keys to the tick the client gets the setback in. */
final class TargetRun {

    private final PredictionChecks checks;
    private final Target target;
    private final TickQueue ring;
    private final VelocityQueue velocities;
    /** Velocity components below this are zeroed by the client at the start of its tick (1.8.9: 0.005). */
    static final double MOTION_FLOOR = 0.005D;
    /**
     * #172: for a sent target that followed a knockback, the ghost at the newest tick that had arrived when it was run
     * on (every velocity before it in the tick the client got it), that tick and its {@link #ghostNext}; -1 none
     * ({@link #replayFrom}).
     */
    final PlayerPhysics sentExact = new PlayerPhysics();
    long sentExactTick = -1L;
    long sentExactNext;
    /** #172: the held target follows a refused knockback ({@link #project}). */
    boolean wanted;
    /** The target as a legit client without keys: the failed tick's end, run on to {@link #ghostTick}. */
    final PlayerPhysics ghost = new PlayerPhysics();
    private final PlayerPhysics ghostStep = new PlayerPhysics();
    long ghostTick;
    /** The ghost at the newest tick that had arrived when {@link #project} ran it past it, its tick (-1 none), next. */
    final PlayerPhysics ghostExact = new PlayerPhysics();
    long ghostExactTick = -1L;
    long ghostExactNext;
    /**
     * By the clock: when the packet of the ghost's last tick arrives; {@link #ghostExact}'s and {@link #sentExact}'s.
     */
    long ghostNanos;
    long ghostExactNanos;
    long sentExactNanos;
    /**
     * The ghost goes on from a sent target's exact state ({@link #replayFrom}): the S12s sent after our setbacks
     * ({@link VelocityQueue#setbackS12}) are not velocities a legit client hit the same way got, as it was never set
     * back.
     */
    boolean ghostContinued;
    long projected;
    /** Serial of the first velocity the target's motion does not hold ({@link VelocityQueue#pushed} order). */
    long ghostNext;
    /** A failure at most this many ticks after the answer to a setback replays the ticks since from its target. */
    static final long MAX_REPLAYED = 3L;
    /**
     * The predicted end of the last drained ticks, by tick (a replay starts from one, see {@link SetbackTarget#hold}).
     */
    private static final int STATES = 4;
    private final long[] stTick = {-1L, -1L, -1L, -1L};
    private final double[] stX = new double[STATES];
    private final double[] stY = new double[STATES];
    private final double[] stZ = new double[STATES];
    private final double[] stMX = new double[STATES];
    private final double[] stMY = new double[STATES];
    private final double[] stMZ = new double[STATES];
    private final boolean[] stGround = new boolean[STATES];
    /** Most ticks a target is moved back for a velocity the client may have had before the failed tick. */
    static final long MAX_TAKEN_LATE = 3L;
    /** Most ticks a target is run on past its failed tick (2 s): a knockback is spent long before. */
    static final int MAX_PROJECTED = 40;
    /** Most ticks a target is run on by the clock (5 s): a client that stands still is judged four packets late. */
    static final int MAX_CLOCKED = 100;
    /** Most ticks of round trip the target runs on for (1.5 s). */
    static final long MAX_IN_FLIGHT = 30L;
    private static final long TICK_NANOS = 50_000_000L;

    /** Serial of the first velocity not applied after {@link #applyGhostVelocities} (kept if the tick is dropped). */
    private long ghostStepNext;

    TargetRun(PredictionChecks checks, Target target, TickQueue ring, VelocityQueue velocities) {
        this.checks = checks;
        this.target = target;
        this.ring = ring;
        this.velocities = velocities;
    }

    /** The predicted end of the tick just drained ({@link #replayFrom}); a tick the model does not know is none. */
    void recordState() {
        long j = ring.read - 1;
        int i = (int) (j % STATES);
        MovementPredictor p = checks.predictor;
        if (checks.tick.unknown || checks.tick.pending) {
            stTick[i] = -1L;
            return;
        }
        stTick[i] = j;
        stX[i] = p.predictedX();
        stY[i] = p.predictedY();
        stZ[i] = p.predictedZ();
        stMX[i] = p.predictedMotionX();
        stMY[i] = p.predictedMotionY();
        stMZ[i] = p.predictedMotionZ();
        stGround[i] = p.predictedOnGround();
    }

    /**
     * #172: the ghost replays the ticks from {@code from} on as a legit client without keys plays them, taking every
     * velocity the queue let go of since in the first tick it may have had it ({@link #applyGhostVelocities}). From
     * the answer to the last setback it starts at its target (the S08 cleared the motion; the on-ground flag is the
     * target's); else from the predicted end of the tick before. The client's own ticks may differ from a legit
     * client's there: it started the answer tick from its own on-ground flag (a teleport keeps it) and without the S12
     * it ignored, and the prediction takes a velocity it may have had in the last tick it may still have got it (the
     * client that refused it jumped or fell meanwhile). Either puts the failed tick's end behind or ahead of a legit
     * client, in the air where it stood (more push), or still in the air when the next knockback lands. False if
     * there is nothing to replay ({@code from} is the failed tick and no answer) or the state or a velocity is gone.
     */
    boolean replayFrom(long from) {
        boolean answered = from == target.answeredAt;
        // By the clock, a client that stood still when it refused the velocity may have got it any time since the
        // packet before: that tick is replayed too, with the velocity when it arrived.
        if (from >= target.tick && !answered && !(checks.skips && velocities.usedAt == target.tick) || target.tick
                - from > MAX_TAKEN_LATE) {
            return false;
        }
        long next = target.foldFrom;
        boolean gone = velocities.takenSize == VelocityQueue.MAX_TAKEN;
        for (int k = velocities.takenSize - 1; k >= 0; k--) {
            int r = (velocities.takenHead + k) % VelocityQueue.MAX_TAKEN;
            if (velocities.takenTick[r] < from) {
                gone = false;
                break;
            }
            next = velocities.takenSerial[r];
        }
        if (gone) {
            return false;
        }
        PlayerPhysics g = ghost;
        if (answered && sentExactTick >= 0L && takenCovers(sentExactNext)
                && (checks.skips ? arrival(target.tick) - sentExactNanos <= MAX_CLOCKED * TICK_NANOS
                : target.tick - sentExactTick <= MAX_PROJECTED)) {
            // The last target followed a knockback. A legit client hit the same way was never set back: it took
            // every velocity in the tick it got it and played on. The replay goes on from the last state of that
            // client the server knew exactly (the newest tick that had arrived when the target was run on), now with
            // the ticks it guessed then known; the S12s sent after our setbacks are not its velocities. From the
            // answer, each target's guesses (and how late or early its S08 came) would shift every arc after it: a
            // late S08 left the next hit landing higher on the way down (set back above a legit client) (#172).
            // At most MAX_PROJECTED ticks back (a round trip of up to 1.5 s and the answer), so a target runs at most
            // 80 ghost ticks.
            g.copyFrom(sentExact);
            ghostTick = sentExactTick;
            ghostNanos = sentExactNanos;
            ghostNext = sentExactNext;
            ghostContinued = true;
            return true;
        }
        if (answered) {
            g.x = target.sentX;
            g.y = target.sentY;
            g.z = target.sentZ;
            g.motionX = 0.0D;
            g.motionY = 0.0D;
            g.motionZ = 0.0D;
            g.onGround = target.sentGround;
            g.placed();
        } else {
            int i = (int) ((from - 1L) % STATES);
            if (from < 1L || stTick[i] != from - 1L) {
                return false;
            }
            g.x = stX[i];
            g.y = stY[i];
            g.z = stZ[i];
            g.motionX = stMX[i];
            g.motionY = stMY[i];
            g.motionZ = stMZ[i];
            g.onGround = stGround[i];
        }
        ghostTick = from - 1L;
        ghostNanos = answered ? arrival(from) : arrival(from - 1L);
        ghostNext = next;
        return true;
    }

    /** When tick {@code j}'s packet arrived. */
    long arrival(long j) {
        synchronized (ring.lock) {
            return j < 0L || ring.written - j > TickQueue.MAX_QUEUED ? checks.drainNanos
                    : ring.nanos[(int) (j % TickQueue.MAX_QUEUED)];
        }
    }

    /**
     * The taken velocities still hold every one from {@code serial} on (none fell out of {@link
     * VelocityQueue#MAX_TAKEN}).
     */
    private boolean takenCovers(long serial) {
        return velocities.takenSize < VelocityQueue.MAX_TAKEN || velocities.takenSerial[velocities.takenHead] <= serial;
    }

    /**
     * #172: the ticks before this one in which a legit client most likely had the velocity this tick took already (it
     * answered the transaction it came with, {@link VelocityQueue#sentArrive}). The prediction takes a velocity it may
     * have had in the last tick it may still have got it, so the client that refused it is behind by as many ticks: the
     * target replays from there ({@link #replayFrom}). Not before a teleport answer; at most {@link #MAX_TAKEN_LATE}.
     * Under the lock.
     */
    long takenLate() {
        long late = 0L;
        synchronized (ring.lock) {
            long oldest = Math.max(ring.written - TickQueue.MAX_QUEUED + 1L, 0L);
            for (long j = ring.read - 2; j >= oldest && late < MAX_TAKEN_LATE; j--) {
                // Not before a teleport answer: the S08 zeroed the motion (what came before it is in the S12 after).
                if ((ring.flags[(int) ((j + 1L) % TickQueue.MAX_QUEUED)] & TickQueue.RESET) != 0
                        || ring.acked[(int) (j % TickQueue.MAX_QUEUED)] < velocities.usedSeq) {
                    break;
                }
                late++;
            }
        }
        return late;
    }

    /**
     * #172: the ticks a legit client spends between the failed tick and the setback. It plays on until the {@code S08}
     * reaches it: the ticks it already sent ({@code written - 1} is the newest), and as many again as the round trip
     * takes (a packet written now arrives when the client has played about one round trip of ticks past the newest
     * one the server has). The {@code S12} of a velocity written when {@code w} ticks had arrived reaches it in the
     * same way: before tick {@code w + inFlight}.
     */
    private long inFlightTicks() {
        long ping = checks.pingNanos;
        if (ping <= 0L) {
            return 0L;
        }
        return Math.min(MAX_IN_FLIGHT, (ping + TICK_NANOS / 2L) / TICK_NANOS);
    }

    /**
     * #172: runs the held target on as a legit client without keys that took the knockback would move, tick by tick
     * through the world, up to the tick before the client gets the setback ({@link #inFlightTicks}), applying each
     * velocity in the tick the client most likely got it ({@link #applyGhostVelocities}), from where {@link
     * SetbackTarget#hold} started it. Before, the target was the failed tick's end: a client that refused the knockback
     * was pulled one tick of it per round trip, and a knockback taken during that chain started from a target still on
     * the way up (set back above where a legit client stands). The ticks the client already sent are its own (cheated)
     * ones and move nothing; only their count and transaction answers are taken. Stops at a tick the model does not
     * know (an unknown block) and after {@link #MAX_PROJECTED} ticks. Called at the end of a drain, and at the start of
     * the next while the target is still held (ticks that arrived since run it on before the drain's ticks take their
     * velocities off the queue). Main thread, no allocation.
     */
    void project(PredictionWorld world) {
        if (!wanted) {
            // Another cheat fixed the target: it stays the failed tick's end (running it on would hand a movement
            // cheat the ticks of a round trip it may have stretched), unless a velocity reaches the client before the
            // setback. Applied late in the S12 after it, a knockback would start from where the target stopped (on
            // the way up from the last one, or before a fall), not from where a legit client took it.
            if (!velocityQueued()) {
                return;
            }
            wanted = true;
            projected++;
        }
        if (checks.skips) {
            projectByClock(world);
            return;
        }
        long inFlight = inFlightTicks();
        long newest;
        long acked;
        long nanos;
        long ackedNewest;
        synchronized (ring.lock) {
            newest = ring.written - 1;
            int last = (int) ((ring.read - 1) % TickQueue.MAX_QUEUED);
            acked = ring.acked[last];
            nanos = ring.nanos[last];
            ackedNewest = ring.acked[(int) (newest % TickQueue.MAX_QUEUED)];
        }
        long until = Math.min(target.tick + MAX_PROJECTED, newest + inFlight);
        if (ghostTick >= until) {
            return;
        }
        // The world as the client saw it in the last drained tick (the lane's world serves other players too).
        world.at(acked, nanos);
        if (ghostTick == newest) {
            snapshotExact();
        }
        while (ghostTick < until) {
            long j = ghostTick + 1;
            ghostStep.copyFrom(ghost);
            applyGhostVelocities(ghostStep, j, newest, ackedNewest, inFlight);
            ghostStep.tick(world, 0, 0, false, false);
            if (ghostStep.uncertain) {
                break;
            }
            ghost.copyFrom(ghostStep);
            ghostTick = j;
            ghostNext = ghostStepNext;
            if (j == newest) {
                snapshotExact();
            }
        }
        setTargetFromGhost();
        if (ghostTick == until && ghostContinued) {
            // The S08 may as well reach the client a tick later: of the two, the lower state (later on the way down,
            // earlier on the way up), unless that tick takes a velocity. Each chain replays from the exact state, so
            // this guess goes no further than this target (#172).
            ghostStep.copyFrom(ghost);
            applyGhostVelocities(ghostStep, until + 1L, newest, ackedNewest, inFlight);
            if (ghostStepNext == ghostNext) {
                ghostStep.tick(world, 0, 0, false, false);
                if (!ghostStep.uncertain && ghostStep.y < ghost.y) {
                    target.x = ghostStep.x;
                    target.y = ghostStep.y;
                    target.z = ghostStep.z;
                    target.motionX = ghostStep.motionX;
                    target.motionY = ghostStep.motionY;
                    target.motionZ = ghostStep.motionZ;
                    target.ground = ghostStep.onGround;
                }
            }
        }
    }

    /**
     * {@link #project} for a client that skips idle ticks. Its packets do not tell how many ticks it played (an
     * anti-knockback client that stands still sends one a second), so a target run on by packets stayed in the air
     * while a legit client landed, and the next knockback lifted it from there. A legit client ticks every 50 ms
     * whatever it sends: the ghost does too, up to the tick whose packet would arrive a round trip from now (the last
     * before the {@code S08}), and takes a velocity in the first tick whose packet would arrive a round trip after it
     * was written. Main thread, no allocation.
     */
    private void projectByClock(PredictionWorld world) {
        long ping = Math.max(0L, checks.pingNanos);
        long acked;
        long nanos;
        synchronized (ring.lock) {
            int last = (int) ((ring.read - 1) % TickQueue.MAX_QUEUED);
            acked = ring.acked[last];
            nanos = ring.nanos[last];
        }
        world.at(acked, nanos);
        long until = checks.drainNanos + Math.min(ping, MAX_IN_FLIGHT * TICK_NANOS);
        if (ghostNanos <= checks.drainNanos) {
            snapshotExact();
        }
        for (int k = 0; k < MAX_CLOCKED && ghostNanos + TICK_NANOS <= until; k++) {
            long at = ghostNanos + TICK_NANOS;
            ghostStep.copyFrom(ghost);
            applyArrivedBy(ghostStep, at - ping);
            ghostStep.tick(world, 0, 0, false, false);
            if (ghostStep.uncertain) {
                break;
            }
            ghost.copyFrom(ghostStep);
            ghostNanos = at;
            ghostNext = ghostStepNext;
            if (at <= checks.drainNanos) {
                snapshotExact();
            }
        }
        setTargetFromGhost();
    }

    /**
     * {@link #applyGhostVelocities} by the clock: every velocity from {@link #ghostNext} on written by {@code nanos}.
     */
    private void applyArrivedBy(PlayerPhysics g, long nanos) {
        long next = ghostNext;
        boolean skip = ghostContinued;
        for (int k = 0; k < velocities.takenSize; k++) {
            int r = (velocities.takenHead + k) % VelocityQueue.MAX_TAKEN;
            if (velocities.takenSerial[r] < next) {
                continue;
            }
            if (velocities.takenNanos[r] > nanos) {
                ghostStepNext = next;
                return;
            }
            if (!skip || !velocities.setbackS12(velocities.takenSerial[r])) {
                applyVelocity(g, velocities.takenX[r], velocities.takenY[r], velocities.takenZ[r],
                        velocities.takenAdds[r]);
            }
            next = velocities.takenSerial[r] + 1;
        }
        for (int k = 0; k < velocities.size; k++) {
            if (velocities.serial[k] < next) {
                continue;
            }
            if (velocities.nanos[k] > nanos) {
                ghostStepNext = next;
                return;
            }
            if (!skip || !velocities.setbackS12(velocities.serial[k])) {
                applyVelocity(g, velocities.x[k], velocities.y[k], velocities.z[k], velocities.adds[k]);
            }
            next = velocities.serial[k] + 1;
        }
        synchronized (ring.lock) {
            for (int k = 0; k < velocities.sentSize; k++) {
                int i = (velocities.sentHead + k) % VelocityQueue.MAX_VELOCITIES;
                if (velocities.sentSerial[i] < next) {
                    continue;
                }
                if (velocities.sentNanos[i] > nanos) {
                    break;
                }
                if (!skip || !velocities.setbackS12(velocities.sentSerial[i])) {
                    applyVelocity(g, velocities.sentX[i], velocities.sentY[i], velocities.sentZ[i],
                            velocities.sentAdds[i]);
                }
                next = velocities.sentSerial[i] + 1;
            }
        }
        ghostStepNext = next;
    }

    /** The ghost at the newest tick that arrived: every velocity before it in the tick the client got it. */
    private void snapshotExact() {
        ghostExact.copyFrom(ghost);
        ghostExactTick = ghostTick;
        ghostExactNanos = ghostNanos;
        ghostExactNext = ghostNext;
    }

    private void setTargetFromGhost() {
        target.x = ghost.x;
        target.y = ghost.y;
        target.z = ghost.z;
        target.motionX = ghost.motionX;
        target.motionY = ghost.motionY;
        target.motionZ = ghost.motionZ;
        target.ground = ghost.onGround;
    }

    /**
     * A server velocity from {@link #ghostNext} on is queued (pending, or written since the last drained tick). The
     * last setback's own {@code S12} is not one: it only gives back the target's motion.
     */
    private boolean velocityQueued() {
        for (int k = velocities.size - 1; k >= 0 && velocities.serial[k] >= ghostNext; k--) {
            if (!velocities.ownS12(velocities.serial[k])) {
                return true;
            }
        }
        synchronized (ring.lock) {
            for (int k = 0; k < velocities.sentSize; k++) {
                long serial = velocities.sentSerial[(velocities.sentHead + k) % VelocityQueue.MAX_VELOCITIES];
                if (serial >= ghostNext && !velocities.ownS12(serial)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Applies to {@code g}, in order, the velocities from {@link #ghostNext} on the client got before tick {@code j}:
     * those the queue let go of already (by the tick that did at the latest), then the queued ones. Up to the newest
     * tick that arrived ({@code newest}) the first tick it may have had one is known: it answered the transaction it
     * most likely came with ({@link VelocityQueue#sentArrive}). After it, one the newest tick may have had, or one
     * written when {@code w} ticks had arrived by tick {@code w + inFlight}. {@code S12} sets the motion, {@code S27}
     * adds to it.
     */
    private void applyGhostVelocities(PlayerPhysics g, long j, long newest, long ackedNewest, long inFlight) {
        long tickAcked = ackedNewest;
        if (j <= newest) {
            synchronized (ring.lock) {
                tickAcked = ring.written - j < TickQueue.MAX_QUEUED ? ring.acked[(int) (j % TickQueue.MAX_QUEUED)]
                        : ackedNewest;
            }
        }
        long next = ghostNext;
        boolean skip = ghostContinued;
        for (int k = 0; k < velocities.takenSize; k++) {
            int r = (velocities.takenHead + k) % VelocityQueue.MAX_TAKEN;
            if (velocities.takenSerial[r] < next) {
                continue;
            }
            if (velocities.takenArrive[r] > tickAcked && velocities.takenTick[r] > j) {
                ghostStepNext = next;
                return;
            }
            if (!skip || !velocities.setbackS12(velocities.takenSerial[r])) {
                applyVelocity(g, velocities.takenX[r], velocities.takenY[r], velocities.takenZ[r],
                        velocities.takenAdds[r]);
            }
            next = velocities.takenSerial[r] + 1;
        }
        // Not arrived yet: written when w ticks had arrived, by tick w + inFlight. In a continued chain, on the way
        // down a tick later (the lower point, and only this target guesses it: the next replays from the exact state).
        long arrivedBy = j <= newest ? Long.MIN_VALUE
                : j - inFlight - (ghostContinued && g.motionY < 0.0D && !g.onGround ? 1L : 0L);
        for (int k = 0; k < velocities.size; k++) {
            if (velocities.serial[k] < next) {
                continue;
            }
            if (velocities.arrive[k] > tickAcked && velocities.tick[k] > arrivedBy) {
                ghostStepNext = next;
                return;
            }
            if (!skip || !velocities.setbackS12(velocities.serial[k])) {
                applyVelocity(g, velocities.x[k], velocities.y[k], velocities.z[k], velocities.adds[k]);
            }
            next = velocities.serial[k] + 1;
        }
        synchronized (ring.lock) {
            for (int k = 0; k < velocities.sentSize; k++) {
                int i = (velocities.sentHead + k) % VelocityQueue.MAX_VELOCITIES;
                if (velocities.sentSerial[i] < next) {
                    continue;
                }
                if (velocities.sentArrive[i] > tickAcked && velocities.sentTick[i] > arrivedBy) {
                    break;
                }
                if (!skip || !velocities.setbackS12(velocities.sentSerial[i])) {
                    applyVelocity(g, velocities.sentX[i], velocities.sentY[i], velocities.sentZ[i],
                            velocities.sentAdds[i]);
                }
                next = velocities.sentSerial[i] + 1;
            }
        }
        ghostStepNext = next;
    }

    private static void applyVelocity(PlayerPhysics g, double x, double y, double z, boolean adds) {
        if (adds) {
            g.motionX += x;
            g.motionY += y;
            g.motionZ += z;
        } else {
            g.motionX = x;
            g.motionY = y;
            g.motionZ = z;
        }
    }
}
