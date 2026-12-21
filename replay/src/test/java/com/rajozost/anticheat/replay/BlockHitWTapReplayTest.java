package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.wtap.WTapChecks;
import org.junit.jupiter.api.Test;

import java.io.InputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Test-mode replay #25 from mc-test (2026-11-29, build 494): Vape v4 AutoClicker 20-20 CPS and BlockHit 100 %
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
                "/blockhit/vape-autoclicker20-blockhit100-25.actrace")) {
            TraceReader reader = new TraceReader(in);
            PlayerContext ctx = new PlayerContext(reader.uuid(), reader.playerName());
            ctx.addFlagListener(wtap);
            ctx.addTickListener(wtap);
            ctx.addMotionListener(wtap);
            reader.replay(ctx);
        }
        assertTrue(wtap.itemResets() >= 10, "blockhit resets: " + wtap.itemResets());
        assertEquals(0, failed[0]);
    }
}
