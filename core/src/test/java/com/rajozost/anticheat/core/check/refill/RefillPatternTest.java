package com.rajozost.anticheat.core.check.refill;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.cheststealer.ChestPatternChecks;
import com.rajozost.anticheat.core.check.cheststealer.ClosedWindowChecks;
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

/** RefillD, RefillE and ChestStealerE against hands, clickers and modules of {@link LootSimulation}. */
class RefillPatternTest {

    private static final int PLAYERS = 6;
    /** Hands may come this close to the 13.8 of a report. */
    private static final double HAND_MOST = 7.0D;

    private double evidence;

    private List<Violation> play(long seed, Consumer<LootSimulation.Config> tweak) {
        LootSimulation.Config cfg = new LootSimulation.Config();
        cfg.seed = seed;
        cfg.refill = true;
        cfg.chests = 150;
        tweak.accept(cfg);
        List<Violation> raised = new ArrayList<>();
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
        RefillPatternChecks pattern = new RefillPatternChecks(CheckConfig::defaults, raised::add);
        RefillFillChecks fill = new RefillFillChecks(CheckConfig::defaults, raised::add);
        ChestPatternChecks chests = new ChestPatternChecks(CheckConfig::defaults, raised::add);
        ctx.addListeners(chests);
        ctx.addListeners(pattern);
        ctx.addListeners(fill);
        RefillPaceChecks pace = new RefillPaceChecks(CheckConfig::defaults, raised::add);
        ctx.addListeners(pace);
        ctx.addListeners(new ClosedWindowChecks(CheckConfig::defaults, raised::add));
        ctx.clientVersion(0, cfg.idlePackets ? 47 : 765);
        new LootSimulation(cfg, ctx).run();
        evidence = Math.max(chests.patternEvidence(), Math.max(pattern.patternEvidence(), Math.max(pace.paceEvidence(), fill.fillEvidence())));
        return raised;
    }

    private void caught(CheckType rule, String name, Consumer<LootSimulation.Config> tweak) {
        for (int i = 1; i <= PLAYERS; i++) {
            assertTrue(play(i, tweak).stream().anyMatch(v -> v.confirmed && v.check == rule), name + ", player " + i);
        }
    }

    private void clean(String name, Consumer<LootSimulation.Config> tweak) {
        for (int i = 1; i <= PLAYERS; i++) {
            assertEquals(0, play(i, tweak).size(), name + ", player " + i);
            assertTrue(evidence < HAND_MOST, name + ", player " + i + ": " + evidence);
        }
    }

    @Test
    void sameTimesEveryRefillAreCaught() {
        for (int[] d : new int[][] {{100, 100, 250, 250}, {200, 200, 300, 300}, {50, 100, 200, 250}, {150, 200, 200, 250}}) {
            for (double potions : new double[] {1.0, 0.6}) {
                caught(CheckType.REFILL_D, d[0] + "-" + d[1] + " ms, first after " + d[2] + "-" + d[3], c -> {
                    c.style = Style.STEALER;
                    c.order = Order.ROWS;
                    c.potions = potions;
                    c.minDelayMs = d[0];
                    c.maxDelayMs = d[1];
                    c.firstMinMs = d[2];
                    c.firstMaxMs = d[3];
                });
            }
        }
    }

    @Test
    void potionsTakenAsTheMousePassesAreCaught() {
        caught(CheckType.REFILL_E, "a flick over a full inventory", c -> {
            c.style = Style.DRAG;
            c.order = Order.SNAKE;
            c.sweepSpeed = 45;
        });
        caught(CheckType.REFILL_E, "a fast flick, 60 % potions", c -> {
            c.style = Style.DRAG;
            c.order = Order.SNAKE;
            c.potions = 0.6;
            c.sweepSpeed = 70;
        });
    }

    @Test
    void stacksThrownOutTooFastAreCaught() {
        caught(CheckType.REFILL_C, "two in a tick", c -> {
            throwsOut(c);
            c.style = Style.STEALER;
            c.order = Order.ROWS;
            c.minDelayMs = 0;
            c.maxDelayMs = 50;
        });
        caught(CheckType.REFILL_C, "50-100 ms, in any order", c -> {
            throwsOut(c);
            c.style = Style.STEALER;
            c.order = Order.ANY;
            c.minDelayMs = 50;
            c.maxDelayMs = 100;
        });
    }

    @Test
    void visitsOfAClickOrTwoWithTheSameTimesAreCaught() {
        caught(CheckType.REFILL_D, "armour now and then", c -> {
            throwsOut(c);
            c.potions = 0.93;
            c.style = Style.STEALER;
            c.order = Order.ROWS;
            c.firstMinMs = 250;
            c.firstMaxMs = 300;
        });
    }

    /** The drop key does nothing over an empty slot: quick presses over the rows waste no packet. */
    @Test
    void sweepsWithTheDropKeyPass() {
        for (Order order : new Order[] {Order.SNAKE, Order.ROWS}) {
            for (int cps : new int[] {8, 12, 20}) {
                for (int speed : new int[] {12, 25, 40, 55}) {
                    clean("throws " + cps + " a second over " + speed + " slots, " + order, c -> {
                        throwsOut(c);
                        c.potions = 0;
                        c.style = Style.SPAM;
                        c.order = order;
                        c.cps = cps;
                        c.sweepSpeed = speed;
                        c.firstMaxMs = 450;
                        c.closeMaxMs = 200;
                    });
                }
            }
        }
    }

    @Test
    void handsThatThrowOutPass() {
        for (Order order : Order.values()) {
            for (double keep : new double[] {0.5, 0.93}) {
                clean("throws out by hand " + order + ", keeps " + keep, c -> {
                    throwsOut(c);
                    c.potions = keep;
                    c.order = order;
                    c.bitsPerSecond = 12;
                    c.firstMinMs = 270;
                    c.firstMaxMs = 390;
                    c.closeMinMs = 80;
                    c.closeMaxMs = 130;
                });
            }
        }
    }

    private static void throwsOut(LootSimulation.Config c) {
        c.throwsOut = true;
        c.potions = 0.5;
    }

    /** 1.9-1.21.1 send no packet while they stand at the chest: the clock counts. */
    @Test
    void clientsThatSkipTicksAreJudgedByTheClock() {
        caught(CheckType.CHESTSTEALER_E, "1.20.4", c -> {
            c.refill = false;
            c.idlePackets = false;
            c.style = Style.STEALER;
            c.order = Order.ROWS;
            c.chestFirstMaxMs = 350;
            c.chestCloseMaxMs = 250;
        });
        for (int jitter : new int[] {3, 15}) {
            clean("1.20.4 by hand, jitter " + jitter, c -> {
                c.refill = false;
                c.idlePackets = false;
                c.jitterMs = jitter;
                c.chestFirstMaxMs = 420;
                c.chestCloseMinMs = 150;
                c.chestCloseMaxMs = 220;
            });
        }
    }

    /** Its clicks take as long as a hand's would; the way in and the way out do not change. */
    @Test
    void aDelayByTheWayDoesNotHideThePattern() {
        for (int spread : new int[] {0, 50}) {
            caught(CheckType.CHESTSTEALER_E, "delay by the way, " + spread + " ms at the ends", c -> {
                c.refill = false;
                c.style = Style.STEALER;
                c.order = Order.ANY;
                c.minDelayMs = 60;
                c.maxDelayMs = 100;
                c.msASlot = 40;
                c.chestFirstMinMs = 300;
                c.chestFirstMaxMs = 300 + spread;
                c.chestCloseMaxMs = 200 + spread / 2;
            });
        }
    }

    @Test
    void misclicksOnPurposeDoNotHideThePattern() {
        caught(CheckType.REFILL_D, "every fifth on an empty slot", c -> {
            c.style = Style.STEALER;
            c.potions = 0.6;
            c.misses = 0.2;
            c.minDelayMs = 150;
            c.maxDelayMs = 200;
            c.firstMinMs = 250;
            c.firstMaxMs = 300;
        });
    }

    @Test
    void aClickerWithoutALimitIsCaught() {
        for (int speed : new int[] {12, 25}) {
            caught(CheckType.REFILL_E, "80 clicks a second over " + speed + " slots a second", c -> {
                c.style = Style.SPAM;
                c.order = Order.SNAKE;
                c.cps = 80;
                c.sweepSpeed = speed;
            });
        }
    }

    @Test
    void sameTimesInEveryChestAreCaught() {
        for (double misses : new double[] {0, 0.2}) {
            caught(CheckType.CHESTSTEALER_E, "150-200 ms, misses " + misses, c -> {
                c.refill = false;
                c.style = Style.STEALER;
                c.order = Order.NEAREST;
                c.misses = misses;
                c.minDelayMs = 150;
                c.maxDelayMs = 200;
                c.chestFirstMinMs = 300;
                c.chestFirstMaxMs = 350;
            });
        }
    }

    @Test
    void handsInChestsPass() {
        for (Order order : Order.values()) {
            for (int beat : new int[] {0, 200}) {
                clean("chests by hand " + order + ", beat " + beat, c -> {
                    c.refill = false;
                    c.order = order;
                    c.beatMs = beat;
                    c.bitsPerSecond = 12;
                    c.chestFirstMaxMs = 400;
                    c.chestCloseMaxMs = 300;
                });
            }
        }
        clean("a clicker over chests", c -> {
            c.refill = false;
            c.style = Style.SPAM;
            c.cps = 12;
            c.chestFirstMaxMs = 400;
            c.chestCloseMaxMs = 300;
        });
    }

    @Test
    void handsWithHabitsPass() {
        for (Order order : Order.values()) {
            for (int beat : new int[] {0, 200}) {
                clean("steady hand " + order + ", beat " + beat, c -> {
                    c.order = order;
                    c.beatMs = beat;
                    c.bitsPerSecond = 12;
                    c.firstMinMs = 300;
                    c.firstMaxMs = 400;
                    c.closeMaxMs = 200;
                });
            }
        }
        clean("frames that hang", c -> {
            c.bitsPerSecond = 12;
            c.hangs = 0.1;
        });
        clean("quick on the keys", c -> {
            c.rollMs = 40;
            c.numberKeys = true;
        });
    }

    @Test
    void clickersPass() {
        for (int cps : new int[] {8, 12, 16, 20, 25}) {
            for (int speed : new int[] {12, 20, 25, 40}) {
                clean(cps + " clicks a second over " + speed + " slots a second", c -> {
                    c.style = Style.SPAM;
                    c.order = Order.SNAKE;
                    c.cps = cps;
                    c.sweepSpeed = speed;
                    c.firstMinMs = 300;
                    c.firstMaxMs = 400;
                });
            }
        }
    }

    /** Vanilla's shift double-click takes every potion in one tick, with a stack on the cursor. */
    @Test
    void theReleaseOfADoubleClickPasses() {
        List<Violation> raised = new ArrayList<>();
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
        ctx.addListeners(new RefillFillChecks(CheckConfig::defaults, raised::add));
        ctx.serverJoinGame(0L, 1);
        long t = 0L;
        for (int i = 0; i < 60; i++) {
            ctx.clientStatus(t, 2);
            for (int k = 0; k < 6; k++) {
                t += 50_000_000L;
                if (k == 2) {
                    ctx.clientWindowClick(t, 0, 10, 0, 0);
                }
                for (int slot = 9; k == 4 && slot < 18; slot++) {
                    ctx.clientClickedItem(t, RefillChecks.POTION);
                    ctx.clientWindowClick(t, 0, slot, 0, 1);
                }
                ctx.clientFlying(t, true, 0.5, 64, 0.5, true, 0F, 30F, true);
            }
            ctx.clientCloseWindow(t, 0);
        }
        assertEquals(0, raised.size(), raised.toString());
    }
}
