package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.punish.BanWave;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class BanServiceTest {

    private static BanWave.Entry queued(String trigger, String rule) {
        return new BanWave.Entry(new UUID(1, 1), "Alice", trigger, 20, "", "", "", 0, 0L, "Cryon", rule);
    }

    @Test
    void aQueuedBanFallsWithTheSwitchThatMadeIt() {
        BanWave.Entry reach = queued("Reach", "ReachA");
        assertTrue(BanService.stands(reach, true, true));
        assertFalse(BanService.stands(reach, false, true), "auto-ban off");
        assertFalse(BanService.stands(reach, true, false), "rule off");
        assertTrue(BanService.stands(queued(BanWaveCommand.MANUAL, ""), false, true), "by hand");
    }

    @Test
    void aPardonNamesAPlayer() {
        assertEquals("Alice", BanListener.pardoned("/pardon Alice"));
        assertEquals("Alice", BanListener.pardoned("minecraft:pardon  Alice"));
        assertEquals("Alice", BanListener.pardoned("/UNBAN Alice wrong ban"));
        assertNull(BanListener.pardoned("/pardon"));
        assertNull(BanListener.pardoned("/pardon-ip 1"));
        assertNull(BanListener.pardoned("/"));
        assertNull(BanListener.pardoned(""));
    }
}
