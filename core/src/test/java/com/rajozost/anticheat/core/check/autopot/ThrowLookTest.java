package com.rajozost.anticheat.core.check.autopot;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.sim.ModernServer;
import com.rajozost.anticheat.core.sim.ThrowSimulation;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** AutoPotD against hands and modules of {@link ThrowSimulation}. */
class ThrowLookTest {

    private static final int PLAYERS = 6;
    private static final CheckConfig CONFIG = CheckConfig.defaults();

    private long judged;

    private List<Violation> play(int protocol, long seed, Consumer<ThrowSimulation.Config> tweak) {
        return play(protocol, Protocols.V1_8, seed, tweak);
    }

    /** On a modern server every rule of AutoPot counts. */
    private List<Violation> play(int protocol, int server, long seed, Consumer<ThrowSimulation.Config> tweak) {
        ThrowSimulation.Config cfg = new ThrowSimulation.Config();
        cfg.seed = seed;
        cfg.named = Protocols.useNamesRotation(protocol, server);
        tweak.accept(cfg);
        List<Violation> raised = new ArrayList<>();
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
        AutoPotChecks checks = new AutoPotChecks(() -> CONFIG, v -> {
            if (v.check == CheckType.AUTOPOT_D || server != Protocols.V1_8) {
                raised.add(v);
            }
        });
        ctx.addListeners(checks);
        ctx.clientVersion(0, protocol);
        ConnectionEvents on = ModernServer.of(server, ctx);
        on.serverHealth(0, 20.0F, 20);
        if (protocol >= Protocols.V1_21_2) {
            on.clientTickEnd(0);
        }
        new ThrowSimulation(cfg, on).run();
        judged = checks.throwsJudged();
        return raised;
    }

    private void caught(String name, Consumer<ThrowSimulation.Config> tweak) {
        for (int i = 1; i <= PLAYERS; i++) {
            assertTrue(play(47, i, tweak).stream().anyMatch(v -> v.confirmed), name + ", player " + i);
        }
    }

    private void clean(String name, Consumer<ThrowSimulation.Config> tweak) {
        clean(name, 90L, tweak);
    }

    private void clean(String name, long least, Consumer<ThrowSimulation.Config> tweak) {
        for (int i = 1; i <= PLAYERS; i++) {
            assertEquals(0, play(47, i, tweak).size(), name + ", player " + i);
            assertTrue(judged >= least, name + ": " + judged);
        }
    }

    @Test
    void silentRotationsOverSeveralTicksAreCaught() {
        for (int ticks = 1; ticks <= 4; ticks++) {
            int held = ticks;
            for (int item : new int[] {373, 368}) {
                caught(item + " held " + held + " ticks", c -> {
                    c.moduleTicks = held;
                    c.item = item;
                });
            }
        }
        caught("draws its pitch anew every tick", c -> {
            c.moduleTicks = 3;
            c.moduleShakes = true;
        });
    }

    @ParameterizedTest
    @CsvSource({"765,766", "766,774", "767,774", "769,774", "774,774", "776,776"})
    void onAModernServerModulesAreCaughtAndHandsPass(int protocol, int server) {
        for (int i = 1; i <= PLAYERS; i++) {
            int item = i % 2 == 0 ? ConnectionEvents.ITEM_WIND_CHARGE : 438;
            for (double ms : new double[] {40, 80, 130}) {
                List<Violation> hand = play(protocol, server, i, c -> {
                    c.item = item;
                    c.data = 5;
                    c.downMs = ms;
                    c.upMs = ms;
                    c.hangs = 0.1;
                });
                assertEquals("[]", hand.toString(), "turns in " + ms + " ms, player " + i);
                assertTrue(judged > 50L, judged + " throws judged");
            }
            for (int ticks = 1; ticks <= 3; ticks++) {
                int held = ticks;
                List<Violation> module = play(protocol, server, i, c -> {
                    c.item = item;
                    c.data = 5;
                    c.moduleTicks = held;
                });
                assertTrue(module.stream().anyMatch(v -> v.confirmed), "held " + held + " ticks, player " + i);
            }
        }
    }

    @Test
    void handsPass() {
        for (double ms : new double[] {40, 60, 80, 120}) {
            for (double to : new double[] {70, 85, 150}) {
                clean("turns in " + ms + " ms to " + to, c -> {
                    c.downMs = ms;
                    c.upMs = ms;
                    c.downTo = to;
                });
            }
        }
        for (double fps : new double[] {10, 15, 22, 30}) {
            // Two ticks out of one frame are not judged: at 10 and 15 frames a second that is nearly every throw.
            for (double ms : new double[] {60, 80}) {
                clean(fps + " frames a second, turns in " + ms, fps < 20 ? 0L : 90L, c -> {
                    c.fps = fps;
                    c.downMs = ms;
                    c.upMs = ms;
                });
            }
        }
        clean("frames hang", 50L, c -> c.hangs = 0.3);
    }

    @Test
    void handsThatComeBackToTheSamePixelPass() {
        for (double sensitivity = 0; sensitivity <= 1; sensitivity += 0.2) {
            double share = sensitivity;
            clean("sensitivity " + share, c -> {
                c.throwsDone = 200;
                c.sensitivity = share;
                c.wander = 0;
                c.sideways = 0;
                c.error = 0.01;
                c.precision = 0.1;
            });
        }
    }

    @Test
    void drinksAndBlocksAreNoThrows() {
        // A drinkable potion of healing, a sword.
        assertEquals(0, play(47, 1, c -> {
            c.moduleTicks = 2;
            c.data = 8197;
        }).size());
        assertEquals(0L, judged);
        assertEquals(0, play(47, 1, c -> {
            c.moduleTicks = 2;
            c.item = 276;
            c.data = 0;
        }).size());
        assertEquals(0L, judged);
    }
}
