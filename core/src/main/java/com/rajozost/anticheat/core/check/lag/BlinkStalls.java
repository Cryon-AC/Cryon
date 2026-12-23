package com.rajozost.anticheat.core.check.lag;

import static com.rajozost.anticheat.core.check.lag.LagLine.BURST_NANOS;
import static com.rajozost.anticheat.core.check.lag.LagLine.MS;
import static com.rajozost.anticheat.core.check.lag.LagLine.TICK_NANOS;

import com.rajozost.anticheat.core.PlayerContext;

/**
 * Blink: the client's own packets held back at any time. Reads each long stall and its burst ({@link BlinkStall}) and
 * judges it: EqualStalls (BlinkD), then BlinkB, BlinkE and {@link BlinkSeries} (BlinkF) until one fails.
 */
final class BlinkStalls {

    /** BlinkE needs this many answers to transactions sent during the stall, ... */
    static final int BLINK_MIN_ANSWERS = 8;
    /** ... and this share of them processed on time, between the client ticks they belong to. */
    static final double BLINK_ON_TIME = 0.9D;
    /** How far from its tick an answer may sit in the burst, beyond the floor round trip. */
    static final long BLINK_SLACK_NANOS = 100_000_000L;
    /**
     * BlinkB: an answer the server sent at least this long after the last flying packet arrived, received while no
     * flying packet has come since, proves the connection works and the client wrote no tick in that time. TCP keeps
     * the client's packets in order: a tick written before the answer arrives before it, lost or not. Keep-alives are
     * answered on the client's network thread, so they also pass a frozen game.
     */
    static final int PROOF_LEAD_MS = 100;
    /** BlinkB: shortest stall judged. */
    static final int BLINKB_MIN_STALL_MS = 150;
    /**
     * BlinkB: the burst must bring at least this share of the ticks the stall lasted (a freeze over 0.55 s brings 10).
     */
    static final double BLINKB_BURST_SHARE = 0.8D;
    /**
     * BlinkB: answers to transactions sent before the proof that sit between the burst's ticks, on time. They reached
     * the client before the proof did (TCP order), so a client that only hitched answered them before its catch-up
     * ticks.
     */
    static final int BLINKB_MIN_PROVEN_ANSWERS = 2;
    /** A frame can run at most 10 catch-up ticks. Allow two frames already in progress around the proof,
     * two rounding ticks, and 25 ticks/s (more than vanilla's 20) for all server time since the proof was sent. */
    static final int BLINKB_FRAME_ALLOWANCE = 22;
    static final long BLINKB_PROOF_TICK_NANOS = 40_000_000L;
    /**
     * BlinkB: the proof must come at least this long into the stall (was 1 s from 2026-11-09 to 2026-11-16). A client
     * that only hitched cannot pass at any length: it handles the transactions queued during the freeze at the start of
     * its next frame, before all of that frame's catch-up ticks, so none of them sit between the burst's ticks on time.
     * A lost uplink segment cannot give a proof at all: the answer queues behind it with the ticks (TCP order). The 1 s
     * minimum only cost every blink under a second (the probes give a proof ~100-200 ms into each one).
     */
    static final int BLINKB_MIN_PROOF_MS = 150;
    static final double FULL_BURST_SHARE = 0.9D;
    /**
     * BlinkE: one long silence the client did not lose. The burst brings {@value #FULL_BURST_SHARE} of its ticks
     * (a frozen client catches up 10 per frame) and {@value #BLINK_ON_TIME} of the answers sit one round trip after
     * their transaction, between the ticks they belong to. A real uplink outage cannot give that for long: the server
     * gets no ACKs, its retransmission timer collapses the window and the downlink stops within a few hundred ms, so
     * the transactions of the rest of the outage reach the client late. A cheat keeps the kernel's ACKs flowing.
     */
    static final int BLINKE_MIN_STALL_MS = 2000;
    /** Attacks arriving after this much proven silence, or in the burst after it, were held back (hit cancelling). */
    static final int HELD_HIT_LEAD_MS = 150;

    private final LagRule proven;
    private final LagRule longSilence;
    private final LagLine line;
    private final EqualStalls equal;
    private final BlinkSeries series;

    private final BlinkStall stall = new BlinkStall();
    /** The burst of {@link #stall} is being read. */
    private boolean reading;
    // Proof that the connection works during the current silence (since lastFlying); reset by every tick.
    private long proofSent = -1;

    /** {@code proven}: BlinkB. {@code longSilence}: BlinkE. */
    BlinkStalls(LagRule proven, LagRule longSilence, LagLine line, EqualStalls equal, BlinkSeries series) {
        this.proven = proven;
        this.longSilence = longSilence;
        this.line = line;
        this.equal = equal;
        this.series = series;
    }

    /**
     * An answer to a packet sent at {@code sent}: it proves the connection if the server sent it well into the silence.
     * It does not prove the game: some clients (not vanilla) answer transactions off the game thread, so answers that
     * keep coming while ticks do not can be a client that hitches while it loads chunks.
     */
    void onProof(long sent) {
        if (line.lastFlying >= 0 && sent - line.lastFlying >= PROOF_LEAD_MS * MS) {
            proofSent = Math.max(proofSent, sent);
        }
    }

    /** Before {@link LagLine#onTick}. */
    void onTick(PlayerContext player, long nanos, long floor) {
        long gap = nanos - line.lastFlying;
        if (reading) {
            if (gap <= BURST_NANOS) {
                stall.ticks++;
            } else {
                reading = false;
                stall.paused = player.latency().serverPausedNanos(stall.start, stall.end);
                judge(player);
            }
        }
        if (line.lastFlying >= 0 && (gap >= EqualStalls.BLINKD_MIN_STALL_MS * MS
                || gap >= BLINKB_MIN_STALL_MS * MS && proofSent >= 0)) {
            reading = true;
            stall.begin(line.lastFlying, nanos, floor, proofSent);
        }
        proofSent = -1;
    }

    /**
     * An answer that arrived in the burst ending a long stall. The client answers a transaction while it processes
     * packets at the start of a frame, before that frame's ticks, so its place in the burst says when the client
     * handled it: after the last tick of the burst so far. If that matches when the transaction was sent, the
     * client received and processed everything on time and only its own packets were held (Blink). A frozen client
     * answers everything in its first frame after the freeze; an outage both ways delivers the transactions late.
     */
    void onAnswer(long nanos, long rttNanos) {
        long sent = nanos - rttNanos;
        if (!reading || nanos - line.lastFlying > BURST_NANOS || sent - stall.start < 0 || sent - stall.end > 0) {
            return;
        }
        stall.answers++;
        long tick = stall.start + stall.ticks * TICK_NANOS;
        long lag = tick - sent;
        // Without the hold, the tick before the answer would have arrived one round trip after the transaction was
        // sent, less up to one tick.
        if (lag >= -BLINK_SLACK_NANOS && lag <= stall.floor + BLINK_SLACK_NANOS) {
            stall.onTime++;
            if (stall.proofSent >= 0 && sent - stall.proofSent <= 0) {
                stall.proven++;
            }
        }
    }

    /**
     * True if an attack arriving now was held back by the client: no tick for {@value #HELD_HIT_LEAD_MS} ms or more
     * while the connection was proven to work, or the burst that ends such a silence.
     */
    boolean heldHit(long nanos) {
        if (line.lastFlying < 0) {
            return false;
        }
        if (proofSent >= 0 && proofSent - line.lastFlying >= HELD_HIT_LEAD_MS * MS) {
            return true;
        }
        return reading && stall.proofSent - stall.start >= HELD_HIT_LEAD_MS * MS
                && nanos - line.lastFlying <= BURST_NANOS;
    }

    /** The burst after a long stall has been read. One stall gives one failure of B, E and F at most. */
    private void judge(PlayerContext player) {
        series.add(stall);
        // The server's own standstill (its transactions stopped too): the client's ticks waited unread on the server,
        // then came in at once. Only the rest of the silence can be the client's (BlinkE, F); D skips it.
        if (stall.paused < TICK_NANOS) {
            equal.judge(player, stall);
        }
        if (!provenHold(player) && !longSilence(player)) {
            series.judge(player, stall);
        }
    }

    /**
     * BlinkB: the stall was proven not to be the network (an answer came through while ticks did not), the burst
     * brought the ticks of the whole stall (a frozen or dead client, or one in an unloaded chunk, brings few or none)
     * and the client handled the server's packets between them on time (a client that only hitched answers them before
     * its catch-up ticks), or more ticks came than any catch-up runs.
     */
    private boolean provenHold(PlayerContext player) {
        long stalled = stall.length();
        if (stalled < BLINKB_MIN_STALL_MS * MS || !stall.brought(BLINKB_BURST_SHARE) || stall.proofSent < 0
                || stall.proofSent - stall.start < BLINKB_MIN_PROOF_MS * MS) {
            return false;
        }
        // An answer in the silence proves the player's uplink was not blocked up to that response. The
        // response was written before every flying packet in the burst (TCP order), and no earlier than the
        // server sent its request. Even if the game froze, two in-progress/catch-up frames and all time
        // from that send until the final burst packet arrived cannot produce more than this many vanilla ticks.
        long sinceProof = Math.max(0L, line.lastFlying - stall.proofSent);
        long possibleTicks = BLINKB_FRAME_ALLOWANCE + sinceProof / BLINKB_PROOF_TICK_NANOS;
        if (stall.paused < TICK_NANOS && stall.ticks > possibleTicks) {
            series.fail(player, proven, stalled, String.format(
                    "%.0fms without ticks with an answer in the silence; %d burst ticks exceed conservative"
                            + " catch-up bound %d",
                    stalled / 1e6, stall.ticks, possibleTicks));
            return true;
        }
        if (!stall.handledOnTime() || stall.proven < BLINKB_MIN_PROVEN_ANSWERS) {
            return false;
        }
        series.fail(player, proven, stalled, String.format("%.0fms without ticks while answers still came through"
                        + " (%.0fms into it), then %d ticks at once with %d of %d transactions handled on time",
                stalled / 1e6, (stall.proofSent - stall.start) / 1e6, stall.ticks, stall.onTime, stall.answers));
        return true;
    }

    /** BlinkE: see {@link #BLINKE_MIN_STALL_MS}. */
    private boolean longSilence(PlayerContext player) {
        if (stall.own() < BLINKE_MIN_STALL_MS * MS || !stall.brought(FULL_BURST_SHARE)
                || stall.answers < BLINK_MIN_ANSWERS || !stall.handledOnTime()) {
            return false;
        }
        long stalled = stall.length();
        series.fail(player, longSilence, stalled, String.format(
                "%.0fms without ticks, then %d ticks at once; %d of %d transactions sent meanwhile were handled on"
                        + " time", stalled / 1e6, stall.ticks, stall.onTime, stall.answers));
        return true;
    }
}
