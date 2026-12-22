package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.lag.LagChecks;
import org.junit.jupiter.api.Test;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Lag-check regressions on real traces that are not (yet) in {@code corpus.tsv}. {@code legit-delta002-badwifi}: a
 * legit player at a 10 ms floor whose answers spike 60-300 ms about once a second, in and out of combat alike; the
 * first BacktrackA version failed 149 of its holds (the owner saw two of them live).
 */
class LagTraceTest {

    @Test
    void badConnectionIsNotBacktrack() throws IOException {
        LagChecks lag = replay("legit-delta002-badwifi.actrace");
        // Only the spikes that no frame of the client explains are counted (76; before #131 every one, over 100).
        assertTrue(lag.combatHolds(CheckType.BACKTRACK_A) > 50, "the trace should still show its spikes");
        assertEquals(0, lag.failures(CheckType.BACKTRACK_A));
        assertEquals(0, lag.failures(CheckType.FAKELAG_A));
    }

    private static LagChecks replay(String trace) throws IOException {
        LagChecks lag = new LagChecks(CheckConfig::defaults, v -> { });
        InputStream resource = LagTraceTest.class.getResourceAsStream("/corpus/" + trace);
        assertNotNull(resource, trace);
        try (InputStream in = new BufferedInputStream(resource)) {
            TraceReader reader = new TraceReader(in);
            PlayerContext ctx = new PlayerContext(reader.uuid(), reader.playerName());
            ctx.addAttackListener(lag);
            ctx.addTickListener(lag);
            ctx.addTransactionListener(lag);
            ctx.addKeepAliveListener(lag);
            ctx.addMotionListener(lag);
            reader.replay(ctx);
        }
        return lag;
    }
}
