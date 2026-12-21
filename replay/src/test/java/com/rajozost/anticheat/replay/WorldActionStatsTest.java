package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.cheststealer.ChestStealerChecks;
import com.rajozost.anticheat.core.check.nuker.NukerChecks;
import com.rajozost.anticheat.core.check.fastbow.FastBowChecks;
import com.rajozost.anticheat.core.check.fasteat.FastEatChecks;
import com.rajozost.anticheat.core.check.regen.RegenChecks;
import com.rajozost.anticheat.core.check.timer.TimerChecks;
import com.rajozost.anticheat.core.check.tower.TowerChecks;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Opt-in research tool for the world/inventory action checks (Nuker, ChestStealer): for every trace under
 * -Dworldstats=<dir1>:<dir2>..., what each check judged and every failure. One block per trace.
 * Run: ./gradlew :replay:test --tests '*WorldActionStatsTest*' -Dworldstats=<dirs> -Dworldstats.out=<file>.
 */
class WorldActionStatsTest {

    @Test
    @EnabledIfSystemProperty(named = "worldstats", matches = ".+")
    void stats() throws Exception {
        List<File> files = new ArrayList<>();
        for (String dir : System.getProperty("worldstats").split(":")) {
            collect(new File(dir), files);
        }
        Collections.sort(files);
        try (PrintWriter out = new PrintWriter(System.getProperty("worldstats.out", "worldstats.txt"), "UTF-8")) {
            for (File f : files) {
                try {
                    run(f, out);
                } catch (Exception e) {
                    out.println(f + "\tERROR " + e);
                }
                out.flush();
            }
        }
    }

    private static void collect(File f, List<File> files) {
        if (f.isDirectory()) {
            File[] children = f.listFiles();
            if (children != null) {
                for (File c : children) {
                    collect(c, files);
                }
            }
        } else if (f.getName().endsWith(".actrace")) {
            files.add(f);
        }
    }

    private static void run(File f, PrintWriter out) throws Exception {
        Supplier<CheckConfig> cfg = CheckConfig::defaults;
        Map<CheckType, int[]> counts = new EnumMap<>(CheckType.class);
        List<String> lines = new ArrayList<>();
        ViolationSink sink = v -> {
            counts.computeIfAbsent(v.check, k -> new int[2])[0]++;
            if (v.confirmed) {
                counts.get(v.check)[1]++;
            }
            if (lines.size() < 20) {
                lines.add("  " + v.check.id() + (v.confirmed ? " ! " : "   ") + v.detail);
            }
        };
        NukerChecks nuker = new NukerChecks(cfg, sink);
        TimerChecks timer = new TimerChecks(cfg, v -> { });
        FastEatChecks eat = new FastEatChecks(cfg, sink, timer);
        FastBowChecks bow = new FastBowChecks(cfg, sink, timer);
        RegenChecks regen = new RegenChecks(cfg, sink, timer);
        TowerChecks tower = new TowerChecks(cfg, sink);
        ChestStealerChecks stealer = new ChestStealerChecks(cfg, sink);
        int[] clicks = new int[1];
        try (InputStream in = new BufferedInputStream(new FileInputStream(f))) {
            TraceReader reader = new TraceReader(in);
            PlayerContext ctx = new PlayerContext(reader.uuid(), reader.playerName());
            ctx.addTickListener(timer);
            ctx.addItemUseListener(eat);
            ctx.addTickListener(eat);
            ctx.addItemUseListener(bow);
            ctx.addTickListener(bow);
            ctx.addFlagListener(bow);
            ctx.addHealthListener(regen);
            ctx.addTickListener(regen);
            ctx.addPlaceListener(tower);
            ctx.addTickListener(tower);
            ctx.addMotionListener(tower);
            ctx.addDigListener(nuker);
            ctx.addTickListener(nuker);
            ctx.addWindowListener(stealer);
            ctx.addTransactionListener(stealer);
            ctx.addTickListener(stealer);
            ctx.addPlaceListener(stealer);
            ctx.addWindowListener(new PlayerContext.WindowListener() {
                @Override
                public void onServerOpenWindow(PlayerContext player, int windowId, long nanos) {
                }

                @Override
                public void onWindowClick(PlayerContext player, int windowId, int slot, int button, int mode,
                                          long nanos) {
                    clicks[0]++;
                }

                @Override
                public void onWindowClose(PlayerContext player, boolean fromServer) {
                }
            });
            reader.replay(ctx);
        }
        StringBuilder sb = new StringBuilder(f.getPath());
        sb.append(String.format("\tdigTicks=%d windows=%d clicks=%d burstTicks=%d maxSlotsPerSecond=%d eats=%d bows=%d heals=%d timerExcess=%d towerPlacements=%d",
                nuker.judgedTicks(), stealer.windowsJudged(), clicks[0], stealer.burstTicksJudged(),
                stealer.maxRateSum(), eat.judged(), bow.judged(), regen.judged(), timer.excessTicks(),
                tower.placementsJudged()));
        for (Map.Entry<CheckType, int[]> e : counts.entrySet()) {
            sb.append(String.format(" %s=%d/%d", e.getKey().id(), e.getValue()[0], e.getValue()[1]));
        }
        out.println(sb);
        for (String l : lines) {
            out.println(l);
        }
    }
}
