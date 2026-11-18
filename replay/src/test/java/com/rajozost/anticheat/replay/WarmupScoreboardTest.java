package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.lag.LagChecks;
import com.rajozost.anticheat.core.sim.NetworkSimulation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.lang.reflect.Proxy;
import java.util.EnumMap;
import java.util.Map;

/**
 * Opt-in: the lag checks on a recorded trace after the player has first walked around alone for
 * -Dwarmup.seconds (default 40) on a clean line with the trace's own floor, as in a real session, where nobody fights
 * from the moment they join. Short test recordings start fighting at once and give the checks that need time out of
 * combat no baseline. Run: ./gradlew :replay:test --tests '*WarmupScoreboardTest*' -Dwarmup=<dir or file>.
 */
class WarmupScoreboardTest {

    @Test
    @EnabledIfSystemProperty(named = "warmup", matches = ".+")
    void warmup() throws Exception {
        File root = new File(System.getProperty("warmup"));
        File[] files = root.isDirectory() ? root.listFiles((d, n) -> n.endsWith(".actrace")) : new File[]{root};
        java.util.Arrays.sort(files);
        long seconds = Long.getLong("warmup.seconds", 40);
        StringBuilder out = new StringBuilder();
        for (File f : files) {
            long[] first = {-1};
            long[] minRtt = {Long.MAX_VALUE};
            PlayerContext probe = new PlayerContext(java.util.UUID.randomUUID(), "probe");
            probe.addTransactionListener((p, seq, rtt, nanos) -> minRtt[0] = Math.min(minRtt[0], rtt));
            ConnectionEvents clock = (ConnectionEvents) Proxy.newProxyInstance(ConnectionEvents.class.getClassLoader(),
                    new Class<?>[]{ConnectionEvents.class}, (proxy, m, args) -> {
                        if (first[0] < 0 && args != null && args.length > 0 && args[0] instanceof Long) {
                            first[0] = (Long) args[0];
                        }
                        return null;
                    });
            try (InputStream in = new BufferedInputStream(new FileInputStream(f))) {
                new TraceReader(in).replay(new ConnectionEventsTee(clock, probe));
            }
            Map<CheckType, Integer> failures = new EnumMap<>(CheckType.class);
            try (InputStream in = new BufferedInputStream(new FileInputStream(f))) {
                TraceReader reader = new TraceReader(in);
                PlayerContext ctx = new PlayerContext(reader.uuid(), reader.playerName());
                LagChecks lag = new LagChecks(CheckConfig::defaults, v -> failures.merge(v.check, 1, Integer::sum));
                ctx.addAttackListener(lag);
                ctx.addTickListener(lag);
                ctx.addTransactionListener(lag);
                ctx.addKeepAliveListener(lag);
                ctx.addMotionListener(lag);
                NetworkSimulation.Config c = new NetworkSimulation.Config();
                c.durationMs = seconds * 1000;
                c.fights = new long[0][];
                c.noSetup = true;
                double oneWay = Math.max(1, minRtt[0] / 2e6 - 1);
                c.down.baseMs = oneWay;
                c.up.baseMs = oneWay;
                c.offsetNanos = first[0] - c.durationMs * 1_000_000L - 1_000_000L;
                new NetworkSimulation(c, ctx).run();
                reader.replay(ctx);
            }
            out.append(String.format("%-70s %s%n", f.getName(), failures));
        }
        System.out.println(out);
    }
}
