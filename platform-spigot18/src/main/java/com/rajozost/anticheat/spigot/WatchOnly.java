package com.rajozost.anticheat.spigot;

import java.util.UUID;
import java.util.function.BooleanSupplier;

/**
 * {@code watch-only}: Cryon flags, alerts and logs, and does nothing to any player. Everything it does to one asks here
 * right before ({@link #allows}); {@code WatchOnlyGuardTest} holds the code to that. What only prepares or tests a player
 * (probes, baits, the last-hit trap, anti-ESP, the sword and item fixes) is off while it is on ({@link #on}).
 */
public final class WatchOnly {

    /** What Cryon does to a player, as {@code /cryon watch} counts it. */
    enum Act {
        BAN("ban", "bans"),
        KICK("kick", "kicks"),
        SETBACK("setback", "setbacks"),
        HIT("refused hit", "refused hits"),
        TICK("dropped extra move", "dropped extra moves"),
        FALL("time fall damage given back", "times fall damage given back"),
        PACKET("dropped crash packet", "dropped crash packets");

        final String one;
        final String many;

        Act(String one, String many) {
            this.one = one;
            this.many = many;
        }
    }

    private final WatchReport report = new WatchReport();
    private final BooleanSupplier on;

    WatchOnly(BooleanSupplier on) {
        this.on = on;
    }

    /** Any thread. */
    public boolean on() {
        return on.getAsBoolean();
    }

    /** What Cryon would have done since it was turned on ({@code 3 setbacks, 1 refused hit}), empty if nothing. */
    public String wouldHaveDone() {
        return report.totals();
    }

    /**
     * Any thread, right before Cryon does {@code act} to a player: whether it may. In watch-only mode never, and it counts
     * as something Cryon would have done. {@code player} is null for a connection that is not a player yet.
     */
    boolean allows(Act act, UUID player, String name) {
        if (!on()) {
            return true;
        }
        report.count(act, player, name, System.currentTimeMillis());
        return false;
    }

    boolean allows(Act act, Session session) {
        return !on() || allows(act, session.context().uuid(), session.context().name());
    }

    WatchReport report() {
        return report;
    }
}
