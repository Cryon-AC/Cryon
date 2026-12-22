package com.rajozost.anticheat.core.check.autofish;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.FrameClientModel;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** AutoFishA and AutoFishB for 1.9+ clients that stand still, over connections that delay the packets. */
class ViaAutoFishTest {

    private static final int[] RELEASES = {107, 340, 498, 767, 774};
    /** Ping, jitter, loss, frames per second, share of frames that take long. */
    private static final double[][] CONNECTIONS = {{20, 2, 0, 144, 0}, {120, 40, 0.01, 60, 0.002},
            {200, 80, 0.02, 25, 0.004}, {60, 10, 0.002, 8, 0}, {40, 5, 0, 60, 0.03}};

    /** Fishes without moving: a bite every 3-8 s, and now and then a bait. */
    private static final class Fisher extends FrameClientModel {
        final AutoFishChecks checks = new AutoFishChecks(CheckConfig::defaults, raised::add);
        /** The reaction to a bite in ms: from {@code fastest} on, up to {@code spread} more. */
        final double fastest;
        final double spread;
        final boolean takesBaits;
        int next = 60;
        boolean bait;
        /** When the use button goes down, and whether it is down for the next tick. */
        double click = Double.MAX_VALUE;
        boolean clicked;

        Fisher(int protocol, long seed, double[] c, double fastest, double spread, boolean takesBaits) {
            super(protocol, seed, c[0], c[1], c[2], c[3], c[4]);
            this.fastest = fastest;
            this.spread = spread;
            this.takesBaits = takesBaits;
            ctx.addListeners(checks);
        }

        @Override
        protected void serverTick() {
            if (--next > 0) {
                return;
            }
            next = 60 + random.nextInt(100);
            bait = !bait;
            if (bait) {
                if (!checks.baitAllowed()) {
                    return;
                }
                checks.baitSent(ctx);
                toClient(() -> {
                    if (takesBaits) {
                        hear();
                    }
                });
            } else {
                ctx.serverFishBite(nanos());
                toClient(this::hear);
            }
            transaction();
        }

        private void hear() {
            click = now + fastest + random.nextDouble() * spread;
        }

        @Override
        protected void clientTick() {
            if (clicked) {
                clicked = false;
                toServer(() -> {
                    ctx.traceItemUse(nanos(), ConnectionEvents.USE_NONE);
                    ctx.clientBlockPlace(nanos(), ConnectionEvents.PLACE_FACE_USE_ITEM);
                });
            }
        }

        @Override
        protected void mouse() {
            if (now >= click) {
                click = Double.MAX_VALUE;
                clicked = true;
            }
        }
    }

    private static Fisher play(int protocol, long seed, double[] c, double fastest, double spread, boolean baits,
                               double millis) {
        Fisher f = new Fisher(protocol, seed, c, fastest, spread, baits);
        f.run(millis);
        return f;
    }

    @Test
    void aHumanNeverFails() {
        long judged = 0;
        long baits = 0;
        for (int release : RELEASES) {
            for (int c = 0; c < CONNECTIONS.length; c++) {
                for (int seed = 0; seed < 4; seed++) {
                    Fisher f = play(release, seed * 31L + c, CONNECTIONS[c], 150, 400, false, 600_000);
                    assertEquals(0, f.checks.failures(), release + "/" + c + "/" + seed);
                    assertEquals(0, f.checks.baitFailures(), release + "/" + c + "/" + seed);
                    judged += f.checks.judged();
                    baits += f.checks.baitsJudged();
                }
            }
        }
        assertTrue(judged > 5_000, judged + " bites");
        assertTrue(baits > 5_000, baits + " baits");
    }

    @Test
    void aModuleIsConfirmedOnEveryRelease() {
        for (int release : RELEASES) {
            for (int c = 0; c < 2; c++) {
                Fisher f = play(release, 7L + c, CONNECTIONS[c], 0, 10, true, 300_000);
                assertTrue(f.checks.violations() > 0, release + "/" + c + ": " + f.checks.failures() + " of "
                        + f.checks.judged());
                assertTrue(f.checks.baitViolations() > 0, release + "/" + c + ": " + f.checks.baitFailures() + " of "
                        + f.checks.baitsJudged());
            }
        }
    }

    @Test
    void aModuleThatWaitsLikeAHumanTakesTheBaits() {
        for (int release : RELEASES) {
            for (int c = 0; c < 2; c++) {
                Fisher f = play(release, 7L + c, CONNECTIONS[c], 200, 100, true, 300_000);
                assertEquals(0, f.checks.failures(), release + "/" + c);
                assertTrue(f.checks.baitFailures() >= f.checks.baitsJudged() * 0.8D, release + "/" + c + ": "
                        + f.checks.baitFailures() + " of " + f.checks.baitsJudged());
                assertTrue(f.checks.baitViolations() > 0, release + "/" + c);
            }
        }
    }
}
