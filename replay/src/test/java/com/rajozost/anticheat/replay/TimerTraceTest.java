package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.timer.TimerChecks;
import org.junit.jupiter.api.Test;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Real corpus traces with the client's tick cadence sped up: after {@link #CHEAT_FROM_SECONDS}, one extra tick (a
 * {@code C03} flying packet) is inserted for every {@code 1 / (speed - 1)} real ones, the way a timer client sends
 * more ticks over the same real network. Prints the time from the start of the speed-up to the first TimerA alert
 * and the first confirmed one.
 */
class TimerTraceTest {

    private static final String[] TRACES = {"legit-pvp-a-01.actrace", "legit-pvp-b-01.actrace",
            "reach-vape-3.25.actrace", "killaura-vape-360.actrace"};
    private static final double CHEAT_FROM_SECONDS = 10;

    @Test
    void spedUpTracesAreDetected() throws IOException {
        double[] speeds = {1.01D, 1.02D, 1.03D, 1.05D, 1.10D};
        StringBuilder out = new StringBuilder("TimerA on real traces sped up after " + CHEAT_FROM_SECONDS
                + " s: seconds to first alert / first confirmed (- = not within the trace)\n");
        for (String trace : TRACES) {
            out.append(String.format("  %-28s", trace));
            for (double speed : speeds) {
                double[] r = replay(trace, speed);
                out.append(String.format(" %4.0f%%: %-13s", (speed - 1) * 100,
                        (r[0] < 0 ? "-" : String.format("%.1f", r[0])) + " / "
                                + (r[1] < 0 ? "-" : String.format("%.1f", r[1]))));
                assertTrue(r[2] == 0, trace + ": TimerB failed on a sped-up trace");
                if (speed >= 1.05D) {
                    assertTrue(r[1] >= 0, trace + " at " + speed + " not confirmed");
                }
            }
            out.append('\n');
        }
        System.out.print(out);
    }

    /** Returns {seconds to first alert, seconds to first confirmed, TimerB failures}. */
    private static double[] replay(String trace, double speed) throws IOException {
        double[] result = {-1, -1, 0};
        try (InputStream in = new BufferedInputStream(resource(trace))) {
            TraceReader reader = new TraceReader(in);
            PlayerContext ctx = new PlayerContext(reader.uuid(), reader.playerName());
            long[] start = {Long.MIN_VALUE};
            long[] now = {0};
            ctx.addTickListener((p, nanos) -> now[0] = nanos);
            TimerChecks timer = new TimerChecks(CheckConfig::defaults, v -> {
                if (v.check != CheckType.TIMER_A) {
                    return;
                }
                double at = (now[0] - start[0]) / 1e9 - CHEAT_FROM_SECONDS;
                assertTrue(at >= 0, trace + ": TimerA alert before the speed-up at " + at + " s");
                if (result[0] < 0) {
                    result[0] = at;
                }
                if (v.confirmed && result[1] < 0) {
                    result[1] = at;
                }
            });
            ctx.addTickListener(timer);
            Injector injector = new Injector(ctx, speed - 1, start);
            reader.replay(new ConnectionEventsTee(ctx, injector));
            result[2] = timer.failedTicks(CheckType.TIMER_B);
        }
        return result;
    }

    /** Inserts extra ticks after real ones once the speed-up has started. */
    private static final class Injector extends NoOpEvents {
        private final PlayerContext ctx;
        private final double extraPerTick;
        private final long[] start;
        private double owed;

        Injector(PlayerContext ctx, double extraPerTick, long[] start) {
            this.ctx = ctx;
            this.extraPerTick = extraPerTick;
            this.start = start;
        }

        @Override
        public void clientFlying(long nanos, boolean hasPos, double x, double y, double z, boolean hasLook,
                                 float yaw, float pitch, boolean onGround) {
            if (start[0] == Long.MIN_VALUE) {
                start[0] = nanos;
            }
            if (nanos - start[0] < CHEAT_FROM_SECONDS * 1e9 || (hasPos && hasLook && !onGround)) {
                // Before the speed-up, or possibly a teleport answer (not a tick).
                return;
            }
            owed += extraPerTick;
            while (owed >= 1) {
                owed -= 1;
                ctx.clientFlying(nanos, false, 0, 0, 0, false, 0, 0, onGround);
            }
        }
    }

    private static InputStream resource(String name) {
        InputStream in = TimerTraceTest.class.getResourceAsStream("/corpus/" + name);
        assertNotNull(in, name);
        return in;
    }

    private abstract static class NoOpEvents implements ConnectionEvents {
        @Override
        public void clientAttack(long nanos, int entityId) {
        }

        @Override
        public void clientSwing(long nanos) {
        }

        @Override
        public void clientEntityAction(long nanos, int action) {
        }

        @Override
        public void clientTransaction(long nanos, int windowId, short actionId, boolean accepted) {
        }

        @Override
        public void clientKeepAlive(long nanos, long id) {
        }

        @Override
        public void serverTransaction(long nanos, int windowId, short actionId, boolean accepted) {
        }

        @Override
        public void serverKeepAlive(long nanos, long id) {
        }

        @Override
        public void serverSpawnPlayer(long nanos, int entityId, int fixedX, int fixedY, int fixedZ) {
        }

        @Override
        public void serverEntityRelativeMove(long nanos, int entityId, int deltaX, int deltaY, int deltaZ,
                                             boolean onGround) {
        }

        @Override
        public void serverEntityTeleport(long nanos, int entityId, int fixedX, int fixedY, int fixedZ,
                                         boolean onGround) {
        }

        @Override
        public void serverDestroyEntities(long nanos, int[] entityIds) {
        }

        @Override
        public void serverPlayerPosLook(long nanos, double x, double y, double z, float yaw, float pitch,
                                        int relativeFlags) {
        }

        @Override
        public void serverRespawn(long nanos) {
        }

        @Override
        public void serverGameMode(long nanos, int gameMode) {
        }
    }
}
