package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.geometry.Aabb;
import com.rajozost.anticheat.geometry.Intersections;
import com.rajozost.anticheat.geometry.LookVector;
import com.rajozost.anticheat.geometry.Vec3;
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
 * Opt-in research dump for triggerbot work: per trace one line, per client tick "clicks,attacks,ray,near" where ray is
 * the shortest look-ray entry distance into any tracked player's box (all branches, grown by the branch radius and the
 * collision border; 99 for a miss) and near the shortest eye-to-box distance. -Dtrigdump=<dirs> -Dtrigdump.out=<file>.
 */
class TriggerDumpTest {
    @Test
    @EnabledIfSystemProperty(named = "trigdump", matches = ".+")
    void dump() throws Exception {
        List<File> files = new ArrayList<>();
        for (String dir : System.getProperty("trigdump").split(":")) {
            collect(new File(dir), files);
        }
        try (PrintWriter out = new PrintWriter(System.getProperty("trigdump.out"), "UTF-8")) {
            for (File f : files) {
                StringBuilder sb = new StringBuilder();
                Vec3 look = new Vec3();
                Aabb box = new Aabb();
                try (InputStream in = new BufferedInputStream(new FileInputStream(f))) {
                    TraceReader reader = new TraceReader(in);
                    PlayerContext ctx = new PlayerContext(reader.uuid(), reader.playerName());
                    ctx.addTickListener((p, n) -> {
                        double ex = p.self().x();
                        double ey = p.self().y() + 1.62D;
                        double ez = p.self().z();
                        LookVector.vanilla(p.self().yaw(), p.self().pitch(), look);
                        double[] best = {99, 99};
                        p.entities().forEach(t -> {
                            for (int b = 0; b < t.branchCount(); b++) {
                                box.setPlayer(t.branchX(b), t.branchY(b), t.branchZ(b));
                                box.expand(Aabb.COLLISION_BORDER + t.branchRadius(b));
                                double d = Intersections.rayEntryDistance(ex, ey, ez, look.x, look.y, look.z, box);
                                if (d < best[0]) best[0] = d;
                                double q = Intersections.pointDistance(ex, ey, ez, box);
                                if (q < best[1]) best[1] = q;
                            }
                        });
                        sb.append(p.clicksThisTick()).append(',').append(p.attacksThisTick()).append(',')
                                .append(String.format("%.3f,%.3f", Math.min(99, best[0]), best[1])).append(';');
                    });
                    reader.replay(ctx);
                } catch (Exception e) {
                    sb.append("!ERR");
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
