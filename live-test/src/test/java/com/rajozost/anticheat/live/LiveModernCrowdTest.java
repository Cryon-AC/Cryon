package com.rajozost.anticheat.live;

import com.rajozost.anticheat.live.net.LagProxy;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * Hits through another player on a real modern server ({@code docs/checks/wall.md}): threes in a lane, each after the
 * next one and the last after the first, with the second in between ({@link ModernDuelist}). A legit one hits whoever
 * its crosshair meets first and may not be flagged by any rule; the last hits its opponent all the same, which WallB or
 * WallE must confirm. {@code -Dlive.scenario=modern}; report {@code live-test/build/live/live-modern-crowd-report.md}.
 */
class LiveModernCrowdTest {

    /** Every second hit through somebody fails, and one failure says nothing: by chance it had 4 in a whole fight. */
    private static final int HITS_THROUGH = 16;

    private final List<ModernDuelist> crowd = new ArrayList<>();

    private ModernDuels.Player player(ModernDuelist.Module module, LagProxy.Profile line, String... flags) {
        ModernDuelist d = new ModernDuelist(LiveModernPhaseTest.DIG_SPEED,
                Long.getLong("live.crowd.seed", 1L) + crowd.size(), module, 5);
        crowd.add(d);
        return new ModernDuels.Player(d, d::hits, null, line, flags);
    }

    @Test
    void whoIsInFront() throws Exception {
        if (!"modern".equals(System.getProperty("live.scenario"))) {
            return;
        }
        ModernDuels.Plan plan = new ModernDuels.Plan();
        plan.name = "crowd";
        plan.title = "Slag gennem andre spillere på en moderne server";
        plan.item = "diamond_sword";
        plan.seconds = Long.getLong("live.crowd.seconds", 120L);
        plan.hits = (int) plan.seconds / 6;
        plan.group = 3;
        plan.wide = 1;
        LagProxy.Profile near = new LagProxy.Profile("near", 25, 8, 0.0D);
        ModernDuels duels = new ModernDuels(plan);
        duels.add("LegitNear", player(ModernDuelist.Module.NONE, near));
        duels.add("LegitFar", player(ModernDuelist.Module.NONE, new LagProxy.Profile("far", 90, 30, 0.0D)));
        duels.add("LegitLoss", player(ModernDuelist.Module.NONE, new LagProxy.Profile("loss", 25, 10, 1.0D)
                .fastRetransmit()));
        duels.add("LegitBeside", player(ModernDuelist.Module.NONE, near));
        duels.add("LegitLocal", player(ModernDuelist.Module.NONE, null));
        duels.add("Through", player(ModernDuelist.Module.THROUGH, near, "WallB", "WallE"));
        ModernDuelist through = crowd.get(crowd.size() - 1);
        plan.enough = () -> through.behind() >= HITS_THROUGH;
        try {
            duels.run();
        } finally {
            StringBuilder between = new StringBuilder("Slag med en anden foran:");
            for (ModernDuelist d : crowd) {
                between.append(' ').append(d.behind());
            }
            System.out.println(between);
        }
    }
}
