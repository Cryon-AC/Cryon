package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.killaura.KillAuraChecks;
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

/**
 * Opt-in research tool for AimO: one row per trace under -Daimfrozen=<dir>[,<dir>] (recursively) with the judged runs,
 * the most tracking ticks in one frozen-pitch run, the yaw turned on them, the calm mouse step, the step AimO learnt
 * from every pitch change while the calm one was unknown, and the failures.
 * Output in -Daimfrozen.out=<file>.
 */
class AimFrozenPitchStatsTest {

    @Test
    @EnabledIfSystemProperty(named = "aimfrozen", matches = ".+")
    void stats() throws Exception {
        List<File> files = new ArrayList<>();
        for (String dir : System.getProperty("aimfrozen").split(",")) {
            collect(new File(dir), files);
        }
        try (PrintWriter out = new PrintWriter(System.getProperty("aimfrozen.out", "aimfrozen.tsv"), "UTF-8")) {
            out.println("file\tjudged\tlongest_run\tyaw_deg\tstep\tfallback_step\tfailures\tviolations");
            for (File f : files) {
                KillAuraChecks ka = new KillAuraChecks(CheckConfig::defaults, v -> { });
                try (InputStream in = new BufferedInputStream(new FileInputStream(f))) {
                    TraceReader reader = new TraceReader(in);
                    PlayerContext ctx = new PlayerContext(reader.uuid(), reader.playerName());
                    ctx.addAttackListener(ka);
                    ctx.addTickListener(ka);
                    ctx.addFlagListener(ka);
                    ctx.addItemUseListener(ka);
                    ctx.addPlaceListener(ka);
                    ctx.addInteractListener(ka);
                    reader.replay(ctx);
                } catch (java.io.EOFException e) {
                    // A trace cut off when the server stopped: keep what was read.
                }
                out.printf("%s\t%d\t%d\t%.1f\t%.5f\t%.5f\t%d\t%d%n", f.getPath(), ka.judged(CheckType.AIM_O),
                        ka.longestFrozenPitchRun(), ka.longestFrozenPitchRunYaw(), ka.mouseStep(),
                        ka.frozenPitchFallbackStep(), ka.failures(CheckType.AIM_O), ka.violations(CheckType.AIM_O));
            }
        }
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
