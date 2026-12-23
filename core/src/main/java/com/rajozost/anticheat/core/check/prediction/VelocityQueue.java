package com.rajozost.anticheat.core.check.prediction;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.latency.LatencyTracker;
import com.rajozost.anticheat.core.movement.ClientTick;
import com.rajozost.anticheat.core.movement.Margins;
import com.rajozost.anticheat.core.movement.MovementPredictor;

/**
 * The server's velocities, from the packet until the client's tick that took them: when each may, and when it must have
 * arrived.
 */
final class VelocityQueue {

    private final PredictionChecks checks;
    private final TickQueue ring;

    static final int MAX_VELOCITIES = 16;
    final long[] sentTick = new long[MAX_VELOCITIES];
    private final long[] sentSeq = new long[MAX_VELOCITIES];
    /**
     * The transaction a legit client most likely answered in the frame it got the velocity ({@link #SAME_FRAME_NANOS}).
     */
    final long[] sentArrive = new long[MAX_VELOCITIES];
    /** When each velocity was written ({@link TargetRun#projectByClock}). */
    final long[] sentNanos = new long[MAX_VELOCITIES];
    final double[] sentX = new double[MAX_VELOCITIES];
    final double[] sentY = new double[MAX_VELOCITIES];
    final double[] sentZ = new double[MAX_VELOCITIES];
    final boolean[] sentAdds = new boolean[MAX_VELOCITIES];
    /** Push order of each velocity ({@link #pushed} at its push), to void those a teleport cleared. */
    final long[] sentSerial = new long[MAX_VELOCITIES];
    int sentHead;
    int sentSize;
    long pushed;
    private final long[] seq = new long[MAX_VELOCITIES];
    final long[] arrive = new long[MAX_VELOCITIES];
    final double[] x = new double[MAX_VELOCITIES];
    final double[] y = new double[MAX_VELOCITIES];
    final double[] z = new double[MAX_VELOCITIES];
    final boolean[] adds = new boolean[MAX_VELOCITIES];
    final long[] serial = new long[MAX_VELOCITIES];
    /** {@link #sentTick} of each pending velocity: when the client gets it ({@link TargetRun#project}). */
    final long[] tick = new long[MAX_VELOCITIES];
    final long[] nanos = new long[MAX_VELOCITIES];
    int size;
    /** The serial of the first velocity written after the last setback was taken (its own S12, if one was sent). */
    long nextOwn = -1;

    /**
     * #172: written within half a tick after a transaction, a velocity most likely reaches the client in the same
     * frame as it (the setback's S12 right after the tick's transaction); later, with the next one (an attack's
     * knockback written just before it). The prediction allows either; the setback target takes this one.
     */
    static final long SAME_FRAME_NANOS = 25_000_000L;
    /** The newest pending velocity the tick may have applied, and the newest it certainly had (or -1). */
    private int eligible = -1;
    private int forced = -1;
    /**
     * Pending velocities at the head the client may have taken in an earlier tick already (that tick ended alike with
     * and without them, or one of several identical ones was taken): not owed; dropped once it certainly had them and
     * did not take them now.
     */
    int optional;
    /** The tick's velocity choices: 1 (none) + the candidates offered ({@code Tick.vel*}, {@code Tick.alt*}). */
    private int choices = 1;
    /** More distinct prefixes than the tick could try ({@link ClientTick#MAX_VELOCITY_ALTS}). */
    private boolean untried;
    /** Choosing none drops the pending velocities through this index (owed ones taken earlier, pushes of nothing). */
    private int noneThrough = -1;
    /** Per candidate (1 the newest, from 2 the alternatives): the first and last prefix that leaves its motion. */
    private final int[] choiceLo = new int[ClientTick.MAX_VELOCITY_ALTS + 2];
    private final int[] choiceHi = new int[ClientTick.MAX_VELOCITY_ALTS + 2];
    /** Scratch: the motion each prefix of the pending velocities leaves (from the one not left out). */
    private final boolean[] cAdds = new boolean[MAX_VELOCITIES];
    private final double[] cX = new double[MAX_VELOCITIES];
    private final double[] cY = new double[MAX_VELOCITIES];
    private final double[] cZ = new double[MAX_VELOCITIES];
    /** Serials of the S12s sent after the last setbacks (whatever they carried), the newest before setbackS12Next. */
    final long[] setbackS12 = {-1L, -1L, -1L, -1L};
    int setbackS12Next;
    /**
     * Serials of the S12s the last setbacks sent with only their target's own motion (not a knockback), newest at
     * {@link #ownNext} - 1; -1 none. A setback may follow one whose S12 the client has not taken yet.
     */
    final long[] ownSerials = {-1L, -1L, -1L, -1L};
    int ownNext;
    /** The last tick a server velocity left the queue (taken, refused, or taken in an earlier tick). */
    long takenAt = Long.MIN_VALUE / 2;
    /**
     * The transaction a legit client most likely got the velocity with that the last tick that took one took
     * ({@link #sentArrive}, {@link #consume}), and that tick.
     */
    long usedSeq;
    long usedAt = Long.MIN_VALUE;
    /** The last velocities taken off the queue, in order, with the tick that took them ({@link TargetRun#project}). */
    static final int MAX_TAKEN = 8;
    int takenHead;
    int takenSize;
    final long[] takenSerial = new long[MAX_TAKEN];
    final long[] takenArrive = new long[MAX_TAKEN];
    final long[] takenNanos = new long[MAX_TAKEN];
    final double[] takenX = new double[MAX_TAKEN];
    final double[] takenY = new double[MAX_TAKEN];
    final double[] takenZ = new double[MAX_TAKEN];
    final boolean[] takenAdds = new boolean[MAX_TAKEN];
    final long[] takenTick = new long[MAX_TAKEN];

    VelocityQueue(PredictionChecks checks, TickQueue ring) {
        this.checks = checks;
        this.ring = ring;
    }

    void push(PlayerContext player, double x, double y, double z, boolean adds) {
        LatencyTracker l = player.latency();
        long seq = l.sentSequence();
        long sent = l.lastSentNanos();
        long arrive = sent != Long.MIN_VALUE && player.serverMotionNanos() - sent < SAME_FRAME_NANOS ? seq : seq + 1L;
        push(seq, arrive, player.serverMotionNanos(), x, y, z, adds);
    }

    private void push(long seq, long arrive, long nanos, double x, double y, double z, boolean adds) {
        synchronized (ring.lock) {
            if (sentSize == MAX_VELOCITIES) {
                sentHead = (sentHead + 1) % MAX_VELOCITIES;
                sentSize--;
            }
            int i = (sentHead + sentSize) % MAX_VELOCITIES;
            sentTick[i] = ring.written;
            sentSeq[i] = seq;
            sentArrive[i] = arrive;
            sentNanos[i] = nanos;
            sentX[i] = x;
            sentY[i] = y;
            sentZ[i] = z;
            sentAdds[i] = adds;
            sentSerial[i] = pushed++;
            sentSize++;
        }
    }

    /** The velocities sent before the tick's flying packet arrived are the client's to take from now on. */
    void receive() {
        while (sentSize > 0 && sentTick[sentHead] <= ring.read) {
            if (size == MAX_VELOCITIES) {
                System.arraycopy(seq, 1, seq, 0, size - 1);
                System.arraycopy(arrive, 1, arrive, 0, size - 1);
                System.arraycopy(x, 1, x, 0, size - 1);
                System.arraycopy(y, 1, y, 0, size - 1);
                System.arraycopy(z, 1, z, 0, size - 1);
                System.arraycopy(adds, 1, adds, 0, size - 1);
                System.arraycopy(serial, 1, serial, 0, size - 1);
                System.arraycopy(tick, 1, tick, 0, size - 1);
                System.arraycopy(nanos, 1, nanos, 0, size - 1);
                size--;
                optional = Math.max(0, optional - 1);
            }
            seq[size] = sentSeq[sentHead];
            arrive[size] = sentArrive[sentHead];
            x[size] = sentX[sentHead];
            y[size] = sentY[sentHead];
            z[size] = sentZ[sentHead];
            adds[size] = sentAdds[sentHead];
            serial[size] = sentSerial[sentHead];
            tick[size] = sentTick[sentHead];
            nanos[size] = sentNanos[sentHead];
            size++;
            sentHead = (sentHead + 1) % MAX_VELOCITIES;
            sentSize--;
        }
    }

    /**
     * The teleport answered before tick {@code i} of the ring: the client handled every velocity written before it, and
     * its S08 cleared the motion of its absolute axes ({@code handlePlayerPosLook}), so nothing of them is owed there.
     * That goes for this check's setback too ({@code setback}): the S12 after its S08 carries them.
     */
    void clear(int i, boolean setback) {
        int keep = 0;
        for (int k = 0; k < size; k++) {
            long serial = this.serial[k];
            boolean cx = serial < ring.clearedX[i];
            boolean cy = serial < ring.clearedY[i];
            boolean cz = serial < ring.clearedZ[i];
            if (cx && cy && cz) {
                if (setback) {
                    // Kept for the ghost (project, replayFrom): a legit client hit the same way, never set back, took
                    // it when it arrived (before the S08). Its tick is before the answer, so a replay from the answer
                    // does not take it again (the S12 after the S08 carries it).
                    int r = (takenHead + takenSize) % MAX_TAKEN;
                    if (takenSize == MAX_TAKEN) {
                        takenHead = (takenHead + 1) % MAX_TAKEN;
                    } else {
                        takenSize++;
                    }
                    takenSerial[r] = this.serial[k];
                    takenArrive[r] = arrive[k];
                    takenNanos[r] = nanos[k];
                    takenX[r] = x[k];
                    takenY[r] = y[k];
                    takenZ[r] = z[k];
                    takenAdds[r] = adds[k];
                    takenTick[r] = ring.read - 1;
                }
                continue;
            }
            seq[keep] = serial < ring.handled[i] ? Long.MIN_VALUE : seq[k];
            arrive[keep] = arrive[k];
            x[keep] = cx ? 0.0D : x[k];
            y[keep] = cy ? 0.0D : y[k];
            z[keep] = cz ? 0.0D : z[k];
            adds[keep] = adds[k];
            this.serial[keep] = serial;
            tick[keep] = tick[k];
            nanos[keep] = nanos[k];
            keep++;
        }
        // Written in order, so the cleared ones were the oldest: the optional prefix shrinks by as many.
        optional = Math.max(0, optional - (size - keep));
        size = keep;
    }

    /**
     * The velocities this tick may have applied. The client handles the pending ones in write order before its move
     * (an {@code S12} sets the motion, an {@code S27} adds to it), each from the tick it answered the transaction
     * written before it ({@code seq <= acked}: maybe) and certainly once it answered a later one ({@code seq < acked}).
     * One written after a teleport ({@code later} and on) it handles after its answer to that.
     * So it applied a prefix of them in this tick: none (only while nothing beyond {@link #optional} is certain),
     * or through any index from the newest certain one to the newest eligible one. Each prefix's motion is a
     * candidate; prefixes that leave the same motion are one (two identical knockbacks: either taken). A prefix also
     * counts without the ones at its head an earlier tick may have taken ({@link #optional}). The newest is
     * {@code Tick.vel*}, older ones {@code Tick.alt*}; more than {@link ClientTick#MAX_VELOCITY_ALTS} + 1
     * distinct ones are followed (the newest ones) but not judged.
     */
    void offer(ClientTick t, long acked, long later) {
        t.velocity = 0;
        t.velAlts = 0;
        t.idleAlts = 0;
        int eligible = -1;
        int forced = -1;
        for (int k = 0; k < size && serial[k] < later; k++) {
            if (seq[k] <= acked) {
                eligible = k;
                if (seq[k] < acked) {
                    forced = k;
                }
            }
        }
        this.eligible = eligible;
        this.forced = forced;
        choices = 1;
        untried = false;
        noneThrough = forced;
        if (eligible < 0) {
            return;
        }
        // Nothing owed beyond what an earlier tick may have taken already (it ended alike with and without).
        boolean none = forced < optional;
        int from = Math.max(forced, 0);
        boolean overflow = false;
        int count = 0;
        // Those at the head an earlier tick may have taken are in its motion then: an explosion after them adds its
        // push alone. Every number of them left out, down to none.
        for (int skip = 0; skip <= Math.min(optional, eligible); skip++) {
            boolean adds = true;
            double x = 0.0D;
            double y = 0.0D;
            double z = 0.0D;
            for (int b = skip; b <= eligible; b++) {
                if (this.adds[b]) {
                    x += this.x[b];
                    y += this.y[b];
                    z += this.z[b];
                } else {
                    adds = false;
                    x = this.x[b];
                    y = this.y[b];
                    z = this.z[b];
                }
                cAdds[b] = adds;
                cX[b] = x;
                cY[b] = y;
                cZ[b] = z;
            }
            for (int b = eligible; b >= Math.max(from, skip); b--) {
                if (cAdds[b] && cX[b] == 0.0D && cY[b] == 0.0D && cZ[b] == 0.0D) {
                    // Explosions that push nothing: the same as none.
                    none = true;
                    noneThrough = Math.max(noneThrough, b);
                    continue;
                }
                int same = -1;
                for (int c = 0; c < count && same < 0; c++) {
                    boolean a = c == 0 ? t.velocityAdds : t.altAdds[c - 1];
                    if (a == cAdds[b] && (c == 0 ? t.velX : t.altX[c - 1]) == cX[b]
                            && (c == 0 ? t.velY : t.altY[c - 1]) == cY[b]
                            && (c == 0 ? t.velZ : t.altZ[c - 1]) == cZ[b]) {
                        same = c;
                    }
                }
                if (same >= 0) {
                    choiceLo[same + 1] = Math.min(choiceLo[same + 1], b);
                    choiceHi[same + 1] = Math.max(choiceHi[same + 1], b);
                    continue;
                }
                if (count > ClientTick.MAX_VELOCITY_ALTS) {
                    overflow = true;
                    continue;
                }
                choiceLo[count + 1] = b;
                choiceHi[count + 1] = b;
                if (count == 0) {
                    t.velocityAdds = cAdds[b];
                    t.velX = cX[b];
                    t.velY = cY[b];
                    t.velZ = cZ[b];
                } else {
                    t.altAdds[count - 1] = cAdds[b];
                    t.altX[count - 1] = cX[b];
                    t.altY[count - 1] = cY[b];
                    t.altZ[count - 1] = cZ[b];
                }
                count++;
            }
        }
        choices = count + 1;
        if (count == 0) {
            return;
        }
        t.velocity = none ? 1 : 2;
        t.velAlts = count - 1;
        if (t.ghosts > 0) {
            offerIdle(t, from);
        }
        if (overflow) {
            // More distinct prefixes than are tried: followed, not judged.
            t.noJudge = true;
            untried = true;
        }
    }

    /**
     * The prefixes this tick cannot end with, because a later one is certain: a client that skips idle ticks may have
     * taken them in one ({@code Tick.idleAlts}), and the rest in the tick itself.
     */
    private void offerIdle(ClientTick t, int from) {
        boolean adds = true;
        double x = 0.0D;
        double y = 0.0D;
        double z = 0.0D;
        int n = t.velAlts;
        for (int b = 0; b < from && n < ClientTick.MAX_VELOCITY_ALTS; b++) {
            adds &= this.adds[b];
            x = (this.adds[b] ? x : 0.0D) + this.x[b];
            y = (this.adds[b] ? y : 0.0D) + this.y[b];
            z = (this.adds[b] ? z : 0.0D) + this.z[b];
            if (!adds || x != 0.0D || y != 0.0D || z != 0.0D) {
                t.altAdds[n] = adds;
                t.altX[n] = x;
                t.altY[n] = y;
                t.altZ[n] = z;
                n++;
            }
        }
        t.idleAlts = n - t.velAlts;
    }

    /**
     * Drops the velocities the tick took. Of the choices that ended where the chosen one did, the client certainly
     * applied what all of them applied: dropped. What only some applied stays, not owed ({@link #optional}): the
     * next ticks may take it or not, and once it is certain and not taken it was taken here.
     */
    void consume() {
        if (eligible < 0) {
            return;
        }
        MovementPredictor p = checks.predictor;
        if (p.usedVelocity()) {
            int v = p.usedCandidate() + 1;
            if (v < choices) {
                // The oldest prefix that leaves the motion the tick took: what the client had at the least.
                usedSeq = arrive[choiceLo[v]];
                usedAt = ring.read - 1;
            }
        }
        int through;
        int optional;
        if (p.knockbackFound() && p.knockbackIgnored()) {
            // A miss that ignored every velocity: the owed ones are gone.
            through = forced;
            optional = forced;
        } else if (untried && p.offset() > Margins.EPSILON) {
            // The client took one of the prefixes that were not tried: which is not known, so none is owed or dropped.
            through = -1;
            optional = eligible;
        } else {
            int mask = p.velocityTies();
            if (mask == 0) {
                mask = p.usedVelocity() ? 1 << (p.usedCandidate() + 1) : 1;
            }
            through = Integer.MAX_VALUE;
            optional = -1;
            for (int v = 0; v < choices; v++) {
                if ((mask & 1 << v) == 0) {
                    continue;
                }
                through = Math.min(through, v == 0 ? noneThrough : choiceLo[v]);
                optional = Math.max(optional, v == 0 ? noneThrough : choiceHi[v]);
            }
            if (optional < 0) {
                through = -1;
            }
        }
        int n = through + 1;
        int keep = Math.max(this.optional, optional + 1) - Math.max(n, 0);
        this.optional = Math.max(0, Math.min(keep, size - Math.max(n, 0)));
        if (n <= 0) {
            return;
        }
        for (int k = 0; k < n; k++) {
            if (!ownS12(serial[k])) {
                takenAt = ring.read - 1;
            }
            // Kept for the ghost (project): it may still have to apply it after the queue let it go.
            int r = (takenHead + takenSize) % MAX_TAKEN;
            if (takenSize == MAX_TAKEN) {
                takenHead = (takenHead + 1) % MAX_TAKEN;
            } else {
                takenSize++;
            }
            takenSerial[r] = serial[k];
            takenArrive[r] = arrive[k];
            takenNanos[r] = nanos[k];
            takenX[r] = x[k];
            takenY[r] = y[k];
            takenZ[r] = z[k];
            takenAdds[r] = adds[k];
            takenTick[r] = ring.read - 1;
        }
        System.arraycopy(seq, n, seq, 0, size - n);
        System.arraycopy(arrive, n, arrive, 0, size - n);
        System.arraycopy(x, n, x, 0, size - n);
        System.arraycopy(y, n, y, 0, size - n);
        System.arraycopy(z, n, z, 0, size - n);
        System.arraycopy(adds, n, adds, 0, size - n);
        System.arraycopy(serial, n, serial, 0, size - n);
        System.arraycopy(tick, n, tick, 0, size - n);
        System.arraycopy(nanos, n, nanos, 0, size - n);
        size -= n;
    }

    boolean setbackS12(long serial) {
        long[] own = setbackS12;
        for (int k = 0; k < own.length; k++) {
            if (own[k] == serial) {
                return true;
            }
        }
        return false;
    }

    boolean ownS12(long serial) {
        long[] own = ownSerials;
        for (int k = 0; k < own.length; k++) {
            if (own[k] == serial) {
                return true;
            }
        }
        return false;
    }
}
