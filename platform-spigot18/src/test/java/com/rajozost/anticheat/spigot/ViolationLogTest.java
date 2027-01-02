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

    /** A disable + re-enable of the same plugin instance recreates the writer: lines after it are still written. */
    @Test
    void survivesAStopAndStart(@TempDir Path dir) throws Exception {
        File file = dir.resolve("violations.log").toFile();
        ViolationLog log = new ViolationLog(file, Logger.getLogger("test"));
        log.start();
        log.write(violation(CheckType.REACH_A, 1), "before", TICK);
        assertTrue(log.stop());
        log.close();
        // The re-enable: without a fresh writer the next line would be rejected and only counted as dropped.
        log.start();
        log.write(violation(CheckType.REACH_A, 2), "after", 2 * TICK);
        assertTrue(log.stop());
        log.close();
        long reach = Files.readAllLines(file.toPath()).stream().filter(l -> l.contains("Reach(A)")).count();
        assertEquals(2, reach, "both the line before the re-enable and the one after it are in the file");
    }

    /** A rotation that cannot move the file keeps writing to the current one and warns once, not per line. */
    @Test
    void aFailedRotationKeepsWritingAndWarnsOnce(@TempDir Path dir) throws Exception {
        File file = dir.resolve("violations.log").toFile();
        // Block the rotation target: violations.1.log is a non-empty directory, so the move fails.
        File blocker = dir.resolve("violations.1.log").toFile();
        assertTrue(blocker.mkdir());
        assertTrue(new File(blocker, "keep").createNewFile());
        CountingLogger logger = new CountingLogger();
        ViolationLog log = new ViolationLog(file, logger, 10L); // tiny cap: rotation is attempted at once
        log.start();
        for (int i = 0; i < 100; i++) {
            log.writeLine(i * TICK, null, "line " + i);
        }
        assertTrue(log.stop());
        log.close();
        List<String> lines = Files.readAllLines(file.toPath());
        assertTrue(lines.size() >= 90, "lines kept despite the failed rotation: " + lines.size());
        assertTrue(lines.get(lines.size() - 1).endsWith("line 99"), lines.get(lines.size() - 1));
        assertEquals(1, logger.logged, "one rotation warning within the minute, not one per line");
    }

    /** Counts what is logged, so a rate-limited warning can be told from one per line, and prints nothing. */
    private static final class CountingLogger extends Logger {
        private int logged;

        CountingLogger() {
            super("test-rotate", null);
        }

        @Override
        public void log(java.util.logging.LogRecord record) {
            logged++;
        }
    }

    /** A full file moves on, the oldest goes, and a restart goes on in the last one. */
    @Test
    void fullFilesMoveOnAndTheOldestGoes(@TempDir Path dir) throws Exception {
        File file = dir.resolve("violations.log").toFile();
        for (int start = 0; start < 2; start++) {
            ViolationLog log = new ViolationLog(file, Logger.getLogger("test"), 1_000L);
            for (int i = 0; i < 100; i++) {
                log.writeLine(0L, null, "line " + (start * 100 + i));
            }
            assertTrue(log.stop());
            log.close();
        }
        int next = 200;
        for (int n = 0; n <= ViolationLog.KEPT; n++) {
            Path path = dir.resolve(n == 0 ? "violations.log" : "violations." + n + ".log");
            assertTrue(Files.size(path) < 1_100L, path + " " + Files.size(path));
            List<String> lines = Files.readAllLines(path);
            for (int i = lines.size() - 1; i >= 0; i--) {
                assertTrue(lines.get(i).endsWith("line " + --next), lines.get(i) + ", not " + next);
            }
        }
        assertEquals(ViolationLog.KEPT + 1, dir.toFile().list().length);
    }

    private static Violation violation(CheckType type, int count) {
        return new Violation(type, PLAYER, "alfa", count, true, 3.0D, 0.1D, "detail", 40_000_000L);
    }
}
