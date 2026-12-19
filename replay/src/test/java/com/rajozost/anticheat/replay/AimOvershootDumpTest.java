package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.io.File;
import java.io.FileInputStream;
import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Opt-in research dump for AimF: one row per slow approach (the check's own rules) with distance, hitbox half-width,
 * entry speed and how far past the centre the yaw went in the watch, plus the trace's AimF/KillAuraI violations.
 * {@code -Daimdump=<dirs> -Daimdump.out=<file>}; {@code -Daimdump.kai=true} lowers KillAuraI's margin to 1 exit, so
 * every all-hit window with 5+ ticks off shows up with its exits. Used for docs/checks/aim.md (AimF, 2026-12-19).
 */
class AimOvershootDumpTest {

    @Test
    @EnabledIfSystemProperty(named = "aimdump", matches = ".+")
    void dump() throws Exception {
        List<File> files = new ArrayList<>();
        for (String dir : System.getProperty("aimdump").split(":")) {
            collect(new File(dir), files);
        }
        try (PrintWriter out = new PrintWriter(System.getProperty("aimdump.out"), "UTF-8")) {
            for (File f : files) {
                StringBuilder sb = new StringBuilder();
                int[] fails = new int[4];
                Probe probe = new Probe(f.getPath(), sb);
                CheckConfig cfg = Boolean.getBoolean("aimdump.kai")
                        ? CheckConfig.defaults().with(CheckType.KILLAURA_I,
                        new com.rajozost.anticheat.core.check.CheckSettings(true, true, 2.5D, 0.05D, 1.0D))
                        : CheckConfig.defaults();
                try {
                CorpusTest.run("", f.getName(), () -> new FileInputStream(f), "pending", "", () -> cfg,
                        new CorpusTest.Probe() {
                            @Override
                            public void onViolation(Violation v) {
                                if (v.check == CheckType.AIM_F) {
                                    fails[0]++;
                                    sb.append("V\t").append(f.getPath()).append("\tAimF\t").append(v.detail)
                                            .append('\n');
                                } else if (v.check == CheckType.KILLAURA_I) {
                                    fails[1]++;
                                    sb.append("V\t").append(f.getPath()).append("\tKillAuraI\t").append(v.detail)
                                            .append('\n');
                                }
                            }

                            @Override
                            public ConnectionEvents tap() {
                                return new NoOpConnectionEvents();
                            }

                            @Override
                            public void attach(PlayerContext ctx) {
                                ctx.addAttackListener((p, a) -> {
                                    if (!a.mob) {
                                        probe.target = a.targetId;
                                        probe.attacked = true;
                                    }
                                });
                                ctx.addTickListener(probe::onTick);
                            }

                            @Override
                            public void summary(String line) {
                            }
                        });
                } catch (Exception e) {
                    sb.append("E\t").append(f.getPath()).append('\t').append(e).append('\n');
                }
                out.print(sb);
                out.println("T\t" + f.getPath() + "\t" + fails[0] + "\t" + fails[1]);
                out.flush();
            }
        }
    }

    /** The approach logic of OvershootCheck with the watch extended to log how far past the centre the yaw went. */
    private static final class Probe {
        final String name;
        final StringBuilder sb;
        int target = -1;
        boolean attacked;
        long tick;
        long lastAttackTick = Long.MIN_VALUE / 2;
        boolean havePrev;
        float prevYaw;
        long farTick = Long.MIN_VALUE / 2;
        int farSide;
        int farTarget = -1;
        double farError;
        long farStart;
        int watch;
        int watchSide;
        int watchTarget;
        double watchHalf;
        double maxPast;
        double entrySpeed;
        double entryDistance;
        double entryPitchErr;
        long entryTick;
        double sumAbsDyaw;

        Probe(String name, StringBuilder sb) {
            this.name = name;
            this.sb = sb;
        }

        void onTick(PlayerContext player, long nanos) {
            tick++;
            if (attacked) {
                lastAttackTick = tick;
            }
            attacked = false;
            SelfState self = player.self();
            boolean usable = self.hasLook() && self.hasPosition() && !player.rotationForcedThisTick()
                    && !player.selfPossiblyRiding();
            float yaw = self.yaw();
            double dYaw = Math.IEEEremainder((double) yaw - (double) prevYaw, 360.0D);
            boolean turnKnown = havePrev;
            havePrev = usable;
            prevYaw = yaw;
            TrackedPlayer t = usable && tick - lastAttackTick <= 20 && target >= 0
                    ? player.entities().get(target) : null;
            if (t == null || t.branchCount() == 0 || t.degraded() || !turnKnown) {
                drop();
                return;
            }
            double dx = t.branchX(0) - self.x();
            double dz = t.branchZ(0) - self.z();
            double distance = Math.sqrt(dx * dx + dz * dz);
            if (distance < 1.0D || distance > 6.0D) {
                drop();
                return;
            }
            double targetYaw = Math.toDegrees(Math.atan2(dz, dx)) - 90.0D;
            double error = Math.IEEEremainder(targetYaw - yaw, 360.0D);
            double half = Math.toDegrees(Math.atan(0.4D / distance));
            if (watch > 0) {
                if (target != watchTarget) {
                    drop();
                    return;
                }
                maxPast = Math.max(maxPast, -error * watchSide);
                sumAbsDyaw += Math.abs(dYaw);
                if (--watch == 0) {
                    sb.append(String.format("A\t%s\t%d\t%.3f\t%.3f\t%.3f\t%.3f\t%.3f\t%d\t%.3f\t%d\t%.3f%n", name,
                            entryTick, entryDistance, watchHalf, entrySpeed, maxPast, farError,
                            entryTick - farStart, sumAbsDyaw, lastAttackTick >= entryTick ? 1 : 0, entryPitchErr));
                }
                return;
            }
            int side = error > 0.0D ? 1 : -1;
            boolean entered = tick - farTick <= 11 && farTarget == target
                    && (Math.abs(error) <= half || side != farSide);
            if (entered) {
                farTick = Long.MIN_VALUE / 2;
                if (Math.abs(dYaw) < 0.5D * half) {
                    watch = 7;
                    watchSide = farSide;
                    watchTarget = target;
                    watchHalf = half;
                    maxPast = -error * farSide;
                    entrySpeed = Math.abs(dYaw);
                    entryDistance = distance;
                    entryTick = tick;
                    sumAbsDyaw = 0;
                    double dy = t.branchY(0) + 0.9D - (self.y() + 1.62D);
                    entryPitchErr = -Math.toDegrees(Math.atan2(dy, distance)) - self.pitch();
                }
                return;
            }
            if (Math.abs(error) >= 4.0D) {
                if (tick - farTick > 11 || farTarget != target || side != farSide) {
                    farStart = tick;
                    farError = Math.abs(error);
                }
                farTick = tick;
                farSide = side;
                farTarget = target;
            }
        }

        void drop() {
            watch = 0;
            farTick = Long.MIN_VALUE / 2;
        }
    }

    private static void collect(File f, List<File> files) {
        if (f.isDirectory()) {
            File[] list = f.listFiles();
            if (list != null) {
                Arrays.sort(list);
                for (File c : list) {
                    collect(c, files);
                }
            }
        } else if (f.getName().endsWith(".actrace")) {
            files.add(f);
        }
    }
}
