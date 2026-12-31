package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.wtap.WTapChecks;
import org.junit.jupiter.api.Test;

import java.io.InputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A test-mode replay (2026-11-29): an autoclicker at a steady 20 CPS that block-hits on every hit
 * (manual). Every swing blocks in the same tick (the 0.2 input stops the sprint) and releases the next (START), which
 * WTapA took for a 0-tick W-tap and failed 8 times before blockhit resets were left out.
 */
class BlockHitWTapReplayTest {

    @Test
    void blockhitResetsAreNotWTaps() throws Exception {
        CheckConfig cfg = CheckConfig.defaults();
        long[] failed = {0};
        WTapChecks wtap = new WTapChecks(() -> cfg, v -> failed[0]++);
        try (InputStream in = BlockHitWTapReplayTest.class.getResourceAsStream(
                "/archive/autoclicker-blockhit-03.actrace")) {
            TraceReader reader = new TraceReader(in);
            PlayerContext ctx = new PlayerContext(reader.uuid(), reader.playerName());
            ctx.addListeners(wtap);
            reader.replay(ctx);
        }
        assertTrue(wtap.itemResets() >= 10, "blockhit resets: " + wtap.itemResets());
        assertEquals(0, failed[0]);
    }
}
