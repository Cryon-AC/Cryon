package com.rajozost.anticheat.core.check.refill;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.sim.LootSimulation;
import com.rajozost.anticheat.core.sim.LootSimulation.Order;
import com.rajozost.anticheat.core.sim.LootSimulation.Style;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** RefillC against hands and modules of {@link LootSimulation} that fill the hotbar with potions. */
class RefillPaceTest {

    private static final int PLAYERS = 6;

    private long judged;

    private List<Violation> play(int protocol, long seed, Consumer<LootSimulation.Config> tweak) {
        LootSimulation.Config cfg = new LootSimulation.Config();
        cfg.seed = seed;
        cfg.refill = true;
        cfg.chests = 150;
        tweak.accept(cfg);
        List<Violation> raised = new ArrayList<>();
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
        RefillPaceChecks checks = new RefillPaceChecks(CheckConfig::defaults, raised::add);
        ctx.addListeners(checks);
        ctx.clientVersion(0, protocol);
        new LootSimulation(cfg, ctx).run();
        judged = checks.waysJudged();
        return raised;
    }

    private void caught(String name, int protocol, Consumer<LootSimulation.Config> tweak) {
        for (int i = 1; i <= PLAYERS; i++) {
            List<Violation> raised = play(protocol, i, tweak);
            assertTrue(raised.stream().anyMatch(v -> v.confirmed), name + ", player " + i);
            assertEquals(CheckType.REFILL_C, raised.get(0).check);
            assertTrue(raised.get(0).detail.startsWith("Refill: "), raised.get(0).detail);
        }
    }

    private void clean(String name, Consumer<LootSimulation.Config> tweak) {
        for (int i = 1; i <= PLAYERS; i++) {
            assertEquals(0, play(47, i, tweak).size(), name + ", player " + i);
            assertTrue(judged > 0L, name);
        }
    }

    private static Consumer<LootSimulation.Config> module(Order order, double potions, int min, int max) {
        return c -> {
            c.style = Style.STEALER;
            c.order = order;
            c.potions = potions;
            c.minDelayMs = min;
            c.maxDelayMs = max;
            c.jitterMs = 10;
        };
    }

    @Test
    void refillsThatStartLikeAHandAreCaught() {
        for (int[] delay : new int[][] {{0, 50}, {50, 50}, {50, 100}, {150, 200}, {200, 250}}) {
            for (double potions : new double[] {1.0, 0.6}) {
                String name = potions + " potions, " + delay[0] + "-" + delay[1] + " ms";
                caught(name + " in order", 47, module(Order.ROWS, potions, delay[0], delay[1]));
                caught(name + " in any order", 47, module(Order.ANY, potions, delay[0], delay[1]));
            }
        }
    }

    @Test
    void handsPass() {
        for (Order order : Order.values()) {
            clean("fast hand " + order, c -> {
                c.order = order;
                c.bitsPerSecond = 12;
            });
            clean("keeps a beat " + order, c -> {
                c.order = order;
                c.potions = 0.6;
                c.beatMs = 200;
            });
        }
        clean("sweeps with quick clicks", c -> {
            c.style = Style.SPAM;
            c.order = Order.ROWS;
            c.sweepSpeed = 14;
        });
        for (int speed : new int[] {12, 40, 70}) {
            clean("drags over " + speed + " slots a second", c -> {
                c.style = Style.DRAG;
                c.order = Order.ROWS;
                c.sweepSpeed = speed;
            });
        }
    }

    @Test
    void clientsWithoutAnInventoryPacketAreJudgedToo() {
        // 1.12.2 sends no C16 and skips idle ticks.
        caught("1.12.2", 340, module(Order.ROWS, 0.6, 150, 200).andThen(c -> {
            c.idlePackets = false;
            c.jitterMs = 3;
        }));
    }

    @Test
    void clicksWithoutAStackAreNotJudged() {
        assertEquals(0, play(756, 1, module(Order.ANY, 0.6, 150, 200).andThen(c -> c.stacks = false)).size());
        assertEquals(0L, judged);
    }

    /** Number keys carry no stack: only two slots in one tick that no mouse crosses speak against them. */
    private List<Violation> numberKeys(int from, int to) {
        List<Violation> raised = new ArrayList<>();
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
        ctx.addListeners(new RefillPaceChecks(CheckConfig::defaults, raised::add));
        ctx.serverJoinGame(0L, 1);
        long t = 0L;
        for (int i = 0; i < 40; i++) {
            t += 50_000_000L;
            if (i % 4 == 3) {
                ctx.clientWindowClick(t, 0, from, i % 9, 2);
                ctx.clientWindowClick(t, 0, to, (i + 1) % 9, 2);
            }
            ctx.clientFlying(t, true, 0.5, 64, 0.5, true, 0F, 30F, true);
        }
        return raised;
    }

    @Test
    void numberKeysOnFarSlotsInOneTickAreCaught() {
        assertTrue(numberKeys(9, 35).stream().anyMatch(v -> v.confirmed));
        assertEquals(0, numberKeys(9, 12).size());
    }
}
