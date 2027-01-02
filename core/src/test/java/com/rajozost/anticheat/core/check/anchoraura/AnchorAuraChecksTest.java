package com.rajozost.anticheat.core.check.anchoraura;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.sim.AnchorSimulation;
import com.rajozost.anticheat.core.sim.HumanHand;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** AnchorAuraA and B on {@link AnchorSimulation} and on single anchors. */
class AnchorAuraChecksTest {

    private static final int[] VERSIONS = {Protocols.V1_16_2, Protocols.V1_20, Protocols.V1_21, Protocols.V1_21_11};

    private final List<Violation> raised = new ArrayList<>();
    private long judged;

    /** Fights of 5 minutes; returns how many of them were caught. */
    private int fights(int runs, Consumer<AnchorSimulation.Config> tweak) {
        int caught = 0;
        for (int seed = 0; seed < runs; seed++) {
            AnchorSimulation.Config c = new AnchorSimulation.Config();
            c.seed = seed;
            c.fps = new double[]{30D, 60D, 144D, 240D}[seed % 4];
            c.jitter = seed % 3 * 2D;
            c.protocol = VERSIONS[seed / 4 % 4];
            tweak.accept(c);
            PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
            boolean[] confirmed = new boolean[1];
            AnchorAuraChecks checks = new AnchorAuraChecks(CheckConfig::defaults, v -> {
                raised.add(v);
                confirmed[0] |= v.confirmed;
            });
            ctx.addListeners(checks);
            new AnchorSimulation(c, ctx).run();
            judged += checks.judged();
            caught += confirmed[0] ? 1 : 0;
        }
        return caught;
    }

    @Test
    void fastHandsNeverFlag() {
        for (double spread : new double[]{4D, 10D, 20D}) {
            fights(16, c -> {
                c.gap = 45D + c.seed % 4 * 10D;
                c.spread = spread;
            });
        }
        // The slot keys rolled under a burst of clicks, up to 13 per second.
        for (double interval : new double[]{77D, 80D, 90D, 100D}) {
            fights(16, c -> {
                c.gap = interval;
                c.spread = 6D + c.seed % 3 * 6D;
                c.lead = 20D;
            });
        }
        assertEquals(new ArrayList<Violation>(), raised);
        assertTrue(judged > 40_000L, "judged " + judged);
    }

    /** Real hands on the mouse, at the middle of the block as well as they can. */
    @Test
    void aimingHandsNeverFlag() {
        fights(56, c -> {
            c.human = HumanHand.CORPUS[(int) (c.seed % HumanHand.CORPUS.length)];
            c.gap = 60D + c.seed % 3 * 30D;
        });
        assertEquals(new ArrayList<Violation>(), raised);
        assertTrue(judged > 10_000L, "judged " + judged);
    }

    /** Whatever it waits and however long it holds the look: it turns to the exact middle of the block. */
    @Test
    void slowAurasAreCaughtByTheirAim() {
        assertEquals(16, fights(16, c -> {
            c.delayMin = 3;
            c.delayMax = 14;
            c.turns = 0D;
            c.hold = c.seed % 2 == 0 ? 0 : 4;
            c.ticks = 1200;
        }));
    }

    @Test
    void fastAurasAreCaught() {
        assertEquals(16, fights(16, c -> c.delayMin = c.delayMax = 0));
        assertEquals(16, fights(16, c -> c.delayMin = c.delayMax = 1));
        assertEquals(16, fights(16, c -> {
            c.delayMin = 0;
            c.delayMax = 2;
        }));
    }

    @Test
    void slowAurasWithAFixedDelayAreCaught() {
        for (int delay = 2; delay <= 4; delay++) {
            int ticks = delay;
            // Client ticks left out are counted by the clock, which a slow frame can put off by one: a streak then ends.
            int caught = fights(16, c -> c.delayMin = c.delayMax = ticks);
            assertTrue(caught >= 15, "delay " + delay + ": " + caught);
        }
    }

    /** Clients that leave out idle ticks, on lines whose packets come late by 10 to 40 ms on average, each way. */
    private static void jitters(AnchorSimulation.Config c) {
        c.protocol = c.seed % 2 == 0 ? Protocols.V1_20 : Protocols.V1_21;
        c.jitter = 10D + c.seed / 2 % 4 * 10D;
    }

    @Test
    void jitterHidesNoAura() {
        for (int[] delay : new int[][]{{0, 0}, {1, 1}, {0, 2}}) {
            int caught = fights(16, c -> {
                jitters(c);
                c.steps = true;
                c.delayMin = delay[0];
                c.delayMax = delay[1];
            });
            assertTrue(caught >= 15, delay[0] + "-" + delay[1] + ": " + caught);
        }
    }

    @Test
    void handsNeverFlagThroughJitter() {
        for (double interval : new double[]{55D, 80D, 100D}) {
            fights(16, c -> {
                jitters(c);
                c.steps = c.seed / 8 % 2 == 0;
                c.gap = interval;
                c.spread = 6D + c.seed % 3 * 6D;
                c.lead = 20D;
            });
        }
        assertEquals(new ArrayList<Violation>(), raised);
        assertTrue(judged > 5_000L, "judged " + judged);
    }

    /** The next item is in hand a tick after each click, which no slot key can do: whatever it waits before the click. */
    @Test
    void readiedItemsAreCaughtAtAnyDelay() {
        for (int[] delay : new int[][]{{1, 3}, {2, 4}, {3, 9}}) {
            assertEquals(16, fights(16, c -> {
                c.delayMin = delay[0];
                c.delayMax = delay[1];
                c.ready = true;
                c.layout = new int[]{0, 4, 7};
            }), delay[0] + "-" + delay[1]);
        }
        // The hand clicks, a macro changes the slot.
        for (double cps : new double[]{6D, 9D, 13D}) {
            assertEquals(16, fights(16, c -> {
                c.macroCps = cps;
                c.layout = new int[]{3, 0, 8};
            }), cps + " clicks a second");
        }
    }

    /** Slot keys right after the click, and a wheel that turns 2 to 4 slots right after it. */
    @Test
    void handsThatChangeSlotAfterTheClickNeverFlag() {
        for (int[] layout : new int[][]{{0, 1, 2}, {0, 2, 4}, {0, 4, 8}, {5, 8, 3}}) {
            for (double after : new double[]{10D, 30D, 40D, 47D, 55D, 70D}) {
                fights(16, c -> {
                    c.wheel = after;
                    c.notch = c.seed % 2 == 0 ? 6D : 12D;
                    c.gap = 60D + c.seed % 4 * 20D;
                    c.spread = 5D + c.seed % 3 * 5D;
                    c.layout = layout;
                });
                fights(16, c -> {
                    c.gap = 80D + c.seed % 4 * 20D;
                    c.lead = c.gap - after;
                    c.spread = 5D + c.seed % 3 * 5D;
                    c.layout = layout;
                });
            }
        }
        assertEquals(new ArrayList<Violation>(), raised);
    }

    /** The same clicks on another block, or without knowing the item, are no anchor. */
    @Test
    void otherBlocksAreNotJudged() {
        for (int item : new int[]{-1, 1}) {
            PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
            AnchorAuraChecks checks = new AnchorAuraChecks(CheckConfig::defaults, raised::add);
            ctx.clientVersion(0L, Protocols.V1_21_11);
            ctx.clientTickEnd(0L);
            ctx.addListeners(checks);
            long now = 1_000_000_000L;
            for (int i = 0; i < 200; i++) {
                int used = i % 3 == 0 ? item : i % 3 == 1 ? ConnectionEvents.ITEM_GLOWSTONE : 276;
                ctx.clientHeldItemChange(now, i % 3);
                ctx.traceUsedItem(now, used, 0);
                ctx.clientBlockPlace(now, i % 3 == 0 ? 1 : 4);
                ctx.placeTarget(now, 3, i % 3 == 0 ? 63 : 64, 0, 8, 16, 8);
                ctx.clientFlying(now, false, 0D, 0D, 0D, true, i, 0F, true);
                ctx.clientTickEnd(now);
                now += 50_000_000L;
            }
            assertEquals(0L, checks.judged());
        }
        assertEquals(new ArrayList<Violation>(), raised);
    }
}
