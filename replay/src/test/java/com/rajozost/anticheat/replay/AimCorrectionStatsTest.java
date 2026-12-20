package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.killaura.KillAuraChecks;
import com.rajozost.anticheat.core.check.killaura.KillAuraSimulation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

/**
 * Opt-in research tool for AimM: one row per trace under -Daimcorrection=<dir>[,<dir>] (recursively) with the judged
 * windows, the largest share minus momentum and the failures, then (with -Daimcorrection.sim=true) the
 * {@link KillAuraSimulation} smoothing assist spread over the frames at a grid of shares and noise. Output in
 * -Daimcorrection.out=<file>.
 */
class AimCorrectionStatsTest {

    @Test
    @EnabledIfSystemProperty(named = "aimcorrection", matches = ".+")
    void stats() throws Exception {
        List<File> files = new ArrayList<>();
        for (String dir : System.getProperty("aimcorrection").split(",")) {
            collect(new File(dir), files);
        }
        try (PrintWriter out = new PrintWriter(System.getProperty("aimcorrection.out", "aimcorrection.tsv"), "UTF-8")) {
            out.println("file\tjudged\tmax_score\tfailures\tviolations");
            for (File f : files) {
                KillAuraChecks ka = new KillAuraChecks(CheckConfig::defaults, v -> { });
                try (InputStream in = new BufferedInputStream(new FileInputStream(f))) {
                    TraceReader reader = new TraceReader(in);
                    PlayerContext ctx = new PlayerContext(reader.uuid(), reader.playerName());
                    attach(ctx, ka);
                    reader.replay(ctx);
                } catch (java.io.EOFException e) {
                    // A trace cut off when the server stopped: keep what was read.
                }
                row(out, f.getPath(), ka);
            }
            if (Boolean.getBoolean("aimcorrection.sim")) {
                for (double share : new double[]{0.0, 0.1, 0.15, 0.2, 0.25, 0.3, 0.4, 0.6, 1.0}) {
                    for (double noise : new double[]{0.0, 1.0, 3.0}) {
                        for (long seed = 1; seed <= 5; seed++) {
                            KillAuraSimulation.Profile p = new KillAuraSimulation.Profile();
                            if (share > 0) {
                                p.aura = KillAuraSimulation.Aura.SMOOTH;
                                p.smoothMin = share;
                                p.smoothMax = share;
                                p.smoothNoiseDeg = noise;
                                p.smoothMouseCounts = true;
                                p.smoothFrames = true;
                            } else if (noise > 0) {
                                continue;
                            }
                            KillAuraChecks ka = new KillAuraChecks(CheckConfig::defaults, v -> { });
                            PlayerContext ctx = new PlayerContext(new UUID(0L, seed), "sim");
                            attach(ctx, ka);
                            new KillAuraSimulation(p, seed).run(ctx);
                            row(out, String.format("sim share %.2f noise %.1f seed %d", share, noise, seed), ka);
                        }
                    }
                }
            }
        }
    }

    private static void attach(PlayerContext ctx, KillAuraChecks ka) {
        ctx.addAttackListener(ka);
        ctx.addTickListener(ka);
        ctx.addFlagListener(ka);
        ctx.addItemUseListener(ka);
        ctx.addPlaceListener(ka);
        ctx.addInteractListener(ka);
    }

    private static void row(PrintWriter out, String name, KillAuraChecks ka) {
        out.printf("%s\t%d\t%.3f\t%d\t%d%n", name, ka.judged(CheckType.AIM_M), ka.correctionScore(),
                ka.failures(CheckType.AIM_M), ka.violations(CheckType.AIM_M));
    }

    private static void collect(File dir, List<File> files) {
        File[] list = dir.listFiles();
        if (list == null) {
            return;
        }
        Arrays.sort(list);
        for (File f : list) {
            if (f.isDirectory()) {
                collect(f, files);
            } else if (f.getName().endsWith(".actrace")) {
                files.add(f);
            }
        }
    }
}
