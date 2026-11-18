package com.rajozost.anticheat.spigot;

import org.bukkit.configuration.ConfigurationSection;

/** {@code replay.*} in config.yml: when auto-replay saves a trace, how much, and how long it is kept. Immutable. */
final class ReplaySettings {

    static final ReplaySettings DEFAULTS = new ReplaySettings(true, 50, 20, 10, 60, 200, 14, 512);

    final boolean enabled;
    /** A confirmed violation saves a replay when the player's cheat rating is at least this (percent). */
    final int minRating;
    /** At least this much before the trigger is kept (up to 1.5 times as much, see {@code ReplayRecorder}). */
    final int beforeSeconds;
    final int afterSeconds;
    /** No new replay for the same player this long after one was saved. */
    final int cooldownSeconds;
    /** Oldest replays beyond this many are deleted ({@code replays/gemt/} is never touched). */
    final int maxFiles;
    final int maxAgeDays;
    /** Memory bound of one player's rolling buffer. */
    final int maxKbPerPlayer;

    ReplaySettings(boolean enabled, int minRating, int beforeSeconds, int afterSeconds, int cooldownSeconds,
                   int maxFiles, int maxAgeDays, int maxKbPerPlayer) {
        this.enabled = enabled;
        this.minRating = clamp(minRating, 0, 100);
        this.beforeSeconds = clamp(beforeSeconds, 2, 120);
        this.afterSeconds = clamp(afterSeconds, 0, 60);
        this.cooldownSeconds = clamp(cooldownSeconds, 0, 3600);
        this.maxFiles = clamp(maxFiles, 1, 100_000);
        this.maxAgeDays = clamp(maxAgeDays, 0, 3650);
        this.maxKbPerPlayer = clamp(maxKbPerPlayer, 64, 16_384);
    }

    static ReplaySettings read(ConfigurationSection file) {
        ReplaySettings d = DEFAULTS;
        return new ReplaySettings(file.getBoolean("replay.enabled", d.enabled),
                file.getInt("replay.min-rating", d.minRating),
                file.getInt("replay.before-seconds", d.beforeSeconds),
                file.getInt("replay.after-seconds", d.afterSeconds),
                file.getInt("replay.cooldown-seconds", d.cooldownSeconds),
                file.getInt("replay.max-files", d.maxFiles),
                file.getInt("replay.max-age-days", d.maxAgeDays),
                file.getInt("replay.max-kb-per-player", d.maxKbPerPlayer));
    }

    ReplaySettings withEnabled(boolean value) {
        return new ReplaySettings(value, minRating, beforeSeconds, afterSeconds, cooldownSeconds, maxFiles,
                maxAgeDays, maxKbPerPlayer);
    }

    private static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : v > hi ? hi : v;
    }
}
