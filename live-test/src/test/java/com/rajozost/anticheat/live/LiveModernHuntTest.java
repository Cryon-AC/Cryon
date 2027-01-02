package com.rajozost.anticheat.live;

import com.rajozost.anticheat.geometry.Vec3;
import com.rajozost.anticheat.live.net.LagProxy;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

/**
 * Hits on mobs on a real modern server ({@code docs/checks/reach-hitbox.md}): each in a pen of its own with cows that walk
 * about, honest players on good and bad lines, one that reaches farther and one that hits without a look at the cow.
 * {@code -Dlive.scenario=modern}; report {@code live-test/build/live/live-modern-hunt-report.md}.
 */
class LiveModernHuntTest {

    /** A {@link ModernFighter} whose clicks hit more than its crosshair does. */
    private static final class Cheat extends ModernFighter {
        private static final double FARTHER = 1.2D;
        private final boolean aims;

        Cheat(long seed, boolean aims) {
            super(LiveModernPhaseTest.DIG_SPEED, seed, false, false);
            this.aims = aims;
        }

        @Override
        public boolean hits(double x, double y, double z, Vec3 look, double distance, double reach) {
            return aims ? super.hits(x, y, z, look, distance, reach + FARTHER)
                    : super.hits(x, y, z, look, Double.isInfinite(distance) ? 0.0D : distance, reach);
        }
    }

    private static ModernDuels.Player legit(long seed, LagProxy.Profile line) {
        ModernFighter fighter = new ModernFighter(LiveModernPhaseTest.DIG_SPEED, seed, false, false);
        return new ModernDuels.Player(fighter, fighter::open, null, line);
    }

    private static ModernDuels.Player cheat(long seed, boolean aims, String... flags) {
        Cheat fighter = new Cheat(seed, aims);
        return new ModernDuels.Player(fighter, fighter::open, null, null, flags);
    }

    @Test
    void cows() throws Exception {
        if (!"modern".equals(System.getProperty("live.scenario"))) {
            return;
        }
        ModernDuels.Plan plan = new ModernDuels.Plan();
        plan.name = "hunt";
        plan.title = "Slag på mobs på en moderne server";
        plan.config = ModernServer.NO_SETBACKS;
        plan.item = "diamond_pickaxe";
        plan.seconds = Long.getLong("live.hunt.seconds", 60L);
        plan.hits = (int) plan.seconds / 2;
        plan.group = 1;
        plan.cows = 3;
        // They move as their script has it; how a player moves among cows is LiveModernMoveTest's.
        plan.judged = Arrays.asList("Reach", "Hitbox", "Misplace", "KillAura", "AutoBlock", "TriggerBot", "Backtrack", "FakeLag");
        long seed = Long.getLong("live.hunt.seed", 1L);
        ModernDuels duels = new ModernDuels(plan);
        duels.add("LegitNear", legit(seed, null));
        duels.add("LegitFar", legit(seed + 1, new LagProxy.Profile("far", 90, 30, 0.0D)));
        duels.add("LegitLoss", legit(seed + 2, new LagProxy.Profile("loss", 25, 10, 1.0D).fastRetransmit()));
        duels.add("Reach", cheat(seed + 3, true, "Reach"));
        duels.add("Hitbox", cheat(seed + 4, false, "Hitbox"));
        duels.run();
    }
}
