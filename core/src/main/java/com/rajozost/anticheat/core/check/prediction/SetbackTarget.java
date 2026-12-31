package com.rajozost.anticheat.core.check.prediction;

import com.rajozost.anticheat.core.movement.ClientTick;
import com.rajozost.anticheat.core.movement.InputRule;
import com.rajozost.anticheat.core.movement.MovementPredictor;
import com.rajozost.anticheat.core.movement.PredictionWorld;
import com.rajozost.anticheat.core.movement.ServerBlocks;

/**
 * Holds where a failed move is set back to (the end and the motion of the closest legit input) until the client
 * answered the setback.
 */
final class SetbackTarget {

    private final PredictionState state;
    private final Target target;
    private final TargetRun run;
    private final TickQueue ring;
    private final VelocityQueue velocities;

    /**
     * Ticks a held target waits for the client's teleport answer before it lets go (the setback was off, cancelled by
     * another plugin, or the answer is slower than 2 s): then the next failure may set a new one. Once the setback was
     * sent, they are ticks that came after it: a server that stood still for 2 s drains as many from before it at once,
     * and the next target went out behind the first. The client had landed on the first by then, and a teleport keeps
     * its on-ground flag: it jumped from the second, in the air.
     */
    static final int SETBACK_HOLD_TICKS = 40;
    boolean held;
    boolean taken;
    /** {@link PredictionChecks#setbackBeyond}. */
    boolean beyond;
    /** The failed tick that fixed the held target ({@link Target#tick} moves with a target run on). */
    private long heldAt;
    /** Ticks written when the client last processed a teleport (guarded by {@link TickQueue#lock}). */
    long teleportedAt;
    private int age;
    /** Ticks written when the held target was taken. */
    private long takenAt;
    private final ServerBlocks serverBlocks = new ServerBlocks();
    private final double[] serverAt = new double[3];
    long targets;
    /** The target taken for the setback in flight (its answer is judged, see {@link TickReader#load}). */
    private boolean sent;

    SetbackTarget(PredictionState state, Target target, TargetRun run, TickQueue ring, VelocityQueue velocities) {
        this.state = state;
        this.target = target;
        this.run = run;
        this.ring = ring;
        this.velocities = velocities;
    }

    /** Whether the tick starts with the answer to this check's own setback. */
    boolean answers(ClientTick t) {
        // The answer to this check's own setback is judged: the client stands at the target with the motion the S12
        // after it set (a velocity the client must take). Its on-ground flag is its own (a teleport keeps it): on a
        // target on the ground both are tried; in the air the start is in the air, so a setback never lends a jump.
        boolean answer = t.reset && sent && t.resetX == target.sentX && t.resetY == target.sentY
                && t.resetZ == target.sentZ;
        if (t.reset) {
            sent = false;
            if (!answer) {
                // Another teleport: a legit client hit the same way would have been moved too, so no chain goes on
                // from the last target's exact state (replayFrom).
                run.sentExactTick = -1L;
            }
        }
        if (answer) {
            target.answeredAt = ring.read;
        }
        t.setbackGround = !answer ? 0 : target.sentGround ? ClientTick.SETBACK_GROUND : ClientTick.SETBACK_AIR;
        return answer;
    }

    /**
     * The first failure since the last teleport answer fixes the setback target: where the closest 1.8.9 input ends
     * this tick and the motion it leaves. A legit client with the same keys would stand there, so a setback there takes
     * away exactly what the cheat gained, and the velocity sent after the teleport gives back the motion a teleport
     * clears (falls go on falling, knockback the cheat refused is taken). The ticks after are predicted from the
     * client's cheated state, so the target holds until the answer to the setback restarts the prediction. A refused
     * knockback, or one that reaches the client before the setback, runs the target on to where the client gets it
     * ({@link TargetRun#project}, #172). With {@code allowed} the tick broke an {@link InputRule}: where the closest
     * input that keeps it ends.
     */
    void hold(boolean allowed) {
        if (held) {
            return;
        }
        held = true;
        taken = false;
        beyond = state.tick.pending;
        heldAt = ring.read - 1;
        age = 0;
        place(allowed);
        targets++;
        // #172: a server velocity that left the queue within KNOCKBACK_TICKS (refused, cut or taken; the setback's own
        // S12 only when it carries a knockback) goes on after this tick: the target follows it over the ticks until the
        // client gets the setback (replayFrom, project).
        // So does one in the air: a teleport keeps the client's on-ground flag, and it jumped from up there if it had
        // landed when the setback came.
        run.wanted = !target.ground
                || ring.read - 1 - velocities.takenAt <= MovementPredictor.KNOCKBACK_TICKS;
        target.fell = 0.0D;
        if (run.wanted) {
            run.projected++;
        }
        run.ghost.corrX = 0.0D;
        run.ghost.corrY = 0.0D;
        run.ghost.corrZ = 0.0D;
        target.tick = ring.read - 1;
        run.ghostContinued = false;
        run.ghostExactTick = -1L;
        long queued;
        synchronized (ring.lock) {
            queued = velocities.sentSize > 0 ? velocities.sentSerial[velocities.sentHead] : velocities.pushed;
        }
        target.foldFrom = velocities.size > 0 ? velocities.serial[0] : queued;
        run.ghostNanos = run.arrival(target.tick);
        if (run.wanted && run.replayFrom(target.tick - target.answeredAt <= TargetRun.MAX_REPLAYED ? target.answeredAt
                : velocities.usedAt == target.tick ? target.tick - run.takenLate() : target.tick)) {
            return;
        }
        if (run.wanted && velocities.usedAt == target.tick) {
            // No state to replay from: the failed tick's end stands for the tick a legit client took it.
            target.tick -= run.takenLate();
        }
        // The drop of the failed tick, read from the motion it left: (dy - 0.08) * 0.98.
        target.fell = Math.max(0.0D, -(target.motionY / 0.98D + 0.08D));
        run.ghostTick = target.tick;
        // The ghost is the failed tick's end. Velocities still queued are not in its motion, but those at the head the
        // client may have taken in an earlier tick (VelocityQueue.optional: the target's motion has them). The ghost
        // applies the others when the client got them; the S12 after the S08 carries the rest (take). A target that is
        // not run on folds every queued one into that S12, as before #172.
        run.ghostNext = velocities.optional < velocities.size ? velocities.serial[velocities.optional] : queued;
    }

    /** At the end of the failed tick. */
    private void place(boolean allowed) {
        MovementPredictor p = state.predictor;
        if (allowed) {
            p.copyAllowed(run.ghost);
            target.x = run.ghost.x;
            target.y = run.ghost.y;
            target.z = run.ghost.z;
        } else {
            p.copyPredicted(run.ghost);
            target.x = p.predictedX();
            target.y = p.predictedY();
            target.z = p.predictedZ();
        }
        target.motionX = run.ghost.motionX;
        target.motionY = run.ghost.motionY;
        target.motionZ = run.ghost.motionZ;
        target.ground = run.ghost.onGround;
    }

    /** Per drained tick: a teleport answer (the setback's, or any other) lets the target go, and so does time. */
    void tick() {
        if (!held) {
            return;
        }
        if (state.tick.reset || (taken ? ring.read - takenAt : ++age) > SETBACK_HOLD_TICKS) {
            held = false;
            run.wanted = false;
        }
    }

    /**
     * After a drain: a held target the server's player cannot get to ({@code world}: the server's blocks) is on the far
     * side of a wall. The server refused the move through it, but had not written its teleport back when the client's
     * next moves were received, so {@code beyond} did not tell: a server freeze, whose moves of seconds are drained at
     * once. The first target is let go within them, and the way back through the wall sets one over there.
     * Asked here and not where the setback is sent, since the world is this player's only during its drain; it takes a
     * few dozen block reads when the straight way is free, and only while a target is held.
     */
    void checkWay(PredictionWorld world) {
        if (held && !taken && !beyond && world.serverAt(serverAt)) {
            beyond = serverBlocks.between(world, serverAt[0], serverAt[1], serverAt[2], target.x, target.y, target.z);
        }
    }

    /** {@link PredictionChecks#setbackStale}. */
    boolean stale() {
        if (!held || taken) {
            return false;
        }
        long at;
        synchronized (ring.lock) {
            at = teleportedAt;
        }
        if (heldAt >= at) {
            return false;
        }
        if (ring.read > at) {
            held = false;
            run.wanted = false;
        }
        return true;
    }

    /** {@link PredictionChecks#takeSetbackTarget}. */
    boolean take(double[] out) {
        if (!held || taken) {
            return false;
        }
        taken = true;
        sent = true;
        target.sentX = target.x;
        target.sentY = target.y;
        target.sentZ = target.z;
        target.sentGround = target.ground;
        out[0] = target.x;
        out[1] = target.y;
        out[2] = target.z;
        double mx = target.motionX;
        double my = target.motionY;
        double mz = target.motionZ;
        // Velocities the prediction has not seen the client take (still pending, or written after the last drained
        // tick) reach the client before the S08, which then zeroes them: sent again after it, in order (S12 sets the
        // motion, S27 adds to it), so a setback never cancels knockback. Otherwise a chain of setbacks (each the next
        // one's cause, as an anti-knockback client ignores the S12 after each) wiped every knockback written while one
        // was in flight (#78). Legit clients are never set back, so they never get a velocity twice.
        boolean projected = run.wanted;
        long from = projected ? run.ghostNext : target.foldFrom;
        run.wanted = false;
        boolean folded = false;
        boolean skip = projected && run.ghostContinued;
        for (int k = 0; k < velocities.size; k++) {
            if (velocities.serial[k] < from || skip && velocities.setbackS12(velocities.serial[k])) {
                // In the target's motion already (project): the client got it before the S08. Or the S12 after an
                // earlier setback, when the target is a legit client's that was never set back.
                continue;
            }
            folded |= !velocities.ownS12(velocities.serial[k]);
            if (velocities.adds[k]) {
                mx += velocities.x[k];
                my += velocities.y[k];
                mz += velocities.z[k];
            } else {
                mx = velocities.x[k];
                my = velocities.y[k];
                mz = velocities.z[k];
            }
        }
        synchronized (ring.lock) {
            takenAt = ring.written;
            velocities.nextOwn = velocities.pushed;
            for (int k = 0; k < velocities.sentSize; k++) {
                int i = (velocities.sentHead + k) % VelocityQueue.MAX_VELOCITIES;
                if (velocities.sentSerial[i] < from || skip && velocities.setbackS12(velocities.sentSerial[i])) {
                    continue;
                }
                folded |= !velocities.ownS12(velocities.sentSerial[i]);
                if (velocities.sentAdds[i]) {
                    mx += velocities.sentX[i];
                    my += velocities.sentY[i];
                    mz += velocities.sentZ[i];
                } else {
                    mx = velocities.sentX[i];
                    my = velocities.sentY[i];
                    mz = velocities.sentZ[i];
                }
            }
        }
        out[3] = Math.abs(mx) < TargetRun.MOTION_FLOOR ? 0.0D : mx;
        out[4] = Math.abs(my) < TargetRun.MOTION_FLOOR ? 0.0D : my;
        out[5] = Math.abs(mz) < TargetRun.MOTION_FLOOR ? 0.0D : mz;
        out[6] = target.fell;
        if (projected && run.ghostExactTick >= 0L) {
            run.sentExact.copyFrom(run.ghostExact);
            run.sentExactTick = run.ghostExactTick;
            run.sentExactNanos = run.ghostExactNanos;
            run.sentExactNext = run.ghostExactNext;
        } else {
            run.sentExactTick = -1L;
        }
        if (out[3] != 0.0D || out[4] != 0.0D || out[5] != 0.0D) {
            // The S12 sent after the S08 is the next velocity written.
            velocities.setbackS12[velocities.setbackS12Next] = velocities.nextOwn;
            velocities.setbackS12Next = (velocities.setbackS12Next + 1) % velocities.setbackS12.length;
        }
        // The S12 sent after the S08 is the next velocity written: the target's own motion, not a knockback, unless it
        // carries one (written before it, or the motion of a target run on along one): refused, it runs the next
        // target on too.
        if (!projected && !folded && (out[3] != 0.0D || out[4] != 0.0D || out[5] != 0.0D)) {
            velocities.ownSerials[velocities.ownNext] = velocities.nextOwn;
            velocities.ownNext = (velocities.ownNext + 1) % velocities.ownSerials.length;
        }
        return true;
    }

    /** {@link PredictionChecks#setbackNotSent}. */
    void notSent() {
        run.sentExactTick = -1L;
        int last = (velocities.setbackS12Next + velocities.setbackS12.length - 1) % velocities.setbackS12.length;
        if (velocities.setbackS12[last] == velocities.nextOwn) {
            velocities.setbackS12[last] = -1L;
        }
        int own = (velocities.ownNext + velocities.ownSerials.length - 1) % velocities.ownSerials.length;
        if (velocities.ownSerials[own] == velocities.nextOwn) {
            velocities.ownSerials[own] = -1L;
        }
    }
}
