package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.tower.TowerChecks;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** TowerA on real traces. */
class TowerTraceTest {

    /**
     * Sprint-bridging up a staircase on mc-test (2026-11-29): the player jumps from the last step, clicks the top of the
     * block below the next step and, one tick later, the top of that new step. Already a block above the first one,
     * the second needs no rise.
     */
    @ParameterizedTest
    @ValueSource(strings = {"legit-staircase-stack-1", "legit-staircase-stack-2"})
    void staircaseStackingDoesNotFail(String trace) throws IOException {
        try (InputStream in = new BufferedInputStream(TowerTraceTest.class.getResourceAsStream(
                "/archive/" + trace + ".actrace"))) {
            TraceReader reader = new TraceReader(in);
            PlayerContext ctx = new PlayerContext(reader.uuid(), reader.playerName());
            TowerChecks tower = new TowerChecks(CheckConfig::defaults, v -> { });
            ctx.addPlaceListener(tower);
            ctx.addTickListener(tower);
            ctx.addMotionListener(tower);
            reader.replay(ctx);
            assertTrue(tower.placementsJudged() > 0, "judged");
            assertEquals(0, tower.failures(), "TowerA, judged " + tower.placementsJudged());
        }
    }
}
