package com.rajozost.anticheat.spigot;

import org.bukkit.ChatColor;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** One guard being fought: how close it is to dying, and what each tested player did. Main thread. */
final class LastHitFight {

    /** The fight is over this long after the last hit on the guard. */
    static final long OVER_NANOS = 8_000_000_000L;
    /** A single hit counts up to this much toward {@link #weak}, so one critical does not bring the copies up early. */
    private static final double HARDEST = 10.0D;
    /** The guard must heal this far above the limit before the copies go down again. */
    private static final double HEALED = 2.0D;

    final UUID guard;
    final String guardName;
    long lastHit;
    private double hardestHit;
    private boolean weak;
    final Map<UUID, Result> results = new LinkedHashMap<>();

    LastHitFight(UUID guard, String guardName) {
        this.guard = guard;
        this.guardName = guardName;
    }

    /** What one player's copies in this fight saw. */
    static final class Result {
        final String name;
        boolean attacked;
        /** The copy stood behind the guard at some time. */
        boolean tested;
        int copyHits;
        int proven;
        int flags;
        /** Why no copy was shown, or null. */
        String problem;

        Result(String name) {
            this.name = name;
        }

        void hit(boolean isProven, int flagsNow) {
            copyHits++;
            proven += isProven ? 1 : 0;
            flags = Math.max(flags, flagsNow);
        }
    }

    Result of(UUID player, String name) {
        return results.computeIfAbsent(player, k -> new Result(name));
    }

    void hit(double damage, long now) {
        lastHit = now;
        hardestHit = Math.max(hardestHit, Math.min(HARDEST, damage));
    }

    boolean over(long now) {
        return now - lastHit > OVER_NANOS;
    }

    /** Whether the next hit may kill the guard at {@code health}, by the hits it took in this fight. */
    boolean weak(double health, double lowHealth) {
        double limit = Math.max(lowHealth, hardestHit);
        weak = health <= (weak ? limit + HEALED : limit);
        return weak;
    }

    /** The line of {@code r} in the summary staff gets when the guard is dead. */
    static String verdict(Result r) {
        if (r.flags > 0) {
            return word(ChatColor.RED, "KILLAURA") + "hit the hidden copy through the guard (" + r.proven + " of "
                    + r.copyHits + " hits proven)";
        }
        if (r.proven > 0) {
            return word(ChatColor.GOLD, "SUSPICIOUS") + "hit the hidden copy through the guard once; the next proven hit"
                    + " is a flag";
        }
        if (!r.tested) {
            return word(ChatColor.YELLOW, "NOT TESTED") + (r.problem != null ? r.problem
                    : "the guard died before the copy came up");
        }
        return word(ChatColor.GREEN, "CLEAN") + (r.copyHits == 0 ? "never went for the copy"
                : "only hit the copy where a normal player can");
    }

    static String word(ChatColor color, String word) {
        return color.toString() + ChatColor.BOLD + word + ChatColor.RESET + ChatColor.WHITE + " ";
    }
}
