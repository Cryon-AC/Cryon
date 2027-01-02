package com.rajozost.anticheat.core.check.hitselect;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.ModernClient;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * HitSelectB against hands that are silent now and then for reasons of their own while an opponent hits them, and
 * against the module that waits for the first hit.
 */
class FirstHitTest {

    private static final int PROTOCOL_1_8 = 47;
    /** 15 minutes. */
    private static final int SESSION = 18_000;

    /** One player next to an opponent, and what HitSelectB said about it. */
    private static final class Fight {
        final List<Violation> raised = new ArrayList<>();
        final HitSelectChecks checks = new HitSelectChecks(CheckConfig::defaults, v -> {
            if (v.check == CheckType.HITSELECT_B) {
                raised.add(v);
            }
        });
        final ModernClient client;
        final Random r;
        final double cps;
        /** Client time of the next click, ms. */
        double click;
        double now;

        Fight(int protocol, int ping, int jitter, double cps, long seed) {
            client = new ModernClient(protocol, false, ping, jitter, seed, checks);
            r = new Random(seed * 77L);
            this.cps = cps;
        }

        /** The next tick: whether the finger came down in it; {@code pauseShare} of the clicks are followed by a pause. */
        boolean clicks(double pauseShare, double shortest, double longest) {
            now += 50.0D;
            boolean clicked = false;
            while (click <= now) {
                clicked = true;
                click += Math.max(25.0D, 1000.0D / cps * Math.exp(0.25D * r.nextGaussian() - 0.03D));
                if (r.nextDouble() < pauseShare) {
                    click += shortest + (longest - shortest) * r.nextDouble();
                }
            }
            return clicked;
        }
    }

    /** Ticks until an opponent who hits about once per knockback hits again. */
    private static int nextHit(Random r) {
        int gap = Math.max(10, (int) Math.round(11.0D + 1.5D * r.nextGaussian()));
        return r.nextDouble() < 0.1D ? gap + 5 + r.nextInt(40) : gap;
    }

    /** Clicking hands that rest a moment now and then: the click after a hit was due anyway. */
    @Test
    void handsThatPausePass() {
        long engagements = 0;
        int sessions = 0;
        for (int protocol : new int[]{PROTOCOL_1_8, 340}) {
            for (double cps : new double[]{6.0D, 9.0D, 13.0D}) {
                for (double[] pause : new double[][]{{200.0D, 600.0D}, {300.0D, 1500.0D}, {500.0D, 3000.0D}}) {
                    for (double share : new double[]{0.03D, 0.1D, 0.25D}) {
                        for (int ping : new int[]{5, 150}) {
                            Fight f = new Fight(protocol, ping, 5 + ping / 6, cps, ++sessions);
                            int hit = 20;
                            for (int i = 0; i < SESSION; i++) {
                                f.client.begin();
                                if (f.clicks(share, pause[0], pause[1])) {
                                    f.client.attack();
                                }
                                if (--hit <= 0) {
                                    f.client.hitPlayer();
                                    hit = nextHit(f.r);
                                }
                                f.client.end(0.1D, true);
                            }
                            engagements += f.checks.engagements();
                            assertEquals(0, f.raised.size(), Protocols.name(protocol) + ", " + cps + " CPS, " + share
                                    + " pauses of " + pause[0] + "-" + pause[1] + " ms, ping " + ping + ": " + f.raised);
                        }
                    }
                }
            }
        }
        System.out.printf("HitSelectB, pausing hands: %d engagements in %d sessions%n", engagements, sessions);
        assertTrue(engagements > 5000, "engagements " + engagements);
    }

    /**
     * Two players who each hit once per knockback, on rhythms of their own. While one runs a tick ahead of the other, hit
     * after hit comes just before the other's own click.
     */
    @Test
    void handsOnTheSameRhythmPass() {
        long engagements = 0;
        int sessions = 0;
        for (double rhythm : new double[]{11.0D, 12.5D, 14.0D, 20.0D}) {
            for (double spread : new double[]{0.3D, 0.7D, 1.5D, 3.0D}) {
                for (double other : new double[]{11.0D, rhythm}) {
                    Fight f = new Fight(PROTOCOL_1_8, 60, 5, 9.0D, ++sessions);
                    double click = 20.0D;
                    double hit = 15.0D + 10.0D * f.r.nextDouble();
                    for (int i = 0; i < SESSION; i++) {
                        f.client.begin();
                        if (i >= click) {
                            f.client.attack();
                            click += Math.max(2.0D, rhythm + spread * f.r.nextGaussian());
                        }
                        if (i >= hit) {
                            f.client.hitPlayer();
                            hit += Math.max(10.0D, other + spread * f.r.nextGaussian());
                        }
                        f.client.end(0.1D, true);
                    }
                    engagements += f.checks.engagements();
                    assertEquals(0, f.raised.size(), "every " + rhythm + " +- " + spread + " ticks against " + other
                            + ": " + f.raised);
                }
            }
        }
        System.out.printf("HitSelectB, hands on a rhythm: %d engagements in %d sessions%n", engagements, sessions);
        assertTrue(engagements > 3000, "engagements " + engagements);
    }

    /** The module holds a clicking hand (or a clicker) back until the player is hit, 25 fights in a row. */
    private static Fight module(int protocol, double cps, int ping, long seed) {
        return module(protocol, cps, ping, seed, false);
    }

    /** {@code meals}: it eats before every fight, which the server ends. */
    private static Fight module(int protocol, double cps, int ping, long seed, boolean meals) {
        Fight f = new Fight(protocol, ping, 5 + ping / 6, cps, seed);
        int least = Protocols.newerThan18(protocol) ? 30 : 10;
        for (int e = 0; e < 25; e++) {
            int wait = least + (int) (-Math.log(1.0D - f.r.nextDouble()) * 8.0D);
            int fight = 60 + f.r.nextInt(100);
            boolean free = false;
            if (meals) {
                eat(f);
            }
            for (int i = 0; i < wait + fight; i++) {
                f.client.begin();
                free |= f.client.sinceKnockback == 0;
                if (f.clicks(0.0D, 0.0D, 0.0D) && free) {
                    f.client.attack();
                }
                if (i >= wait && (i - wait) % 12 == 0) {
                    f.client.hitPlayer();
                }
                f.client.end(0.1D, true);
            }
        }
        return f;
    }

    private static void eat(Fight f) {
        PlayerContext player = f.client.player;
        for (int i = 0; i < 33; i++) {
            f.client.begin();
            if (i == 0) {
                f.client.send(at -> {
                    player.traceItemUse(at, ConnectionEvents.USE_CONSUME);
                    player.clientBlockPlace(at, ConnectionEvents.PLACE_FACE_USE_ITEM);
                });
            }
            f.client.end(0.1D, true);
            f.now += 50.0D;
        }
        player.serverUseDone(System.nanoTime());
    }

    /** A use the server ended is over once the client has heard of it. */
    @Test
    void itIsJudgedAfterAMeal() {
        int caught = 0;
        for (int seed = 1; seed <= 20; seed++) {
            caught += module(PROTOCOL_1_8, 12.0D, seed % 2 == 0 ? 5 : 100, seed, true)
                    .checks.violations(CheckType.HITSELECT_B) > 0 ? 1 : 0;
        }
        assertTrue(caught >= 19, caught + " of 20");
    }

    @Test
    void theModuleFails() {
        for (int protocol : new int[]{PROTOCOL_1_8, 340, Protocols.V1_21_11}) {
            for (double[] want : new double[][]{{12.0D, 19}, {8.0D, 15}}) {
                int caught = 0;
                for (int seed = 1; seed <= 20; seed++) {
                    Fight f = module(protocol, want[0], seed % 2 == 0 ? 5 : 100, seed);
                    for (Violation v : f.raised) {
                        assertTrue(v.confirmed, "only confirmed failures are reported");
                    }
                    if (f.checks.violations(CheckType.HITSELECT_B) > 0) {
                        caught++;
                    }
                }
                System.out.printf("HitSelectB, module over %.0f CPS on %s: %d of 20%n", want[0], Protocols.name(protocol),
                        caught);
                assertTrue(caught >= want[1], Protocols.name(protocol) + " " + want[0] + " CPS: " + caught + " of 20");
            }
        }
    }
}
