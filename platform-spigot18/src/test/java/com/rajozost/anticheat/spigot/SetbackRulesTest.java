package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.check.Mitigation;
import com.rajozost.anticheat.core.check.CheckType;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import org.bukkit.Location;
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
        assertTrue(p.setsBack(CheckType.INVENTORY_WALK_A, true, 0, true));
        assertFalse(p.setsBack(CheckType.INVENTORY_WALK_A, false, 5, true));
        assertTrue(p.setsBack(CheckType.PREDICTION_A, false, 0, true));
        assertFalse(p.setsBack(CheckType.PREDICTION_A, false, 0, false));
        assertTrue(p.blinkSetsBack(CheckType.BLINK_D, false, 0));
        Punishments q = p.withSetbackVl(CheckType.INVENTORY_WALK_A, 3).withSetbackVl(CheckType.PREDICTION_A, 3)
                .withSetbackVl(CheckType.BLINK_D, 3);
        for (CheckType t : new CheckType[] {CheckType.INVENTORY_WALK_A, CheckType.PREDICTION_A}) {
            assertFalse(q.setsBack(t, false, 0, true), t + " unconfirmed");
            assertFalse(q.setsBack(t, true, 0, true), t + " 1st");
            assertFalse(q.setsBack(t, true, 1, true), t + " 2nd");
            assertTrue(q.setsBack(t, true, 2, true), t + " 3rd");
            assertTrue(q.setsBack(t, true, 7, true), t + " 8th");
        }
        assertFalse(q.blinkSetsBack(CheckType.BLINK_D, false, 4));
        assertFalse(q.blinkSetsBack(CheckType.BLINK_D, true, 1));
        assertTrue(q.blinkSetsBack(CheckType.BLINK_D, true, 2));
        Punishments off = p.withMitigate(CheckType.INVENTORY_WALK_A, false).withMitigate(CheckType.PREDICTION_A, false)
                .withMitigate(CheckType.BLINK_D, false);
        assertFalse(off.setsBack(CheckType.INVENTORY_WALK_A, true, 9, true));
        assertFalse(off.setsBack(CheckType.PREDICTION_A, true, 9, true));
        assertFalse(off.blinkSetsBack(CheckType.BLINK_D, true, 9));
    }

    @Test
    void setbackVlDefaultsToTheFirstConfirmedViolation() {
        Punishments p = Punishments.defaults();
        assertEquals(1, p.setbackVl(CheckType.INVENTORY_WALK_A));
        assertEquals(1, CheckFileValues.defaultValue(CheckType.INVENTORY_WALK_A, "setback-vl"));
        Punishments q = p.withSetbackVl(CheckType.INVENTORY_WALK_A, 3).withMitigate(CheckType.INVENTORY_WALK_A, false);
        assertEquals(3, q.setbackVl(CheckType.INVENTORY_WALK_A));
        assertFalse(q.mitigate(CheckType.INVENTORY_WALK_A));
        assertEquals(1, q.withSetbackVl(CheckType.PHASE_A, -2).setbackVl(CheckType.PHASE_A));
        assertEquals(1, p.setbackVl(CheckType.INVENTORY_WALK_A));
    }

    /**
     * Only a place the server chose becomes the safe position: not its own corrections and our setbacks (both
     * {@code UNKNOWN} and short), every other cause and {@code /tp} with coordinates.
     */
    @Test
    void onlyPlacesTheServerChoseSeedTheSafePosition() {
        Location from = new Location(null, 0.0D, 64.0D, 0.0D);
        Location near = new Location(null, 3.0D, 60.0D, 4.0D);
        Location far = new Location(null, 0.5D, 5.0D, 440.5D);
        for (org.bukkit.event.player.PlayerTeleportEvent.TeleportCause c
                : org.bukkit.event.player.PlayerTeleportEvent.TeleportCause.values()) {
            assertEquals(c != org.bukkit.event.player.PlayerTeleportEvent.TeleportCause.UNKNOWN,
                    SetbackRules.placesSafely(c, from, near), c.name());
            assertTrue(SetbackRules.placesSafely(c, from, far), c.name());
        }
        assertFalse(SetbackRules.placesSafely(null, from, far));
        assertFalse(SetbackRules.placesSafely(org.bukkit.event.player.PlayerTeleportEvent.TeleportCause.PLUGIN, from, null));
    }

    /**
     * A client hovering 20 blocks up that PredictionA sets back every tick to where 1.8.9 falls: the server counts none
     * of it itself (each answer stands at its target), so the setbacks must add up to the whole fall.
     */
    @Test
    void aHoverBroughtDownBySetbacksHasFallenTheWholeWay() {
        double y = 20.0;
        double motion = 0.0;
        float fallen = 0.0F;
        while (y > 0.5) {
            double target = y + motion;
            motion = (motion - 0.08) * 0.98;
            fallen = SetbackRules.fallAtTarget(fallen, y, target, motion);
            y = target;
        }
        assertEquals(20.0 - y, fallen, 1e-4);
    }

    @Test
    void aPredictionTargetTakesBackTheWayFallenTooFarAndIgnoresHeightGained() {
        assertEquals(3.0F, SetbackRules.fallAtTarget(5.0F, 60.0, 62.0, -0.5), 1e-6);
        assertEquals(0.0F, SetbackRules.fallAtTarget(1.0F, 60.0, 62.0, -0.5), 1e-6);
        // A high jump 5 blocks above the legit one, on its way up: no fall.
        assertEquals(0.0F, SetbackRules.fallAtTarget(0.0F, 66.0, 61.0, 0.2), 1e-6);
        // Standing (the motion gravity leaves on the ground): none either.
        assertEquals(0.0F, SetbackRules.fallAtTarget(0.0F, 61.0, 60.0, -0.0784), 1e-6);
    }

    @Test
    void theSafePositionSettlesTheFallDownToIt() {
        assertEquals(0.0F, SetbackRules.fallAtSafe(4.0F, 60.0, 64.0), 1e-6);
        assertEquals(20.0F, SetbackRules.fallAtSafe(5.0F, 75.0, 60.0), 1e-6);
        // Climbed or swam up (the server clears the distance there), or only jumped: not hurt.
        assertEquals(0.0F, SetbackRules.fallAtSafe(0.0F, 70.0, 60.0), 1e-6);
        assertEquals(0.15F, SetbackRules.fallAtSafe(0.15F, 70.0, 60.0), 1e-6);
    }

    @Test
    void aBlinkSetbackGivesTheFallDistanceOfTheStall() {
        // 12 blocks fallen before the stall, 6 more in the burst: not 0, or each blink would end the fall.
        assertEquals(12.0F, SetbackRules.fallAtStall(18.0F, 50.0, 56.0), 1e-6);
        assertEquals(0.0F, SetbackRules.fallAtStall(6.0F, 50.0, 56.2), 1e-6);
        assertEquals(2.0F, SetbackRules.fallAtStall(2.0F, 60.0, 56.0), 1e-6);
    }

    @Test
    void onlyAFallingPlayerBelowTheSafePositionWouldBeLifted() {
        assertTrue(SetbackRules.liftsOutOfFall(false, 5.0F, 59.0, 64.0));
        assertFalse(SetbackRules.liftsOutOfFall(true, 0.0F, 59.0, 64.0));
        assertFalse(SetbackRules.liftsOutOfFall(false, 0.3F, 63.7, 64.0));
        assertFalse(SetbackRules.liftsOutOfFall(false, 5.0F, 65.0, 64.0));
        for (CheckType type : CheckType.values()) {
            if (type.rule().mitigation == Mitigation.SETBACK) {
                assertEquals(type == CheckType.TIMER_A || type == CheckType.INVENTORY_WALK_A, !SetbackRules.judgesPlace(type), type.name());
            }
        }
    }
}
