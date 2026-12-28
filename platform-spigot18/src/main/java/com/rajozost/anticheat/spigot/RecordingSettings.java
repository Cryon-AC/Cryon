package com.rajozost.anticheat.spigot;

import org.bukkit.configuration.ConfigurationSection;

/** {@code recording.*} in config.yml: whether every player is recorded all the time, and how much is kept. Immutable. */
final class RecordingSettings {

    static final RecordingSettings DEFAULTS = new RecordingSettings(false, 2048, 14, 60);

    final boolean enabled;
    /** The folder never holds more than this: the oldest recordings are deleted first. */
    final int maxDiskMb;
    /** Older recordings are deleted (0 = only the disk limit counts). */
    final int maxAgeDays;
    /** A session longer than this is split into more files. */
    final int fileMinutes;

    RecordingSettings(boolean enabled, int maxDiskMb, int maxAgeDays, int fileMinutes) {
        this.enabled = enabled;
        this.maxDiskMb = clamp(maxDiskMb, 50, 1_000_000);
        this.maxAgeDays = clamp(maxAgeDays, 0, 3650);
        this.fileMinutes = clamp(fileMinutes, 5, 360);
    }

    static RecordingSettings read(ConfigurationSection file) {
        RecordingSettings d = DEFAULTS;
        return new RecordingSettings(file.getBoolean("recording.enabled", d.enabled),
                file.getInt("recording.max-disk-mb", d.maxDiskMb),
                file.getInt("recording.max-age-days", d.maxAgeDays),
                file.getInt("recording.file-minutes", d.fileMinutes));
    }

    RecordingSettings withEnabled(boolean value) {
        return new RecordingSettings(value, maxDiskMb, maxAgeDays, fileMinutes);
    }

    private static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : v > hi ? hi : v;
    }
}
