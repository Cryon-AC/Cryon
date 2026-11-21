package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.PrintWriter;

/**
 * Opt-in research tool: one TSV per trace under -Drotdump=<dir> with every client tick's look, eye position, attack
 * target and the nearest tracked player (client view, first branch). Output in -Drotdump.out=<dir>.
 */
class RotationDumpTest {

    @Test
    @EnabledIfSystemProperty(named = "rotdump", matches = ".+")
    void dump() throws Exception {
        File outDir = new File(System.getProperty("rotdump.out", "rotdump"));
        outDir.mkdirs();
        dumpDir(new File(System.getProperty("rotdump")), outDir);
    }

    private static void dumpDir(File dir, File outDir) throws Exception {
        File[] list = dir.listFiles();
        if (list == null) {
            return;
        }
        for (File f : list) {
            if (f.isDirectory()) {
                dumpDir(f, outDir);
            } else if (f.getName().endsWith(".actrace")) {
                try {
                    dump(f, new File(outDir, f.getName().replace(".actrace", ".tsv")));
                } catch (java.io.EOFException e) {
                    // A trace cut off when the server stopped: keep what was read.
                }
            }
        }
    }

    private static void dump(File file, File out) throws Exception {
        try (InputStream in = new BufferedInputStream(new FileInputStream(file));
             PrintWriter w = new PrintWriter(out, "UTF-8")) {
            TraceReader reader = new TraceReader(in);
            PlayerContext ctx = new PlayerContext(reader.uuid(), reader.playerName());
            int[] attacked = {-1};
            ctx.addAttackListener((p, r) -> attacked[0] = r.targetId);
            w.println("nanos\tyaw\tpitch\tx\ty\tz\tforced\tattack\ttid\ttx\tty\ttz");
            ctx.addTickListener((p, nanos) -> {
                double ex = p.self().x();
                double ey = p.self().y() + 1.62D;
                double ez = p.self().z();
                double[] best = {Double.MAX_VALUE, 0, 0, 0, -1};
                p.entities().forEach(t -> {
                    if (t.branchCount() == 0) {
                        return;
                    }
                    double dx = t.branchX(0) - ex;
                    double dz = t.branchZ(0) - ez;
                    double d = dx * dx + dz * dz;
                    if (d < best[0]) {
                        best[0] = d;
                        best[1] = t.branchX(0);
                        best[2] = t.branchY(0);
                        best[3] = t.branchZ(0);
                        best[4] = t.entityId();
                    }
                });
                w.printf("%d\t%.6f\t%.6f\t%.4f\t%.4f\t%.4f\t%d\t%d\t%d\t%.4f\t%.4f\t%.4f%n", nanos,
                        (double) p.self().yaw(), (double) p.self().pitch(), ex, ey, ez,
                        p.rotationForcedThisTick() ? 1 : 0, attacked[0], (int) best[4], best[1], best[2], best[3]);
                attacked[0] = -1;
            });
            reader.replay(ctx);
        }
    }
}
