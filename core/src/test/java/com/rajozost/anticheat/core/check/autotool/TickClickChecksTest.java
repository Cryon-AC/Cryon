package com.rajozost.anticheat.core.check.autotool;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.sim.SwapSimulation;
import com.rajozost.anticheat.core.sim.SwapSimulation.Config;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Random;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** AutoToolE: macros that click when a tick has just ended, against hands on any line and computer. */
class TickClickChecksTest {

    private static final class Session {
        private boolean confirmed;
        private int reports;
        private double most;
        private long judged;

        Session(Config c) {
            PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
            TickClickChecks checks = new TickClickChecks(CheckConfig::defaults, this::raise);
            ctx.addListeners(checks);
            ctx.addListeners((PlayerContext.TickListener) (player, nanos) -> most = Math.max(most, checks.evidence()));
            new SwapSimulation(c, ctx).run();
            judged = checks.judged();
        }

        private void raise(Violation v) {
            reports++;
            confirmed |= v.confirmed;
        }
    }

    /** Five minutes each. */
    private static Session[] sessions(int count, Consumer<Config> as) {
        return IntStream.range(0, count).parallel().mapToObj(seed -> {
            Random r = new Random(seed * 131L + 5L);
            Config c = new Config();
            c.seed = seed;
            c.ticks = 6000;
            c.protocol = seed % 2 == 0 ? Protocols.V1_21_11 : Protocols.V1_21_4;
            c.fps = 25D + r.nextInt(250);
            c.uses = seed % 3 == 0;
            c.onBlocks = seed % 2 == 0;
            c.weapon = 1 + seed % 8;
            as.accept(c);
            return new Session(c);
        }).toArray(Session[]::new);
    }

    private static double most(Session[] sessions) {
        assertEquals(0, Arrays.stream(sessions).mapToInt(s -> s.reports).sum());
        return Arrays.stream(sessions).mapToDouble(s -> s.most).max().orElse(0D);
    }

    @Test
    void handsAreClean() {
        Session[] calm = sessions(48, c -> { });
        assertTrue(most(calm) < 3D, "" + most(calm));
        assertTrue(Arrays.stream(calm).mapToLong(s -> s.judged).sum() > 10_000L);
        // Every packet held up on its own, by more than a line that anybody plays on.
        for (double jitter : new double[]{5D, 15D, 40D}) {
            double most = most(sessions(24, c -> {
                c.jitter = jitter;
                c.hitches = 1D;
                c.frameSpread = 0.3D;
            }));
            assertTrue(most < 9D, jitter + " ms: " + most);
        }
    }

    @Test
    void macrosBetweenTicksAreCaught() {
        for (int ticks : new int[]{0, 1, 2}) {
            Session[] macros = sessions(16, c -> {
                c.afterTick = true;
                c.macroMin = ticks;
                c.macroMax = ticks + 2; // drawn anew each time
                c.fps = 60D + 30D * (c.seed % 7);
                c.jitter = c.seed % 4;
            });
            assertEquals(macros.length, Arrays.stream(macros).filter(s -> s.confirmed).count(), ticks + " ticks");
        }
    }

    /** Most of the clicks are the player's own. */
    @Test
    void macrosAmongTheirOwnClicksAreCaught() {
        Session[] macros = sessions(16, c -> {
            c.afterTick = true;
            c.macroMin = 1;
            c.macroMax = 4;
            c.fps = 120D;
            c.swordHits = 0.95D;
            c.uses = false;
        });
        assertTrue(Arrays.stream(macros).filter(s -> s.confirmed).count() >= 15);
    }

    /** A macro within the tick clicks where the game does: it is judged by its rhythm (AutoToolC and D). */
    @Test
    void macrosWithinTheTickAreNotJudged() {
        most(sessions(16, c -> {
            c.macroMin = 1;
            c.macroMax = 1;
        }));
    }
}
