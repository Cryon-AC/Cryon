package com.rajozost.anticheat.core.check.autototem;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.Evidence;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.sim.TotemSimulation;
import com.rajozost.anticheat.core.sim.TotemSimulation.Hand;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** AutoTotemA on {@link TotemSimulation} and on single pops. */
class AutoTotemChecksTest {

    private static final int[] VERSIONS = {Protocols.V1_11, Protocols.V1_12, Protocols.V1_20, Protocols.V1_21,
            Protocols.V1_21_2, Protocols.V1_21_11};

    private final List<Violation> raised = new ArrayList<>();
    private long judged;

    /** Fights of 10 minutes; returns how many of them were caught. */
    private int fights(int runs, Consumer<TotemSimulation.Config> tweak) {
        int caught = 0;
        for (int seed = 0; seed < runs; seed++) {
            TotemSimulation.Config c = new TotemSimulation.Config();
            c.seed = seed;
            c.protocol = VERSIONS[seed % VERSIONS.length];
            c.fps = new double[]{30D, 60D, 144D, 240D}[seed / 2 % 4];
            c.oneWay = new double[]{5D, 25D, 75D, 150D}[seed / 3 % 4];
            c.jitter = seed % 4 * 2D;
            tweak.accept(c);
            PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
            boolean[] confirmed = new boolean[1];
            AutoTotemChecks checks = new AutoTotemChecks(CheckConfig::defaults, v -> {
                raised.add(v);
                confirmed[0] |= v.confirmed;
            });
            ctx.addListeners(checks);
            new TotemSimulation(c, ctx).run();
            judged += checks.judged();
            caught += confirmed[0] ? 1 : 0;
        }
        return caught;
    }

    @Test
    void handsNeverFlag() {
        for (Hand hand : new Hand[]{Hand.REACT, Hand.SCREEN}) {
            for (double reaction : new double[]{150D, 180D, 230D}) {
                fights(24, c -> {
                    c.hand = hand;
                    c.reaction = reaction;
                    c.spread = 20D + c.seed % 3 * 15D;
                    c.hotbar = hand == Hand.REACT && c.seed % 2 == 1;
                    c.scroll = c.seed % 4 * 0.5D;
                });
            }
        }
        fights(24, c -> c.hand = Hand.HOLD);
        fights(24, c -> c.hand = Hand.SPAM);
        // One pop in five does not surprise it.
        fights(24, c -> {
            c.hand = Hand.EXPECT;
            c.expected = 0.2D;
            c.aim = 30D;
        });
        // It expects every one, now and then a little early.
        fights(24, c -> {
            c.hand = Hand.EXPECT;
            c.aim = c.seed % 4 * 30D;
            c.aimSpread = 60D;
        });
        fights(24, c -> c.hand = Hand.PANIC);
        // Its own anchors pop it, and the next totem is already on its way.
        fights(24, c -> {
            c.own = 1D;
            c.ownGap = 40D + c.seed % 4 * 50D;
        });
        for (Violation v : raised) {
            // A report now and then, from the hand that expects them.
            assertFalse(v.confirmed, v.detail);
        }
        assertTrue(raised.size() <= 5, "reports " + raised.size());
        assertTrue(judged > 50_000L, "judged " + judged);
    }

    @Test
    void fastModulesAreCaught() {
        for (int way = 0; way < 3; way++) {
            boolean clicks = way == 1;
            boolean hotbar = way == 2;
            assertEquals(24, fights(24, c -> {
                c.delayMin = c.delayMax = 0;
                c.clicks = clicks;
                c.hotbar = hotbar;
            }));
            assertEquals(24, fights(24, c -> {
                c.delayMin = 0;
                c.delayMax = 2;
                c.clicks = clicks;
                c.hotbar = hotbar;
            }));
        }
    }

    /** It reads the pop when it arrives, and its client answers the transactions before it only after the refill. */
    @Test
    void soAreThoseThatAnswerAfterwards() {
        for (int most : new int[]{0, 2}) {
            for (boolean hotbar : new boolean[]{false, true}) {
                assertEquals(24, fights(24, c -> {
                    c.delayMin = 0;
                    c.delayMax = most;
                    c.hotbar = hotbar;
                    c.anyTime = true;
                    c.answersLate = true;
                    c.ticks = most == 0 ? 2_400 : 5_000;
                }), most + " " + hotbar);
            }
        }
    }

    @Test
    void modulesWithAFixedDelayAreCaught() {
        for (int delay : new int[]{1, 3, 6, 10}) {
            int caught = fights(24, c -> c.delayMin = c.delayMax = delay);
            assertTrue(caught >= 22, "delay " + delay + ": " + caught);
        }
    }

    /** Clients that leave out idle ticks, on lines whose packets come late by 10 to 40 ms on average, each way. */
    private static void jitters(TotemSimulation.Config c) {
        c.protocol = c.seed % 2 == 0 ? Protocols.V1_20 : Protocols.V1_21;
        c.jitter = 10D + c.seed / 2 % 4 * 10D;
    }

    @Test
    void jitterHidesNoModule() {
        for (int delay : new int[]{0, 1, 4}) {
            int caught = fights(16, c -> {
                jitters(c);
                c.walks = true;
                c.delayMin = c.delayMax = delay;
                c.ticks = 5_000;
            });
            assertTrue(caught >= 15, "delay " + delay + ": " + caught);
        }
    }

    @Test
    void handsNeverFlagThroughJitter() {
        for (boolean walks : new boolean[]{true, false}) {
            for (Hand hand : new Hand[]{Hand.REACT, Hand.PANIC, Hand.HOLD}) {
                fights(16, c -> {
                    jitters(c);
                    c.hand = hand;
                    c.walks = walks;
                    c.reaction = 150D + c.seed % 3 * 30D;
                    c.spread = 20D;
                });
            }
            fights(16, c -> {
                jitters(c);
                c.hand = Hand.EXPECT;
                c.walks = walks;
                c.aim = c.seed % 4 * 30D;
                c.aimSpread = 60D;
            });
        }
        for (Violation v : raised) {
            assertFalse(v.confirmed, v.detail);
        }
        assertTrue(judged > 10_000L, "judged " + judged);
    }

    /** A 1.21.11 client's ticks one by one; {@code before} and {@code after}: swap key this many ticks from the pop. */
    private AutoTotemChecks pops(int count, int before, int after) {
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
        AutoTotemChecks checks = new AutoTotemChecks(CheckConfig::defaults, raised::add);
        ctx.addListeners(checks);
        ctx.clientVersion(0L, Protocols.V1_21_11);
        ctx.clientTickEnd(0L);
        long now = 1_000_000_000L;
        short id = -1;
        for (int tick = 0; tick < count * 40; tick++) {
            now += 50_000_000L;
            int since = tick % 40 - 20;
            ctx.serverTransaction(now, 0, id, false);
            ctx.clientTransaction(now + 1_000_000L, 0, id--, true);
            if (since == 0) {
                ctx.serverTotemPop(now + 1_000_000L);
                ctx.serverTransaction(now + 1_000_000L, 0, id, false);
                ctx.clientTransaction(now + 2_000_000L, 0, id--, true);
            }
            if (since == -before || since == after) {
                ctx.clientOffhand(now + 3_000_000L, ConnectionEvents.OFFHAND_SWAP, -1, ConnectionEvents.USE_NONE,
                        0, 0, 0, 0);
            }
            ctx.clientFlying(now + 3_000_000L, false, 0D, 0D, 0D, true, tick, 0F, true);
            ctx.clientTickEnd(now + 3_000_000L);
        }
        return checks;
    }

    /** What 40 refills in the same tick are worth, at most: the steady kind alone. */
    private static final double STEADY = 40D * Math.log(0.97D / 0.70D);

    @Test
    void theThirdTickIsAHands() {
        assertTrue(pops(45, 100, 2).evidence() > Evidence.FIRST);
        assertTrue(raised.get(raised.size() - 1).confirmed);
        raised.clear();
        AutoTotemChecks slow = pops(40, 100, 3);
        assertEquals(40L, slow.judged());
        assertTrue(slow.evidence() < STEADY);
        assertEquals(new ArrayList<Violation>(), raised);
    }

    /**
     * What it takes up in the inventory and puts into the off hand: {@code millis} from click to click, a tick's end
     * ({@code ticks}) or the answer to a server packet ({@code answers}) between them or not.
     */
    private AutoTotemChecks clicks(int count, double millis, boolean ticks, boolean answers) {
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
        AutoTotemChecks checks = new AutoTotemChecks(CheckConfig::defaults, raised::add);
        ctx.addListeners(checks);
        ctx.clientVersion(0L, Protocols.V1_20);
        long now = 1_000_000_000L;
        short id = -1;
        for (int i = 0; i < count; i++) {
            now += 2_000_000_000L;
            ctx.serverTransaction(now, 0, id, false);
            ctx.clientWindowClick(now + 1_000_000L, 0, 20, 0, 0);
            if (answers) {
                ctx.clientTransaction(now + 1_000_000L, 0, id, true);
            }
            if (ticks) {
                ctx.clientFlying(now + 1_000_000L, false, 0D, 0D, 0D, true, i, 0F, true);
            }
            ctx.clientWindowClick(now + 1_000_000L + (long) (millis * 1.0E6D), 0, 45, 0, 0);
            if (!answers) {
                ctx.clientTransaction(now + 100_000_000L, 0, id, true);
            }
            id--;
        }
        return checks;
    }

    @Test
    void twoClicksAtOnceAreNoHands() {
        assertTrue(clicks(5, 0.5D, false, false).evidence() > Evidence.FIRST);
        assertTrue(raised.get(raised.size() - 1).confirmed);
        assertTrue(raised.get(raised.size() - 1).detail.contains("5 of 5"), raised.get(raised.size() - 1).detail);
        raised.clear();
        clicks(200, 60D, false, false);
        // Packets that the line held back arrive at once, with what the client did in between.
        clicks(200, 0.5D, true, false);
        clicks(200, 0.5D, false, true);
        assertEquals(new ArrayList<Violation>(), raised);
    }

    /** The key was already down, or being pressed, before the totem popped. */
    @Test
    void aKeyPressedBeforeThePopAnswersNothing() {
        for (int before : new int[]{1, 10}) {
            assertTrue(pops(40, before, 1).evidence() < STEADY);
        }
        assertTrue(pops(25, 11, 1).evidence() > Evidence.FIRST);
    }
}
