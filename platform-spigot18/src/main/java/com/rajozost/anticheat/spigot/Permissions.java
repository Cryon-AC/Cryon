package com.rajozost.anticheat.spigot;

/**
 * The plugin's permissions. The pre-Cryon names ({@code anticheat.admin}, {@code anticheat.alerts},
 * {@code anticheat.bypass}, {@code anticheat.lasthit}) stay in plugin.yml as hidden aliases: each grants its
 * {@code cryon.*} child, so ranks set up before the rename keep working. Code checks only the {@code cryon.*} names.
 */
public final class Permissions {

    /** Staff commands ({@code /cryon}, {@code /ac}) and the menu. */
    public static final String ADMIN = "cryon.admin";
    /** Alerts in chat. */
    public static final String ALERTS = "cryon.alerts";
    /** Never auto-banned or set back. */
    public static final String BYPASS = "cryon.bypass";
    /** A guard for KillAuraL's clone (the default of {@code guard-clone.guard-permissions}). */
    public static final String LASTHIT = "cryon.lasthit";
    /** {@code /cryon report} (testers). */
    public static final String REPORT = "cryon.report";

    private Permissions() {
    }
}
