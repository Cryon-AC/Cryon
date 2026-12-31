package com.rajozost.anticheat.core.check.hitselect;

import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.ModernClient;
import com.rajozost.anticheat.core.sim.SimClient;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** HitSelectA and B on 1.9+ clients of every release: moving, and standing still (ticks without a packet). */
class ModernHitSelectTest {

    private static final int[][] NETWORKS = {{20, 5}, {90, 25}, {210, 60}};

    private interface Scenario {
        void run(SimClient client, int[] network, String where);
    }

    private static void everywhere(Scenario scenario) {
        for (SimClient client : SimClient.all(ModernClient.RELEASES)) {
            for (int[] network : NETWORKS) {
                scenario.run(client, network, client + " ping " + network[0]);
            }
        }
    }

    /** Ticks until the next click of a clicker at {@code cps}. */
    private static int interval(ModernClient c, double cps) {
        return Math.max(1, (int) Math.round(20.0D / cps + c.r.nextGaussian() * 0.8D));
    }

    /** The tick's move: walks and turns, or in a standing phase does neither in most ticks. */
    private static void end(ModernClient c, boolean standing) {
        boolean still = standing && c.r.nextInt(4) != 0;
        c.end(still ? 0.0D : 0.1D, !still);
    }

    private static HitSelectChecks module(SimClient client, int[] network, double cps, int ticks) {
        HitSelectChecks checks = new HitSelectChecks(CheckConfig::defaults, v -> { });
        ModernClient c = new ModernClient(client, 20.0F, network[0], network[1], 1, checks);
        int next = 0;
        int sinceLanded = 100;
        for (int i = 0; i < ticks; i++) {
            c.begin();
            sinceLanded++;
            if (--next <= 0) {
                next = interval(c, cps);
                if (sinceLanded >= 10) {
                    sinceLanded = 0;
                    c.attack();
                }
            }
            end(c, false);
        }
        return checks;
    }

    /** A module that holds back what it sends at a hit, as if ticks without a packet came before it. */
    @Test
    void modulesWithDelayedHitsFail() {
        for (int protocol : new int[]{Protocols.V1_9, 340, Protocols.V1_16_2, Protocols.V1_21}) {
            for (int delay : new int[]{0, 35, 60, 90}) {
                HitSelectChecks checks = new HitSelectChecks(CheckConfig::defaults, v -> { });
                ModernClient c = new ModernClient(protocol, false, 20, 5, 1, checks);
                int next = 0;
                int since = 100;
                for (int i = 0; i < 4000; i++) {
                    c.delay(next <= 1 && since >= 9 ? delay : 0);
                    c.begin();
                    since++;
                    if (--next <= 0) {
                        next = interval(c, 12.0D);
                        if (since >= 10) {
                            since = 0;
                            c.attack();
                        }
                    }
                    c.end(0.2D, true);
                }
                assertTrue(checks.violations() > 0, Protocols.name(protocol) + " with hits " + delay + " ms late: "
                        + checks.samples() + " samples, " + checks.inexactSamples() + " left out");
            }
        }
    }

    /** HitSelectC: a module that takes the hits of the damage pause away and keeps their swings. */
    @Test
    void swingsWithoutTheirHitFail() {
        everywhere((client, network, where) -> {
            HitSelectChecks checks = new HitSelectChecks(CheckConfig::defaults, v -> { });
            ModernClient c = new ModernClient(client, 20.0F, network[0], network[1], 1, checks);
            int next = 0;
            int sinceLanded = 100;
            for (int i = 0; i < 1600; i++) {
                c.begin();
                sinceLanded++;
                if (--next <= 0) {
                    next = interval(c, 12.0D);
                    if (sinceLanded >= 10) {
                        sinceLanded = 0;
                        c.attack();
                    } else {
                        c.swing();
                    }
                }
                end(c, false);
            }
            // Not judged on a modern server, where the ends of digs are inferred.
            assertEquals(client.server == Protocols.V1_8, checks.violations(CheckType.HITSELECT_C) > 0, where + " "
                    + checks.cancelled());
        });
    }

    @Test
    void modulesFailOnEveryRelease() {
        everywhere((client, network, where) -> {
            HitSelectChecks fast = module(client, network, 12.0D, 1600);
            assertTrue(fast.violations() > 0, "12 CPS " + where + " samples " + fast.samples() + " inexact "
                    + fast.inexactSamples() + " best " + fast.bestOnTime());
            HitSelectChecks hand = module(client, network, 8.0D, 6000);
            assertTrue(hand.violations() > 0, "8 CPS " + where + " samples " + hand.samples() + " inexact "
                    + hand.inexactSamples() + " best " + hand.bestOnTime());
        });
    }

    /** Clickers, hands that time the knockback and hands with the 1.9 cooldown's rhythm (12.5 ticks), some standing. */
    @Test
    void handsPass() {
        long[] judged = new long[3];
        everywhere((client, network, where) -> {
            for (double[] hand : new double[][]{{2.2D, 0.8D}, {10.8D, 1.5D}, {12.5D, 1.0D}}) {
                for (boolean stands : new boolean[]{false, true}) {
                    HitSelectChecks checks = new HitSelectChecks(CheckConfig::defaults, v -> { });
                    ModernClient c = new ModernClient(client, 20.0F, network[0], network[1], 3, checks);
                    int next = 0;
                    for (int i = 0; i < 4000; i++) {
                        c.begin();
                        if (--next <= 0) {
                            next = Math.max(1, (int) Math.round(hand[0] + c.r.nextGaussian() * hand[1]));
                            c.attack();
                        }
                        end(c, stands && i / 200 % 2 == 0);
                    }
                    assertEquals(0, checks.failures(), hand[0] + " ticks " + (stands ? "standing " : "") + where);
                    assertEquals(0L, checks.cancelled(), where);
                    judged[2] = Math.max(judged[2], checks.bestOnTime());
                    judged[0] += checks.samples();
                    judged[1] += checks.inexactSamples();
                }
            }
        });
        System.out.printf("1.9+ HitSelectA legit: %d samples, %d left out, at most %d of 20 on time%n", judged[0],
                judged[1], judged[2]);
        assertTrue(judged[0] > 20000);
    }

    /**
     * A modern server's own attack speed, 1.6 of a sword to 0.6 of a mace and with Haste: hands that click when the bar is
     * full, some just as the target can be hurt again, and that are hit right before.
     */
    @Test
    void handsThatWaitForTheChargePass() {
        for (SimClient client : SimClient.modern()) {
            for (float speed : new float[]{0.6F, 0.8F, 1.6F, 1.92F, 2.24F}) {
                for (double spread : new double[]{0.0D, 1.0D}) {
                    HitSelectChecks checks = new HitSelectChecks(CheckConfig::defaults, v -> { });
                    ModernClient c = new ModernClient(client, speed, 20, 5, 3, checks);
                    int next = 0;
                    for (int i = 0; i < 6000; i++) {
                        c.begin();
                        if (--next <= 0) {
                            next = Math.max(1, (int) Math.round(Math.ceil(20.0D / speed) + c.r.nextGaussian() * spread));
                            c.attack();
                        } else if (next == 1) {
                            c.hitPlayer();
                        }
                        end(c, false);
                    }
                    String where = client + " speed " + speed + " spread " + spread;
                    assertEquals(0, checks.failures(), "A " + where);
                    assertEquals(0, checks.failures(CheckType.HITSELECT_B), "B " + where);
                }
            }
        }
    }

    /** Stands next to the target for 35-64 ticks, is hit, clicks {@code react} ticks after its client saw it. */
    private static void engagement(ModernClient c, int react, boolean standing) {
        for (int i = 35 + c.r.nextInt(30); i > 0; i--) {
            c.begin();
            end(c, standing);
        }
        c.hitPlayer();
        boolean arrived = false;
        int clicks = 0;
        for (int i = 0; i < 60; i++) {
            c.begin();
            arrived |= c.sinceKnockback == 0;
            if (arrived && c.sinceKnockback >= react && (c.sinceKnockback - react) % 3 == 0 && clicks < 10) {
                clicks++;
                c.attack();
            }
            // The knockback moves the client (back and forth: it stays next to the target).
            c.end(0.1D, c.sinceKnockback < 1000);
        }
    }

    /**
     * Hands on the cooldown's rhythm (a sword's 12.5 ticks, an axe's 25) next to a player who hits them just before their
     * own click is due, again and again: 10 ticks without a click are no waiting for them.
     */
    @Test
    void cooldownRhythmsAreNoWaiting() {
        long[] judged = new long[1];
        everywhere((client, network, where) -> {
            for (double rhythm : new double[]{12.5D, 25.0D}) {
                for (int before = 0; before < 4; before++) {
                    HitSelectChecks checks = new HitSelectChecks(CheckConfig::defaults, v -> { });
                    ModernClient c = new ModernClient(client, 20.0F, network[0], network[1], 7, checks);
                    int next = 20;
                    for (int i = 0; i < 6000; i++) {
                        c.begin();
                        if (--next <= 0) {
                            next = Math.max(1, (int) Math.round(rhythm + c.r.nextGaussian()));
                            c.attack();
                        } else if (next == before + 1 + (network[0] + 49) / 100) {
                            c.hitPlayer();
                        }
                        end(c, false);
                    }
                    assertEquals(0, checks.failures(CheckType.HITSELECT_B), where + " rhythm " + rhythm + " hit " + before
                            + " ticks before the click, " + checks.engagements() + " engagements");
                    judged[0] += checks.engagements();
                }
            }
        });
        System.out.printf("1.9+ HitSelectB on the cooldown's rhythm: %d engagements%n", judged[0]);
    }

    @Test
    void waitForFirstHitFailsAndReactionsPass() {
        long[] judged = new long[1];
        everywhere((client, network, where) -> {
            for (boolean standing : new boolean[]{false, true}) {
                HitSelectChecks module = new HitSelectChecks(CheckConfig::defaults, v -> { });
                ModernClient c = new ModernClient(client, 20.0F, network[0], network[1], 5, module);
                HitSelectChecks hand = new HitSelectChecks(CheckConfig::defaults, v -> { });
                ModernClient h = new ModernClient(client, 20.0F, network[0], network[1], 6, hand);
                for (int i = 0; i < 24; i++) {
                    engagement(c, i % 2, standing);
                    engagement(h, 3 + i % 4, standing);
                }
                if (!standing) {
                    assertTrue(module.violations(CheckType.HITSELECT_B) > 0, where + " " + module.engagements());
                }
                assertEquals(0, hand.failures(CheckType.HITSELECT_B), where + (standing ? " standing" : ""));
                judged[0] += hand.engagements();
            }
        });
        System.out.printf("1.9+ HitSelectB legit: %d engagements%n", judged[0]);
        assertTrue(judged[0] > 100);
    }
}
