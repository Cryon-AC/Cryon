package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.velocity.VelocityHitChecks;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.List;

/**
 * Opt-in research dump for VelocityG: per trace the knockbacks placed in one tick while fighting, those with a hit in
 * the knockback tick, the hit rate in the ticks before, the lowest log10 chance and the failures.
 * -Dvgdump=<dirs> -Dvgdump.out=<file>.
 */
class VelocityHitDumpTest {
    @Test
    @EnabledIfSystemProperty(named = "vgdump", matches = ".+")
    void dump() throws Exception {
        List<File> files = new ArrayList<>();
        for (String dir : System.getProperty("vgdump").split(":")) {
            collect(new File(dir), files);
        }
        try (PrintWriter out = new PrintWriter(System.getProperty("vgdump.out"), "UTF-8")) {
            out.println("trace\tsamples\tkbHits\tkbRate\tbaseRate\tlowestLog\tfailures\tviolations");
            for (File f : files) {
                try (InputStream in = new BufferedInputStream(new FileInputStream(f))) {
                    TraceReader reader = new TraceReader(in);
                    PlayerContext ctx = new PlayerContext(reader.uuid(), reader.playerName());
                    VelocityHitChecks vg = new VelocityHitChecks(CheckConfig::defaults, v -> { });
                    ctx.addAttackListener(vg);
                    ctx.addTickListener(vg);
                    ctx.addMotionListener(vg);
                    reader.replay(ctx);
                    long n = vg.samples();
                    out.printf("%s\t%d\t%d\t%.3f\t%.3f\t%.2f\t%d\t%d%n", f.getPath(), n, vg.knockbackHits(),
                            n == 0 ? 0.0 : (double) vg.knockbackHits() / n,
                            n == 0 ? 0.0 : (double) vg.baseHits() / (n * VelocityHitChecks.BASE_TICKS),
                            vg.lowestLog(), vg.failures(), vg.violations());
                } catch (Exception e) {
                    out.println(f.getPath() + "\t!ERR " + e);
                }
            }
        }
    }

    private static void collect(File dir, List<File> files) {
        File[] list = dir.listFiles();
        if (list == null) return;
        java.util.Arrays.sort(list);
        for (File f : list) {
            if (f.isDirectory()) collect(f, files);
            else if (f.getName().endsWith(".actrace")) files.add(f);
        }
    }
}
