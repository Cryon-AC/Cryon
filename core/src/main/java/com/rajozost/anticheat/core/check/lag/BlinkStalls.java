package com.rajozost.anticheat.core.check.lag;

import static com.rajozost.anticheat.core.check.lag.LagLine.BURST_NANOS;
import static com.rajozost.anticheat.core.check.lag.LagLine.MS;
import static com.rajozost.anticheat.core.check.lag.LagLine.TICK_NANOS;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.util.Stamps;

/**
 * Blink: the client's own packets held back at any time. Reads each long stall and its burst ({@link BlinkStall}) and
 * judges it: EqualStalls (BlinkD), then BlinkB, BlinkE, {@link BlinkSeries} (BlinkF) and BlinkH until one fails.
 *
 * <p>A frozen client brings at most 10 ticks per frame and answers what waited before the frame's first one; a lost
 * segment holds the answers behind it with the ticks. So a burst of the whole stall with answers on time between its
 * ticks was held back by the client (BlinkB, once an answer in the silence proves the line; BlinkE, when it lasts longer
 * than any loss leaves the downlink running).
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
    static final double PROVEN_BURST_SHARE = 0.8D;
    /** How far into the stall the proof must be sent. */
    static final int MIN_PROOF_MS = 150;
    /** Answers on time to transactions sent before the proof: they reached the client before it did. */
    static final int MIN_PROVEN_ANSWERS = 2;
    /**
     * The most ticks a client can write after the proof: two frames of 10 in progress and two rounding ticks, and 25 per
     * second (vanilla: 20) from then on.
     */
    static final int FRAME_ALLOWANCE = 22;
    static final long PROOF_TICK_NANOS = 40_000_000L;
    /**
     * BlinkH: how long the silence must go on after a sample. An acknowledgement may overtake a packet by the line's
     * jitter, and what has reached the kernel may not have been read yet.
     */
    static final int SETTLED_MS = 30;
    /**
     * BlinkH: the most the game's round trip may exceed the kernel's (PingSpoofC's margin). Beyond it the connection ends
     * in another machine, such as a satellite line's accelerator, and silence may be the line behind that one.
     */
    static final int MAX_BEYOND_MS = 40;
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
    /** The burst of {@link #stall} is being read. */
    private boolean reading;
    /** When the newest packet that proves the current silence was sent, or -1. */
    private long proofSent = -1;
    /**
     * When the newest transaction was sent that the client's machine acknowledged in the current silence, or -1: by the
     * samples read long enough ago ({@link #SETTLED_MS}), and by the last one with news.
     */
    private long machineSent = -1;
    private long newestSent = -1;
    private long newestRead;
    /** BlinkH waits for a sample from after the burst of {@link #stall}. */
    private boolean unordered;
    /** The game itself answered a transaction in the current silence. */
    private boolean gameAnswered;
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
     * An answer to a packet sent at {@code sent}. It proves the line, not the game: keep-alives are answered on the
     * client's network thread, and some clients (not vanilla) answer transactions there too.
     */
    void onProof(long sent) {
        if (line.lastFlying >= 0 && sent - line.lastFlying >= PROOF_LEAD_MS * MS) {
            proofSent = Math.max(proofSent, sent);
        }
    }

    /** A new sample of what the client's machine has acknowledged. */
    void onSample(PlayerContext player) {
        long sent = player.socket().newestReceived();
        if (sent != Stamps.NEVER && line.lastFlying >= 0 && sent - line.lastFlying >= PROOF_LEAD_MS * MS
                && sent != newestSent) {
            settle(player.socket().readNanos());
            newestSent = sent;
            newestRead = player.socket().readNanos();
        }
        judgeMachine(player);
    }

    private void settle(long nanos) {
        if (nanos - newestRead >= SETTLED_MS * MS) {
            machineSent = newestSent;
        }
    }

    /** Before {@link LagLine#onTick}. */
    void onTick(PlayerContext player, long nanos, long floor) {
        long gap = nanos - line.lastFlying;
        if (reading && gap <= BURST_NANOS) {
            stall.ticks++;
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
            settle(nanos);
            stall.begin(line, nanos, floor, proofSent, machineSent, gameAnswered);
        }
        proofSent = -1;
        machineSent = -1;
        newestSent = -1;
        gameAnswered = false;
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
        // A hold starts before the next tick is due, so it lets no answer to a transaction sent after that pass.
        gameAnswered |= line.lastFlying >= 0 && sent - line.lastFlying >= TICK_NANOS;
        if (!reading || nanos - line.lastFlying > BURST_NANOS || sent - stall.start < 0 || sent - stall.end > 0) {
            return;
        }
        stall.answers++;
        long lag = stall.start + stall.ticks * TICK_NANOS - sent;
        if (lag >= -SLACK_NANOS && lag <= stall.floor + SLACK_NANOS) {
            stall.onTime++;
            stall.proven += stall.proofSent >= 0 && sent - stall.proofSent <= 0 ? 1 : 0;
            stall.provenByMachine += stall.machineSent >= 0 && sent - stall.machineSent <= 0 ? 1 : 0;
        }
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

    /** The burst after a long stall has been read. One stall gives one failure of B, E, F and H at most. */
    private void judge(PlayerContext player) {
        series.add(stall);
        // The server's own standstill (its transactions stopped too): the client's ticks waited unread on the server,
        // then came in at once. Only the rest of the silence can be the client's (BlinkE, F); D skips it.
        if (stall.paused < TICK_NANOS) {
            equal.judge(player, stall);
        }
        if (!provenHold(player) && !longSilence(player) && !series.judge(player, stall)) {
            unordered = !player.legacyClient() && heldByMachine();
            judgeMachine(player);
        }
    }

    /** BlinkH, but for the order of the client's packets. */
    private boolean heldByMachine() {
        return stall.paused < TICK_NANOS && stall.brought(PROVEN_BURST_SHARE) && stall.machineSent >= 0
                && stall.machineSent - stall.start >= MIN_PROOF_MS * MS && !stall.gameAnswered
                && stall.handledOnTime() && stall.provenByMachine >= MIN_PROVEN_ANSWERS;
    }

    /** BlinkH, once a sample says whether anything waited behind a lost packet from the stall's start to its burst. */
    private void judgeMachine(PlayerContext player) {
        if (!unordered || player.socket().readNanos() - stall.end < 0) {
            return;
        }
        unordered = false;
        long roundTrip = player.socket().roundTripNanos();
        if (roundTrip >= 0L && stall.floor - roundTrip <= MAX_BEYOND_MS * MS
                && player.socket().inOrder(stall.start, stall.end)) {
            long stalled = stall.length();
            series.fail(player, machine, stalled, String.format("%.0fms without ticks while the player's machine still"
                            + " received packets (%.0fms into it), then %d ticks at once with %d of %d transactions"
                            + " handled on time", stalled / 1e6, (stall.machineSent - stall.start) / 1e6, stall.ticks,
                    stall.onTime, stall.answers));
        }
    }

    /** BlinkB: the line was proven to work, and the burst has the answers on time or more ticks than any catch-up. */
    private boolean provenHold(PlayerContext player) {
        long stalled = stall.length();
        if (stalled < PROVEN_MIN_STALL_MS * MS || !stall.brought(PROVEN_BURST_SHARE) || stall.proofSent < 0
                || stall.proofSent - stall.start < MIN_PROOF_MS * MS) {
            return false;
        }
        long sinceProof = Math.max(0L, line.lastFlying - stall.proofSent);
        long possibleTicks = FRAME_ALLOWANCE + sinceProof / PROOF_TICK_NANOS;
        if (stall.paused < TICK_NANOS && stall.ticks > possibleTicks) {
            series.fail(player, proven, stalled, String.format(
                    "%.0fms without ticks with an answer in the silence; %d burst ticks exceed conservative"
                            + " catch-up bound %d",
                    stalled / 1e6, stall.ticks, possibleTicks));
            return true;
        }
        // A frozen frame answers what waited, then writes its ticks. What reaches the client in between is answered in the
        // next frame, among the burst's ticks and on time, like a held answer. A hold keeps the first ones back too.
        if (stall.gameAnswered || !stall.handledOnTime() || stall.proven < MIN_PROVEN_ANSWERS) {
            return false;
        }
        series.fail(player, proven, stalled, String.format("%.0fms without ticks while answers still came through"
                        + " (%.0fms into it), then %d ticks at once with %d of %d transactions handled on time",
                stalled / 1e6, (stall.proofSent - stall.start) / 1e6, stall.ticks, stall.onTime, stall.answers));
        return true;
    }

    /** BlinkE. */
    private boolean longSilence(PlayerContext player) {
        if (stall.own() < LONG_SILENCE_MS * MS || !stall.brought(FULL_BURST_SHARE)
                || stall.answers < LONG_SILENCE_ANSWERS || !stall.handledOnTime()) {
            return false;
        }
        long stalled = stall.length();
        series.fail(player, longSilence, stalled, String.format(
                "%.0fms without ticks, then %d ticks at once; %d of %d transactions sent meanwhile were handled on"
                        + " time", stalled / 1e6, stall.ticks, stall.onTime, stall.answers));
        return true;
    }
}
