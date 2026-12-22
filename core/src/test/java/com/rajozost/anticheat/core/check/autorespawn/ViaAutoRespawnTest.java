package com.rajozost.anticheat.core.check.autorespawn;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.FrameClientModel;
import com.rajozost.anticheat.core.version.ViaSettings;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** AutoRespawnA for 1.9+ clients: the death screen's delay by time, over connections that delay the packets. */
class ViaAutoRespawnTest {

    private static final int[] RELEASES = {107, 340, 498, 573, 755, 767, 774};
    /** Ping, jitter, loss, frames per second, share of frames that take long. */
    private static final double[][] CONNECTIONS = {{20, 2, 0, 144, 0}, {120, 40, 0.01, 60, 0.002},
            {200, 80, 0.02, 25, 0.004}, {60, 10, 0.002, 4, 0}, {40, 5, 0, 60, 0.03}};

    /** Dies again and again; respawns as soon as the button works, or {@code module} ms after the screen opened. */
    private static final class Dying extends FrameClientModel {
        final AutoRespawnChecks checks = new AutoRespawnChecks(CheckConfig::defaults, raised::add);
        final double module;
        /** Server: ticks until the next death; -1 while dead. */
        int alive = 60;
        /** Client: the death screen is open, its ticks and when it opened. */
        boolean screen;
        int screenTicks;
        double opened;

        Dying(int protocol, long seed, double[] c, double module) {
            super(protocol, seed, c[0], c[1], c[2], c[3], c[4]);
            this.module = module;
            ctx.addListeners(checks);
        }

        @Override
        protected void serverTick() {
            if (alive > 0 && --alive == 0) {
                alive = -1;
                ctx.serverSelfDeath(nanos());
                toClient(() -> {
                    screen = true;
                    screenTicks = 0;
                    opened = now;
                });
                transaction();
            }
        }

        @Override
        protected void clientTick() {
            if (screen) {
                screenTicks++;
            }
        }

        @Override
        protected void mouse() {
            if (screen && (module < 0 ? screenTicks >= AutoRespawnChecks.BUTTON_TICKS : now - opened >= module)) {
                screen = false;
                toServer(() -> {
                    ctx.clientStatus(nanos(), ConnectionEvents.STATUS_PERFORM_RESPAWN);
                    ctx.serverHealth(nanos(), 20.0F, 20);
                    alive = 40 + random.nextInt(60);
                });
            }
        }
    }

    private static Dying play(int protocol, long seed, double[] connection, double module, double millis) {
        Dying d = new Dying(protocol, seed, connection, module);
        d.run(millis);
        return d;
    }

    @Test
    void theFastestClickNeverFails() {
        long judged = 0;
        for (int release : RELEASES) {
            for (int c = 0; c < CONNECTIONS.length; c++) {
                for (int seed = 0; seed < 4; seed++) {
                    Dying d = play(release, seed * 31L + c, CONNECTIONS[c], -1, 600_000);
                    assertEquals(0, d.checks.failures(), release + "/" + c + "/" + seed);
                    judged += d.checks.judged();
                }
            }
        }
        assertTrue(judged > 10_000, judged + "");
    }

    @Test
    void aModuleIsConfirmedOnEveryRelease() {
        for (int release : RELEASES) {
            for (int c = 0; c < 2; c++) {
                for (double delay : new double[]{0, 100, 400}) {
                    Dying d = play(release, 7L + c, CONNECTIONS[c], delay, 200_000);
                    assertTrue(d.checks.judged() >= 30, d.checks.judged() + " judged");
                    assertTrue(d.checks.failures() >= d.checks.judged() * (delay < 200 ? 0.9D : 0.7D), release + "/" + c + "/" + delay + ": "
                            + d.checks.failures() + " of " + d.checks.judged());
                    assertTrue(d.checks.violations() > 0, release + "/" + c + "/" + delay);
                }
            }
        }
    }

    @Test
    void theServersInstantRespawnIsNoModule() {
        int on = ViaSettings.DEFAULTS | ViaSettings.INSTANT_RESPAWN;
        Dying modern = new Dying(573, 1, CONNECTIONS[0], 0);
        modern.ctx().clientViaSettings(1L, on);
        modern.run(60_000);
        assertEquals(0, modern.checks.judged());
        // 1.14.4 and older know no such option.
        Dying older = new Dying(498, 1, CONNECTIONS[0], 0);
        older.ctx().clientViaSettings(1L, on);
        older.run(60_000);
        assertTrue(older.checks.violations() > 0);
    }
}
