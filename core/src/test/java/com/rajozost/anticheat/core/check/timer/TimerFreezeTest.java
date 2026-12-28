package com.rajozost.anticheat.core.check.timer;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A game that froze for over a second runs slow for some seconds after it, and TimerB must see the freeze to allow that.
 * With lost packets the server sees less of it: the last tick before the freeze comes late, so the gap is shorter.
 */
class TimerFreezeTest {

    private static final double[] FPS = {60, 144, 30, 20, 12};

    private static TimerSimulation.Profile frozen(double ping, double loss, double jitter, double longest, long seed) {
        TimerSimulation.Profile p = new TimerSimulation.Profile();
        p.pingMs = ping;
        p.packetLoss = loss;
        p.jitterMs = jitter;
        p.fps = FPS[(int) (seed % FPS.length)];
        p.freezePerSecond = 0.08;
        p.freezeMinMs = 700;
        p.freezeMaxMs = longest;
        return p;
    }

    private static int failures(TimerSimulation.Profile p, double speed, long seed) {
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "freeze");
        TimerChecks timer = new TimerChecks(CheckConfig::defaults, v -> { });
        ctx.addListeners(timer);
        new TimerSimulation(p, seed).run(120_000, speed, 35_000, ctx);
        return (int) timer.failures(CheckType.TIMER_B);
    }

    /** Seven in a thousand of these sessions confirmed a slow timer until 2026-12-28 (first seen on a live server). */
    @Test
    void aFreezeBehindALostPacketIsNotASlowTimer() {
        List<String> failed = new ArrayList<>();
        for (boolean inTick : new boolean[]{false, true}) {
            for (double ping : new double[]{40, 150, 400}) {
                for (double loss : new double[]{0, 0.005, 0.02}) {
                    for (double jitter : new double[]{2, 30}) {
                        for (double longest : new double[]{1200, 2500}) {
                            for (long seed = 1; seed <= 20; seed++) {
                                TimerSimulation.Profile p = frozen(ping, loss, jitter, longest, seed);
                                p.freezeInTick = inTick;
                                if (failures(p, 1.0D, seed) > 0) {
                                    failed.add(String.format("%.0f ms, loss %.3f, jitter %.0f, freezes up to %.0f ms%s,"
                                            + " seed %d", ping, loss, jitter, longest, inTick ? " in a tick" : "", seed));
                                }
                            }
                        }
                    }
                }
            }
        }
        assertEquals(new ArrayList<>(), failed);
    }

    /** What a freeze allows is no more than its dip can still lose, however many there are. */
    @Test
    void freezesDoNotHideASlowTimer() {
        for (double loss : new double[]{0, 0.01}) {
            for (long seed = 1; seed <= 10; seed++) {
                int failures = failures(frozen(60, loss, 5, 1500, seed), 0.9D, seed);
                assertTrue(failures > 20, "loss " + loss + ", seed " + seed + ": " + failures);
            }
        }
    }
}
