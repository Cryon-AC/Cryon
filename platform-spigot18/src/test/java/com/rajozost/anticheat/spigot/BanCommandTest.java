package com.rajozost.anticheat.spigot;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BanCommandTest {

    @Test
    void anOwnCommandThatNeverRunsIsToldOf() {
        String own = "litebans:ban {player}";
        assertTrue(BanService.commandUnused(own, 15L, new long[0]));
        assertTrue(BanService.commandUnused(own, 0L, new long[]{60L, 1440L}));
        assertFalse(BanService.commandUnused(own, 0L, new long[0]));
        assertFalse(BanService.commandUnused(own, 15L, new long[]{60L, 0L}));
        assertFalse(BanService.commandUnused(ServerSettings.DEFAULT_BAN_COMMAND, 15L, new long[0]));
    }
}
