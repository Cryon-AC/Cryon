package com.rajozost.anticheat.spigot;

import org.bukkit.configuration.ConfigurationSection;

import java.util.Collections;
import java.util.List;

/** {@code last-hit} in config.yml. */
final class LastHitSettings {

    /** Who is shown a copy of a guard: every player in the fight, or only those staff chose. */
    final boolean everyone;
    final List<String> guardPermissions;
    /** Health at which a guard is about to die; a guard hit harder than this is so sooner ({@link LastHitFight}). */
    final double lowHealth;
    final int maxCopies;
    final boolean staffMessages;

    LastHitSettings(ConfigurationSection config) {
        everyone = "everyone".equalsIgnoreCase(config.getString("last-hit.players", "chosen"));
        List<String> guards = config.getStringList("last-hit.guard-permissions");
        guardPermissions = guards.isEmpty() ? Collections.singletonList(Permissions.LASTHIT) : guards;
        lowHealth = Math.max(0.5D, config.getDouble("last-hit.low-health", 4.0D));
        maxCopies = Math.max(1, config.getInt("last-hit.max-copies", 32));
        staffMessages = config.getBoolean("last-hit.staff-messages", true);
    }
}
