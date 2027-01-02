package com.rajozost.anticheat.core.check.knockbackdisplace;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Evidence;
import com.rajozost.anticheat.core.sim.HitFlickSimulation;
import com.rajozost.anticheat.core.sim.HitFlickSimulation.Profile;
import com.rajozost.anticheat.core.sim.HumanHand;
import com.rajozost.anticheat.core.sim.ModernServer;
import com.rajozost.anticheat.core.sim.SimClient;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.Locale;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** KnockbackDisplaceE over whole fights of flicks: by hands of every speed at every frame rate, and by modules. */
class FlickTimingTest {

    private static final int HANDS = HumanHand.CORPUS.length;

    /** What one fight left behind. */
    private static final class Fight {
        final KnockbackDisplaceChecks checks = new KnockbackDisplaceChecks(CheckConfig::defaults, v -> { });
        /** The most KnockbackDisplaceE ever had against the player, and the minutes until it was confirmed. */
        double most;
        double minutes;

        Fight(int seed, Consumer<Profile> who) {
            Profile p = new Profile();
            p.hand = HumanHand.CORPUS[seed % HANDS];
            who.accept(p);
            PlayerContext player = new PlayerContext(new UUID(1L, seed), "sim");
            player.addListeners(checks);
            long[] ticks = {0L};
            player.addListeners((PlayerContext.TickListener) (c, nanos) -> {
                ticks[0]++;
                most = Math.max(most, checks.timingEvidence());
                if (minutes == 0.0D && checks.violations(CheckType.KNOCKBACK_DISPLACE_E) > 0) {
                    minutes = ticks[0] / 1200.0D;
                }
            });
            new HitFlickSimulation(p, 1000L + seed, ModernServer.of(p.client.server, player)).run();
        }
    }

    private static Fight[] fights(Consumer<Profile> who) {
        return IntStream.range(0, HANDS).parallel().mapToObj(i -> new Fight(i, who)).toArray(Fight[]::new);
    }

    /** 120 flicks in a row by every hand: never near what a report takes. Returns how many were judged. */
    private static long passes(String name, Consumer<Profile> who) {
        double most = 0.0D;
        long judged = 0L;
        for (Fight f : fights(p -> {
            p.flicks = 120;
            p.restMs = 300.0D;
            p.plainHits = 0;
            who.accept(p);
        })) {
            assertEquals(0L, f.checks.failures(CheckType.KNOCKBACK_DISPLACE_E), name);
            most = Math.max(most, f.most);
            judged += f.checks.timed();
        }
        System.out.printf(Locale.ROOT, "KnockbackDisplaceE, hand, %s: evidence %.1f of %.1f, %d flicks judged%n", name, most,
                Evidence.FIRST, judged);
        assertTrue(most < 2.0D, name + ": " + most);
        return judged;
    }

    /** 60 flicks confirm at least {@code least} of the 14. */
    private static void caught(String name, int least, Consumer<Profile> how) {
        int n = 0;
        double minutes = 0.0D;
        for (Fight f : fights(p -> {
            p.module = true;
            how.accept(p);
        })) {
            n += f.minutes > 0.0D ? 1 : 0;
            minutes += f.minutes;
        }
        System.out.printf(Locale.ROOT, "KnockbackDisplaceE, module, %s: %d of %d, after %.1f minutes%n", name, n, HANDS,
                minutes / Math.max(1, n));
        assertTrue(n >= least, name + ": " + n);
    }

    /** From faster than any stroke in the recordings to slow ones, and hands that always flick the same. */
    @Test
    void handsPassAtEverySpeed() {
        for (double ms : new double[]{30.0D, 60.0D, 90.0D, 120.0D, 160.0D}) {
            passes(ms + " ms strokes", p -> p.strokeMs = ms);
            passes(ms + " ms strokes, always the same", p -> {
                p.strokeMs = ms;
                p.timeSpread = 0.03D;
                p.angleSpread = 0.03D;
                p.missDeg = 1.0D;
                p.clickMs = 3.0D;
                p.clickSpreadMs = 1.0D;
            });
        }
    }

    /** The frames may keep step with the ticks: a hand still does not. */
    @Test
    void handsPassAtEveryFrameRate() {
        for (double fps : new double[]{18.0D, 20.0D, 21.0D, 25.0D, 30.0D, 40.0D, 60.0D}) {
            for (double ms : new double[]{50.0D, 110.0D}) {
                passes(ms + " ms strokes, " + fps + " fps", p -> {
                    p.strokeMs = ms;
                    p.fps = fps;
                    p.fpsJitter = 0.0D;
                    p.timeSpread = 0.05D;
                });
            }
        }
    }

    @Test
    void smallTurnsBadLinesAndStraightMicePass() {
        for (double angle : new double[]{18.0D, 25.0D, 40.0D, 150.0D}) {
            passes(angle + " degrees", p -> p.angle = angle);
        }
        passes("100 ms of jitter", p -> p.jitterMs = 100.0D);
        passes("no pause", p -> p.pauseMs = 0.0D);
        passes("straightening mouse", p -> p.straightens = 0.05D);
    }

    /** Most players click all the time: the hit is the first click that finds the crosshair back on the target. */
    @Test
    void handsThatClickAllTheTimePass() {
        for (double ms : new double[]{50.0D, 83.0D, 125.0D}) {
            for (double stroke : new double[]{60.0D, 110.0D}) {
                passes("a click every " + ms + " ms, " + stroke + " ms strokes", p -> {
                    p.spamMs = ms;
                    p.strokeMs = stroke;
                });
            }
        }
    }

    /** Most of the turn in one go and a correction after it, in one stroke of the mouse or nearly two. */
    @Test
    void handsThatCorrectTheirFlickPass() {
        for (double first : new double[]{0.5D, 0.6D, 0.75D, 1.08D}) {
            for (double ms : new double[]{80.0D, 110.0D, 150.0D}) {
                passes(first + " of the turn, then the rest, in " + ms + " ms", p -> {
                    p.stroke = HitFlickSimulation.corrected(first, 0.65D, 0.5D);
                    p.strokeMs = ms;
                    p.timeSpread = 0.07D;
                });
            }
        }
    }

    /**
     * A snap away, and straight into a slower turn back with no stop between: the look is furthest away between two ticks,
     * so the turn back seems to begin with one of them.
     */
    @Test
    void handsThatSwingStraightBackPass() {
        for (double ms : new double[]{54.0D, 73.0D}) {
            passes("a snap of " + ms + " ms, straight back", p -> {
                p.strokeMs = ms;
                p.stroke = HitFlickSimulation.ramped(0.4D, 0.35D);
                p.pauseMs = 0.0D;
                p.backMs = 2.5D * ms;
                p.backStroke = HitFlickSimulation.ramped(0.04D, 0.3D);
                p.timeSpread = 0.06D;
                p.angleSpread = 0.07D;
                p.spamMs = 70.0D;
                p.flicks = 400;
            });
        }
    }

    /**
     * They click before the crosshair is back, so only the flicks at some moments of the tick hit at all. Whoever misses
     * most of them is not judged.
     */
    @Test
    void handsThatClickTooEarlyPass() {
        for (double ms : new double[]{100.0D, 130.0D}) {
            passes("clicks " + 0.45D * ms + " ms early, " + ms + " ms strokes", p -> {
                p.clickMs = -0.45D * ms;
                p.clickSpreadMs = 10.0D;
                p.strokeMs = ms;
                p.timeSpread = 0.06D;
                p.missDeg = 1.5D;
            });
        }
        long judged = passes("clicks 42 ms early after a flick in two equal goes", p -> {
            p.stroke = HitFlickSimulation.corrected(0.53D, 0.68D, 0.7D);
            p.clickMs = -42.0D;
            p.clickSpreadMs = 6.0D;
            p.strokeMs = 93.0D;
            p.timeSpread = 0.03D;
            p.angle = 124.0D;
            p.angleSpread = 0.05D;
            p.missDeg = 1.5D;
        });
        assertTrue(judged < 120 * HANDS / 20, "judged " + judged);
    }

    /** Hits land on ticks, every half second in a fight, and a hand may flick to their beat. */
    @Test
    void handsOnTheBeatOfTheHitsPass() {
        for (double ms : new double[]{60.0D, 90.0D, 120.0D}) {
            passes("on the beat, " + ms + " ms strokes", p -> {
                p.beatMs = 10.0D;
                p.strokeMs = ms;
                p.timeSpread = 0.05D;
            });
        }
    }

    /** From the lowest sensitivity to twice the highest, and mice that report rarely, as over a bad wireless link. */
    @Test
    void handsPassWithEveryMouse() {
        for (float sensitivity : new float[]{0.0F, 0.5F, 1.0F, 2.0F}) {
            passes("sensitivity " + sensitivity, p -> p.sensitivity = sensitivity);
        }
        for (double ms : new double[]{8.0D, 25.0D, 50.0D}) {
            passes("a mouse that reports every " + ms + " ms", p -> {
                p.mouseMs = ms;
                p.strokeMs = 90.0D;
            });
        }
    }

    /** Modules whose turns take whole ticks. */
    @Test
    void modulesThatTakeTheirTimeAreCaught() {
        caught("turns over 2 ticks, its player clicks all the time", 13, p -> {
            p.turnTicks = 2;
            p.spamMs = 80.0D;
            p.restMs = 300.0D;
        });
        int[] least = {13, 8};
        for (int ticks = 2; ticks <= 3; ticks++) {
            int n = ticks;
            caught("turns over " + n + " ticks", least[n - 2], p -> p.turnTicks = n);
            caught("turns over " + n + " ticks each way", 12, p -> {
                p.turnTicks = n;
                p.turnsBackSo = true;
            });
        }
    }

    /** Every release's hand and module, through ViaVersion and on modern servers. */
    @Test
    void everyRelease() {
        for (SimClient client : SimClient.all(Protocols.V1_7_6, Protocols.V1_9, 340, 754, Protocols.V1_21)) {
            passes(client + ", hand", p -> {
                p.client = client;
                p.flicks = 60;
            });
            caught(client.toString(), 13, p -> {
                p.client = client;
                p.turnTicks = 2;
            });
        }
    }
}
