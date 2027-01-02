package com.rajozost.anticheat.core.check.autoblock;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.badpackets.BadPacketsChecks;
import com.rajozost.anticheat.core.check.killaura.KillAuraChecks;
import com.rajozost.anticheat.core.check.prediction.PredictionChecks;
import com.rajozost.anticheat.core.movement.PredictionWorld;
import com.rajozost.anticheat.core.sim.SwordFightSimulation;
import com.rajozost.anticheat.core.sim.SwordFightSimulation.Style;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A client that keeps its releases back (NoItemRelease) and one that block-hits by hand, in the same fight. In a crit
 * fight a block follows every hit, and the packet for the sword's wear ends most of them before the key is up, unless it
 * waits for the end of the block ({@code SwordWear}): then the first missing release shows.
 */
class SwordFightTest {

    private static final double[] ONE_WAY_MS = {5, 25, 50, 100};
    private static final int SEEDS = 10;

    /** Seconds to the first confirmed failure of each rule in one fight; {@code failures}: what failed at all. */
    private static final class Fight {
        final Map<CheckType, Double> confirmed = new EnumMap<>(CheckType.class);
        final List<String> failures = new ArrayList<>();
        /** Releases kept back when the first rule was sure. */
        int keptBack = Integer.MAX_VALUE;
        final SwordFightSimulation simulation;
        private long now;

        Fight(long seed, Style style, double oneWayMs, Consumer<SwordFightSimulation.Config> tweak) {
            SwordFightSimulation.Config c = new SwordFightSimulation.Config();
            c.seed = seed;
            c.style = style;
            c.latencyMs = oneWayMs;
            tweak.accept(c);
            PlayerContext player = new PlayerContext(UUID.randomUUID(), "Fighter");
            CheckConfig config = CheckConfig.defaults();
            ViolationSink sink = this::failed;
            PredictionChecks prediction = new PredictionChecks(() -> config, sink);
            player.addListeners(new KillAuraChecks(() -> config, sink));
            player.addListeners(new AutoBlockChecks(() -> config, sink));
            player.addListeners(new BadPacketsChecks(() -> config, sink));
            player.addListeners(prediction);
            PredictionWorld world = new Flat();
            player.addTickListener((p, nanos) -> {
                now = nanos;
                prediction.drain(world);
            });
            simulation = new SwordFightSimulation(c, player);
            simulation.run();
            assertTrue(prediction.judged() > c.durationMs / 100, "PredictionA judged " + prediction.judged());
        }

        private void failed(Violation v) {
            failures.add(now / 1_000_000L + " ms " + v.check.id() + " " + v.detail);
            if (v.confirmed) {
                keptBack = Math.min(keptBack, simulation.releases);
                confirmed.putIfAbsent(v.check, now / 1e9D);
            }
        }

        double first(CheckType... rules) {
            double first = Double.POSITIVE_INFINITY;
            for (CheckType rule : rules) {
                first = Math.min(first, confirmed.getOrDefault(rule, Double.POSITIVE_INFINITY));
            }
            return first;
        }
    }

    private static final class Flat implements PredictionWorld {
        @Override
        public int state(int x, int y, int z) {
            return SwordFightSimulation.flat(x, y, z);
        }

        @Override
        public void at(long acked) {
        }

        @Override
        public int depthStrider() {
            return 0;
        }

        @Override
        public boolean alone(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
            return true;
        }
    }

    @Test
    void blockHitsByHandNeverFail() {
        int released = 0;
        int ended = 0;
        for (Style style : Style.values()) {
            for (double oneWayMs : ONE_WAY_MS) {
                for (int seed = 1; seed <= SEEDS * 3; seed++) {
                    long n = seed;
                    Fight fight = new Fight(seed, style, oneWayMs, c -> {
                        c.breakable = n % 2 == 0;
                        c.blockFix = n % 3 != 0;
                        c.wearWaits = n % 8 > 3;
                        c.opponentMoves = n % 7 != 0;
                        c.jitterMs = n % 5 * 20;
                        c.fps = n % 4 == 0 ? 25 : 200;
                        c.blockMs = 60 + 40 * (n % 4);
                    });
                    released += fight.simulation.releases;
                    ended += fight.simulation.endedByServer;
                    assertEquals(new ArrayList<String>(), fight.failures,
                            style + ", one way " + oneWayMs + " ms, seed " + seed);
                }
            }
        }
        assertTrue(released > 10_000 && ended > 1_000, released + " blocks released, " + ended + " ended by the server");
    }

    /** Whatever the ping, the frame rate and the jitter: one missing release in a crit fight is enough. */
    @Test
    void noItemReleaseIsCaughtAtTheFirstReleaseItKeepsBack() {
        for (Style style : Style.values()) {
            for (double oneWayMs : new double[]{1, 5, 25, 50, 100}) {
                for (int seed = 1; seed <= SEEDS * 2; seed++) {
                    long n = seed;
                    Fight fight = new Fight(seed, style, oneWayMs, c -> {
                        c.noRelease = true;
                        c.breakable = n % 4 != 0;
                        c.opponentMoves = n % 2 == 0;
                        c.jitterMs = n % 3 * 20;
                        c.fps = n % 5 == 0 ? 25 : 200;
                        c.durationMs = 5_000;
                    });
                    assertTrue(fight.keptBack <= (style == Style.CRITS ? 1 : 2), style + ", one way " + oneWayMs
                            + " ms, seed " + seed + ": sure after " + fight.keptBack);
                }
            }
        }
    }

    @Test
    void noItemReleaseIsCaughtInTheFirstCritsWithoutTheWait() {
        for (double oneWayMs : ONE_WAY_MS) {
            double[] seconds = new double[SEEDS * 2];
            for (int seed = 1; seed <= seconds.length; seed++) {
                boolean moves = seed % 2 == 0;
                Fight fight = new Fight(seed, Style.CRITS, oneWayMs, c -> {
                    c.noRelease = true;
                    c.wearWaits = false;
                    c.opponentMoves = moves;
                    c.durationMs = 20_000;
                });
                seconds[seed - 1] = fight.first(CheckType.PREDICTION_A, CheckType.BADPACKETS_G);
            }
            Arrays.sort(seconds);
            assertTrue(seconds[seconds.length / 2] < 4.0D && seconds[seconds.length - 1] < 14.0D,
                    "one way " + oneWayMs + " ms: " + Arrays.toString(seconds));
        }
    }

    /** Two proven failures minutes apart are enough: the blocks between them prove nothing. */
    @Test
    void everyRuleConfirmsNoItemReleaseInACritFight() {
        for (double oneWayMs : ONE_WAY_MS) {
            for (int seed = 1; seed <= SEEDS; seed++) {
                Fight fight = new Fight(seed, Style.CRITS, oneWayMs, c -> c.noRelease = true);
                for (CheckType rule : new CheckType[]{CheckType.AUTOBLOCK_A, CheckType.BADPACKETS_G,
                        CheckType.AUTOBLOCK_C, CheckType.PREDICTION_A}) {
                    assertTrue(fight.confirmed.containsKey(rule), rule.id() + ", one way " + oneWayMs + " ms, seed "
                            + seed);
                }
            }
        }
    }
}
