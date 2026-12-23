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
 * Opt-in research dump for HitSelect: per client tick "clicks,attacks,target,kb,selfkb,near,on,sure" where target is
 * the last attacked entity id, kb 1 if a velocity for an entity this player attacked arrived since the previous tick,
 * selfkb 1 if the player's own velocity arrived, near the shortest eye-to-box distance (grown boxes), on the shortest
 * ray entry (grown) and sure the ray entry that holds for every branch (shrunk boxes, 99 if any branch misses).
 * -Dhsdump=<dirs> -Dhsdump.out=<file>.
 */
class HitSelectDumpTest {
    @Test
    @EnabledIfSystemProperty(named = "hsdump", matches = ".+")
    void dump() throws Exception {
        List<File> files = new ArrayList<>();
        for (String dir : System.getProperty("hsdump").split(":")) {
            collect(new File(dir), files);
        }
        try (PrintWriter out = new PrintWriter(System.getProperty("hsdump.out"), "UTF-8")) {
            for (File f : files) {
                StringBuilder sb = new StringBuilder();
                Vec3 look = new Vec3();
                Aabb box = new Aabb();
                int[] st = {-1, 0, 0, -1}; // last target, kb, selfkb, self id
                try (InputStream in = new BufferedInputStream(new FileInputStream(f))) {
                    TraceReader reader = new TraceReader(in);
                    PlayerContext ctx = new PlayerContext(reader.uuid(), reader.playerName());
                    com.rajozost.anticheat.core.check.hitselect.HitSelectChecks hs =
                            new com.rajozost.anticheat.core.check.hitselect.HitSelectChecks(
                                    com.rajozost.anticheat.core.check.CheckConfig::defaults, v -> { });
                    ctx.addFlagListener(hs);
                    ctx.addTickListener(hs);
                    ctx.addMotionListener(hs);
                    ctx.addItemUseListener(hs);
                    ctx.addFlagListener((p, cause, target) -> {
                        if (cause == PlayerContext.FlagCause.ATTACK) st[0] = target;
                    });
                    NoOpConnectionEvents spy = new NoOpConnectionEvents() {
                        @Override
                        public void serverJoinGame(long nanos, int id) {
                            st[3] = id;
                        }

                        @Override
                        public void serverEntityVelocity(long nanos, int id, int vx, int vy, int vz) {
                            if (id == st[0]) st[1] = 1;
                            if (id == st[3]) st[2] = 1;
                        }
                    };
                    ctx.addTickListener((p, n) -> {
                        double ex = p.self().x();
                        double ey = p.self().y() + (p.self().sneaking() ? 1.54D : 1.62D);
                        double ez = p.self().z();
                        LookVector.vanilla(p.self().yaw(), p.self().pitch(), look);
                        double[] best = {99, 99, 99};
                        p.entities().forEach(t -> {
                            double worst = 0;
                            for (int b = 0; b < t.branchCount(); b++) {
                                box.setPlayer(t.branchX(b), t.branchY(b), t.branchZ(b));
                                box.expand(Aabb.COLLISION_BORDER + t.branchRadius(b));
                                double d = Intersections.rayEntryDistance(ex, ey, ez, look.x, look.y, look.z, box);
                                if (d < best[0]) best[0] = d;
                                double q = Intersections.pointDistance(ex, ey, ez, box);
                                if (q < best[1]) best[1] = q;
                                box.setPlayer(t.branchX(b), t.branchY(b), t.branchZ(b));
                                box.expand(Aabb.COLLISION_BORDER - t.branchRadius(b));
                                double s = Intersections.rayEntryDistance(ex, ey, ez, look.x, look.y, look.z, box);
                                worst = Math.max(worst, s);
                            }
                            if (t.branchCount() > 0 && !t.degraded() && worst < best[2]) best[2] = worst;
                        });
                        sb.append(p.clicksThisTick()).append(',').append(p.attacksThisTick()).append(',')
                                .append(st[0]).append(',').append(st[1]).append(',').append(st[2]).append(',')
                                .append(String.format("%.3f,%.3f,%.3f", Math.min(99, best[1]), Math.min(99, best[0]),
                                        Math.min(99, best[2]))).append(';');
                        st[1] = 0;
                        st[2] = 0;
                    });
                    reader.replay(new ConnectionEventsTee(spy, ctx));
                    out.println("HS\t" + f.getPath() + "\t" + hs.samples() + "\t" + hs.bestOnTime() + "\t"
                            + hs.failures() + "\t" + hs.engagements() + "\t" + hs.failures(com.rajozost.anticheat.core.check.CheckType.HITSELECT_B)
                            + "\t" + String.format("%.1f", hs.mostEvidence()));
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
