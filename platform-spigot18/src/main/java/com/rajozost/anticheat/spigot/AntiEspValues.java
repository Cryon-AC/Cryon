package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.shield.BehindWalls;
import com.rajozost.anticheat.core.shield.ShieldOption;
import com.rajozost.anticheat.core.shield.ShieldSettings;
import org.bukkit.configuration.file.FileConfiguration;

import java.util.logging.Logger;

/** The {@code anti-esp} section of {@code config.yml}; a value nobody can mean is its default, with a warning. */
final class AntiEspValues {

    private AntiEspValues() {
    }

    static ShieldSettings read(FileConfiguration values, Logger log) {
        ShieldSettings shield = ShieldSettings.defaults();
        for (ShieldOption option : ShieldOption.values()) {
            shield = shield.with(option, values.getBoolean("anti-esp." + option.key(), option.defaultValue()));
        }
        shield = shield.withBehindWalls(behindWalls(values, log));
        String fakeName = values.getString("anti-esp.fake-name", ShieldSettings.DEFAULT_FAKE_NAME);
        shield = shield.withFakeName(fakeName);
        if (!shield.fakeName().equals(fakeName)) {
            log.warning("anti-esp.fake-name '" + fakeName + "' is not a valid player name (1-16 of"
                    + " A-Z, a-z, 0-9, _); using " + shield.fakeName());
        }
        return shield;
    }

    private static BehindWalls behindWalls(FileConfiguration values, Logger log) {
        Object value = values.get("anti-esp." + BehindWalls.KEY, BehindWalls.DEFAULT.key());
        BehindWalls known = BehindWalls.of(value);
        if (known != null) {
            return known;
        }
        log.warning("anti-esp." + BehindWalls.KEY + " '" + value + "' is not off, sneaking or all; using "
                + BehindWalls.DEFAULT.key());
        return BehindWalls.DEFAULT;
    }
}
