package com.rajozost.anticheat.core.check;

import java.util.UUID;

/**
 * One failed attack, with its evidence. Raised for every failed attack; {@link #confirmed} says whether the check's
 * buffer reached its threshold (only confirmed violations may ever lead to punishment). Immutable; safe to hand to
 * other threads.
 */
public final class Violation {

    public final CheckType check;
    public final UUID player;
    public final String playerName;
    /** Failed attacks of this check by this player so far this session, including this one. */
    public final int count;
    /** True if the buffer is at or above the threshold: repeated, not a single failed attack. */
    public final boolean confirmed;
    public final double buffer;
    /** How far beyond the limit the attack was (blocks of distance or of hitbox expansion). */
    public final double magnitude;
    /** Human-readable evidence for the failed attack. */
    public final String detail;
    /** Median transaction round trip at the time, or -1 if unknown. */
    public final long pingNanos;
    /** False if the check only reports this failure: no setback, whatever the check's mitigation says. */
    public final boolean setsBack;

    public Violation(CheckType check, UUID player, String playerName, int count, boolean confirmed, double buffer,
                     double magnitude, String detail, long pingNanos) {
        this(check, player, playerName, count, confirmed, buffer, magnitude, detail, pingNanos, true);
    }

    public Violation(CheckType check, UUID player, String playerName, int count, boolean confirmed, double buffer,
                     double magnitude, String detail, long pingNanos, boolean setsBack) {
        this.check = check;
        this.player = player;
        this.playerName = playerName;
        this.count = count;
        this.confirmed = confirmed;
        this.buffer = buffer;
        this.magnitude = magnitude;
        this.detail = detail;
        this.pingNanos = pingNanos;
        this.setsBack = setsBack;
    }

    @Override
    public String toString() {
        return String.format("%s failed %s x%d%s (%s, buffer %.2f, ping %s)", playerName, Check.label(check), count,
                confirmed ? " confirmed" : "", detail, buffer, pingNanos < 0 ? "-" : String.format("%.0fms", pingNanos / 1e6));
    }
}
