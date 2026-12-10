package com.rajozost.anticheat.core.notify;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DiscordPayloadTest {

    @Test
    void quotesAndNeverPings() {
        String json = DiscordPayload.embed("AC", "Bob \"x\" bannet", null, DiscordPayload.RED, "Grund", "a\\b\nc");
        assertTrue(json.contains("\"title\":\"Bob \\\"x\\\" bannet\""), json);
        assertTrue(json.contains("\"value\":\"a\\\\b\\nc\""), json);
        assertTrue(json.endsWith("\"allowed_mentions\":{\"parse\":[]}}"), json);
    }

    @Test
    void alertBatchStaysUnderDiscordLimit() {
        List<String> lines = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            lines.add("[AC] Player" + i + " failed ReachA x3 ! HIGH (ray 3.412 > 3.0) ping 80ms | flag 95% sikkert");
        }
        String json = DiscordPayload.alerts("AC", lines, 5);
        assertTrue(json.length() < 2100, "length " + json.length());
        assertTrue(json.contains("more alerts left out"));
    }

    @Test
    void stripsColorsAndReadsRetryAfter() {
        assertEquals("[AC] Bob", DiscordPayload.stripColors("§8[§cAC§8] §fBob"));
        assertEquals(1500L, DiscordPayload.retryAfterMillis("{\"retry_after\": 1.5, \"global\": false}", 0L));
        assertEquals(7L, DiscordPayload.retryAfterMillis("{}", 7L));
        assertTrue(DiscordPayload.alerts("AC", Arrays.asList("a"), 0).contains("```\\na\\n```"));
    }
}
