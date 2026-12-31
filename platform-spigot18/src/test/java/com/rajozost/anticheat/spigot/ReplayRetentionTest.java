package com.rajozost.anticheat.spigot;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ReplayRetentionTest {

    @TempDir
    Path dir;
    private int number;

    @Test
    void whoFlagsOnPurposeOnlyLosesTheirOwn() throws IOException {
        replay("bravo", 1);
        replay("alfa_1", 2);
        replay("alfa_1", 3);
        replay("alfa_1", 4);
        replay("charlie", 5);
        assertEquals(Arrays.asList("0002_alfa_1", "0003_alfa_1"), surplus(3, 0L));
    }

    @Test
    void oldOnesGoFirstAndWhoeverIsOldestOfAsMany() throws IOException {
        replay("charlie", 1);
        replay("bravo", 20);
        replay("alfa_1", 30);
        assertEquals(Arrays.asList("0001_charlie", "0002_bravo"), surplus(1, 10_000L));
        assertEquals(Arrays.asList(), surplus(3, 0L));
    }

    private void replay(String player, int seconds) throws IOException {
        File f = dir.resolve(String.format("%04d_%s-20260101-120000-PhaseC.actrace", ++number, player)).toFile();
        Files.write(f.toPath(), new byte[1]);
        f.setLastModified(seconds * 1000L);
    }

    private List<String> surplus(int max, long cutoff) {
        return ReplayRetention.surplus(dir.toFile().listFiles(), max, cutoff).stream()
                .map(f -> f.getName().substring(0, f.getName().indexOf('-'))).collect(Collectors.toList());
    }
}
