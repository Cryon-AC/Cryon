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
    }

    @Test
    void valuesAreClamped() {
        YamlConfiguration file = new YamlConfiguration();
        file.set("mitigation.setback-loop.max-unanswered", 500);
        file.set("mitigation.setback-loop.window-seconds", -3);
        file.set("mitigation.setback-resync-blocks", false);
        SetbackRules r = SetbackRules.read(file);
        assertEquals(32, r.maxUnanswered);
        assertEquals(0L, r.windowNanos);
        assertFalse(r.resyncBlocks);
        file.set("mitigation.setback-loop.max-unanswered", 0);
        assertEquals(1, SetbackRules.read(file).maxUnanswered);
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
}
