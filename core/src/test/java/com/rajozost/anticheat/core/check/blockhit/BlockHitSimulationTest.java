package com.rajozost.anticheat.core.check.blockhit;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.sim.NetworkSimulation;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * BlockHitA on five minutes of block-hitting over a simulated line: hands whose sword really comes down between the
 * hits, and AutoBlocks that hide it ({@link SwordDown}).
 */
class BlockHitSimulationTest {

    private static final int SECONDS = 300;

    private static final Map<String, Consumer<NetworkSimulation.Config>> LINES = new LinkedHashMap<>();
    private static final Map<String, Consumer<NetworkSimulation.Config>> FRAMES = new LinkedHashMap<>();
    private static final Map<String, Consumer<NetworkSimulation.Config>> HANDS = new LinkedHashMap<>();

    static {
        LINES.put("20 ms", c -> line(c, 10, 3, 0));
        LINES.put("80 ms", c -> line(c, 40, 15, 0));
        LINES.put("150 ms, 1 % loss", c -> line(c, 75, 40, 0.01));
        LINES.put("60 ms, 3 % loss", c -> line(c, 30, 10, 0.03));
        LINES.put("40 ms, Wi-Fi stalls", c -> {
            line(c, 20, 8, 0);
            stalls(c.down, 3, 30, 120);
            stalls(c.up, 3, 30, 120);
        });
        LINES.put("20 ms, server at 14 TPS", c -> c.serverTickMs = 70);

        FRAMES.put("60 fps", c -> c.fps = 60);
        FRAMES.put("15 fps", c -> c.fps = 15);
        FRAMES.put("200 fps with hitches", c -> hitches(c, 200, 6, 50, 150));
        FRAMES.put("60 fps with freezes", c -> hitches(c, 60, 1, 100, 400));

        HANDS.put("as fast as hands go", c -> hand(c, 50, 50, 0.25));
        HANDS.put("a tick or two down", c -> hand(c, 110, 130, 0.35));
        HANDS.put("mostly blocking", c -> hand(c, 200, 100, 0.3));
    }

    private static void line(NetworkSimulation.Config c, double baseMs, double jitterMs, double loss) {
        c.down.baseMs = c.up.baseMs = baseMs;
        c.down.jitterMs = c.up.jitterMs = jitterMs;
        c.down.loss = c.up.loss = loss;
    }

    private static void stalls(NetworkSimulation.Link l, double perSecond, double minMs, double maxMs) {
        l.burstsPerSecond = perSecond;
        l.burstMinMs = minMs;
        l.burstMaxMs = maxMs;
    }

    private static void hitches(NetworkSimulation.Config c, double fps, double perSecond, long minMs, long maxMs) {
        c.fps = fps;
        c.longFramesPerSecond = perSecond;
        c.longFrameMinMs = minMs;
        c.longFrameMaxMs = maxMs;
    }

    private static void hand(NetworkSimulation.Config c, double upMs, double downMs, double sigma) {
        c.blockUpMs = upMs;
        c.blockDownMs = downMs;
        c.blockSigma = sigma;
    }

    /** One fight of five minutes. */
    private static final class Run {
        /** The highest the sum over the releases got, as a share of its limit. */
        double highest;
        /** Seconds until the first flag, and its text; null for none. */
        double flaggedAt;
        String flag;
    }

    private static Run run(long seed, Consumer<NetworkSimulation.Config> tweak) {
        NetworkSimulation.Config c = new NetworkSimulation.Config();
        c.seed = seed;
        c.movingTarget = true;
        c.durationMs = SECONDS * 1000;
        c.fights = new long[][]{{2_000, SECONDS * 1000}};
        tweak.accept(c);
        Run run = new Run();
        PlayerContext player = new PlayerContext(new UUID(0, 1), "t");
        Violation[] first = new Violation[1];
        BlockHitChecks checks = new BlockHitChecks(CheckConfig::defaults, v -> {
            if (v.confirmed && first[0] == null) {
                first[0] = v;
            }
        });
        player.addListeners(checks);
        player.addTickListener((p, nanos) -> {
            run.highest = Math.max(run.highest, checks.hidden());
            if (first[0] != null && run.flag == null) {
                run.flag = first[0].detail;
                run.flaggedAt = (nanos - c.offsetNanos) / 1e9;
            }
        });
        new NetworkSimulation(c, player).run();
        return run;
    }

    @Test
    void handsAreNotFlaggedWhateverTheLineAndTheFrames() {
        long seed = 1;
        for (Map.Entry<String, Consumer<NetworkSimulation.Config>> line : LINES.entrySet()) {
            for (Map.Entry<String, Consumer<NetworkSimulation.Config>> frames : FRAMES.entrySet()) {
                for (Map.Entry<String, Consumer<NetworkSimulation.Config>> hand : HANDS.entrySet()) {
                    Run run = run(seed++, line.getValue().andThen(frames.getValue()).andThen(hand.getValue()));
                    String name = line.getKey() + ", " + frames.getKey() + ", " + hand.getKey();
                    assertNull(run.flag, () -> name + ": " + run.flag);
                    assertTrue(run.highest < 0.75D, () -> name + ": " + run.highest + " of the limit");
                }
            }
        }
    }

    /**
     * Every hit makes the next frame take longer (its particles and sounds, on a weak PC), and the hand lets the sword
     * down in that frame: the server gets the release late and the next block on time, again and again. The weakest PC
     * works 40 ms on every tick too.
     */
    @Test
    void aClientThatHitchesAtItsHitsIsNotFlagged() {
        LINES.put("10 ms", c -> line(c, 5, 1, 0));
        FRAMES.put("1000 fps", c -> c.fps = 1000);
        FRAMES.put("30 fps", c -> c.fps = 30);
        FRAMES.put("15 fps, ticks of 40 ms", c -> {
            c.fps = 15;
            c.tickCostMs = 40;
        });
        long seed = 1;
        for (String line : new String[]{"10 ms", "80 ms", "150 ms, 1 % loss"}) {
            for (String frames : new String[]{"1000 fps", "60 fps", "30 fps", "15 fps, ticks of 40 ms"}) {
                for (double hitch : new double[]{20, 40, 60, 80}) {
                    Run run = run(seed++, LINES.get(line).andThen(FRAMES.get(frames)).andThen(c -> {
                        hand(c, 80, 130, 0.3);
                        c.hitFrameMs = hitch;
                    }));
                    String name = line + ", " + frames + ", " + hitch + " ms longer at a hit";
                    assertNull(run.flag, () -> name + ": " + run.flag);
                    assertTrue(run.highest < 0.75D, () -> name + ": " + run.highest + " of the limit");
                }
            }
        }
    }

    /** A module's rhythm alone is not what this check is about. */
    @Test
    void aModuleThatHidesNothingIsNotFlagged() {
        long seed = 1;
        for (Map.Entry<String, Consumer<NetworkSimulation.Config>> line : LINES.entrySet()) {
            for (int down = 1; down <= 2; down++) {
                int ticks = down;
                Run run = run(seed++, line.getValue().andThen(c -> {
                    autoBlock(c, ticks);
                    c.cheatChance = 0.0D;
                }));
                assertNull(run.flag, () -> line.getKey() + ": " + run.flag);
                assertTrue(run.highest < 0.75D, () -> line.getKey() + ": " + run.highest + " of the limit");
            }
        }
    }

    /** Every release waits for the next block, with everything else the client sends meanwhile. */
    private static void autoBlock(NetworkSimulation.Config c, int downTicks) {
        c.cheat = NetworkSimulation.Cheat.AUTOBLOCK;
        c.downTicks = downTicks;
        c.cheatMs = downTicks * 50L;
        c.cheatChance = 1.0D;
        c.blinkHoldsKeepAlives = true;
    }

    private static void flagged(String name, double seconds, Consumer<NetworkSimulation.Config> cheat) {
        for (long seed = 1; seed <= 3; seed++) {
            Run run = run(seed, cheat);
            assertNotNull(run.flag, () -> name + ": highest " + run.highest + " of the limit");
            assertTrue(run.flaggedAt <= seconds, () -> name + ": after " + run.flaggedAt + " s");
        }
    }

    @Test
    void autoBlockThatHidesItsReleaseIsFlagged() {
        for (String line : new String[]{"20 ms", "80 ms"}) {
            flagged("1 tick, " + line, 25, LINES.get(line).andThen(c -> autoBlock(c, 1)));
            flagged("3 ticks, " + line, 35, LINES.get(line).andThen(c -> autoBlock(c, 3)));
        }
        flagged("1 tick, with loss", 60, LINES.get("60 ms, 3 % loss").andThen(c -> autoBlock(c, 1)));
    }

    /** The transaction answers go ahead of what waits, and show that the client was not in a long frame. */
    @Test
    void autoBlockThatLetsItsAnswersPassIsFlagged() {
        Consumer<NetworkSimulation.Config> cheat = c -> {
            autoBlock(c, 1);
            c.blinkHoldsKeepAlives = false;
            c.blinkPassesAnswers = true;
        };
        flagged("answers pass, 20 ms", 25, LINES.get("20 ms").andThen(cheat));
        flagged("answers pass, 80 ms", 25, LINES.get("80 ms").andThen(cheat));
        flagged("answers pass, with loss", 120, LINES.get("60 ms, 3 % loss").andThen(cheat));
    }

    /** Everything from block to block at once: most other ticks are as close together, but the release always is. */
    @Test
    void autoBlockThatSendsEverythingWithTheBlockIsFlagged() {
        for (String line : new String[]{"20 ms", "80 ms", "150 ms, 1 % loss"}) {
            flagged("all at once, " + line, 60, LINES.get(line).andThen(c -> {
                autoBlock(c, 2);
                c.upTicksMin = c.upTicksMax = 4;
                c.cheatMs = 1_000;
                c.holdsBlock = true;
            }));
        }
    }
}
