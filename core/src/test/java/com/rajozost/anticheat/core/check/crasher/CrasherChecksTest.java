package com.rajozost.anticheat.core.check.crasher;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CrasherChecksTest {

    private static final long MS = 1_000_000L;

    private final List<Violation> violations = new ArrayList<>();
    private final PlayerContext player = new PlayerContext(UUID.randomUUID(), "test");
    private final CrasherChecks checks = new CrasherChecks(CheckConfig::defaults, violations::add);

    @Test
    void steadyClientNeverDrains() {
        // 150 packets a second for 10 minutes, the most a 1.8.9 client sends.
        for (long i = 0; i < 150L * 600L; i++) {
            assertFalse(checks.onPacket(player, i * 1000 * MS / 150));
        }
        assertTrue(violations.isEmpty());
    }

    @Test
    void stalledUplinkBurstPasses() {
        // 25 s of 65 packets a second held by the network, delivered at once.
        for (int i = 0; i < 25 * 65; i++) {
            assertFalse(checks.onPacket(player, 25_000 * MS));
        }
        assertTrue(violations.isEmpty());
    }

    @Test
    void floodFailsAndReportsOncePerSecond() {
        int failed = 0;
        for (int i = 0; i < 20_000; i++) {
            if (checks.onPacket(player, i * 50_000L)) { // 20,000 a second for 1 s
                failed++;
            }
        }
        assertTrue(failed > 15_000);
        assertEquals(1, violations.size());
        assertEquals(CheckType.CRASHER_A, violations.get(0).check);
    }

    @Test
    void vanillaClicksPass() {
        int[][] ok = {{5, 0, 0}, {-999, 1, 0}, {40, 1, 1}, {36, 8, 2}, {12, 2, 3}, {20, 1, 4}, {-999, 0, 4},
            {-999, 0, 5}, {10, 1, 5}, {-999, 2, 5}, {-999, 4, 5}, {10, 9, 5}, {44, 0, 6}, {89, 0, 0}};
        for (int[] c : ok) {
            assertTrue(CrasherChecks.validClick(c[0], c[1], c[2]), c[0] + "/" + c[1] + "/" + c[2]);
        }
    }

    @Test
    void impossibleClicksFail() {
        int[][] bad = {{5, 9, 2}, {5, -1, 2}, {5, 2, 0}, {90, 0, 0}, {-1, 0, 0}, {-998, 0, 0}, {-999, 0, 1},
            {-999, 3, 2}, {10, 3, 5}, {10, 11, 5}, {10, 1, 6}, {10, 0, 7}, {10, 16, 3}};
        for (int[] c : bad) {
            assertFalse(CrasherChecks.validClick(c[0], c[1], c[2]), c[0] + "/" + c[1] + "/" + c[2]);
        }
        assertTrue(checks.onWindowClick(player, 5, 40, 2, false));
        assertFalse(checks.onWindowClick(player, 5, 40, 2, true)); // creative: not judged
        assertEquals(1, checks.failures(CheckType.CRASHER_B));
    }

    @Test
    void bookSpamAndOversizedBooksFail() {
        assertFalse(checks.onBook(player, 50, 256, 16));
        assertTrue(checks.onBook(player, 51, 10, 0));
        assertTrue(checks.onBook(player, 1, 257, 0));
        assertTrue(checks.onBook(player, 1, 10, 17));
        // One book every 4 ticks (the fastest right click) passes, 50 in a second do not.
        for (int i = 0; i < 100; i++) {
            assertFalse(checks.onPayload(player, i * 200 * MS, CrasherChecks.PAYLOAD_BOOK));
        }
        int failed = 0;
        for (int i = 0; i < 50; i++) {
            if (checks.onPayload(player, 100_000 * MS + i * 20 * MS, CrasherChecks.PAYLOAD_SIGN)) {
                failed++;
            }
        }
        assertTrue(failed >= 38, "failed " + failed);
    }

    @Test
    void anvilTypingPassesPayloadFloodFails() {
        for (int i = 0; i < 600; i++) { // 15 keys a second for 40 s
            assertFalse(checks.onPayload(player, i * 66 * MS, CrasherChecks.PAYLOAD_OTHER));
        }
        int failed = 0;
        for (int i = 0; i < 1000; i++) {
            if (checks.onPayload(player, 100_000 * MS + i * MS, CrasherChecks.PAYLOAD_OTHER)) {
                failed++;
            }
        }
        assertTrue(failed > 900);
    }

    @Test
    void badNumbersFail() {
        assertFalse(checks.onFlying(player, true, 1.5, 64, -29_999_999, true, 1e9F, 90F));
        assertTrue(checks.onFlying(player, true, Double.NaN, 64, 0, false, 0F, 0F));
        assertTrue(checks.onFlying(player, true, 0, Double.POSITIVE_INFINITY, 0, false, 0F, 0F));
        assertTrue(checks.onFlying(player, true, 3.1e7, 64, 0, false, 0F, 0F));
        assertTrue(checks.onFlying(player, false, 0, 0, 0, true, Float.NaN, 0F));
        assertEquals(4, checks.failures(CheckType.CRASHER_D));
    }
}
