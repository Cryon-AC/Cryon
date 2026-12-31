package com.rajozost.anticheat.core.sight;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;
import org.junit.jupiter.api.Test;

class PathCubeTest {

    @Test
    void itStandsInTheLookAndNeverNearerThanAsked() {
        Random random = new Random(3L);
        PathCube cube = new PathCube();
        for (int i = 0; i < 20_000; i++) {
            double yaw = random.nextDouble() * 720D - 360D;
            double pitch = random.nextDouble() * 180D - 90D;
            double need = PathCube.CLEAR + random.nextDouble() * 7D;
            cube.place(10D, 65.62D, -3D, yaw, pitch, need);
            double x = Math.max(0D, Math.abs(cube.x() - 10D) - PathCube.HALF);
            double y = Math.max(0D, Math.abs(cube.y() + PathCube.HALF - 65.62D) - PathCube.HALF);
            double z = Math.max(0D, Math.abs(cube.z() + 3D) - PathCube.HALF);
            assertTrue(Math.sqrt(x * x + y * y + z * z) >= need);
            assertTrue(cube.holds(10D, 65.62D, -3D, yaw, pitch, need));
            assertFalse(cube.holds(10D, 65.62D, -3D, yaw, pitch > 0D ? pitch - 8D : pitch + 8D, need));
        }
        cube.place(0D, 0D, 0D, 0D, 0D, 8D);
        assertTrue(cube.holds(0D, 0D, 0.5D, 0D, 0D, 8D));
        assertFalse(cube.holds(0D, 0D, 1.5D, 0D, 0D, 8D), "too near");
        assertFalse(cube.holds(0D, 0D, -5D, 0D, 0D, 8D), "too far");
    }

    @Test
    void anArrowIsInItsWayUntilItIsPast() {
        PathCube cube = new PathCube();
        cube.place(0D, 65.6D, 0D, 0D, 0D, 7D); // 8 to 12 blocks ahead
        ArrowFlights arrows = new ArrowFlights();
        assertFalse(arrows.meet(cube));
        arrows.add(0D, 65.5D, 0D, 0D, 0D, 3D);
        assertTrue(arrows.meet(cube));
        int ticks = 0;
        while (arrows.meet(cube)) {
            arrows.tick();
            ticks++;
        }
        assertTrue(ticks >= 5 && ticks <= 9, "past after " + ticks);
        arrows.add(20D, 65.5D, 0D, 0D, 0D, 3D);
        assertFalse(arrows.meet(cube), "beside it");
        for (int i = 0; i < 100; i++) {
            arrows.add(0D, 65.5D, 30D, 0D, 0.2D, -3D);
        }
        assertTrue(arrows.meet(cube));
        for (int i = 0; i < 60; i++) {
            arrows.tick();
        }
        assertFalse(arrows.meet(cube));
    }
}
