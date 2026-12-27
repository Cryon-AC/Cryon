package com.rajozost.anticheat.core.check.lag;

import static com.rajozost.anticheat.core.check.lag.LagLine.TICK_NANOS;

/** The last long stall of a client's flying packets and the burst that ended it. One per player, reused. */
final class BlinkStall {

    /** The last flying packet before the stall, and the first after it. */
    long start;
    long end;
    /** Flying packets of the burst. */
    int ticks;
    /** Answers in the burst to transactions sent during the stall. */
    int answers;
    /** Of them, those that sit where a client that handled the transaction on time puts them, ... */
    int onTime;
    /** ... and that were sent before the proof, or before what the client's machine is known to have. */
    int proven;
    int provenByMachine;
    long floor;
    boolean floorKnown;
    /** What a lost packet costs ({@link LagLine#resendMost}): the floor, or the player's part of it behind a proxy. */
    long resend;
    /** That is known and at most {@value LagLine#MAX_FLOOR_MS} ms. */
    boolean resendLow;
    /** When the last answered packet that proved the silence was sent (see BlinkB), or -1. */
    long proofSent;
    /** When the newest transaction was sent that the client's machine acknowledged in the silence (BlinkH), or -1. */
    long machineSent;
    /** The game answered a transaction sent a tick or more into the stall before the burst: it was not held back. */
    boolean gameAnswered;
    /** How long the server itself stood still in the stall: the client's ticks waited unread on the server. */
    long paused;

    /** {@code line}: {@link LagLine#onFloor} has read {@code floor}. */
    void begin(LagLine line, long end, long floor, long proofSent, long machineSent,
            boolean gameAnswered) {
        this.start = line.lastFlying;
        this.end = end;
        this.floor = Math.max(0L, floor);
        this.floorKnown = floor >= 0;
        this.resend = Math.max(0L, line.resendMost);
        this.resendLow = line.judged();
        this.proofSent = proofSent;
        this.machineSent = machineSent;
        this.gameAnswered = gameAnswered;
        ticks = 1;
        answers = 0;
        onTime = 0;
        proven = 0;
        provenByMachine = 0;
    }

    long length() {
        return end - start;
    }

    /** The part of the silence that can be the client's. */
    long own() {
        return length() - paused;
    }

    /** True if the burst brought at least this share of the ticks the stall lasted. */
    boolean brought(double share) {
        return ticks >= share * (length() / TICK_NANOS);
    }

    boolean handledOnTime() {
        return answers > 0 && onTime >= BlinkStalls.ON_TIME * answers;
    }

    String pausedNote() {
        return paused > 0 ? String.format(", server paused %.0fms of it", paused / 1e6) : "";
    }
}
