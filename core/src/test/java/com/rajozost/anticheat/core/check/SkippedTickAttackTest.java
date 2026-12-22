package com.rajozost.anticheat.core.check;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.fastbreak.FastBreakChecks;
import com.rajozost.anticheat.core.check.fastplace.FastPlaceChecks;
import com.rajozost.anticheat.core.check.nuker.NukerChecks;
import com.rajozost.anticheat.core.check.tower.TowerChecks;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Block cheats of a client that skips idle ticks (1.12.2 through ViaVersion) and shapes its flying packets so that its
 * ticks look uncertain: each skipped tick counts once ({@code SkipClock}), so none of them hides a cheat for longer than
 * the ticks it really left out.
 */
class SkippedTickAttackTest {

    /** How the client sends the flying packets of its ticks (all of them turn, so vanilla would send each one). */
    enum Packets {
        /** Every one, on time. */
        ALL,
        /** Leaves one out of eighteen. */
        LEAVES_OUT,
        /** The same, and the translator writes its idle filler in the gap. */
        FILLED,
        /** Holds every second tick's packets back for the next tick's. */
        PAIRS,
        /** None at all while it cheats. */
        NONE
    }

    private static final long MS = 1_000_000L;
    private static final int STONE = 1;
    private static final int DIAMOND_PICKAXE = 278;
    /** One way of the ping. */
    private static final long DELAY = 20 * MS;

    private final List<Violation> raised = new ArrayList<>();
    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "p");
    private final CheckConfig config = CheckConfig.defaults();
    private final FastBreakChecks fastBreak = new FastBreakChecks(() -> config, raised::add);
    private final FastPlaceChecks fastPlace = new FastPlaceChecks(() -> config, raised::add);
    private final NukerChecks nuker = new NukerChecks(() -> config, raised::add);
    private final TowerChecks tower = new TowerChecks(() -> config, raised::add);

    /** Client time of the running tick, and the time its packets arrive. */
    private long time = 1_000_000_000L;
    private long nanos;
    private int ticks;
    private short transaction = -1;
    private int next;
    private double y = 64.0D;

    private void join() {
        ctx.serverJoinGame(0L, 1);
        ctx.addDigListener(fastBreak);
        ctx.addTickListener(fastBreak);
        ctx.addDigListener(nuker);
        ctx.addTickListener(nuker);
        ctx.addPlaceListener(fastPlace);
        ctx.addItemUseListener(fastPlace);
        ctx.addTickListener(fastPlace);
        ctx.addPlaceListener(tower);
        ctx.addTickListener(tower);
        ctx.addMotionListener(tower);
        ctx.clientVersion(0L, 340);
        nanos = time + DELAY;
        ctx.clientFlying(nanos, true, 0.5D, y, 0.5D, true, 0, 0, true);
        for (int i = 0; i < 40; i++) {
            tick(Packets.ALL, () -> { });
        }
    }

    /** One client tick: its actions, then its flying packet. */
    private void tick(Packets how, Runnable actions) {
        ticks++;
        time += 50 * MS;
        long arrival = time + DELAY;
        if (how == Packets.PAIRS && ticks % 2 == 0) {
            arrival += 50 * MS;
        }
        nanos = Math.max(nanos + 1, arrival);
        // The transaction the server wrote a round trip ago, answered at the start of the tick.
        ctx.serverTransaction(nanos - 2 * DELAY, 0, transaction, false);
        ctx.clientTransaction(nanos, 0, transaction, true);
        transaction = transaction == Short.MIN_VALUE ? -1 : (short) (transaction - 1);
        actions.run();
        boolean left = how == Packets.NONE || (how == Packets.LEAVES_OUT || how == Packets.FILLED) && ticks % 18 == 0;
        if (!left) {
            ctx.clientFlying(nanos, true, 0.5D, y, 0.5D, true, ticks % 360, 0, true);
        } else if (how == Packets.FILLED) {
            ctx.clientFlying(nanos, false, 0, 0, 0, false, 0, 0, true);
        }
    }

    private void dig(int action, int x) {
        ctx.clientDigging(nanos, action);
        ctx.digTarget(nanos, x, 64, 0, STONE, DIAMOND_PICKAXE, 0);
    }

    private void place(int x, int blockY, int z) {
        ctx.clientBlockPlace(nanos, 1);
        ctx.placeTarget(nanos, x, blockY, z, 8, 16, 8);
        ctx.clientSwing(nanos);
    }

    private void swing(int times) {
        for (int i = 0; i < times; i++) {
            ctx.clientSwing(nanos);
        }
    }

    /** Stone with a diamond pickaxe takes 6 ticks and 5 of delay: {@code damageTicks} and 5, with ten swings a tick. */
    private void digBlocks(Packets how, int blocks, int damageTicks) {
        for (int b = 0; b < blocks; b++) {
            int x = next++;
            for (int d = 0; d < 5; d++) {
                tick(how, () -> swing(10));
            }
            for (int d = 1; d <= damageTicks; d++) {
                int tick = d;
                tick(how, () -> {
                    if (tick == 1) {
                        dig(ConnectionEvents.DIG_START, x);
                        swing(10);
                    }
                    if (tick == damageTicks) {
                        dig(ConnectionEvents.DIG_FINISH, x);
                    }
                    swing(10);
                });
            }
        }
    }

    @Test
    void vanillaDigPasses() {
        for (Packets how : Packets.values()) {
            SkippedTickAttackTest test = new SkippedTickAttackTest();
            test.join();
            test.digBlocks(how, 30, 6);
            assertEquals(0, test.raised.size(), how + " " + test.raised);
            assertEquals(30, test.fastBreak.judged());
        }
    }

    /**
     * A tick whose packets the uplink holds back; {@link #release} lets them all arrive at once. Without a turn it sends
     * no flying packet.
     */
    private void heldTick(List<Runnable> held, boolean turns, Runnable actions) {
        ticks++;
        time += 50 * MS;
        short answer = transaction;
        transaction = transaction == Short.MIN_VALUE ? -1 : (short) (transaction - 1);
        ctx.serverTransaction(time - DELAY, 0, answer, false);
        int yaw = ticks % 360;
        held.add(() -> {
            ctx.clientTransaction(nanos, 0, answer, true);
            actions.run();
            if (turns) {
                ctx.clientFlying(nanos, true, 0.5D, y, 0.5D, true, yaw, 0, true);
            }
        });
    }

    private void release(List<Runnable> held) {
        nanos = time + DELAY;
        held.forEach(Runnable::run);
        held.clear();
    }

    /**
     * The uplink stalls for 3 s. The client turned in the first 1.25 s of it, so when the rest arrives none of the packets
     * that bound its skipped ticks came in time; then it stood still, building or digging at vanilla's pace.
     */
    @Test
    void vanillaInAStallPasses() {
        join();
        List<Runnable> held = new ArrayList<>();
        for (int stall = 0; stall < 12; stall++) {
            for (int i = 0; i < 25; i++) {
                heldTick(held, true, () -> { });
            }
            int kind = stall % 3;
            for (int i = 0; i < 35; i++) {
                int x = next;
                int dug = i % 11;
                if (kind == 0 && i % 4 == 0) {
                    next++;
                    heldTick(held, false, () -> place(x, 63, 0));
                } else if (kind == 1) {
                    // Blocks that break at once, one a tick (NukerA).
                    next++;
                    heldTick(held, false, () -> {
                        dig(ConnectionEvents.DIG_START, x);
                        swing(1);
                    });
                } else if (kind == 2) {
                    next += dug == 10 ? 1 : 0;
                    heldTick(held, false, () -> {
                        if (dug == 5) {
                            dig(ConnectionEvents.DIG_START, x);
                            swing(1);
                        }
                        if (dug == 10) {
                            dig(ConnectionEvents.DIG_FINISH, x);
                        }
                        swing(1);
                    });
                } else {
                    heldTick(held, false, () -> { });
                }
            }
            release(held);
            for (int i = 0; i < 40; i++) {
                tick(Packets.ALL, () -> { });
            }
        }
        assertEquals(0, raised.size(), raised.toString());
    }

    @ParameterizedTest
    @EnumSource(Packets.class)
    void fastBreak(Packets how) {
        join();
        digBlocks(how, 30, 4);
        assertTrue(fastBreak.failures() >= 14, how + ": " + fastBreak.failures() + " of 30");
    }

    /** Every tick the packets held back look like one more: the client's own clock has none left soon. */
    @Test
    void fastBreakOverTheClientsClock() {
        join();
        for (int b = 0; b < 60; b++) {
            digBlocks(Packets.PAIRS, 1, 5);
        }
        assertTrue(fastBreak.failures() >= 20, fastBreak.failures() + " of 60");
    }

    @ParameterizedTest
    @EnumSource(Packets.class)
    void nuker(Packets how) {
        join();
        for (int i = 0; i < 100; i++) {
            tick(how, () -> {
                dig(ConnectionEvents.DIG_START, next++);
                dig(ConnectionEvents.DIG_START, next++);
            });
        }
        assertTrue(nuker.failures() >= 45, how + ": " + nuker.failures());
    }

    /** Two blocks only in the ticks whose packets are late. */
    @Test
    void nukerInHeldBackTicks() {
        join();
        for (int i = 0; i < 100; i++) {
            tick(Packets.PAIRS, () -> {
                dig(ConnectionEvents.DIG_START, next++);
                if (ticks % 2 == 0) {
                    dig(ConnectionEvents.DIG_START, next++);
                }
            });
        }
        assertTrue(nuker.failures() >= 30, "" + nuker.failures());
    }

    @ParameterizedTest
    @EnumSource(Packets.class)
    void twoTargetsInOneTick(Packets how) {
        join();
        for (int i = 0; i < 100; i++) {
            tick(how, () -> {
                place(next++, 63, 0);
                place(next++, 63, 0);
            });
        }
        assertTrue(fastPlace.failures(CheckType.FASTPLACE_B) >= 45, how + ": "
                + fastPlace.failures(CheckType.FASTPLACE_B));
    }

    @ParameterizedTest
    @EnumSource(Packets.class)
    void placingEveryTick(Packets how) {
        join();
        for (int i = 0; i < 200; i++) {
            tick(how, () -> place(next++, 63, 0));
        }
        assertTrue(fastPlace.failures(CheckType.FASTPLACE_A) >= 60, how + ": "
                + fastPlace.failures(CheckType.FASTPLACE_A));
    }

    /** Without flying packets the time alone cannot tell one tick from two: not judged ({@link Packets#NONE}). */
    @ParameterizedTest
    @EnumSource(value = Packets.class, names = {"ALL", "LEAVES_OUT", "FILLED", "PAIRS"})
    void placingEverySecondTick(Packets how) {
        join();
        for (int i = 0; i < 800; i++) {
            tick(how, () -> {
                if (ticks % 2 == 0) {
                    place(next++, 63, 0);
                }
            });
        }
        assertTrue(fastPlace.failures(CheckType.FASTPLACE_C) >= 60, how + ": "
                + fastPlace.failures(CheckType.FASTPLACE_C));
    }

    /** A block under the player every {@code period} ticks. */
    private void towerUp(Packets how, int levels, int period) {
        for (int level = 0; level < levels; level++) {
            for (int k = 1; k <= period; k++) {
                y += 1.0D / period;
                boolean last = k == period;
                int below = 63 + level;
                double feet = y;
                tick(how, () -> {
                    if (last) {
                        y = Math.max(feet, below + 2.0D);
                    }
                });
            }
            int below = 63 + level;
            place(0, below, 0);
        }
    }

    @ParameterizedTest
    @EnumSource(value = Packets.class, names = {"ALL", "LEAVES_OUT", "FILLED", "PAIRS"})
    void fastTower(Packets how) {
        join();
        y = 64.0D;
        towerUp(how, 30, 4);
        assertTrue(tower.failures() >= 18, how + ": " + tower.failures());
    }

    /** One tick per level faster than jumping: only a longer run shows it. */
    @ParameterizedTest
    @EnumSource(value = Packets.class, names = {"ALL", "LEAVES_OUT", "FILLED", "PAIRS"})
    void slightlyFastTower(Packets how) {
        join();
        y = 64.0D;
        towerUp(how, 60, 7);
        assertTrue(tower.failures() >= 20, how + ": " + tower.failures());
    }
}
