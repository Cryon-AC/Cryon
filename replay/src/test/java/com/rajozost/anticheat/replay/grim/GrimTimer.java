// Copyright (C) GrimAC contributors (https://github.com/GrimAnticheat/Grim), GPL-3.0
package com.rajozost.anticheat.replay.grim;

/**
 * GrimAC's {@code Timer} (TimerA), {@code TimerLimit} and {@code NegativeTimer}, ported to the trace's events
 * (benchmark only). One class, three variants, as in Grim where both subclass {@code Timer}:
 * <ul>
 *   <li>Every tick packet (a flying packet that is not a teleport answer) adds 50 ms to the balance; a balance ahead
 *   of real time flags and is paid back one tick. The balance may not fall more than {@code drift} (120 ms) behind the
 *   clock proven by the first transaction answer after a movement.</li>
 *   <li>{@code TimerLimit}: the same, but the clock it may fall behind is at most 1000 ms old (Grim's stall exemption,
 *   a stalled Grim process, never applies to a replay).</li>
 *   <li>{@code NegativeTimer} (experimental, off in Grim's default config): the balance starts at real time + 1200 ms
 *   and is reset there whenever a movement without position (0.03) was seen in the last 2 ticks or the movement was
 *   not predicted (teleport); it flags once the balance falls 1200 ms behind the proven clock.</li>
 * </ul>
 */
final class GrimTimer {

    enum Kind { TIMER, LIMIT, NEGATIVE }

    private static final long TICK = 50_000_000L;

    private final GrimReference grim;
    private final Kind kind;
    private final String name;
    private final long clockDrift;
    private final long limitAbuseOverPing = 1_000_000_000L;
    private long timerBalanceRealTime;
    private long knownPlayerClockTime;
    private long lastMovementPlayerClock;
    private boolean hasGottenMovementAfterTransaction;
    private boolean started;

    GrimTimer(GrimReference grim, Kind kind) {
        this.grim = grim;
        this.kind = kind;
        this.name = kind == Kind.TIMER ? "Timer" : kind == Kind.LIMIT ? "TimerLimit" : "NegativeTimer";
        this.clockDrift = kind == Kind.NEGATIVE ? 1_200_000_000L : 120_000_000L;
    }

    private void start(long now) {
        if (!started) {
            started = true;
            knownPlayerClockTime = now - 60_000_000_000L;
            lastMovementPlayerClock = now - 60_000_000_000L;
            // NegativeTimer's constructor runs before its config is read: drift 0 there. Grim's balance starts at 0, on a
            // server's nanoTime long past and raised to the clock at the first tick; a trace's own clock can start at 0,
            // where the same 0 would be a balance with no drift left.
            timerBalanceRealTime = kind == Kind.NEGATIVE ? now : lastMovementPlayerClock - clockDrift;
        }
    }

    /** {@code onPrePredictionPacketReceive} for a transaction answer (after the answer was handled). */
    void onTransaction(long now) {
        start(now);
        if (hasGottenMovementAfterTransaction) {
            knownPlayerClockTime = lastMovementPlayerClock;
            lastMovementPlayerClock = grim.playerClockAtLeast(now);
            hasGottenMovementAfterTransaction = false;
        }
    }

    /** NegativeTimer's {@code onPredictionComplete}, before the packet listeners (a position packet only). */
    void onPredictionComplete(long now, boolean checked) {
        if (kind != Kind.NEGATIVE) {
            return;
        }
        start(now);
        if (grim.pointThreeSince(2) || !checked) {
            timerBalanceRealTime = now + clockDrift;
        }
        if (timerBalanceRealTime < lastMovementPlayerClock - clockDrift) {
            int lostMs = (int) ((now - timerBalanceRealTime) / 1_000_000L);
            grim.flag(now, name, "-" + lostMs + "ms");
            timerBalanceRealTime += TICK;
        }
    }

    /**
     * A tick packet. {@code cancelled}: an earlier timer already cancelled it ({@code TimerLimit} then does not flag).
     * Returns true when this check flagged (Timer then cancels the packet: Grim drops it before the movement is handled).
     */
    boolean onTick(long now, boolean cancelled) {
        start(now);
        hasGottenMovementAfterTransaction = true;
        timerBalanceRealTime += TICK;
        if (kind == Kind.NEGATIVE) {
            return false; // NegativeTimer's doCheck does nothing: its prediction listener judges.
        }
        boolean flagged = false;
        if (timerBalanceRealTime > now) {
            if (!cancelled) {
                grim.flag(now, name, "");
                flagged = true;
            }
            timerBalanceRealTime -= TICK;
        }
        long playerClock = lastMovementPlayerClock;
        if (kind == Kind.LIMIT && now - playerClock > limitAbuseOverPing) {
            playerClock = now - limitAbuseOverPing;
        }
        timerBalanceRealTime = Math.max(timerBalanceRealTime, playerClock - clockDrift);
        return flagged;
    }
}
