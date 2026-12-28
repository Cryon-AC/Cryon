package com.rajozost.anticheat.core.check.automine;

import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Where AutoMineA's bait goes: never where its player could see it or bump into it. */
class BaitCellTest {

    private final BaitCell cell = new BaitCell();

    @Test
    void inTheOpenItIsBehindAndAboveWhereverThePlayerLooks() {
        Random random = new Random(3);
        for (int i = 0; i < 2_000; i++) {
            double x = random.nextDouble() * 100 - 50;
            double y = 60 + random.nextInt(3) * 0.5D;
            double z = random.nextDouble() * 100 - 50;
            float yaw = random.nextFloat() * 720F - 360F;
            float pitch = random.nextFloat() * 80F - 5F;
            assertTrue(cell.find(x, y, z, yaw, pitch, (bx, by, bz) -> by >= y));
            assertTrue(cell.y() >= y + 3.0D - 1.0E-6D, "a jump reaches it");
            double forwardX = -Math.sin(Math.toRadians(yaw)) * Math.cos(Math.toRadians(pitch));
            double forwardY = -Math.sin(Math.toRadians(pitch));
            double forwardZ = Math.cos(Math.toRadians(yaw)) * Math.cos(Math.toRadians(pitch));
            for (int corner = 0; corner < 8; corner++) {
                double dx = cell.x() + (corner & 1) - x;
                double dy = cell.y() + (corner >> 1 & 1) - y - 1.62D;
                double dz = cell.z() + (corner >> 2) - z;
                assertTrue(dx * forwardX + dy * forwardY + dz * forwardZ < -0.35D, "in front of the eye");
            }
            assertTrue(Math.sqrt(Math.pow(cell.x() + 0.5 - x, 2) + Math.pow(cell.y() + 0.5 - y - 1.62, 2)
                    + Math.pow(cell.z() + 0.5 - z, 2)) < 4.5D);
            assertTrue(cell.distance() <= 4.3D);
        }
    }

    @Test
    void aTunnelHasNoRoomForOne() {
        assertFalse(cell.find(0.5, 64, 0.5, 0F, 20F, (x, y, z) -> x == 0 && (y == 64 || y == 65)));
    }

    @Test
    void aBlockInTheWayMovesItToOneInSight() {
        assertTrue(cell.find(0.5, 64, 0.5, 0F, 0F, (x, y, z) -> y >= 64));
        int x = cell.x();
        int y = cell.y();
        int z = cell.z();
        assertTrue(cell.find(0.5, 64, 0.5, 0F, 0F, (bx, by, bz) -> by >= 64 && !(bx == x && by == y && bz == z)));
        assertFalse(cell.x() == x && cell.y() == y && cell.z() == z);
        assertEquals(67, y);
    }

    @Test
    void aPlayerWhoTurnsRoundHasTurnedToIt() {
        assertTrue(cell.find(0.5, 64, 0.5, 0F, 10F, (x, y, z) -> y >= 64));
        assertFalse(cell.turnedTo(0.5, 64, 0.5, 0F, 10F, cell.x(), cell.y(), cell.z()));
        assertFalse(cell.turnedTo(0.5, 64, 0.5, 5F, 5F, cell.x(), cell.y(), cell.z()));
        assertTrue(cell.turnedTo(0.5, 64, 0.5, 180F, 10F, cell.x(), cell.y(), cell.z()));
    }

    @Test
    void lookingStraightUpLeavesNoPlace() {
        assertFalse(cell.find(0.5, 64, 0.5, 0F, -90F, (x, y, z) -> y >= 64));
    }
}
