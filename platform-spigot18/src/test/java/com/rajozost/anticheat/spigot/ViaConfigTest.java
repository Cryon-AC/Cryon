package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.version.ViaSettings;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ViaConfigTest {

    @TempDir
    File dir;

    @Test
    void missingFileOrKeysAreViaVersionsDefaults() throws Exception {
        assertEquals(ViaSettings.DEFAULTS, ViaConfig.read(new File(dir, "none.yml"), true));
        File file = new File(dir, "config.yml");
        Files.write(file.toPath(), "checkforupdates: true\n".getBytes(StandardCharsets.UTF_8));
        assertEquals(ViaSettings.DEFAULTS, ViaConfig.read(file, true));
    }

    @Test
    void readsTheOwnersChanges() throws Exception {
        File file = new File(dir, "config.yml");
        Files.write(file.toPath(), ("use-1_8-hitbox-margin: false\nchange-1_9-hitbox: true\n"
                + "shield-blocking: false\nfix-low-snow-collision: true\n").getBytes(StandardCharsets.UTF_8));
        int expected = (ViaSettings.DEFAULTS & ~ViaSettings.HITBOX_MARGIN & ~ViaSettings.SHIELD_BLOCKING)
                | ViaSettings.CHANGE_1_9_HITBOX | ViaSettings.LOW_SNOW_COLLISION;
        assertEquals(expected, ViaConfig.read(file, true));
    }

    @Test
    void noMarginBeforeViaVersionHasIt() {
        assertEquals(ViaSettings.DEFAULTS & ~ViaSettings.HITBOX_MARGIN, ViaConfig.read(new File(dir, "x.yml"), false));
    }
}
