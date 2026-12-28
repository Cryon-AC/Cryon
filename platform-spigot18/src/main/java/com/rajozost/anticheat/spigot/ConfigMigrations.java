package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.check.CheckType;
import org.bukkit.configuration.file.FileConfiguration;

import java.util.function.Consumer;

/**
 * One-time changes to an existing config.yml: rule ids that moved, defaults that changed after a release. Each runs once
 * per server ({@code migrations.*}), so an owner who changes a value back keeps it. Read those flags with an explicit
 * {@code false}: the shipped config.yml, where they are all true, is behind the owner's file as its defaults.
 */
final class ConfigMigrations {

    /** Set in config.yml once the one-time switch-off of KnockbackDisplace has run. */
    static final String DISPLACE_OFF_MIGRATION = "migrations.knockback-displace-off";

    /** Set in config.yml once PredictionA's mitigate (setback) has been switched on (it was off until 2026-12-04). */
    static final String PREDICTION_SETBACK_MIGRATION = "migrations.prediction-a-setback";

    /** Set in config.yml once both hit-cancelling mitigations have been switched on (off until 2026-12-16). */
    static final String CANCEL_HITS_MIGRATION = "migrations.cancel-hits-on";

    /** Set in config.yml once anti-esp names (on), equipment (off) and show-real-name-in-tab (gone) were migrated. */
    static final String ANTI_ESP_DEFAULTS_MIGRATION = "migrations.anti-esp-names-on";

    /** Set in config.yml once client-version.kick has been switched off (it was on from 2026-12-16 to 2026-12-26). */
    static final String VERSION_LET_IN_MIGRATION = "migrations.client-version-let-in";

    private static final String KICK_MESSAGE_PATH = "client-version.kick-message";

    /** Earlier defaults of client-version.kick-message. */
    private static final String[] OLD_KICK_MESSAGES = {
            "&cDenne server kr\u00e6ver Minecraft 1.8.9.", "&cThis server requires Minecraft 1.7.10 or 1.8.9.",
            "&cThis server only allows Minecraft 1.8.9 and 1.7.10.\n&7You joined with %version%. Switch version and join again."};

    /** The default {@code punishment.ban-command} before the rename. */
    static final String OLD_BAN_COMMAND = "ban {player} [AntiCheat] Unfair advantage ({check})";

    /**
     * Defaults changed after release ({check, key, old default}). Append only: each entry runs once
     * ({@link CheckFileValues#RETIRED_MIGRATION} counts them, and the shipped config.yml holds the length). config.yml leaves out what the owner did not change
     * ({@link CheckFileValues}), so a new default reaches those servers by itself; this list removes an old default
     * that a config.yml from before the short file (or the menu, which wrote every key until then) still holds.
     */
    static final Object[][] RETIRED_DEFAULTS = {
            // Reach/Hitbox 2026-12-04: exact model, two failed hits confirm, a failure is remembered ~100 hits.
            {CheckType.REACH_A, "threshold", 2.5D},
            {CheckType.REACH_A, "decay", 0.05D},
            {CheckType.REACH_B, "threshold", 2.5D},
            {CheckType.REACH_B, "decay", 0.05D},
            {CheckType.HITBOX_A, "threshold", 2.5D},
            {CheckType.HITBOX_A, "decay", 0.05D},
            {CheckType.HITBOX_B, "threshold", 2.5D},
            {CheckType.HITBOX_B, "decay", 0.05D},
            {"KeepSprintA", "margin", 0.02D},
            {"NoSlowA", "margin", 0.01D},
            {CheckType.FASTBREAK_A, "threshold", 2.5D},
            {CheckType.FASTBREAK_A, "decay", 0.25D},
            {CheckType.FASTBREAK_A, "margin", 0.05D},
            {"KnockbackDisplaceA", "margin", 40.0D},
            {CheckType.KNOCKBACK_DISPLACE_B, "margin", 40.0D},
            // The CriticalsC test jar (PR #22) wrote 0.15.
            {CheckType.CRITICALS_C, "margin", 0.15D},
            {"KnockbackDisplaceA", "alerts", true},
            {"KnockbackDisplaceA", "mitigate", true},
            {"KnockbackDisplaceA", "ban-vl", 20},
            {CheckType.KNOCKBACK_DISPLACE_B, "alerts", true},
            {CheckType.KNOCKBACK_DISPLACE_B, "mitigate", true},
            {CheckType.KNOCKBACK_DISPLACE_B, "ban-vl", 20},
            // KnockbackDisplaceC was off with A and B from 2026-11-17; a hand only turns by whole mouse steps, so C cannot
            // fail a legit hitflick (0 on every trace, the floats of hand flicks within 14 ulps of whole steps): on again.
            {CheckType.KNOCKBACK_DISPLACE_C, "enabled", false},
            // BlinkA flagged legit players on lossy connections (uplink TCP retransmission looks the same): log only.
            {"BlinkA", "alerts", true},
            {"BlinkA", "mitigate", true},
            {"BlinkA", "ban-vl", 20},
            // config.yml shipped 0.25 for these while the code default was 0.05 (found by RegistrationConsistencyTest).
            {CheckType.BADPACKETS_M, "decay", 0.25D},
            {CheckType.BADPACKETS_N, "decay", 0.25D},
            {CheckType.BADPACKETS_O, "decay", 0.25D},
            // config.yml shipped ban-weight 15 next to ban-vl 0 ("no ban yet"). BacktrackD was retired 2026-12-20: the
            // entry stays (the list is counted), its section goes with CheckFileValues.REMOVED_CHECKS.
            {"BacktrackD", "ban-weight", 15.0D},
            // AutoClickerH 2026-12-19: 5 blocks let alfa's light clicker pass in legit traces; now marked, 3 blocks.
            {CheckType.AUTOCLICKER_H, "margin", 5.0D},
            // ScaffoldE 2026-12-19: the first repeat of a cell is chance and no longer fails; same confirming click.
            {CheckType.SCAFFOLD_E, "threshold", 4.5D},
            // 2026-12-20: alert/log-only checks (STATUS) no longer cancel hits on a confirmed flag.
            {"AimA", "mitigate", true},
            {"AimB", "mitigate", true},
            {"AimC", "mitigate", true},
            {"AimD", "mitigate", true},
            {"AimE", "mitigate", true},
            {"AimF", "mitigate", true},
            {"AimG", "mitigate", true},
            {CheckType.AIM_H, "mitigate", true},
            {"AimI", "mitigate", true},
            {"AimJ", "mitigate", true},
            {"KillAuraF", "mitigate", true},
            {CheckType.AUTOCLICKER_D, "mitigate", true},
            {CheckType.BACKTRACK_E, "mitigate", true},
            {CheckType.REACH_C, "mitigate", true},
            {"KillAuraK", "mitigate", true},
            {CheckType.KILLAURA_L, "mitigate", true},
            // KillAuraG 2026-12-20 (review): a return within 5 degrees fails (closest legit return 11.6).
            {CheckType.KILLAURA_G, "margin", 2.0D},
            // Margin audit 2026-12-20: B like A at the vanilla 0.6; HitSelectA
            // one above the legit maximum 16.
            {"KeepSprintB", "margin", 0.02D},
            {CheckType.HITSELECT_A, "margin", 18.0D},
            // 2026-12-20: AutoFishB (the silent bait) on by default (the owner).
            {CheckType.AUTOFISH_B, "enabled", false},
            // ChestStealerC 2026-12-21: log only until legit traces of the fastest looting (16+ cps sweeps).
            {CheckType.CHESTSTEALER_C, "alerts", true},
            // BadPacketsA 2026-12-22: exact rule, a skipped answer is remembered ~3 minutes instead of 2 s.
            {CheckType.BADPACKETS_A, "decay", 0.05D},
            {CheckType.BADPACKETS_C, "decay", 0.05D},
            {CheckType.BADPACKETS_E, "decay", 0.05D},
            {CheckType.BADPACKETS_F, "decay", 0.05D},
            {CheckType.BADPACKETS_K, "decay", 0.05D},
            {CheckType.BADPACKETS_V, "decay", 0.05D},
            // Margin audit 2026-12-22 (docs/research/margin-audit-2026-12-22.md), human model included.
            {CheckType.AUTOCLICKER_C, "margin", 40.0D},
            // TickBase 2026-12-22: a skipped tick is proven with the line's own allowance, a failure is remembered longer.
            {CheckType.TICKBASE_A, "decay", 0.002D},
            {CheckType.TICKBASE_B, "decay", 0.002D},
            // AimH 2026-12-22: every judged turn takes from the buffer (long fights of legit hands added up).
            {CheckType.AIM_H, "threshold", 3.5D},
            {CheckType.AIM_H, "decay", 0.02D},
            // 2026-12-23: rules that judge a pattern or timing and are not proven on real traces only alert and log.
            {CheckType.KILLAURA_D, "mitigate", true},
            {CheckType.KILLAURA_G, "mitigate", true},
            {CheckType.KILLAURA_I, "mitigate", true},
            {CheckType.KILLAURA_M, "mitigate", true},
            {CheckType.INVENTORY_WALK_A, "mitigate", true},
            {CheckType.CRITICALS_C, "mitigate", true},
            {CheckType.CRITICALS_D, "mitigate", true},
            {CheckType.BADPACKETS_B, "mitigate", true},
            {CheckType.BLINK_G, "mitigate", true},
            {CheckType.PINGSPOOF_C, "mitigate", true},
            {CheckType.AUTOCLICKER_C, "mitigate", true},
            {CheckType.AUTOCLICKER_G, "mitigate", true},
            {CheckType.KILLAURA_D, "ban-vl", 20},
            {CheckType.KILLAURA_D, "ban-weight", 15.0D},
            {CheckType.INVENTORY_WALK_A, "ban-vl", 20},
            {CheckType.INVENTORY_WALK_A, "ban-weight", 15.0D},
            {CheckType.CRITICALS_C, "ban-vl", 20},
            {CheckType.CRITICALS_C, "ban-weight", 15.0D},
            {CheckType.CRITICALS_D, "ban-vl", 20},
            {CheckType.CRITICALS_D, "ban-weight", 15.0D},
            {CheckType.BADPACKETS_B, "ban-vl", 20},
            {CheckType.BADPACKETS_B, "ban-weight", 15.0D},
            {CheckType.AUTOCLICKER_C, "ban-vl", 20},
            {CheckType.AUTOCLICKER_C, "ban-weight", 15.0D},
            // CriticalsA and B removed 2026-12-24: BadPacketsL drops the hit instead.
            {CheckType.BADPACKETS_L, "mitigate", false},
            // Alert only since 2026-12-23: the ban rules an old preset had written for them.
            {CheckType.BLINK_G, "ban-vl", 20},
            {CheckType.BLINK_G, "ban-weight", 15.0D},
            {CheckType.PINGSPOOF_C, "ban-vl", 20},
            {CheckType.PINGSPOOF_C, "ban-weight", 15.0D},
            // 2026-12-25: exact rules of the sword block; most blocks of a crit fight prove nothing, so a failure stays.
            {CheckType.KILLAURA_E, "decay", 0.05D},
            {CheckType.AUTOBLOCK_A, "decay", 0.05D},
            {CheckType.AUTOBLOCK_B, "decay", 0.05D},
            {CheckType.BADPACKETS_G, "decay", 0.05D},
            // 2026-12-26: 1.9+ clients may join by default, so a newer version is no longer worth an alert.
            {CheckType.CLIENT_E, "alerts", true},
            // 2026-12-26: the hold is measured to the last tick before the answer, without the frame it waited for.
            {CheckType.PINGSPOOF_D, "margin", 100.0D},
            // Built anew 2026-12-27: on, but it does nothing until staff chooses a player (last-hit.players).
            {CheckType.KILLAURA_L, "enabled", false},
            // 2026-12-28: two fingers in even turns at 18 clicks a second are as even as the old limit allowed.
            {CheckType.AUTOCLICKER_D, "margin", 0.83D},
    };

    private ConfigMigrations() {
    }

    /** True if {@code file} was changed and must be saved. */
    static boolean run(FileConfiguration file, Consumer<String> log) {
        boolean migrated = CheckFileValues.moveOldIds(file, log::accept);
        if (!file.getBoolean(DISPLACE_OFF_MIGRATION, false)) {
            // Once: KnockbackDisplace is off until it works properly live (the owner, 2026-11-17). Only once, so an owner
            // who turns one on again keeps it on.
            for (CheckType type : new CheckType[]{CheckType.KNOCKBACK_DISPLACE_B,
                    CheckType.KNOCKBACK_DISPLACE_C}) {
                String path = CheckFileValues.path(type, "enabled");
                if (file.isSet(path) && file.getBoolean(path)) {
                    file.set(path, false);
                    log.accept("config.yml: " + path + " set to false (KnockbackDisplace is off for now)");
                }
            }
            file.set(DISPLACE_OFF_MIGRATION, true);
            migrated = true;
        }
        // PredictionA's setback was off until legit traces with blocks had measured the check; once, it goes on.
        if (!file.getBoolean(PREDICTION_SETBACK_MIGRATION, false)) {
            String path = CheckFileValues.path(CheckType.PREDICTION_A, "mitigate");
            if (file.isSet(path) && !file.getBoolean(path)) {
                file.set(path, true);
                log.accept("config.yml: " + path + " was the old default false, now true");
            }
            file.set(PREDICTION_SETBACK_MIGRATION, true);
            migrated = true;
        }
        if (CheckFileValues.migrate(file, RETIRED_DEFAULTS, log::accept)) {
            migrated = true;
        }
        // An old default kick message becomes the new one (which names the version the client joined with).
        for (String old : OLD_KICK_MESSAGES) {
            if (old.equals(file.getString(KICK_MESSAGE_PATH))) {
                file.set(KICK_MESSAGE_PATH, VersionGate.DEFAULT_MESSAGE);
                migrated = true;
                log.accept("config.yml: " + KICK_MESSAGE_PATH + " was an old default, now the new one");
            }
        }
        // The defaults from before the rename name the plugin Cryon; an owner's own text stays.
        if (OLD_BAN_COMMAND.equals(file.getString("punishment.ban-command"))) {
            file.set("punishment.ban-command", ServerSettings.DEFAULT_BAN_COMMAND);
            migrated = true;
            log.accept("config.yml: punishment.ban-command was the old default, now " + ServerSettings.DEFAULT_BAN_COMMAND);
        }
        // 1.9+ clients were kicked by default from 2026-12-16 to 2026-12-26; once, the old default true becomes false, so
        // an owner who sets it true again afterwards keeps it.
        if (!file.getBoolean(VERSION_LET_IN_MIGRATION, false)) {
            if (file.getBoolean("client-version.kick")) {
                file.set("client-version.kick", false);
                log.accept("config.yml: client-version.kick was the old default true, now false"
                        + " (1.9+ clients may join; set it to true to keep them out)");
            }
            file.set("migrations.client-version-kick", null);
            file.set(VERSION_LET_IN_MIGRATION, true);
            migrated = true;
        }
        // The owner, 2026-11-17: impossible and lagged hits are dropped by default. Once, so an owner who turns one off
        // again keeps it off.
        if (!file.getBoolean(CANCEL_HITS_MIGRATION, false)) {
            for (String path : new String[]{"mitigation.cancel-impossible-hits", "mitigation.cancel-lagged-hits"}) {
                if (file.isSet(path) && !file.getBoolean(path)) {
                    file.set(path, true);
                    log.accept("config.yml: " + path + " was the old default false, now true");
                }
            }
            file.set(CANCEL_HITS_MIGRATION, true);
            migrated = true;
        }
        // Staff no longer see how sure Cryon is about a player (2026-12-27), so nothing tells them that it rose.
        if (file.isSet("rating.alerts")) {
            file.set("rating.alerts", null);
            migrated = true;
            log.accept("config.yml: rating.alerts removed (the cheat rating is no longer shown)");
        }
        // The owner, 2026-12-20: names (the shared fake name) on and equipment off by default; show-real-name-in-tab
        // is gone (the real name is always in the tab list now). Once, so an owner who switches them back keeps that.
        if (!file.getBoolean(ANTI_ESP_DEFAULTS_MIGRATION, false)) {
            if (file.isSet("anti-esp.names") && !file.getBoolean("anti-esp.names")) {
                file.set("anti-esp.names", true);
                log.accept("config.yml: anti-esp.names was the old default false, now true");
            }
            if (file.isSet("anti-esp.equipment") && file.getBoolean("anti-esp.equipment")) {
                file.set("anti-esp.equipment", false);
                log.accept("config.yml: anti-esp.equipment was the old default true, now false");
            }
            if (file.isSet("anti-esp.show-real-name-in-tab")) {
                file.set("anti-esp.show-real-name-in-tab", null);
                log.accept("config.yml: anti-esp.show-real-name-in-tab removed (real names are always in tab)");
            }
            file.set(ANTI_ESP_DEFAULTS_MIGRATION, true);
            migrated = true;
        }
        return migrated;
    }
}
