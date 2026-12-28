package com.rajozost.anticheat.core.check.cheststealer;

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

/** ChestStealerD against hands and stealers of {@link LootSimulation}. */
class ChestPaceTest {

    private static final int PLAYERS = 6;
    private static final long MS = 1_000_000L;

    private long judged;

    private List<Violation> play(int protocol, long seed, Consumer<LootSimulation.Config> tweak) {
        LootSimulation.Config cfg = new LootSimulation.Config();
        cfg.seed = seed;
        cfg.chests = 40;
        tweak.accept(cfg);
        List<Violation> raised = new ArrayList<>();
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
        ChestStealerChecks checks = new ChestStealerChecks(CheckConfig::defaults, v -> {
            if (v.check == CheckType.CHESTSTEALER_D) {
                raised.add(v);
            }
        });
        ctx.addListeners(checks);
        ctx.clientVersion(0, protocol);
        new LootSimulation(cfg, ctx).run();
        judged = checks.waysJudged();
        return raised;
    }

    private void caught(String name, int protocol, Consumer<LootSimulation.Config> tweak) {
        for (int i = 1; i <= PLAYERS; i++) {
            assertTrue(play(protocol, i, tweak).stream().anyMatch(v -> v.confirmed), name + ", player " + i);
        }
    }

    private void clean(String name, int protocol, Consumer<LootSimulation.Config> tweak) {
        for (int i = 1; i <= PLAYERS; i++) {
            assertEquals(0, play(protocol, i, tweak).size(), name + ", player " + i);
        }
    }

    private static Consumer<LootSimulation.Config> stealer(Order order, int min, int max) {
        return c -> {
            c.style = Style.STEALER;
            c.order = order;
            c.minDelayMs = min;
            c.maxDelayMs = max;
            c.jitterMs = 10;
        };
    }

    @Test
    void stealersAreCaughtHoweverSlowTheyStart() {
        for (int[] delay : new int[][] {{50, 100}, {100, 150}, {150, 200}, {200, 250}}) {
            for (Order order : new Order[] {Order.ROWS, Order.ANY}) {
                caught(order + " " + delay[0] + "-" + delay[1], 47, stealer(order, delay[0], delay[1]));
            }
        }
    }

    @Test
    void handsPass() {
        for (Order order : Order.values()) {
            clean("fast hand " + order, 47, c -> {
                c.order = order;
                c.bitsPerSecond = 10;
            });
            assertTrue(judged > 0L, "judged");
            clean("keeps a beat " + order, 47, c -> {
                c.order = order;
                c.beatMs = 250;
            });
            clean("frames hang " + order, 47, c -> {
                c.order = order;
                c.hangs = 0.1;
            });
        }
    }

    @Test
    void sweepsPass() {
        for (Order order : new Order[] {Order.SNAKE, Order.ROWS}) {
            for (int cps : new int[] {7, 12, 20}) {
                clean("clicks " + cps + " times a second " + order, 47, c -> {
                    c.style = Style.SPAM;
                    c.order = order;
                    c.cps = cps;
                });
            }
            for (int speed : new int[] {25, 70}) {
                clean("drags over " + speed + " slots a second " + order, 47, c -> {
                    c.style = Style.DRAG;
                    c.order = order;
                    c.sweepSpeed = speed;
                });
            }
        }
    }

    @Test
    void clientsThatSkipIdleTicksAreJudgedByTheirClock() {
        caught("1.12.2", 340, stealer(Order.ROWS, 150, 200).andThen(c -> {
            c.idlePackets = false;
            c.jitterMs = 3;
        }));
        clean("1.12.2 hand", 340, c -> {
            c.idlePackets = false;
            c.bitsPerSecond = 10;
        });
    }

    @Test
    void clicksWithoutAStackAreNotJudged() {
        assertEquals(0, play(47, 1, stealer(Order.ANY, 150, 200).andThen(c -> c.stacks = false)).size());
        assertEquals(0L, judged);
    }

    @Test
    void releaseOfADoubleClickIsNoWay() {
        // Shift double-click on one of two equal stacks, over and over: the release takes the far one at once.
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
        ChestStealerChecks checks = new ChestStealerChecks(CheckConfig::defaults, v -> {
        });
        ctx.addListeners(checks);
        ctx.serverJoinGame(0L, 1);
        long t = 50 * MS;
        for (int chest = 1; chest <= 60; chest++) {
            ctx.serverChestSlots(t, 27);
            ctx.serverOpenWindow(t, chest);
            for (int tick = 0; tick < 60; tick++) {
                if (tick == 10 || tick == 30 || tick == 32) {
                    ctx.clientClickedItem(t, tick == 10 ? 1 : 373);
                    ctx.clientWindowClick(t, chest, tick == 10 ? 1 : tick == 30 ? 0 : 8, 0, 1);
                }
                ctx.clientFlying(t, true, 0.5, 64, 0.5, true, 0F, 30F, true);
                t += 50 * MS;
            }
            ctx.clientCloseWindow(t, chest);
        }
        assertEquals(0.0D, checks.paceEvidence());
    }
}
