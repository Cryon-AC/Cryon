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

/**
 * KnockbackDisplaceD (and C) over whole fights of flicks: by hands faster and steadier than any recorded, and by modules.
 */
class FlickShapeTest {

    private static final int HANDS = HumanHand.CORPUS.length;

    /** What one fight left behind. */
    private static final class Fight {
        final KnockbackDisplaceChecks checks;
        /** The most KnockbackDisplaceD ever had against the player. */
        double most;

        Fight(int hand, Consumer<Profile> who) {
            Profile p = new Profile();
            p.hand = HumanHand.CORPUS[hand];
            who.accept(p);
            checks = new KnockbackDisplaceChecks(CheckConfig::defaults, v -> { });
            PlayerContext player = new PlayerContext(new UUID(1L, hand), "sim");
            player.addListeners(checks);
            player.addListeners((PlayerContext.TickListener) (c, nanos) -> most = Math.max(most, checks.evidence()));
            new HitFlickSimulation(p, 1000L + hand, ModernServer.of(p.client.server, player)).run();
        }

        boolean confirmed() {
            return checks.violations(CheckType.KNOCKBACK_DISPLACE_D) > 0;
        }
    }

    private static Fight[] fights(Consumer<Profile> who) {
        return IntStream.range(0, HANDS).parallel().mapToObj(hand -> new Fight(hand, who)).toArray(Fight[]::new);
    }

    /** 200 flicks in a row by every hand: no failure, and never most of what a report takes. */
    private static void passes(String name, Consumer<Profile> who) {
        double most = 0.0D;
        for (Fight f : fights(p -> {
            p.flicks = 200;
            p.restMs = 600.0D;
            p.plainHits = 0;
            who.accept(p);
        })) {
            assertEquals(0, f.checks.failures(), name);
            most = Math.max(most, f.most);
        }
        System.out.printf(Locale.ROOT, "KnockbackDisplaceD, hand, %s: evidence %.1f of %.1f%n", name, most, Evidence.FIRST);
        assertTrue(most < Evidence.FIRST * 0.85D, name + ": " + most);
    }

    /** 60 flicks confirm at least 12 of the 14. */
    private static void caught(String name, Consumer<Profile> how) {
        long n = IntStream.range(0, HANDS).parallel().filter(hand -> new Fight(hand, p -> {
            p.module = true;
            how.accept(p);
        }).confirmed()).count();
        System.out.printf("KnockbackDisplaceD, module, %s: %d of %d%n", name, n, HANDS);
        assertTrue(n >= 12, name + ": " + n);
    }

    /** 80 degrees in 40 ms is faster than any stroke in the recordings; without a pause it is 12 turns a second. */
    @Test
    void fastHandsPass() {
        passes("40 ms strokes, no pause", p -> {
            p.strokeMs = 40.0D;
            p.pauseMs = 0.0D;
        });
        passes("45 ms strokes", p -> p.strokeMs = 45.0D);
        passes("45 ms strokes, always the same, never late", p -> {
            p.strokeMs = 45.0D;
            p.timeSpread = 0.05D;
            p.angleSpread = 0.05D;
            p.missDeg = 1.0D;
            p.clickMs = 3.0D;
            p.clickSpreadMs = 1.0D;
        });
        passes("70 ms strokes, 110 ms pause", p -> p.pauseMs = 110.0D);
    }

    /** Its lines are level, in the flicks as in every other turn. */
    @Test
    void aMouseThatStraightensLinesPasses() {
        passes("straightening mouse", p -> {
            p.strokeMs = 50.0D;
            p.straightens = 0.05D;
        });
    }

    /** At 20 fps and less a frame shows any flick in one step, and some frames run two ticks. */
    @Test
    void lowFrameRatesAndJitterPass() {
        for (double fps : new double[]{14.0D, 18.0D, 20.0D, 23.0D, 35.0D}) {
            passes(fps + " fps", p -> {
                p.strokeMs = 45.0D;
                p.fps = fps;
            });
        }
        passes("60 ms of jitter", p -> {
            p.strokeMs = 45.0D;
            p.jitterMs = 60.0D;
        });
    }

    @Test
    void modulesAreCaught() {
        caught("80 degrees", p -> { });
        caught("30 to 180 degrees", p -> {
            p.angle = 100.0D;
            p.angleSpread = 0.4D;
        });
        caught("turned for one tick", p -> {
            p.holdMin = 1;
            p.holdMax = 1;
        });
        caught("turned for 4-5 ticks", p -> {
            p.holdMin = 4;
            p.holdMax = 5;
        });
        caught("a pitch of its own", p -> p.pitchNoise = 3.0D);
    }

    /** Every release's hand and module, through ViaVersion and on modern servers. */
    @Test
    void everyRelease() {
        for (SimClient client : SimClient.all(Protocols.V1_9, 340, 754, Protocols.V1_21)) {
            passes(client + ", 45 ms strokes", p -> {
                p.client = client;
                p.strokeMs = 45.0D;
                p.flicks = 100;
            });
            caught(client.toString(), p -> p.client = client);
        }
    }
}
