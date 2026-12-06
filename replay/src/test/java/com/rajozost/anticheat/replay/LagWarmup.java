package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.lag.LagChecks;
import com.rajozost.anticheat.core.sim.NetworkSimulation;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Proxy;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.function.Supplier;

/**
 * Replays a trace into the lag checks alone after {@code seconds} of the player walking around alone on a clean line
 * with the trace's own floor ({@link NetworkSimulation}), as in a real session: nobody fights from the moment they
 * join. Short test recordings start fighting at once, which leaves the checks that compare fighting with time out of
 * combat (BacktrackA, BacktrackB, FakeLagA) no baseline.
 */
final class LagWarmup {

    private LagWarmup() {
    }

    static LagChecks replay(Callable<InputStream> trace, Supplier<CheckConfig> cfg, ViolationSink sink, long seconds)
            throws Exception {
        LagChecks[] lag = new LagChecks[1];
        replay(trace, seconds, ctx -> {
            lag[0] = new LagChecks(cfg, sink);
            ctx.addAttackListener(lag[0]);
            ctx.addTickListener(lag[0]);
            ctx.addTransactionListener(lag[0]);
            ctx.addKeepAliveListener(lag[0]);
            ctx.addMotionListener(lag[0]);
        });
        return lag[0];
    }

    /** As above, with whatever {@code attach} adds to the player's context before the warm-up starts. */
    static void replay(Callable<InputStream> trace, long seconds, java.util.function.Consumer<PlayerContext> attach)
            throws Exception {
        long[] first = {-1};
        long[] minRtt = {Long.MAX_VALUE};
        PlayerContext probe = new PlayerContext(UUID.randomUUID(), "probe");
        probe.addTransactionListener((p, seq, rtt, nanos) -> minRtt[0] = Math.min(minRtt[0], rtt));
        ConnectionEvents clock = (ConnectionEvents) Proxy.newProxyInstance(ConnectionEvents.class.getClassLoader(),
                new Class<?>[]{ConnectionEvents.class}, (proxy, m, args) -> {
                    if (first[0] < 0 && args != null && args.length > 0 && args[0] instanceof Long) {
                        first[0] = (Long) args[0];
                    }
                    return null;
                });
        try (InputStream in = trace.call()) {
            new TraceReader(in).replay(new ConnectionEventsTee(clock, probe));
        }
        try (InputStream in = trace.call()) {
            TraceReader reader = new TraceReader(in);
            PlayerContext ctx = new PlayerContext(reader.uuid(), reader.playerName());
            attach.accept(ctx);
            NetworkSimulation.Config c = new NetworkSimulation.Config();
            c.durationMs = seconds * 1000;
            c.fights = new long[0][];
            c.noSetup = true;
            double oneWay = minRtt[0] == Long.MAX_VALUE ? 10 : Math.max(1, minRtt[0] / 2e6 - 1);
            c.down.baseMs = oneWay;
            c.up.baseMs = oneWay;
            c.offsetNanos = first[0] - c.durationMs * 1_000_000L - 1_000_000L;
            new NetworkSimulation(c, ctx).run();
            reader.replay(ctx);
        } catch (IOException e) {
            throw e;
        }
    }
}
