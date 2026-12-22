package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.packetorder.PacketOrderChecks;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.PrintWriter;
import java.util.Arrays;

/**
 * Opt-in research tool for PacketOrderA-E: per trace under -Dpacketorder=<dir>, the judged ticks and failures, and
 * every failure's detail. Output in -Dpacketorder.out=<file>.
 */
class PacketOrderStatsTest {

    @Test
    @EnabledIfSystemProperty(named = "packetorder", matches = ".+")
    void stats() throws Exception {
        try (PrintWriter out = new PrintWriter(System.getProperty("packetorder.out", "packetorder.tsv"), "UTF-8")) {
            out.println("file\tA_ticks\tA_fail\tB_ticks\tB_fail\tC_ticks\tC_fail\tD_ticks\tD_fail\tE_ticks\tE_fail");
            walk(new File(System.getProperty("packetorder")), out);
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
                PacketOrderChecks c = new PacketOrderChecks(CheckConfig::defaults,
                        v -> details.append("  ").append(v.check.id()).append(' ').append(v.detail).append('\n'));
                try (InputStream in = new BufferedInputStream(new FileInputStream(f))) {
                    TraceReader reader = new TraceReader(in);
                    PlayerContext ctx = new PlayerContext(reader.uuid(), reader.playerName());
                    ctx.addDigListener(c);
                    ctx.addPlaceListener(c);
                    ctx.addInteractListener(c);
                    ctx.addFlagListener(c);
                    ctx.addTickListener(c);
                    ctx.addWindowListener(c);
                    reader.replay(ctx);
                } catch (java.io.EOFException e) {
                    // cut off
                }
                out.printf("%s\t%d\t%d\t%d\t%d\t%d\t%d\t%d\t%d\t%d\t%d%n%s", f.getPath(), c.judgedTargetTicks(),
                        c.failures(CheckType.PACKETORDER_A), c.judgedDigTicks(), c.failures(CheckType.PACKETORDER_B),
                        c.judgedSlotTicks(), c.failures(CheckType.PACKETORDER_C), c.judgedOrderTicks(),
                        c.failures(CheckType.PACKETORDER_D), c.judgedClickTicks(),
                        c.failures(CheckType.PACKETORDER_E), details);
            }
        }
    }
}
