package com.rajozost.anticheat.core.check.lag;

import static com.rajozost.anticheat.core.check.lag.LagLine.BURST_NANOS;
import static com.rajozost.anticheat.core.check.lag.LagLine.MS;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.latency.LatencyTracker;
import com.rajozost.anticheat.core.latency.SocketAcks;
import com.rajozost.anticheat.core.util.MinWindow;
import com.rajozost.anticheat.core.util.Stamps;

/**
 * Which attacks in a silence, or in the burst that ends it, the client held back ({@link LagChecks#heldHit}): by the
 * order of its packets. A vanilla client starts a frame by answering every transaction it has; its ticks and attacks
 * come after that. So behind an answer it owes none of those it had by then. After a freeze it is the same, also one in
 * the middle of a tick: that tick, all the answers, the other ticks. Held packets come as they were written: a tick,
 * its answers, a tick, its answers.
 *
 * <p>A client had what was sent before a packet it answered in the silence (keep-alives are answered on its network
 * thread), and what its machine acknowledged. A client that holds only its ticks and attacks goes on answering in the
 * silence instead ({@link RunningGame}).
 */
final class HeldOrder {

    /** An answer or an acknowledgement proves nothing before the silence is this long. */
    private static final long LEAD_NANOS = BlinkStalls.PROOF_LEAD_MS * MS;
    /** The slowest answer of this long before the silence is how late a full uplink may make the client's packets. */
    private static final long RECENT_NANOS = 3_000 * MS;
    /** An acknowledgement may come this much ahead of a packet the client wrote before it. */
    private static final long ACK_LEAD_NANOS = 30 * MS;

    private final LagLine line;
    private final RunningGame game;
    /** Round trips before the silence, negated, and when the last of them ended. */
    private final MinWindow recent = new MinWindow(RECENT_NANOS);
    private long recentUntil;

    /** The last tick before the silence whose burst is being read, or -1. */
    private long start = -1;
    /** When the newest packet was sent that the client answered in the silence, and in the one before the burst, or -1. */
    private long answered = -1;
    private long answeredBefore = -1;
    /** When the first keep-alive was answered in the silence, or -1, and whether one was in that before the burst. */
    private long keepAlive = -1;
    private boolean keepAliveBefore;

    /** The client had what was sent until then when it wrote its latest answer, ... */
    private long had = -1;
    /** ... and what was sent until then of what its machine had acknowledged {@link #ACK_LEAD_NANOS} before. */
    private long machineHad = -1;
    private long latest;
    /** The burst being read was held back. */
    private boolean held;

    HeldOrder(LagLine line, RunningGame game) {
        this.line = line;
        this.game = game;
    }

    void onKeepAlive(long nanos, long rttNanos) {
        onAnswered(nanos - rttNanos);
        if (keepAlive < 0 && line.lastFlying >= 0 && nanos - line.lastFlying >= LEAD_NANOS) {
            keepAlive = nanos;
        }
    }

    private void onAnswered(long sent) {
        if (line.lastFlying >= 0 && sent - line.lastFlying >= LEAD_NANOS) {
            answered = Math.max(answered, sent);
        }
    }

    /** An own transaction was answered. */
    void onAnswer(PlayerContext player, long nanos, long rttNanos) {
        onAnswered(nanos - rttNanos);
        boolean burst = start >= 0 && nanos - line.lastFlying <= BURST_NANOS;
        long from = burst ? start : line.lastFlying;
        if (from < 0 || nanos - from < LEAD_NANOS) {
            recent.add(nanos, -rttNanos);
            recentUntil = nanos;
            had = -1;
            machineHad = -1;
            return;
        }
        latest = nanos;
        had = burst ? answeredBefore : answered;
        // An acknowledgement comes ahead of what waits in a full uplink. A client that answers keep-alives needs no
        // such proof, and a 1.7 client's socket keeps its packets back by itself.
        SocketAcks socket = player.socket();
        boolean known = !(burst ? keepAliveBefore : keepAlivesPass(nanos)) && !player.legacyClient() && socket.direct()
                && socket.inOrder(from, socket.readNanos());
        machineHad = known ? nanos + recent.min(recentUntil) : -1;
    }

    /** Before {@link LagLine#onTick}. */
    void onTick(PlayerContext player, long nanos) {
        long gap = nanos - line.lastFlying;
        held = gap <= BURST_NANOS && held || proves(player, nanos);
        if (gap > BURST_NANOS) {
            start = gap >= BlinkStalls.PROVEN_MIN_STALL_MS * MS ? line.lastFlying : -1;
            answeredBefore = answered;
            keepAliveBefore = keepAlivesPass(nanos);
        }
        answered = -1;
        keepAlive = -1;
    }

    /** See {@link LagChecks#heldHit}. */
    boolean heldHit(PlayerContext player, long nanos) {
        return held && nanos - line.lastFlying <= BURST_NANOS || proves(player, nanos);
    }

    private boolean proves(PlayerContext player, long nanos) {
        if (game.runs(player, line, nanos)) {
            return true;
        }
        LatencyTracker latency = player.latency();
        long owed = latency.oldestPendingSequence();
        if (owed < 0 || had < 0 && machineHad < 0) {
            return false;
        }
        long sent = latest - latency.oldestPendingAgeNanos(latest);
        return sent <= had || sent <= machineHad && acknowledged(player.socket().receivedNanos(owed));
    }

    private boolean acknowledged(long received) {
        return received != Stamps.NEVER && latest - received >= ACK_LEAD_NANOS;
    }

    /** Not the one at the front of a burst: it may have waited with the rest. */
    private boolean keepAlivesPass(long nanos) {
        return keepAlive >= 0 && nanos - keepAlive > BURST_NANOS;
    }
}
