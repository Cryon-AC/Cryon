package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.CombatChecks;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.combat.HitPointResult;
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
 * Opt-in research tool for MisplaceA/B and HitboxD: per trace, right clicks on players with a hit point (judged and
 * skipped), the largest ray residual and box excess, how many had an exact eye, and the failures of the three checks.
 * Run: ./gradlew :replay:test --tests '*MisplaceStatsTest*' -Dmisplacestats=dir1:dir2 -Dmisplacestats.out=file.
 */
class MisplaceStatsTest {

    @Test
    @EnabledIfSystemProperty(named = "misplacestats", matches = ".+")
    void stats() throws Exception {
        List<File> files = new ArrayList<>();
        for (String dir : System.getProperty("misplacestats").split(":")) {
            collect(new File(dir), files);
        }
        Collections.sort(files);
        try (PrintWriter out = new PrintWriter(System.getProperty("misplacestats.out", "misplacestats.tsv"),
                "UTF-8")) {
            out.println("file\tclicks\tjudged\texactEye\tmaxResidual\tmaxResidualExact\tmaxOutside\tMisplaceA"
                    + "\tHitboxD\tattacks\tMisplaceB\tReachA\tHitboxB\tHitboxC");
            for (File f : files) {
                try {
                    run(f, out);
                } catch (Exception e) {
                    out.println(f + "\tERROR " + e);
                }
                out.flush();
            }
        }
    }

    private static void collect(File dir, List<File> files) {
        File[] list = dir.listFiles();
        if (list == null) {
            return;
        }
        for (File f : list) {
            if (f.isDirectory()) {
                collect(f, files);
            } else if (f.getName().endsWith(".actrace")) {
                files.add(f);
            }
        }
    }

    private static void run(File file, PrintWriter out) throws Exception {
        long[] n = new long[3];
        double[] max = new double[3];
        CombatChecks checks = new CombatChecks(CheckConfig::defaults, v -> { });
        try (InputStream in = new BufferedInputStream(new FileInputStream(file))) {
            TraceReader reader = new TraceReader(in);
            PlayerContext ctx = new PlayerContext(reader.uuid(), reader.playerName());
            ctx.addListeners(checks);
            ctx.addInteractListener(new PlayerContext.InteractListener() {
                @Override
                public void onInteract(PlayerContext p, long nanos, int id, boolean at, float x, float y, float z) {
                }

                @Override
                public void onHitPoint(PlayerContext p, HitPointResult r) {
                    n[0]++;
                    if (r.status != AttackResult.Status.OK) {
                        return;
                    }
                    n[1]++;
                    max[0] = Math.max(max[0], r.rayResidual);
                    if (!r.attackerPositionApproximate) {
                        n[2]++;
                        max[1] = Math.max(max[1], r.rayResidual);
                    }
                    max[2] = Math.max(max[2], r.outsideBox);
                }
            });
            reader.replay(ctx);
        }
        out.printf("%s\t%d\t%d\t%d\t%.6f\t%.6f\t%.6f\t%d\t%d\t%d\t%d\t%d\t%d\t%d%n", file.getPath(), n[0], n[1], n[2],
                max[0], max[1], max[2], checks.failedAttacks(CheckType.MISPLACE_A),
                checks.failedAttacks(CheckType.HITBOX_D), checks.evaluatedAttacks(),
                checks.failedAttacks(CheckType.MISPLACE_B), checks.failedAttacks(CheckType.REACH_A),
                checks.failedAttacks(CheckType.HITBOX_B), checks.failedAttacks(CheckType.HITBOX_C));
    }
}
