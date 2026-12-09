package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.timer.TimerChecks;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Opt-in: -Dtimerheadroom=dir1,dir2 — TimerA/TimerB failures per trace for a sweep of margins, and TimerC's largest
 * lead and failures at its default margin.
 */
class TimerHeadroomTest {
    @Test
    void sweep() throws IOException {
        String dirs = System.getProperty("timerheadroom");
        Assumptions.assumeTrue(dirs != null);
        double[] aMargins = {50, 40, 30, 25, 20, 15, 10, 5};
        double[] bMargins = {300, 240, 180, 150, 120, 90};
        List<Path> files = new ArrayList<>();
        for (String d : dirs.split(",")) {
            try (Stream<Path> s = Files.walk(Paths.get(d))) {
                files.addAll(s.filter(p -> p.toString().endsWith(".actrace")).sorted().collect(Collectors.toList()));
            }
        }
        for (Path f : files) {
            StringBuilder line = new StringBuilder(f.toString()).append(" A:");
            try {
                for (double m : aMargins) {
                    line.append(' ').append((int) m).append('=').append(run(f, m, 300)[0]);
                }
                line.append(" B:");
                for (double m : bMargins) {
                    line.append(' ').append((int) m).append('=').append(run(f, 50, m)[1]);
                }
                long[] c = run(f, 50, 300);
                line.append(" C: lead=").append(c[3] / 1_000_000L).append(" fails=").append(c[2]);
            } catch (Exception e) {
                line.append(" ERROR ").append(e);
            }
            System.out.println("TH " + line);
        }
    }

    private static long[] run(Path f, double a, double b) throws IOException {
        CheckConfig cfg = CheckConfig.defaults()
                .with(CheckType.TIMER_A, new CheckSettings(true, true, 2.5D, 0.002D, a))
                .with(CheckType.TIMER_B, new CheckSettings(true, true, 2.5D, 0.002D, b));
        try (InputStream in = new BufferedInputStream(Files.newInputStream(f))) {
            TraceReader reader = new TraceReader(in);
            PlayerContext ctx = new PlayerContext(reader.uuid(), reader.playerName());
            TimerChecks timer = new TimerChecks(() -> cfg, v -> { });
            ctx.addTickListener(timer);
            reader.replay(ctx);
            return new long[]{timer.failedTicks(CheckType.TIMER_A), timer.failedTicks(CheckType.TIMER_B),
                    timer.failedTicks(CheckType.TIMER_C), timer.maxSkewLeadNanos()};
        }
    }
}
