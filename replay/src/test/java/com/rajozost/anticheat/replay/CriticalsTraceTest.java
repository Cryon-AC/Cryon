package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.criticals.CriticalsChecks;
import org.junit.jupiter.api.Test;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Real legit traces with packet criticals added: before an attack made while the client last reported itself on the
 * ground, the extra position packets of a criticals cheat are inserted (at the last reported position, onGround=false),
 * at most once per {@code delay} like the "maximum delay" of the Slinky Packets mode. Prints the failed and confirmed
 * attacks per mode.
 */
class CriticalsTraceTest {

    private static final String[] TRACES = {"legit-pvp-a-01.actrace", "legit-player-lag75-190ms.actrace",
            "legit-drop4-delta002.actrace"};
    private static final double[][] MODES = {{0.0625D, 0.0D, 1.1E-5D, 0.0D}, {0.0625D, 0.0D},
            {0.11D, 0.1100013579D, 0.0000013579D}, {1.0E-6D, 0.0D}};
    private static final String[] MODE_NAMES = {"0.0625/0/1.1E-5/0", "0.0625/0", "NCP 0.11", "1.0E-6/0"};

    @Test
    void packetCriticalsAreDetected() throws IOException {
        StringBuilder out = new StringBuilder("Packet criticals added to legit traces: crits / CriticalsA failed+flags"
                + " / CriticalsB failed+flags\n");
        for (String trace : TRACES) {
            for (int m = 0; m < MODES.length; m++) {
                for (long delayMs : new long[]{50, 300}) {
                    long[] r = replay(trace, MODES[m], delayMs * 1_000_000L);
                    out.append(String.format("  %-34s %-18s delay %3d ms: %4d crits, A %d/%d, B %d/%d%n", trace,
                            MODE_NAMES[m], delayMs, r[0], r[1], r[2], r[3], r[4]));
                    assertTrue(r[0] > 20, trace + " has too few ground attacks");
                    assertTrue(r[2] + r[4] > 0, trace + " " + MODE_NAMES[m] + " not confirmed");
                    // Every critical is one failure at most, in each check.
                    assertTrue(r[1] <= r[0] && r[3] <= r[0]);
                }
            }
        }
        System.out.print(out);
    }

    @Test
    void untouchedTracesPass() throws IOException {
        for (String trace : TRACES) {
            long[] r = replay(trace, null, 0);
            assertEquals(0, r[1] + r[3], trace);
        }
    }

    /** Returns {crits added, A failed, A violations, B failed, B violations}. */
    private static long[] replay(String trace, double[] offsets, long delayNanos) throws IOException {
        try (InputStream in = new BufferedInputStream(resource(trace))) {
            TraceReader reader = new TraceReader(in);
            PlayerContext ctx = new PlayerContext(reader.uuid(), reader.playerName());
            CriticalsChecks checks = new CriticalsChecks(CheckConfig::defaults, v -> { });
            ctx.addTickListener(checks);
            long[] crits = {0};
            long[] last = {Long.MIN_VALUE / 2};
            ConnectionEvents sink = (ConnectionEvents) Proxy.newProxyInstance(ConnectionEvents.class.getClassLoader(),
                    new Class<?>[]{ConnectionEvents.class}, (proxy, method, args) -> {
                        if (offsets != null && method.getName().equals("clientAttack")) {
                            long nanos = (Long) args[0];
                            if (ctx.self().onGround() && ctx.self().hasPosition() && nanos - last[0] >= delayNanos) {
                                last[0] = nanos;
                                crits[0]++;
                                double x = ctx.self().x();
                                double y = ctx.self().y();
                                double z = ctx.self().z();
                                for (double offset : offsets) {
                                    ctx.clientFlying(nanos, true, x, y + offset, z, false, 0, 0, false);
                                }
                            }
                        }
                        try {
                            return method.invoke(ctx, args);
                        } catch (InvocationTargetException e) {
                            throw e.getCause();
                        }
                    });
            reader.replay(sink);
            return new long[]{crits[0], checks.failures(CheckType.CRITICALS_A),
                    checks.violations(CheckType.CRITICALS_A), checks.failures(CheckType.CRITICALS_B),
                    checks.violations(CheckType.CRITICALS_B)};
        }
    }

    private static InputStream resource(String name) {
        InputStream in = CriticalsTraceTest.class.getResourceAsStream("/corpus/" + name);
        assertNotNull(in, name);
        return in;
    }
}
