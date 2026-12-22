package com.rajozost.anticheat.core.check.horsejump;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.Violation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** HorseJumpA for 1.9+ clients: the keys sent every riding tick, and from 1.21.2 repeated by ViaVersion. */
class ViaHorseJumpTest {

    private static final long TICK = 50_000_000L;
    /** The first release that sends its keys on a change. */
    private static final int KEYS_ON_CHANGE = 768;
    private static final int[] RELEASES = {47, 107, 340, 393, 498, 758, 767, 768, 769, 774};

    /** A client that mounts, rides, jumps and walks at random, as LocalPlayer.aiStep and ViaVersion send it. */
    private static final class Rider {
        final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
        final List<Violation> raised = new ArrayList<>();
        final HorseJumpChecks checks = new HorseJumpChecks(CheckConfig::defaults, raised::add);
        final Random random;
        final int protocol;
        final boolean tickEnd;
        /** The power every jump is sent with, or -1. */
        final int module;
        long now = TICK;
        double x;

        boolean riding;
        boolean forwardKey;
        boolean jumpKey;
        boolean wasJump;
        int counter;
        float power;

        /** The keys the client sent last, and ViaVersion's copy while the player rides. */
        boolean sentForward;
        boolean sentJump;
        boolean viaForward;
        boolean viaJump;

        Rider(int protocol, boolean tickEnd, long seed, int module) {
            this.protocol = protocol;
            this.tickEnd = tickEnd;
            this.random = new Random(seed);
            this.module = module;
            ctx.addListeners(checks);
            ctx.serverJoinGame(0, 1);
            ctx.clientVersion(1, protocol);
            if (tickEnd) {
                ctx.clientTickEnd(1);
            }
        }

        void ticks(int n) {
            for (int i = 0; i < n; i++) {
                tick();
            }
        }

        private void tick() {
            now += TICK;
            boolean mounted = riding;
            if (random.nextInt(riding ? 150 : 12) == 0) {
                riding = !riding;
                viaForward = false;
                viaJump = false;
            } else if (riding && random.nextInt(100) == 0) {
                // The passengers are sent again.
                viaForward = false;
                viaJump = false;
            }
            if (random.nextInt(jumpKey ? 12 : 6) == 0) {
                jumpKey = !jumpKey;
            }
            if (random.nextInt(15) == 0) {
                forwardKey = !forwardKey;
            }
            if (riding) {
                charge();
            }
            wasJump = jumpKey;
            if (forwardKey != sentForward || jumpKey != sentJump) {
                sentForward = forwardKey;
                sentJump = jumpKey;
                if (riding) {
                    viaForward = forwardKey;
                    viaJump = jumpKey;
                }
            }
            if (riding) {
                ctx.clientFlying(now, false, 0, 0, 0, true, random.nextFloat(), 0, false);
                boolean copied = protocol >= KEYS_ON_CHANGE;
                ctx.clientSteerVehicle(now, 0, (copied ? viaForward : forwardKey) ? 0.98F : 0, copied ? viaJump : jumpKey,
                        false);
            } else if (forwardKey || mounted) {
                // Back on foot: the position is not the one it last sent.
                x += 0.2D;
                ctx.clientFlying(now, true, x, 70, 0, false, 0, 0, true);
            } else if (protocol == 47 || tickEnd) {
                ctx.clientFlying(now, false, 0, 0, 0, false, 0, 0, true);
            }
        }

        private void charge() {
            if (counter < 0 && ++counter == 0) {
                power = 0.0F;
            }
            if (wasJump && !jumpKey) {
                counter = -10;
                ctx.clientRidingJump(now, module >= 0 ? module : (int) Math.floor(power * 100.0F));
            } else if (!wasJump && jumpKey) {
                counter = 0;
                power = 0.0F;
            } else if (wasJump) {
                counter++;
                power = counter < 10 ? counter * 0.1F : 0.8F + 2.0F / (counter - 9) * 0.1F;
            }
        }
    }

    @Test
    void aRiderNeverFails() {
        for (int release : RELEASES) {
            for (int end = 0; end < (release >= KEYS_ON_CHANGE ? 2 : 1); end++) {
                for (int seed = 0; seed < 10; seed++) {
                    Rider r = new Rider(release, end == 1, seed, -1);
                    r.ticks(40_000);
                    assertEquals(0, r.checks.failures(), release + "/" + seed + ": " + r.raised);
                    assertTrue(r.checks.judged() > 1_000, release + ": " + r.checks.judged());
                }
            }
        }
    }

    @Test
    void fullPowerFromATapFailsOnEveryRelease() {
        for (int release : RELEASES) {
            Rider r = new Rider(release, release >= KEYS_ON_CHANGE, 5, 100);
            r.ticks(4_000);
            assertTrue(r.checks.failures() > r.checks.judged() * 0.7D, release + ": " + r.checks.failures() + " of "
                    + r.checks.judged());
            assertTrue(r.checks.violations() > 0, release + "");
        }
    }
}
