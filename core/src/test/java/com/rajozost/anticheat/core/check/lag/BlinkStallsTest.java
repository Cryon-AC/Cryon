package com.rajozost.anticheat.core.check.lag;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.sim.NetworkSimulation;
import com.rajozost.anticheat.core.sim.SimSocket;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Which of BlinkB, D, E, F and H a stall fails: one of them. */
class BlinkStallsTest {

    private static final CheckType[] RULES = {CheckType.BLINK_B, CheckType.BLINK_D, CheckType.BLINK_E,
            CheckType.BLINK_F, CheckType.BLINK_H};

    private int stalls;
    private long lastTick = Long.MAX_VALUE;

    private LagChecks run(CheckConfig config, int holdMs, boolean keepAlivesPass) {
        NetworkSimulation.Config c = new NetworkSimulation.Config();
        c.seed = 5;
        c.socket = new SimSocket();
        c.down.baseMs = c.up.baseMs = 10;
        c.cheat = NetworkSimulation.Cheat.BLINK;
        c.cheatMs = holdMs;
        c.blinkEveryMs = holdMs + 2_000;
        c.blinkHoldsKeepAlives = !keepAlivesPass;
        PlayerContext player = new PlayerContext(new UUID(1, 2), "alfa");
        LagChecks checks = new LagChecks(() -> config, v -> { });
        player.addListeners(checks);
        player.addTickListener((p, nanos) -> {
            stalls += nanos - lastTick > (holdMs - 100) * 1_000_000L ? 1 : 0;
            lastTick = nanos;
        });
        new NetworkSimulation(c, player).run();
        return checks;
    }

    private static CheckConfig without(CheckType type) {
        CheckConfig all = CheckConfig.defaults();
        return all.with(type, all.get(type).withEnabled(false));
    }

    /** A blink of 0.8 s every time: equally long (BlinkD), over half a second (F) and proven by the kernel (H). */
    @Test
    void oneStallFailsOneRule() {
        LagChecks checks = run(CheckConfig.defaults(), 800, false);
        long failures = 0;
        for (CheckType rule : RULES) {
            failures += checks.failures(rule);
        }
        assertTrue(checks.failures(CheckType.BLINK_D) > 0 && checks.failures(CheckType.BLINK_F) > 0);
        assertTrue(failures <= stalls, failures + " failures of " + stalls + " stalls");
    }

    @Test
    void aRuleThatIsOffLeavesTheStallToTheOthers() {
        assertTrue(run(CheckConfig.defaults(), 2_500, true).violations(CheckType.BLINK_B) > 0);
        LagChecks checks = run(without(CheckType.BLINK_B), 2_500, true);
        assertEquals(0, checks.failures(CheckType.BLINK_B));
        assertTrue(checks.violations(CheckType.BLINK_E) > 0);
    }
}
