package com.rajozost.anticheat.core.check.autoclicker;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.sim.HumanClicks;
import com.rajozost.anticheat.core.sim.TwoFingers;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.ToDoubleFunction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Butterfly clicking with two steady fingers passes, and programs as fast as they are do not. */
class TwoFingersTest {

    private static final int SESSIONS = 40;
    private static final double SESSION_MS = 180_000.0D;

    /** Sessions with a confirmed flag, per rule. */
    private static Map<CheckType, Integer> confirmed(int sessions, ToDoubleFunction<Random> delay, Function<Random, List<Double>> hand) {
        Map<CheckType, Integer> all = new EnumMap<>(CheckType.class);
        for (int k = 0; k < sessions; k++) {
            Random r = new Random(k * 7_919L + 17);
            List<Double> presses = hand != null ? hand.apply(r) : new ArrayList<>();
            for (double t = 1_000.0D; hand == null && t < SESSION_MS; t += delay.applyAsDouble(r)) {
                presses.add(t);
            }
            PlayerContext player = new PlayerContext(new UUID(1L, k), "p");
            AutoClickerChecks checks = new AutoClickerChecks(CheckConfig::defaults, v -> { });
            player.addTickListener(checks);
            int next = 0;
            for (long tick = 1; tick * 50 <= SESSION_MS; tick++) {
                long nanos = tick * 50_000_000L;
                for (; next < presses.size() && presses.get(next) < tick * 50; next++) {
                    player.clientSwing(nanos);
                }
                player.clientFlying(nanos, false, 0, 0, 0, false, 0, 0, true);
            }
            for (CheckType rule : CheckType.values()) {
                if (rule.family().equals("AutoClicker") && checks.violations(rule) > 0) {
                    all.merge(rule, 1, Integer::sum);
                }
            }
        }
        return all;
    }

    /** Before {@link GapSpread} four of five sessions at 16 clicks a second had a confirmed flag. */
    @Test
    void twoFingersInTurnsPass() {
        Map<String, Map<CheckType, Integer>> flagged = new TreeMap<>();
        for (double cps = 11.0D; cps <= 17.0D; cps++) {
            for (double turn : new double[]{0.5D, 0.35D, 0.2D}) {
                TwoFingers hand = new TwoFingers();
                hand.cps = cps;
                hand.turn = turn;
                Map<CheckType, Integer> found = confirmed(SESSIONS, null, r -> hand.session(r, SESSION_MS));
                if (!found.isEmpty()) {
                    flagged.put(cps + " CPS, turn " + turn, found);
                }
            }
        }
        // 40 hours of clicking, by a hand steadier than any recorded one: one session of 12 CPS in uneven turns.
        assertTrue(flagged.size() <= 1 && flagged.values().stream().flatMap(m -> m.values().stream())
                .mapToInt(n -> n).sum() <= 1, flagged.toString());
    }

    @Test
    void randomDelaysAreCaught() {
        int[][] bounds = {{50, 100}, {60, 90}, {62, 83}, {65, 80}, {70, 130}, {83, 125}, {60, 150}};
        for (int[] b : bounds) {
            Map<CheckType, Integer> found = confirmed(10, r -> b[0] + r.nextDouble() * (b[1] - b[0]), null);
            assertTrue(found.values().stream().mapToInt(n -> n).max().orElse(0) >= 9, b[0] + "-" + b[1] + " ms " + found);
        }
    }

    /** A double click in every block is a hand's, not a shortest delay: AutoClickerH confirmed 13 of these 80 sessions. */
    @Test
    void doubleClicksAreNoLowerBound() {
        int found = 0;
        for (double mean : new double[]{80.0D, 90.0D}) {
            HumanClicks.Skill skill = new HumanClicks.Skill("double clicks", mean, 0.15D, 0.08D, 0.02D, 200.0D, 0.1D, 0.2D);
            found += confirmed(SESSIONS, null, r -> oneFinger(skill, r)).getOrDefault(CheckType.AUTOCLICKER_H, 0);
        }
        assertTrue(found <= 2, found + " of " + 2 * SESSIONS);
    }

    /** The steadiest hand that was recorded: its tempo falls in every fight and comes back after it. */
    @Test
    void steadyHandsThatTirePassG() {
        int found = confirmed(SESSIONS, null, r -> oneFinger(HumanClicks.CORPUS[0], r))
                .getOrDefault(CheckType.AUTOCLICKER_G, 0);
        assertTrue(found <= 1, found + " of " + SESSIONS);
    }

    @Test
    void fixedDelaysAreCaught() {
        for (int[] b : new int[][]{{100, 100}, {90, 110}, {125, 155}, {180, 200}}) {
            Map<CheckType, Integer> found = confirmed(10, r -> b[0] + r.nextDouble() * (b[1] - b[0]), null);
            assertEquals(10, found.getOrDefault(CheckType.AUTOCLICKER_G, 0), b[0] + "-" + b[1] + " ms");
        }
    }

    /** Fights of 4-16 s with 1-9 s between them. */
    private static List<Double> oneFinger(HumanClicks.Skill skill, Random r) {
        HumanClicks hand = new HumanClicks(skill, r);
        List<Double> presses = new ArrayList<>();
        for (double t = 1_000.0D; t < SESSION_MS; t += 1_000.0D + r.nextInt(8_000)) {
            hand.start(t);
            for (double end = t + 4_000.0D + r.nextInt(12_000); t < end; t += hand.interval()) {
                presses.add(t);
            }
            hand.stop(t);
        }
        return presses;
    }

    /** A program whose shortest delay is under a tick has gaps of 0 ticks as well, and is still caught. */
    @Test
    void delaysUnderATickAreCaught() {
        for (int[] b : new int[][]{{20, 120}, {30, 150}}) {
            Map<CheckType, Integer> found = confirmed(10, r -> b[0] + r.nextDouble() * (b[1] - b[0]), null);
            assertTrue(found.getOrDefault(CheckType.AUTOCLICKER_H, 0) >= 9, b[0] + "-" + b[1] + " ms " + found);
        }
    }

    /** Two seconds of more than a click a tick, six of nothing: no two fingers in turns are that fast. */
    @Test
    void burstsFasterThanTwoFingersAreCaught() {
        double[] left = {2_000.0D};
        Map<CheckType, Integer> found = confirmed(10, r -> {
            double gap = 41.7D * (0.7D + 0.6D * r.nextDouble());
            left[0] -= gap;
            if (left[0] > 0.0D) {
                return gap;
            }
            left[0] = 2_000.0D;
            return 6_000.0D;
        }, null);
        assertTrue(found.values().stream().mapToInt(n -> n).max().orElse(0) >= 9, found.toString());
    }

    @Test
    void fasterThanTicksNeedsAllTheGapsAskedFor() {
        GapSpread spread = new GapSpread();
        for (int k = 0; k < 600; k++) {
            spread.add(k % 10 == 0 ? 0 : 1);
            assertEquals(k >= 149, spread.fasterThanTicks(150));
        }
        assertTrue(spread.fasterThanTicks(700), "as many as it keeps");
        for (int k = 0; k < 150; k++) {
            spread.add(1);
        }
        assertFalse(spread.fasterThanTicks(150), "exactly a click a tick");
    }

    /** What two gaps in a row vary by more than one, and what eight do, with gaps of 1 and 2 ticks as they fall. */
    @Test
    void spreadTellsDrawnFromScheduled() {
        Random r = new Random(1);
        GapSpread drawn = new GapSpread();
        GapSpread schedule = new GapSpread();
        for (int k = 0, at = 0; k < 200; k++) {
            drawn.add(r.nextDouble() < 0.6D ? 1 : 2);
            int next = (int) ((k + 1) * 1.4D);
            schedule.add(next - at);
            at = next;
        }
        assertTrue(drawn.drawn(200));
        assertTrue(drawn.drawnWide(200));
        assertTrue(drawn.slowInPairs(150));
        assertFalse(drawn.scheduled(200));
        assertFalse(schedule.drawn(200));
        assertFalse(schedule.slowInPairs(150));
        assertTrue(schedule.scheduled(200));
    }

    @Test
    void onlyOnesGoesOnOverAPause() {
        GapSpread spread = new GapSpread();
        for (int k = 0; k < 24; k++) {
            spread.add(k == 12 ? 9 : 1);
        }
        assertTrue(spread.onlyOnes(20));
        assertFalse(spread.onlyOnes(24), "more than there were");
        spread.add(2);
        spread.add(1);
        assertFalse(spread.onlyOnes(20));
    }
}
