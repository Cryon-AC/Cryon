package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.ConnectionEvents;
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

/**
 * Opt-in research dump for BlockHit: per client tick the ordered actions of the span it closed: A attack, S swing,
 * B sword block (C08 USE_BLOCK), U other use, R release (C07 5). -Dbhdump=<dirs> -Dbhdump.out=<file>.
 */
class BlockHitDumpTest {
    @Test
    @EnabledIfSystemProperty(named = "bhdump", matches = ".+")
    void dump() throws Exception {
        List<File> files = new ArrayList<>();
        for (String dir : System.getProperty("bhdump").split(":")) {
            collect(new File(dir), files);
        }
        try (PrintWriter out = new PrintWriter(System.getProperty("bhdump.out"), "UTF-8")) {
            for (File f : files) {
                StringBuilder sb = new StringBuilder();
                StringBuilder tickSb = new StringBuilder();
                try (InputStream in = new BufferedInputStream(new FileInputStream(f))) {
                    TraceReader reader = new TraceReader(in);
                    PlayerContext ctx = new PlayerContext(reader.uuid(), reader.playerName());
                    ctx.addItemUseListener(new PlayerContext.ItemUseListener() {
                        @Override
                        public void onItemUse(PlayerContext p, int kind) {
                            tickSb.append(kind == ConnectionEvents.USE_BLOCK ? 'B' : 'U');
                        }

                        @Override
                        public void onItemUseEnd(PlayerContext p, boolean fromServer) {
                            if (!fromServer) tickSb.append('R');
                        }
                    });
                    ctx.addFlagListener((p, cause, target) -> {
                        if (cause == PlayerContext.FlagCause.ATTACK) tickSb.append('A');
                    });
                    NoOpConnectionEvents spy = new NoOpConnectionEvents() {
                        @Override
                        public void clientSwing(long nanos) {
                            tickSb.append('S');
                        }
                    };
                    ctx.addTickListener((p, n) -> {
                        sb.append(tickSb).append(';');
                        tickSb.setLength(0);
                    });
                    reader.replay(new ConnectionEventsTee(spy, ctx));
                } catch (Exception e) {
                    sb.append("!ERR").append(e);
                }
                out.println(f.getPath() + "\t" + sb);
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
