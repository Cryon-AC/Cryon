package com.rajozost.anticheat.core.check;

import java.util.UUID;

/** One raised violation, with the evidence that raised it. Immutable; safe to hand to other threads. */
public final class Violation {

    public final CheckType check;
    public final UUID player;
    public final String playerName;
    /** Violations of this check by this player so far this session, including this one. */
    public final int count;
    public final double buffer;
    /** How far beyond the limit the attack was (blocks of distance or of hitbox expansion). */
    public final double magnitude;
    /** Human-readable evidence for the failed attack. */
    public final String detail;
    /** Median transaction round trip at the time, or -1 if unknown. */
    public final long pingNanos;

    public Violation(CheckType check, UUID player, String playerName, int count, double buffer, double magnitude,
                     String detail, long pingNanos) {
        this.check = check;
        this.player = player;
        this.playerName = playerName;
        this.count = count;
        this.buffer = buffer;
        this.magnitude = magnitude;
        this.detail = detail;
        this.pingNanos = pingNanos;
    }

    @Override
    public String toString() {
        return String.format("%s failed %s x%d (%s, buffer %.2f, ping %s)", playerName, check.id(), count, detail,
                buffer, pingNanos < 0 ? "-" : String.format("%.0fms", pingNanos / 1e6));
    }
}
