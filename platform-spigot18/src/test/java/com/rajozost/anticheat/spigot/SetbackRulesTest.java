package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.check.CheckType;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

class SetbackRulesTest {

    /**
     * The resync's chunk split: around any block, also at chunk corners, on negative coordinates and at the world's
     * floor and top, the columns {@code (b - 1) >> 4 .. (b + 1) >> 4} hold exactly the 3x3x3 (clipped to 0..255),
     * each cell once and in its own chunk, in at most 4 packets.
     */
    @Test
    void resyncCellsSplitThe3x3x3ByChunkColumn() {
        int[] coords = {-33, -32, -31, -17, -16, -15, -1, 0, 1, 14, 15, 16, 17, 31, 32, 1_000_000};
        int[] heights = {0, 1, 4, 128, 254, 255};
        int[] xyz = new int[3 * SetbackRules.MAX_RESYNC_CELLS];
        for (int bx : coords) {
            for (int bz : coords) {
                for (int by : heights) {
                    java.util.Set<String> seen = new java.util.HashSet<>();
                    int chunks = 0;
                    for (int chunkX = (bx - 1) >> 4; chunkX <= (bx + 1) >> 4; chunkX++) {
                        for (int chunkZ = (bz - 1) >> 4; chunkZ <= (bz + 1) >> 4; chunkZ++) {
                            int n = SetbackRules.resyncCells(bx, by, bz, chunkX, chunkZ, xyz);
                            assertTrue(n > 0, "an empty column " + chunkX + "," + chunkZ);
                            chunks++;
                            for (int i = 0; i < n; i++) {
                                int x = xyz[3 * i];
                                int y = xyz[3 * i + 1];
                                int z = xyz[3 * i + 2];
                                assertEquals(chunkX, x >> 4);
                                assertEquals(chunkZ, z >> 4);
                                assertTrue(Math.abs(x - bx) <= 1 && Math.abs(z - bz) <= 1 && Math.abs(y - by) <= 1);
                                assertTrue(y >= 0 && y <= 255);
                                assertTrue(seen.add(x + "," + y + "," + z), "twice: " + x + "," + y + "," + z);
                            }
                        }
                    }
                    int layers = Math.min(255, by + 1) - Math.max(0, by - 1) + 1;
                    assertEquals(9 * layers, seen.size(), bx + "," + by + "," + bz);
                    assertTrue(chunks >= 1 && chunks <= 4);
                }
            }
        }
    }

    @Test
    void shippedConfigGivesTheDefaults() throws Exception {
        YamlConfiguration file = new YamlConfiguration();
        try (Reader in = new InputStreamReader(SetbackRulesTest.class.getResourceAsStream("/config.yml"),
                StandardCharsets.UTF_8)) {
            file.load(in);
        }
        SetbackRules r = SetbackRules.read(file);
        assertEquals(SetbackRules.DEFAULT_MAX_UNANSWERED, r.maxUnanswered);
        assertEquals(SetbackRules.DEFAULT.windowNanos, r.windowNanos);
        assertTrue(r.resyncBlocks);
        assertTrue(r.keepRotation);
    }

    @Test
    void valuesAreClamped() {
        YamlConfiguration file = new YamlConfiguration();
        file.set("mitigation.setback-loop.max-unanswered", 500);
        file.set("mitigation.setback-loop.window-seconds", -3);
        file.set("mitigation.setback-resync-blocks", false);
        file.set("mitigation.setback-keep-rotation", false);
        SetbackRules r = SetbackRules.read(file);
        assertEquals(32, r.maxUnanswered);
        assertEquals(0L, r.windowNanos);
        assertFalse(r.resyncBlocks);
        assertFalse(r.keepRotation);
        file.set("mitigation.setback-loop.max-unanswered", 0);
        assertEquals(1, SetbackRules.read(file).maxUnanswered);
    }

    /**
     * Who sets back when: by default (setback-vl 1) every confirmed violation, PredictionA with first-fail on every
     * failure, Blink on every failure; with an owner's setback-vl of 3, all three only from the third confirmed one
     * (first-fail and Blink's every-failure give way to it), and never with mitigation off.
     */
    @Test
    void setbackVlDecidesTheUsualSetbackAndTheBlinkSetback() {
        Punishments p = Punishments.defaults();
        assertTrue(p.setsBack(CheckType.SPEED_A, true, 0, true));
        assertFalse(p.setsBack(CheckType.SPEED_A, false, 5, true));
        assertTrue(p.setsBack(CheckType.PREDICTION_A, false, 0, true));
        assertFalse(p.setsBack(CheckType.PREDICTION_A, false, 0, false));
        assertTrue(p.blinkSetsBack(CheckType.BLINK_C, false, 0));
        Punishments q = p.withSetbackVl(CheckType.SPEED_A, 3).withSetbackVl(CheckType.PREDICTION_A, 3)
                .withSetbackVl(CheckType.BLINK_C, 3);
        for (CheckType t : new CheckType[] {CheckType.SPEED_A, CheckType.PREDICTION_A}) {
            assertFalse(q.setsBack(t, false, 0, true), t + " unconfirmed");
            assertFalse(q.setsBack(t, true, 0, true), t + " 1st");
            assertFalse(q.setsBack(t, true, 1, true), t + " 2nd");
            assertTrue(q.setsBack(t, true, 2, true), t + " 3rd");
            assertTrue(q.setsBack(t, true, 7, true), t + " 8th");
        }
        assertFalse(q.blinkSetsBack(CheckType.BLINK_C, false, 4));
        assertFalse(q.blinkSetsBack(CheckType.BLINK_C, true, 1));
        assertTrue(q.blinkSetsBack(CheckType.BLINK_C, true, 2));
        Punishments off = p.withMitigate(CheckType.SPEED_A, false).withMitigate(CheckType.PREDICTION_A, false)
                .withMitigate(CheckType.BLINK_C, false);
        assertFalse(off.setsBack(CheckType.SPEED_A, true, 9, true));
        assertFalse(off.setsBack(CheckType.PREDICTION_A, true, 9, true));
        assertFalse(off.blinkSetsBack(CheckType.BLINK_C, true, 9));
    }

    @Test
    void setbackVlDefaultsToTheFirstConfirmedViolation() {
        Punishments p = Punishments.defaults();
        assertEquals(1, p.setbackVl(CheckType.SPEED_A));
        assertEquals(1, CheckFileValues.defaultValue(CheckType.SPEED_A, "setback-vl"));
        Punishments q = p.withSetbackVl(CheckType.SPEED_A, 3).withMitigate(CheckType.SPEED_A, false);
        assertEquals(3, q.setbackVl(CheckType.SPEED_A));
        assertFalse(q.mitigate(CheckType.SPEED_A));
        assertEquals(1, q.withSetbackVl(CheckType.FLY_A, -2).setbackVl(CheckType.FLY_A));
        assertEquals(1, p.setbackVl(CheckType.SPEED_A));
    }

    /**
     * The safe position's "a movement check failed lately": a player who never failed has not failed lately, whatever
     * {@code System.nanoTime()} reads (the old {@code now - Long.MIN_VALUE < window} overflowed to a negative number
     * for every positive clock, so a player failing from its first tick never got a safe position and was never set
     * back by the checks that use it).
     */
    @Test
    void neverFailedIsNotFailedLately() {
        long second = 1_000_000_000L;
        long[] clocks = {1L, 123_456_789_000L, Long.MAX_VALUE / 2, Long.MAX_VALUE, 0L, -5L * second};
        for (long now : clocks) {
            assertTrue(now - Long.MIN_VALUE < second || now < 0, "the old test was broken for " + now);
            assertFalse(SetbackRules.failedWithin(Long.MIN_VALUE, now, second), "never failed, at " + now);
            assertTrue(SetbackRules.failedWithin(now, now, second));
            assertTrue(SetbackRules.failedWithin(now - second + 1, now, second));
            assertFalse(SetbackRules.failedWithin(now - second, now, second));
        }
    }

    /**
     * Only a place the server chose becomes the safe position: not its own corrections and our setbacks (both
     * {@code UNKNOWN}), every other cause.
     */
    @Test
    void onlyTeleportsWithACauseSeedTheSafePosition() {
        for (org.bukkit.event.player.PlayerTeleportEvent.TeleportCause c
                : org.bukkit.event.player.PlayerTeleportEvent.TeleportCause.values()) {
            assertEquals(c != org.bukkit.event.player.PlayerTeleportEvent.TeleportCause.UNKNOWN,
                    SetbackRules.placesSafely(c), c.name());
        }
        assertFalse(SetbackRules.placesSafely(null));
    }
}
