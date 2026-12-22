package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.timer.TimerChecks;
import org.junit.jupiter.api.Test;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A legit player stuck in a block: the server sends bursts of about 30 identical setbacks (S08) at once and the client
 * answers every one. The answers are not ticks. Kept out of the corpus because the client also skips a few
 * transactions during the bursts (6 anomalies), which the corpus does not allow.
 */
class SetbackTraceTest {

    @Test
    void setbackBurstsAreNotTicks() throws IOException {
        try (InputStream raw = SetbackTraceTest.class.getResourceAsStream("/archive/legit-stuck-in-block-setbacks.actrace")) {
            assertNotNull(raw);
            TraceReader reader = new TraceReader(new BufferedInputStream(raw));
            PlayerContext ctx = new PlayerContext(reader.uuid(), reader.playerName());
            TimerChecks timer = new TimerChecks(CheckConfig::defaults, v -> { });
            ctx.addTickListener(timer);
            reader.replay(ctx);
            // 14.4 s of play: about 288 ticks, not the 2058 flying packets.
            assertTrue(timer.evaluatedTicks() < 300, "ticks " + timer.evaluatedTicks());
            assertEquals(0, timer.failedTicks(CheckType.TIMER_A));
            assertEquals(0, timer.failedTicks(CheckType.TIMER_B));
        }
    }
}
