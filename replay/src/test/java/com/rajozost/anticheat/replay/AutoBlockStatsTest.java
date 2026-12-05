package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.autoblock.AutoBlockChecks;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.PrintWriter;
import java.util.Arrays;

/**
 * Opt-in research tool for AutoBlockA/B: per trace under -Dpacketorder=<dir>, the judged ticks and failures, and
 * every failure's detail. Output in -Dpacketorder.out=<file>.
 */
class AutoBlockStatsTest {

    @Test
    @EnabledIfSystemProperty(named = "autoblock", matches = ".+")
    void stats() throws Exception {
        try (PrintWriter out = new PrintWriter(System.getProperty("autoblock.out", "autoblock.tsv"), "UTF-8")) {
            out.println("file\tA_clicks\tA_fail\tB_ticks\tB_fail");
            walk(new File(System.getProperty("autoblock")), out);
        }
    }

    private static void walk(File dir, PrintWriter out) throws Exception {
        File[] list = dir.listFiles();
        if (list == null) {
            return;
        }
        Arrays.sort(list);
        for (File f : list) {
            if (f.isDirectory()) {
                walk(f, out);
            } else if (f.getName().endsWith(".actrace")) {
                StringBuilder details = new StringBuilder();
                AutoBlockChecks c = new AutoBlockChecks(CheckConfig::defaults,
                        v -> details.append("  ").append(v.check.id()).append(' ').append(v.detail).append('\n'));
                try (InputStream in = new BufferedInputStream(new FileInputStream(f))) {
                    TraceReader reader = new TraceReader(in);
                    PlayerContext ctx = new PlayerContext(reader.uuid(), reader.playerName());
                    ctx.addFlagListener(c);
                    ctx.addItemUseListener(c);
                    ctx.addPlaceListener(c);
                    ctx.addTickListener(c);
                    reader.replay(ctx);
                } catch (java.io.EOFException e) {
                    // cut off
                }
                out.printf("%s\t%d\t%d\t%d\t%d%n%s", f.getPath(), c.judgedClicks(),
                        c.failures(CheckType.AUTOBLOCK_A), c.judgedTicks(), c.failures(CheckType.AUTOBLOCK_B),
                        details);
            }
        }
    }
}
