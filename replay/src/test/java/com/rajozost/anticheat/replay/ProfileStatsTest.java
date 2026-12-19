package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.velocity.MotionView;
import com.rajozost.anticheat.core.check.velocity.VelocityChecks;
import com.rajozost.anticheat.core.profile.CombatProfile;
import com.rajozost.anticheat.core.profile.ProfileTotals;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Opt-in research tool for {@code /ac profile}: for every trace under -Dprofilestats=<dir1>:<dir2>..., the combat
 * profile of the trace (hits, far share, aim buckets, centre share, combat CPS, knockback share). One TSV row per trace.
 * Run: ./gradlew :replay:test --tests '*ProfileStatsTest*' -Dprofilestats=<dirs> -Dprofilestats.out=<file>.
 */
class ProfileStatsTest {

    @Test
    @EnabledIfSystemProperty(named = "profilestats", matches = ".+")
    void stats() throws Exception {
        List<File> files = new ArrayList<>();
        for (String dir : System.getProperty("profilestats").split(":")) {
            File[] list = new File(dir).listFiles();
            if (list != null) {
                for (File f : list) {
                    if (f.getName().endsWith(".actrace")) {
                        files.add(f);
                    }
                }
            }
        }
        Collections.sort(files);
        try (PrintWriter out = new PrintWriter(System.getProperty("profilestats.out", "profilestats.tsv"), "UTF-8")) {
            out.println("file\thits\tfar\taimed\taim0\taim1\taim2\taim3\tcentre\tcps\tknockbacks\tkbShare"
                    + "\tclicksNear\trateNear\tclicksFar\trateFar\tfarRatio\tclicksFast\tfastRatio\tclicksWide\twideRatio");
            for (File f : files) {
                try {
                    ProfileTotals t = run(f);
                    out.printf("%s\t%d\t%.3f\t%d\t%d\t%d\t%d\t%d\t%.3f\t%.2f\t%d\t%.3f\t%d\t%.3f\t%d\t%.3f\t%.3f\t%d"
                                    + "\t%.3f\t%d\t%.3f%n", f.getName(), t.hits,
                            t.farShare(), t.aimed(), t.aim[0], t.aim[1], t.aim[2], t.aim[3], t.centreShare(),
                            t.combatCps(), t.knockbacks, t.knockbackShare(), t.distanceClicks[0], t.distanceRate(0),
                            t.distanceClicks[2], t.distanceRate(2), ratio(t.distanceRate(2), t.distanceRate(0)),
                            t.speedClicks[1], ratio(t.speedRate(1), t.speedRate(0)), t.angleClicks[1],
                            ratio(t.angleRate(1), t.angleRate(0)));
                } catch (Exception e) {
                    out.println(f.getName() + "\tERROR " + e);
                }
                out.flush();
            }
        }
    }

    /** Ratio without the minimum click counts of the profile (single traces are short). */
    private static double ratio(double rate, double base) {
        return rate != rate || base != base || base == 0.0D ? Double.NaN : rate / base;
    }

    private static ProfileTotals run(File file) throws Exception {
        CheckConfig cfg = CheckConfig.defaults();
        CombatProfile profile = new CombatProfile();
        VelocityChecks velocity = new VelocityChecks(() -> cfg, v -> { });
        MotionView openAir = (a, b, c, d, e, f, acked) -> true;
        try (InputStream in = new BufferedInputStream(new FileInputStream(file))) {
            TraceReader reader = new TraceReader(in);
            PlayerContext ctx = new PlayerContext(reader.uuid(), reader.playerName());
            ctx.addAttackListener(profile);
            ctx.addTickListener(profile);
            ctx.addAttackListener(velocity);
            ctx.addTickListener(velocity);
            ctx.addMotionListener(velocity);
            ctx.addItemUseListener(velocity);
            ctx.addTickListener((p, nanos) -> velocity.drain(openAir));
            reader.replay(ctx);
        }
        ProfileTotals t = profile.snapshot();
        t.knockbacks = velocity.knockbacks();
        t.knockbackTaken = velocity.knockbackTaken();
        return t;
    }
}
