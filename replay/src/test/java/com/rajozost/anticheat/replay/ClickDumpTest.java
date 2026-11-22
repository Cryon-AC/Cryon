package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.PlayerContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.List;

/** Research dump: per trace, clicks per client tick as one digit string. -Dclickdump=<dirs> -Dclickdump.out=<file>. */
class ClickDumpTest {
    @Test
    @EnabledIfSystemProperty(named = "clickdump", matches = ".+")
    void dump() throws Exception {
        List<File> files = new ArrayList<>();
        for (String dir : System.getProperty("clickdump").split(":")) {
            collect(new File(dir), files);
        }
        try (PrintWriter out = new PrintWriter(System.getProperty("clickdump.out"), "UTF-8")) {
            for (File f : files) {
                StringBuilder sb = new StringBuilder();
                StringBuilder rb = new StringBuilder();
                StringBuilder post = new StringBuilder();
                float[] last = {Float.NaN, 0};
                try (InputStream in = new BufferedInputStream(new FileInputStream(f))) {
                    TraceReader reader = new TraceReader(in);
                    PlayerContext ctx = new PlayerContext(reader.uuid(), reader.playerName());
                    ctx.addTickListener((p, n) -> {
                        sb.append((char) ('0' + Math.min(9, p.clicksThisTick())));
                        float y = p.self().yaw(), pi = p.self().pitch();
                        double d = Float.isNaN(last[0]) ? 0 : Math.abs(y - last[0]) + Math.abs(pi - last[1]);
                        last[0] = y; last[1] = pi;
                        rb.append(!p.tickHadLook() || d == 0 ? '0' : d < 0.5 ? '1' : d < 2 ? '2' : d < 5 ? '3' : d < 15 ? '4' : '5');
                    });
                    com.rajozost.anticheat.core.check.badpackets.BadPacketsChecks bp =
                            new com.rajozost.anticheat.core.check.badpackets.BadPacketsChecks(
                                    com.rajozost.anticheat.core.check.CheckConfig::defaults,
                                    v -> { if (v.check.id().equals("BadPacketsK")) post.append(v.detail).append(" | "); });
                    ctx.addTransactionListener(bp);
                    ctx.addTickListener(bp);
                    ctx.addFlagListener(bp);
                    ctx.addItemUseListener(bp);
                    ctx.addTeleportAnswerListener(bp);
                    com.rajozost.anticheat.core.check.killaura.KillAuraChecks ka =
                            new com.rajozost.anticheat.core.check.killaura.KillAuraChecks(
                                    com.rajozost.anticheat.core.check.CheckConfig::defaults,
                                    v -> { if (v.check.id().equals("KillAuraI")) post.append("I:").append(v.detail).append(" | "); });
                    ctx.addAttackListener(ka);
                    ctx.addTickListener(ka);
                    ctx.addFlagListener(ka);
                    ctx.addItemUseListener(ka);
                    ctx.addPlaceListener(ka);
                    reader.replay(ctx);
                } catch (Exception e) {
                    sb.append("!ERR");
                }
                out.println(f.getPath() + "\t" + sb + "\t" + rb + "\t" + post);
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
