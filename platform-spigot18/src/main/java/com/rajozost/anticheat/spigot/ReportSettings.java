package com.rajozost.anticheat.spigot;

import org.bukkit.configuration.ConfigurationSection;

/** {@code report.*} in config.yml ({@code /cryon report}). Immutable. */
final class ReportSettings {

    static final ReportSettings DEFAULTS = new ReportSettings(true, 2, 2048, 300, 8000, 100, "", true);

    final boolean enabled;
    /** At least this many minutes before the report are kept (up to 1.5 times as much). */
    final int minutes;
    /** Memory bound of one reporter's buffer; when full, the window gets shorter instead. */
    final int maxKbPerPlayer;
    /** No new report from the same player this long after one was accepted. */
    final int cooldownSeconds;
    /** A gzipped report larger than this is kept on disk only (Discord takes 10 MB per file without boosts). */
    final int maxUploadKb;
    /** Oldest reports beyond this many are deleted from {@code reports/}. */
    final int maxFiles;
    /** Discord webhook or any https endpoint; empty: local disk only. A secret: never logged or shown. */
    final String uploadUrl;
    /** Blocks around reporters are written into the buffer (movement reports replay with their world). */
    final boolean blocks;

    ReportSettings(boolean enabled, int minutes, int maxKbPerPlayer, int cooldownSeconds, int maxUploadKb,
                   int maxFiles, String uploadUrl, boolean blocks) {
        this.enabled = enabled;
        this.minutes = clamp(minutes, 1, 10);
        this.maxKbPerPlayer = clamp(maxKbPerPlayer, 256, 16_384);
        this.cooldownSeconds = clamp(cooldownSeconds, 0, 86_400);
        this.maxUploadKb = clamp(maxUploadKb, 64, 100_000);
        this.maxFiles = clamp(maxFiles, 1, 100_000);
        this.uploadUrl = uploadUrl == null ? "" : uploadUrl.trim();
        this.blocks = blocks;
    }

    /** Only https: the URL carries its own secret and must never travel in clear text. */
    boolean uploads() {
        return uploadUrl.startsWith("https://");
    }

    /** A set URL that is not https (ignored; reports stay on disk). */
    boolean badUrl() {
        return !uploadUrl.isEmpty() && !uploads();
    }

    static ReportSettings read(ConfigurationSection file) {
        ReportSettings d = DEFAULTS;
        return new ReportSettings(file.getBoolean("report.enabled", d.enabled),
                file.getInt("report.minutes", d.minutes),
                file.getInt("report.max-kb-per-player", d.maxKbPerPlayer),
                file.getInt("report.cooldown-seconds", d.cooldownSeconds),
                file.getInt("report.max-upload-kb", d.maxUploadKb),
                file.getInt("report.max-files", d.maxFiles),
                file.getString("report.upload-url", d.uploadUrl),
                file.getBoolean("report.blocks", d.blocks));
    }

    /** Same buffer shape: a running recorder can stay. */
    boolean sameBuffer(ReportSettings o) {
        return o != null && minutes == o.minutes && maxKbPerPlayer == o.maxKbPerPlayer;
    }

    private static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : v > hi ? hi : v;
    }
}
