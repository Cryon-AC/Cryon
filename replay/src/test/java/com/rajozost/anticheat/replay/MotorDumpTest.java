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
 * Research dump for click/mouse coupling: one TSV per trace with every client tick's clicks, attacks, raw look floats,
 * eye position and the last attacked player (client view, first branch). -Dmotordump=dir1:dir2 -Dmotordump.out=dir.
 */
class MotorDumpTest {

    @Test
    @EnabledIfSystemProperty(named = "motordump", matches = ".+")
    void dump() throws Exception {
        File outDir = new File(System.getProperty("motordump.out", "motordump"));
        outDir.mkdirs();
        for (String dir : System.getProperty("motordump").split(":")) {
            dumpDir(new File(dir), outDir, new File(dir).getName());
        }
    }

    private static void dumpDir(File dir, File outDir, String prefix) throws Exception {
        File[] list = dir.listFiles();
        if (list == null) {
            return;
        }
        java.util.Arrays.sort(list);
        for (File f : list) {
            if (f.isDirectory()) {
                dumpDir(f, outDir, prefix + "__" + f.getName());
            } else if (f.getName().endsWith(".actrace")) {
                String name = (prefix + "__" + f.getName().replace(".actrace", ".tsv")).replaceAll("[^A-Za-z0-9._+-]", "_");
                try {
                    dump(f, new File(outDir, name));
                } catch (Exception e) {
                    // Cut-off trace: keep what was written.
                }
            }
        }
    }

    private static void dump(File file, File out) throws Exception {
        try (InputStream in = new BufferedInputStream(new FileInputStream(file));
             PrintWriter w = new PrintWriter(out, "UTF-8")) {
            TraceReader reader = new TraceReader(in);
            PlayerContext ctx = new PlayerContext(reader.uuid(), reader.playerName());
            int[] lastTarget = {-1};
            int[] attackedThisTick = {-1};
            ctx.addAttackListener((p, r) -> {
                lastTarget[0] = r.targetId;
                attackedThisTick[0] = r.targetId;
            });
            w.println("nanos\tlook\tforced\tcam\tyaw\tpitch\tclicks\tattacks\tswung\tx\ty\tz\tground\tsneak\tsprint\ttid\ttx\tty\ttz\tatk");
            ctx.addTickListener((p, nanos) -> {
                double ex = p.self().x();
                double ey = p.self().y() + 1.62D;
                double ez = p.self().z();
                int tid = lastTarget[0];
                TrackedPlayer t = tid < 0 ? null : p.entities().get(tid);
                boolean has = t != null && t.branchCount() > 0;
                w.print(nanos);
                w.print('\t');
                w.print(p.tickHadLook() ? 1 : 0);
                w.print('\t');
                w.print(p.rotationForcedThisTick() ? 1 : 0);
                w.print('\t');
                w.print(p.cameraAwayThisTick() || p.selfPossiblyRiding() ? 1 : 0);
                w.print('\t');
                w.print(Float.toString(p.self().yaw()));
                w.print('\t');
                w.print(Float.toString(p.self().pitch()));
                w.print('\t');
                w.print(p.clicksThisTick());
                w.print('\t');
                w.print(p.attacksThisTick());
                w.print('\t');
                w.print(p.swungInTick() ? 1 : 0);
                w.printf("\t%.5f\t%.5f\t%.5f\t%d\t%d\t%d\t%d", ex, ey, ez, p.self().onGround() ? 1 : 0,
                        p.self().sneaking() ? 1 : 0, p.self().sprinting() ? 1 : 0, has ? tid : -1);
                if (has) {
                    w.printf("\t%.5f\t%.5f\t%.5f", t.branchX(0), t.branchY(0), t.branchZ(0));
                } else {
                    w.print("\t0\t0\t0");
                }
                w.print('\t');
                w.println(attackedThisTick[0]);
                attackedThisTick[0] = -1;
            });
            reader.replay(ctx);
        }
    }
}
