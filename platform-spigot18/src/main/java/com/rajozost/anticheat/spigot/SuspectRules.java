package com.rajozost.anticheat.spigot;

import org.bukkit.configuration.ConfigurationSection;

import java.util.concurrent.TimeUnit;

/** {@code mitigation.suspects} (immutable, replaced as a whole on reload): what a suspect's fights cost it. */
final class SuspectRules {

    static final SuspectRules DEFAULT = new SuspectRules(false, 2, 180L, 20, 15);

    final boolean enabled;
    /** Independent checks that must have confirmed the player ({@code core.punish.SuspectWindow}). */
    final int checks;
    final long windowNanos;
    /** What a suspect's hits on players do, as a share of their damage. */
    final double damage;
    /** How far a player's hit pushes a suspect sideways, as a share of the push. */
    final double knockback;

    SuspectRules(boolean enabled, int checks, long seconds, int lessDamage, int moreKnockback) {
        this.enabled = enabled;
        this.checks = clamp(checks, 1, 5);
        this.windowNanos = TimeUnit.SECONDS.toNanos(Math.max(1L, Math.min(3600L, seconds)));
        this.damage = 1.0D - clamp(lessDamage, 0, 90) / 100.0D;
        this.knockback = 1.0D + clamp(moreKnockback, 0, 100) / 100.0D;
    }

    static SuspectRules read(ConfigurationSection file) {
        return new SuspectRules(file.getBoolean("mitigation.suspects.enabled", false),
                file.getInt("mitigation.suspects.checks", 2), file.getLong("mitigation.suspects.seconds", 180L),
                file.getInt("mitigation.suspects.less-damage", 20),
                file.getInt("mitigation.suspects.more-knockback", 15));
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
