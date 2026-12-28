package com.rajozost.anticheat.core.check.lag;

import static com.rajozost.anticheat.core.check.lag.LagLine.BURST_NANOS;
import static com.rajozost.anticheat.core.check.lag.LagLine.MS;
import static com.rajozost.anticheat.core.check.lag.LagLine.TICK_NANOS;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.util.Stamps;

/**
 * Blink: the client's own packets held back at any time. Reads each long stall and its burst ({@link BlinkStall}) and
 * judges it: {@link EqualStalls} (BlinkD), BlinkB, BlinkE, {@link BlinkSeries} (BlinkF) and BlinkH, until one fails.
 *
 * <p>A frozen client brings at most 10 ticks per frame and answers what waited before the frame's first one; a lost
 * segment holds the answers behind it with the ticks. So a burst of the whole stall with answers on time between its
 * ticks was held back by the client, when it lasts longer than any loss leaves the downlink running (BlinkE).
 *
 * <p>BlinkB goes by the order of the packets. An answer in the silence proves that the client had all that was sent before.
 * Vanilla reads everything it has at the start of a frame, before the frame's ticks, also after a freeze in the middle of
 * a tick (that tick comes first, then the answers, then the other ticks). So once a burst has brought an answer, a tick
 * that comes while something the client had since the silence is still owed one was held back with it. A client that holds
 * only its ticks owes nothing: there {@link RunningGame} proves that the game went on.
 *
 * <p>BlinkH is BlinkB for a client that holds every answer too. Its machine still acknowledges what arrives
 * ({@link com.rajozost.anticheat.core.latency.SocketAcks}), on the same line and in the same order as its packets. A lost
 * packet of the client's own lets the acknowledgements through as well, so the kernel must also say that nothing waited
 * behind a lost one until the burst was here. A 1.7 client's socket keeps what comes after a lost packet itself, so there
 * the kernel cannot say it.
 */
final class BlinkStalls {

    /** A full burst brings this share of the ticks the stall lasted. */
    static final double FULL_BURST_SHARE = 0.9D;
    /** The share of the answers that must be handled on time, between the ticks they belong to. */
    static final double ON_TIME = 0.9D;
    /** How far from its tick an answer may sit in the burst, beyond the floor round trip. */
    static final long SLACK_NANOS = 100_000_000L;
    /**
     * BlinkB: an answer the server sent at least this long after the last flying packet arrived, received while none has
     * come since, proves that the line works and the client wrote no tick in that time (TCP order).
     */
    static final int PROOF_LEAD_MS = 100;
    static final int PROVEN_MIN_STALL_MS = 150;
    /** A client whose ticks are not written at all (an unloaded chunk) has no such burst. */
    static final double PROVEN_BURST_SHARE = 0.8D;
    /**
     * A client that holds every answer longer than its ticks is told by their number. The most a client can write after a
     * proof sent {@link #MIN_PROOF_MS} into the stall: two frames of 10 in progress and two rounding ticks, and 25 per
     * second (vanilla: 20) from then on.
     */
    static final int MIN_PROOF_MS = 150;
    static final int FRAME_ALLOWANCE = 22;
    static final long PROOF_TICK_NANOS = 40_000_000L;
    static final int LONG_SILENCE_MS = 2000;
    static final int LONG_SILENCE_ANSWERS = 8;
    /**
     * Attacks after this much proven silence, or in the burst after it, were held back (hit cancelling), unless the
     * client froze: it answers every transaction that waited at the start of a frame and attacks in the same frame. So
     * the game answered one sent this long into the silence {@link #HELD_HIT_ANSWER_MS} before the attack, or its answer
     * to one sent before the proof is still held back with the ticks.
     */
    static final int HELD_HIT_LEAD_MS = 150;
    static final int HELD_HIT_ANSWER_MS = 100;
    /**
     * A client that skips idle ticks writes none while it stands still, but its position at least every 20th
     * ({@code LocalPlayer.sendPosition}'s reminder): only a silence longer than that is one.
     */
    static final int IDLE_SPAN_MS = 1050;

    private final SubCheck proven;
    private final SubCheck longSilence;
    private final SubCheck machine;
    private final LagLine line;
    private final EqualStalls equal;
    private final BlinkSeries series;

    private final BlinkStall stall = new BlinkStall();
    private final RunningGame game = new RunningGame();
    /** The burst of {@link #stall} is being read. */
    private boolean reading;
    /** When the newest packet that proves the current silence was sent, and when the first of them was answered, or -1. */
    private long proofSent = -1;
    private long provenAt = -1;
    /** BlinkH waits for a sample from after the burst of {@link #stall}. */
    private boolean unordered;
    /** When the first answer came that proves the game runs in the current silence ({@link #HELD_HIT_LEAD_MS}), or -1. */
    private long runsSince = -1;
    /** The ticks arriving now are the burst after such a silence. */
    private boolean heldBurst;

    /** {@code proven}: BlinkB. {@code longSilence}: BlinkE. {@code machine}: BlinkH. */
    BlinkStalls(SubCheck proven, SubCheck longSilence, SubCheck machine, LagLine line, EqualStalls equal,
                BlinkSeries series) {
        this.proven = proven;
        this.longSilence = longSilence;
        this.machine = machine;
        this.line = line;
        this.equal = equal;
        this.series = series;
    }

    /**
     * An answer that arrived at {@code nanos} to a packet sent at {@code sent}. It proves the line, not the game:
     * keep-alives are answered on the client's network thread.
     */
    void onProof(long nanos, long sent) {
        if (line.lastFlying >= 0 && sent - line.lastFlying >= PROOF_LEAD_MS * MS) {
            provenAt = provenAt < 0 ? nanos : provenAt;
            proofSent = Math.max(proofSent, sent);
        }
    }

    /** Before {@link LagLine#onTick}. */
    void onTick(PlayerContext player, long nanos, long floor) {
        long gap = nanos - line.lastFlying;
        if (reading && gap <= BURST_NANOS) {
            stall.tick(player, nanos);
        } else if (reading) {
            reading = false;
            stall.paused = player.latency().serverPausedNanos(stall.start, stall.end);
            judge(player);
        }
        heldBurst = heldBurst && gap <= BURST_NANOS || heldNow(player, nanos);
        runsSince = -1;
        if (line.lastFlying >= 0 && (gap >= EqualStalls.MIN_STALL_MS * MS
                || gap >= PROVEN_MIN_STALL_MS * MS && proofSent >= 0)) {
            reading = true;
            unordered = false;
            stall.begin(line, player.latency(), nanos, floor, proofSent, provenAt);
            game.onBurst(line);
        }
        proofSent = -1;
        provenAt = -1;
    }

    /**
     * An answer in the burst. The client answers a transaction at the start of a frame, before the frame's ticks, so its
     * place in the burst says when the client handled it: after the last tick of the burst so far. Without the hold that
     * tick would have arrived one round trip after the transaction was sent, less up to one tick.
     */
    void onAnswer(PlayerContext player, long nanos, long rttNanos) {
        long sent = nanos - rttNanos;
        if (runsSince < 0 && silent(player, sent)) {
            runsSince = nanos;
        }
        if (!reading || nanos - line.lastFlying > BURST_NANOS || sent - stall.start < 0 || sent - stall.end > 0) {
            return;
        }
        stall.answers++;
        long lag = stall.start + stall.ticks * TICK_NANOS - sent;
        if (lag >= -SLACK_NANOS && lag <= stall.floor + SLACK_NANOS) {
            stall.onTime++;
        }
    }

    void onKeepAlive(PlayerContext player) {
        game.onKeepAlive(player);
    }

    /** See {@link LagChecks#heldHit}. */
    boolean heldHit(PlayerContext player, long nanos) {
        return heldNow(player, nanos) || heldBurst && nanos - line.lastFlying <= BURST_NANOS;
    }

    private boolean heldNow(PlayerContext player, long nanos) {
        return runsSince >= 0 && nanos - runsSince >= HELD_HIT_ANSWER_MS * MS
                || proofSent >= 0 && silent(player, proofSent)
                && player.latency().sequenceSentBy(proofSent - 1L) > player.latency().ackedSequence();
    }

    /** What was sent at {@code sent} reached a client whose last tick was long over. */
    private boolean silent(PlayerContext player, long sent) {
        return line.lastFlying >= 0
                && sent - line.lastFlying >= (HELD_HIT_LEAD_MS + (player.skipsTicks() ? IDLE_SPAN_MS : 0)) * MS;
    }

    /** The burst after a long stall has been read. One stall gives one failure at most. */
    private void judge(PlayerContext player) {
        series.add(stall);
        // The server's own standstill (its transactions stopped too): the client's ticks waited unread on the server,
        // then came in at once. Only the rest of the silence can be the client's (BlinkE, F); D skips it.
        boolean equalStall = stall.paused < TICK_NANOS && equal.judge(player, stall);
        if (!equalStall && !provenHold(player) && !longSilence(player) && !series.judge(player, stall)) {
            unordered = !player.legacyClient() && !stall.answered && stall.paused < TICK_NANOS
                    && stall.owedByMachine(line);
            judgeMachine(player);
        }
    }

    /** BlinkH, once a sample says whether anything waited behind a lost packet from the stall's start to its burst. */
    void judgeMachine(PlayerContext player) {
        if (!unordered || player.socket().readNanos() - stall.end < 0) {
            return;
        }
        unordered = false;
        // If another machine acknowledges for the player, a packet lost behind it is a silence like this one.
        if (player.socket().direct() && player.socket().inOrder(stall.start, stall.end)) {
            long stalled = stall.length();
            series.fail(player, machine, stalled, String.format("%.0fms without ticks while the player's machine still"
                            + " received packets (%.0fms into it), then %d ticks at once, with the answers to them"
                            + " still missing", stalled / 1e6, (stall.owedReceived - stall.start) / 1e6, stall.ticks));
        }
    }

    /** BlinkB: the line was proven to work, and the burst's ticks were held back with its answers, or are too many. */
    private boolean provenHold(PlayerContext player) {
        if (stall.paused >= TICK_NANOS) {
            return false;
        }
        long stalled = stall.length();
        long into = stall.proofSent - stall.start;
        if (stall.proofSent >= 0 && stall.owed()) {
            return series.fail(player, proven, stalled, String.format("%.0fms without ticks while answers still came"
                    + " through (%.0fms into it), then %d ticks at once, with answers it owed since then still missing",
                    stalled / 1e6, into / 1e6, stall.ticks));
        }
        if (!stall.brought(PROVEN_BURST_SHARE)) {
            return false;
        }
        if (game.ran(player, stall)) {
            return series.fail(player, proven, stalled, String.format("%.0fms without ticks while the game went on"
                    + " answering, then %d ticks at once", stalled / 1e6, stall.ticks));
        }
        long possibleTicks = FRAME_ALLOWANCE + Math.max(0L, line.lastFlying - stall.proofSent) / PROOF_TICK_NANOS;
        return stall.proofSent >= 0 && into >= MIN_PROOF_MS * MS && stall.ticks > possibleTicks
                && series.fail(player, proven, stalled, String.format("%.0fms without ticks with an answer in the"
                        + " silence; %d burst ticks exceed conservative catch-up bound %d", stalled / 1e6, stall.ticks,
                possibleTicks));
    }

    /** BlinkE. */
    private boolean longSilence(PlayerContext player) {
        if (stall.own() < LONG_SILENCE_MS * MS || !stall.brought(FULL_BURST_SHARE)
                || stall.answers < LONG_SILENCE_ANSWERS || !stall.handledOnTime()) {
            return false;
        }
        long stalled = stall.length();
        return series.fail(player, longSilence, stalled, String.format(
                "%.0fms without ticks, then %d ticks at once; %d of %d transactions sent meanwhile were handled on"
                        + " time", stalled / 1e6, stall.ticks, stall.onTime, stall.answers));
    }
}
