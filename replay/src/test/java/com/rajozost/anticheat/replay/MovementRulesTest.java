package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.sim.MovementSimulation;
import com.rajozost.anticheat.core.sim.MovementSimulation.Cheat;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Walks of 5 minutes ({@link MovementSimulation}) for the movement rules that need a fight, a ladder or a thin block:
 * KillAuraH, mini jumps, FastLadder and PhaseD, next to the same walk without the cheat.
 */
class MovementRulesTest {

    /** A hit every half second: the knockback taken, the sprint slowed by each hit, no aura. */
    @Test
    void aFightByHandFailsNothing() {
        for (long seed = 701; seed <= 706; seed++) {
            MovementSimulation[] ran = new MovementSimulation[1];
            Map<CheckType, Integer> flags = run(seed, ran, sim -> sim.hitEvery = 10);
            assertTrue(ran[0].hits > 300, "hits " + ran[0].hits);
            assertTrue(flags.isEmpty(), "seed " + seed + " flagged " + flags);
        }
    }

    /** A look that jumps in a fight and a walk that follows it, as 1.8.9's does: KillAuraH judges keys that turn back. */
    @Test
    void aWalkAlongAJumpingLookIsNotKillAuraH() {
        for (long seed = 711; seed <= 714; seed++) {
            Map<CheckType, Integer> flags = run(seed, new MovementSimulation[1], sim -> {
                sim.hitEvery = 10;
                sim.auraTurn = 20.0D;
            });
            assertFalse(flags.containsKey(CheckType.KILLAURA_H), "seed " + seed + " flagged " + flags);
        }
    }

    @Test
    void movementFixOfASweepingAuraIsKillAuraH() {
        for (long seed = 721; seed <= 724; seed++) {
            assertMovementFixFails(seed, 8.0D, 10);
        }
    }

    @Test
    void movementFixOfASwitchingAuraIsKillAuraH() {
        for (long seed = 731; seed <= 734; seed++) {
            assertMovementFixFails(seed, 20.0D, 10);
        }
    }

    /** Hits only every 1.5 s: still a fight (KillAuraH judges 40 ticks after an attack). */
    @Test
    void movementFixOfASlowAuraIsKillAuraH() {
        for (long seed = 741; seed <= 744; seed++) {
            assertMovementFixFails(seed, 20.0D, 30);
        }
    }

    private static void assertMovementFixFails(long seed, double turn, int every) {
        Map<CheckType, Integer> flags = run(seed, new MovementSimulation[1], sim -> {
            sim.hitEvery = every;
            sim.auraTurn = turn;
            sim.moveFix = true;
        });
        assertTrue(flags.getOrDefault(CheckType.KILLAURA_H, 0) > 0, "seed " + seed + ", " + turn + " degrees: " + flags);
        assertFalse(flags.containsKey(CheckType.PREDICTION_A), "its walk is a 1.8.9 walk: seed " + seed + " " + flags);
    }

    /** Mini jumps of 0.0625 to 0.3425 before each hit: the hit falls, and no 1.8.9 key makes that hop. */
    @Test
    void criticalsOutOfMiniJumpsArePredictionA() {
        double[] hops = {0.0625D, 0.1D, 0.2D, 0.3425D};
        for (int i = 0; i < hops.length; i++) {
            double hop = hops[i];
            MovementSimulation[] ran = new MovementSimulation[1];
            Map<CheckType, Integer> flags = run(751 + i, ran, sim -> {
                sim.hitEvery = 10;
                sim.hopMotion = hop;
            });
            assertTrue(ran[0].hopHits > 100, "hits out of a hop " + ran[0].hopHits);
            assertTrue(flags.getOrDefault(CheckType.PREDICTION_A, 0) > 0, "hop " + hop + " flagged " + flags);
        }
    }

    @Test
    void fastLadderIsPredictionA() {
        // 1.5x as FastLadder modules default to, and 1.2x.
        assertClimbFails(false, 1.5D);
        assertClimbFails(false, 1.2D);
    }

    @Test
    void fastLadderOnVinesIsPredictionA() {
        assertClimbFails(true, 1.5D);
        assertClimbFails(true, 1.2D);
    }

    /** Four walks that reach the ladder or the vine: the vanilla climb passes, the same climb scaled fails. */
    private static void assertClimbFails(boolean vines, double speed) {
        int climbs = 0;
        for (long seed = 761; seed <= 766; seed++) {
            MovementSimulation[] ran = new MovementSimulation[1];
            Map<CheckType, Integer> legit = run(seed, ran, sim -> sim.vines = vines);
            assertTrue(legit.isEmpty(), "climbs at 1.0x: seed " + seed + " flagged " + legit);
            Map<CheckType, Integer> flags = run(seed, ran, sim -> {
                sim.vines = vines;
                sim.branch = MovementSimulation.BRANCH_LADDER;
                sim.branchSpeed = speed;
            });
            if (ran[0].branchTicks < 10) {
                continue; // hardly on the ladder
            }
            climbs++;
            assertTrue(flags.getOrDefault(CheckType.PREDICTION_A, 0) > 0, (vines ? "vine " : "ladder ") + speed + "x, seed "
                    + seed + ": " + ran[0].branchTicks + " ticks up, flagged " + flags);
        }
        assertTrue(climbs >= 2, "walks that climb: " + climbs);
    }

    /** HClip through panes, bars, fences, gates and doors: by a block, by 0.6, and after positions left out. */
    @Test
    void clipsThroughThinBlocksArePhaseD() {
        for (int mode = 0; mode < 4; mode++) {
            int m = mode;
            MovementSimulation[] ran = new MovementSimulation[1];
            Map<CheckType, Integer> flags = run(771 + mode, ran, sim -> {
                sim.thinWalls = true;
                sim.clip = m == 0 ? 0.0D : m == 2 ? 0.6D : 1.0D;
                sim.clipThin = true;
                sim.clipAfterOmitted = m == 3;
                sim.pauseEvery = m == 3 ? 40 : 0;
            });
            if (m == 0) {
                assertEquals(0, ran[0].clips);
                assertTrue(flags.isEmpty(), "walks round the thin blocks: " + flags);
            } else {
                assertTrue(ran[0].clips > 0, "never clipped");
                assertTrue(flags.getOrDefault(CheckType.PHASE_D, 0) > 0, "mode " + m + ": " + ran[0].clips + " clips, flagged "
                        + flags);
            }
        }
    }

    private static Map<CheckType, Integer> run(long seed, MovementSimulation[] ran, Consumer<MovementSimulation> tweak) {
        return MovementSimulationTest.run(seed, Cheat.NONE, false, sim -> {
            ran[0] = sim;
            tweak.accept(sim);
        });
    }
}
