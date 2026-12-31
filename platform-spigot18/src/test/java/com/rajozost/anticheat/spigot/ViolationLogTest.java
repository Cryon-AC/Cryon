package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ViolationLogTest {

    private static final long TICK = 50_000_000L;
    private static final UUID PLAYER = new UUID(1L, 1L);

    /** Stuck in a block and failing every tick for a minute: a few lines, each other rule in full, and every one counted. */
    @Test
    void aPlayerWhoFailsEveryTickDoesNotFillTheLog(@TempDir Path dir) throws Exception {
        File file = dir.resolve("violations.log").toFile();
        ViolationLog log = new ViolationLog(file, Logger.getLogger("test"));
        for (int tick = 0; tick < 1200; tick++) {
            log.write(violation(CheckType.PHASE_C, tick + 1), "low", tick * TICK);
            if (tick % 100 == 0) {
                log.write(violation(CheckType.REACH_A, tick / 100 + 1), "low", tick * TICK);
            }
        }
        log.forget(PLAYER);
        assertTrue(log.stop());
        log.close();
        List<String> lines = Files.readAllLines(file.toPath());
        int phase = 0;
        int reach = 0;
        int skipped = 0;
        for (String line : lines) {
            reach += line.contains("Reach(A)") ? 1 : 0;
            phase += line.contains("Phase(C) count=") ? 1 : 0;
            int at = line.indexOf(" more not written");
            if (at >= 0) {
                skipped += Integer.parseInt(line.substring(line.lastIndexOf(' ', at - 1) + 1, at));
            }
        }
        assertEquals(12, reach);
        assertTrue(phase <= ViolationLog.BURST + 60, "lines: " + phase);
        assertEquals(1200, phase + skipped);
    }

    private static Violation violation(CheckType type, int count) {
        return new Violation(type, PLAYER, "alfa", count, true, 3.0D, 0.1D, "detail", 40_000_000L);
    }
}
