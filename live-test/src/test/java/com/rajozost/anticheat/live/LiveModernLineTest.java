package com.rajozost.anticheat.live;

import com.rajozost.anticheat.live.net.LagProxy;

import java.util.Arrays;

import org.junit.jupiter.api.Test;

/**
 * What a client holds back, on a real modern server ({@code docs/checks/backtrack-fakelag.md}): pairs of players fight, one
 * of each with a module that holds packets or ticks ({@link LineModule}), the other without one on a line of its own
 * kind: far away, with loss, with uploads, or on a machine that hangs. Only the first may fail a check of its line, and
 * must. {@code -Dlive.scenario=modern}; report {@code live-test/build/live/live-modern-line-report.md}.
 */
class LiveModernLineTest {

    private static ModernDuels.Player player(long seed, LineModule.Way way, LagProxy.Profile line, String... flags) {
        ModernFighter fighter = new ModernFighter(LiveModernPhaseTest.DIG_SPEED, seed, false, false);
        return new ModernDuels.Player(fighter, fighter::open, way == null ? null : new LineModule(way, seed), line, flags);
    }

    @Test
    void whatIsHeldBack() throws Exception {
        if (!"modern".equals(System.getProperty("live.scenario"))) {
            return;
        }
        ModernDuels.Plan plan = new ModernDuels.Plan();
        plan.name = "line";
        plan.title = "Tilbageholdte pakker på en moderne server";
        plan.config = "local-network-test: true\n" + ModernServer.NO_SETBACKS;
        plan.item = "diamond_pickaxe";
        plan.seconds = Long.getLong("live.line.seconds", 120L);
        // One of the two walks up to the other at once: the arena is small.
        plan.hits = (int) plan.seconds / 4;
        // The rules of the line, as they are named in the log.
        plan.judged = Arrays.asList("Backtrack", "FakeLag", "Blink", "PingSpoof", "TickBase", "Timer");
        long seed = Long.getLong("live.line.seed", 1L);
        ModernDuels duels = new ModernDuels(plan);
        duels.add("FakeLag", player(seed, LineModule.Way.FAKELAG, null, "FakeLag", "Blink"));
        duels.add("LegitNear", player(seed + 1, null, null));
        duels.add("Blink", player(seed + 2, LineModule.Way.BLINK, null, "Blink", "FakeLag"));
        duels.add("LegitFar", player(seed + 3, null, new LagProxy.Profile("far", 90, 30, 0.0D)));
        duels.add("Backtrack", player(seed + 4, LineModule.Way.BACKTRACK, null, "Backtrack"));
        duels.add("LegitLoss", player(seed + 5, null, new LagProxy.Profile("loss", 25, 10, 1.0D).fastRetransmit()));
        duels.add("PingSpoof", player(seed + 6, LineModule.Way.PINGSPOOF, null, "PingSpoof"));
        duels.add("LegitUpload", player(seed + 7, null, new LagProxy.Profile("upload", 20, 8, 0.0D).uploads(20, 5, 120)));
        duels.add("TickBase", player(seed + 8, LineModule.Way.TICKBASE, null, "TickBase", "Timer"));
        duels.add("LegitHangs", player(seed + 9, LineModule.Way.HITCHES, null));
        duels.run();
    }
}
