package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.combat.AttackListener;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.sim.HumanClicks;
import com.rajozost.anticheat.core.sim.HumanHand;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The human model ({@link HumanHand}, {@link HumanClicks}) against the legit corpus it was fitted to
 * ({@code docs/HUMAN-MODEL.md}).
 * <ul>
 *   <li>Aim: each legit trace's own fights are replayed through the hand fitted to it: the hand gets the target's
 *       direction as that player saw it, tick by tick, and plays at 120 fps (15 % frame jitter) with the player's
 *       sensitivity. Its per-tick turns, aim error and rests are compared with what the player did in the same
 *       ticks (two-sample Kolmogorov-Smirnov distance, rest share, direction changes), and so is the way each turn
 *       follows the last one and the error (AimM's controller fit, the timing a per-tick distribution does not
 *       show).</li>
 *   <li>Clicks: each hand-click trace's click series (start and end as recorded) are clicked again by the clicker
 *       fitted to it; tick intervals within a series (total variation distance), the rate per third of the trace
 *       (fatigue) and AutoClickerG's steadiness over 100 intervals are compared.</li>
 * </ul>
 * Seeds differ from the fit's, so this is a hold-out replay. Report: {@code build/human-model.md}.
 */
class HumanModelTest {

    private static final File REPORT = new File("build/human-model.md");
    /** Fight ticks: up to this many ticks after a hit on a player, the target 1.5-6 blocks away (horizontal). */
    private static final int FIGHT_TICKS = 40;
    private static final double MIN_DISTANCE = 1.5D;
    private static final double MAX_DISTANCE = 6.0D;

    /**
     * Most a per-tick distribution of the model may differ from the player's (KS) and the mean over the four, each
     * plus the sampling noise of {@code n} fight ticks ({@code sqrt(2 / n)} times the factor).
     */
    static final double MAX_KS = 0.25D;
    static final double MAX_MEAN_KS = 0.13D;
    static final double KS_NOISE = 1.2D;
    static final double MAX_REST_DIFF = 0.07D;
    static final double MAX_DIRECTION_DIFF = 0.06D;
    /**
     * AimM's controller fit (share minus momentum, {@link #correction}), judged for every player with
     * {@link #CORRECTION_MIN_ROWS} fit ticks: each of {@link #CORRECTION_SEEDS} replays must have a finite fit over at
     * least {@link #CORRECTION_COVERAGE} of the player's ticks (else the comparison fails instead of dropping out), and
     * their mean may differ from the player's by this plus twice the difference's sampling noise (the spread of the
     * replays: the player's value is one draw like each of them).
     */
    static final double MAX_CORRECTION_DIFF = 0.15D;
    static final int CORRECTION_SEEDS = 8;
    static final int CORRECTION_MIN_ROWS = 100;
    static final double CORRECTION_COVERAGE = 0.5D;
    /**
     * Clicks: most the tick-interval histogram may differ (total variation, plus the sampling noise of
     * {@code n} intervals), the rate within series (relative) and the fatigue trend (last third's rate over the
     * first's).
     */
    static final double MAX_CLICK_TVD = 0.10D;
    static final double CLICK_TVD_NOISE = 1.5D;
    static final double MAX_RATE_DIFF = 0.15D;
    static final double MAX_TREND_DIFF = 0.25D;
    /**
     * AutoClickerG's lowest excess ({@link #steadiness}): the model may be at most this much steadier than the player
     * (or than 1.0, far above G's margin of 0.15).
     */
    static final double MAX_STEADIER = 0.25D;

    /** One trace's fight ticks and clicks as the server saw them. */
    static final class Recorded {
        final String name;
        int[] tick = new int[1024];
        float[] yaw = new float[1024];
        float[] pitch = new float[1024];
        double[] bearingYaw = new double[1024];
        double[] bearingPitch = new double[1024];
        double[] distance = new double[1024];
        int[] since = new int[1024];
        int size;
        int[] clickTicks = new int[1024];
        int clicks;

        Recorded(String name) {
            this.name = name;
        }

        void add(int t, float y, float p, double by, double bp, double d, int s) {
            if (size == tick.length) {
                int n = size * 2;
                tick = Arrays.copyOf(tick, n);
                yaw = Arrays.copyOf(yaw, n);
                pitch = Arrays.copyOf(pitch, n);
                bearingYaw = Arrays.copyOf(bearingYaw, n);
                bearingPitch = Arrays.copyOf(bearingPitch, n);
                distance = Arrays.copyOf(distance, n);
                since = Arrays.copyOf(since, n);
            }
            tick[size] = t;
            yaw[size] = y;
            pitch[size] = p;
            bearingYaw[size] = by;
            bearingPitch[size] = bp;
            distance[size] = d;
            since[size] = s;
            size++;
        }

        void click(int t, int n) {
            for (int i = 0; i < n; i++) {
                if (clicks == clickTicks.length) {
                    clickTicks = Arrays.copyOf(clickTicks, clicks * 2);
                }
                clickTicks[clicks++] = t;
            }
        }
    }

    @Test
    void handMatchesTheCorpusPlayers() throws IOException {
        StringBuilder report = new StringBuilder("# Human model against the legit corpus\n\n## Aim\n\n"
                + "| Trace | Fight ticks | KS turn yaw | KS turn pitch | KS error yaw | KS error pitch"
                + " | Rest (model/real)"
                + " | Direction changes (model/real) | AimM fit: model (8 replays, ticks) / player (ticks), limit"
                + " | AimM window max (model/real) |\n"
                + "|---|---|---|---|---|---|---|---|---|---|\n");
        List<String> failures = new ArrayList<>();
        for (HumanHand.Skill skill : HumanHand.CORPUS) {
            Recorded real = record(skill.trace);
            Features r = features(real, real.yaw, real.pitch);
            float[][] model = playHand(real, skill, new Random(0x5EEDL + skill.trace.hashCode()));
            Features m = features(real, model[0], model[1]);
            double[] ks = {ks(r.turnYaw, m.turnYaw), ks(r.turnPitch, m.turnPitch), ks(r.errorYaw, m.errorYaw),
                    ks(r.errorPitch, m.errorPitch)};
            double mean = (ks[0] + ks[1] + ks[2] + ks[3]) / 4.0D;
            double[] cr = correction(real, real.yaw, real.pitch);
            double[][] seeds = new double[CORRECTION_SEEDS][];
            for (int k = 0; k < CORRECTION_SEEDS; k++) {
                float[][] again = k == 0 ? model
                        : playHand(real, skill, new Random(0x5EEDL + skill.trace.hashCode() + 7919L * k));
                seeds[k] = correction(real, again[0], again[1]);
            }
            CorrectionVerdict cv = judgeCorrection(cr, seeds);
            if (cv.failure != null) {
                failures.add(skill.trace + ": " + cv.failure);
            }
            report.append(String.format(Locale.ROOT, "| %s | %d | %.3f | %.3f | %.3f | %.3f | %.2f / %.2f | %.2f / %.2f"
                            + " | %s | %.2f / %.2f |%n",
                    skill.trace, r.n, ks[0], ks[1], ks[2], ks[3], m.restYaw, r.restYaw, m.directionChanges,
                    r.directionChanges, cv.summary, seeds[0][1], cr[1]));
            double noise = KS_NOISE * Math.sqrt(2.0D / r.n);
            for (double k : ks) {
                if (k > MAX_KS + noise) {
                    failures.add(skill.trace + ": KS " + k);
                }
            }
            if (mean > MAX_MEAN_KS + noise) {
                failures.add(skill.trace + ": mean KS " + mean);
            }
            if (Math.abs(m.restYaw - r.restYaw) > MAX_REST_DIFF) {
                failures.add(skill.trace + ": rest share " + m.restYaw + " vs " + r.restYaw);
            }
            if (Math.abs(m.directionChanges - r.directionChanges) > MAX_DIRECTION_DIFF) {
                failures.add(skill.trace + ": direction changes " + m.directionChanges + " vs " + r.directionChanges);
            }
        }
        report.append("\n## Clicks\n\n| Trace | Intervals | TVD | CPS in series (model / real) | Per third (model)"
                + " | Per third (real) | AutoClickerG lowest excess (model / real) | Longest steady run (model / real)"
                + " |\n|---|---|---|---|---|---|---|---|\n");
        for (HumanClicks.Skill skill : HumanClicks.CORPUS) {
            Recorded real = record(skill.trace);
            int[] realTicks = Arrays.copyOf(real.clickTicks, real.clicks);
            int[] modelTicks = playClicks(realTicks, skill, new Random(0xC11CL + skill.trace.hashCode()));
            double[] hr = histogram(realTicks);
            double[] hm = histogram(modelTicks);
            double tvd = 0.0D;
            for (int i = 0; i < hr.length; i++) {
                tvd += Math.abs(hr[i] - hm[i]) / 2.0D;
            }
            double[] tr = thirds(realTicks);
            double[] tm = thirds(modelTicks);
            double[] sr = steadiness(realTicks);
            double[] sm = steadiness(modelTicks);
            report.append(String.format(Locale.ROOT, "| %s | %d | %.3f | %.1f / %.1f | %.1f %.1f %.1f | %.1f %.1f %.1f"
                            + " | %.2f / %.2f | %d / %d |%n",
                    skill.trace, intervals(realTicks), tvd, rate(modelTicks), rate(realTicks), tm[0], tm[1], tm[2],
                    tr[0], tr[1], tr[2], sm[0], sr[0], (int) sm[1], (int) sr[1]));
            if (tvd > MAX_CLICK_TVD + CLICK_TVD_NOISE / Math.sqrt(intervals(realTicks))) {
                failures.add(skill.trace + ": click TVD " + tvd);
            }
            double rateReal = rate(realTicks);
            double rateModel = rate(modelTicks);
            if (Math.abs(rateModel - rateReal) / rateReal > MAX_RATE_DIFF) {
                failures.add(skill.trace + ": click rate " + rateModel + " vs " + rateReal);
            }
            if (sr[0] == sr[0] && sm[0] == sm[0] && sm[0] < Math.min(sr[0], 1.0D) - MAX_STEADIER) {
                failures.add(skill.trace + ": AutoClickerG excess " + sm[0] + " vs " + sr[0]);
            }
            if (sm[1] >= 8 && sr[1] < 8) {
                failures.add(skill.trace + ": AutoClickerG run " + sm[1] + " where the player had " + sr[1]);
            }
            if (Math.abs(tm[2] / tm[0] - tr[2] / tr[0]) > MAX_TREND_DIFF) {
                failures.add(skill.trace + ": fatigue trend " + tm[2] / tm[0] + " vs " + tr[2] / tr[0]);
            }
        }
        REPORT.getParentFile().mkdirs();
        try (PrintWriter w = new PrintWriter(REPORT, StandardCharsets.UTF_8.name())) {
            w.print(report);
        }
        System.out.println(report);
        assertTrue(failures.isEmpty(), "human model left the corpus players: " + failures);
    }

    /** Negative controls: the AimM comparison fails, never drops out, when the replays do not cover the player. */
    @Test
    void correctionComparisonNeedsCoverage() {
        double[] player = {-0.30D, -0.30D, 200, 0.20D, 0.50D};
        double[][] close = new double[CORRECTION_SEEDS][];
        for (int k = 0; k < close.length; k++) {
            close[k] = new double[]{-0.30D + 0.02D * (k % 3 - 1), Double.NaN, 180, 0.2D, 0.5D};
        }
        assertNull(judgeCorrection(player, close).failure, "replays matching the player pass");

        double[][] noFit = clone(close);
        noFit[3] = new double[]{Double.NaN, Double.NaN, 40, Double.NaN, Double.NaN};
        assertNotNull(judgeCorrection(player, noFit).failure, "a replay without a fit fails");

        double[][] thin = clone(close);
        thin[5] = new double[]{-0.30D, Double.NaN, 99, 0.2D, 0.5D};
        assertNotNull(judgeCorrection(player, thin).failure, "a replay under half the player's ticks fails");

        assertNotNull(judgeCorrection(player, new double[0][]).failure, "no replays fail");

        double[][] off = clone(close);
        for (double[] c : off) {
            c[0] = 0.30D;
        }
        assertNotNull(judgeCorrection(player, off).failure, "a mean far from the player fails");

        double[] shortPlayer = {-0.30D, Double.NaN, CORRECTION_MIN_ROWS - 1, 0.2D, 0.5D};
        CorrectionVerdict skipped = judgeCorrection(shortPlayer, noFit);
        assertNull(skipped.failure, "a player under the minimum is not judged");
        assertTrue(skipped.summary.startsWith("not judged"), "and the report says so");
    }

    private static double[][] clone(double[][] rows) {
        double[][] out = new double[rows.length][];
        for (int i = 0; i < rows.length; i++) {
            out[i] = rows[i].clone();
        }
        return out;
    }

    // ---- recording -------------------------------------------------------------------------------------------------

    static Recorded record(String trace) throws IOException {
        String resource = resource(trace);
        Recorded rec = new Recorded(trace);
        CheckConfig cfg = CorpusTest.withDisplace(CheckConfig.defaults());
        CorpusTest.run("", trace, () -> CorpusTest.class.getResourceAsStream(resource), "legit", "-", () -> cfg,
                new CorpusTest.Probe() {
                    @Override
                    public void onViolation(Violation v) {
                    }

                    @Override
                    public ConnectionEvents tap() {
                        return new NoOpConnectionEvents();
                    }

                    @Override
                    public void attach(PlayerContext ctx) {
                        Meter m = new Meter(rec);
                        ctx.addAttackListener(m);
                        ctx.addTickListener(m);
                    }

                    @Override
                    public void summary(String line) {
                    }
                });
        return rec;
    }

    /** The classpath name of a fitted trace, in the corpus or the archive. */
    static String resource(String trace) {
        return trace.startsWith("velocity-LEGITCPS") ? archive(trace) : "/corpus/" + trace + ".actrace";
    }

    private static String archive(String prefix) {
        File dir = new File("src/test/resources/archive");
        String[] files = dir.list((d, n) -> n.startsWith(prefix) && n.endsWith(".actrace"));
        if (files == null || files.length != 1) {
            throw new IllegalStateException("archive trace " + prefix);
        }
        return "/archive/" + files[0];
    }

    /** The fight ticks (the last player hit, while it is tracked) and every click of a trace. */
    private static final class Meter implements AttackListener, PlayerContext.TickListener {
        private final Recorded rec;
        private int target = Integer.MIN_VALUE;
        private int since = Integer.MAX_VALUE;
        private int tick;

        Meter(Recorded rec) {
            this.rec = rec;
        }

        @Override
        public void onAttack(PlayerContext p, AttackResult a) {
            if (a.status == AttackResult.Status.OK && !a.mob) {
                since = 0;
                target = a.targetId;
            }
        }

        @Override
        public void onClientTick(PlayerContext p, long nanos) {
            tick++;
            rec.click(tick, p.clicks().clicksThisTick());
            if (target != Integer.MIN_VALUE && since <= 60 && p.self().hasPosition() && p.self().hasLook()) {
                TrackedPlayer t = p.entities().get(target);
                if (t != null && t.branchCount() > 0) {
                    double dx = t.branchX(0) - p.self().x();
                    double dz = t.branchZ(0) - p.self().z();
                    double d = Math.sqrt(dx * dx + dz * dz);
                    double by = -Math.toDegrees(Math.atan2(dx, dz));
                    double bp = -Math.toDegrees(Math.atan2(t.branchY(0) + 0.9D - p.self().eyeY(), d));
                    rec.add(tick, p.self().yaw(), p.self().pitch(), by, bp, d, since);
                }
            }
            if (since < Integer.MAX_VALUE) {
                since++;
            }
        }
    }

    // ---- the model on a trace's fights -----------------------------------------------------------------------------

    /**
     * The hand fitted to the trace, fed the trace's target directions over each run of consecutive fight ticks
     * (starting from the player's own view), at 120 fps with 15 % frame jitter. Returns its yaw and pitch per tick.
     */
    static float[][] playHand(Recorded rec, HumanHand.Skill skill, Random rnd) {
        float[] yaw = new float[rec.size];
        float[] pitch = new float[rec.size];
        double step = skill.stepDeg();
        HumanHand hand = new HumanHand(skill, rnd);
        int[] counts = new int[2];
        int start = 0;
        while (start < rec.size) {
            int end = start + 1;
            while (end < rec.size && rec.tick[end] == rec.tick[end - 1] + 1) {
                end++;
            }
            hand.reset();
            float y = rec.yaw[start];
            float p = rec.pitch[start];
            double[] unwrapped = new double[end - start];
            unwrapped[0] = rec.bearingYaw[start];
            for (int i = 1; i < unwrapped.length; i++) {
                unwrapped[i] = unwrapped[i - 1] + wrap(rec.bearingYaw[start + i] - rec.bearingYaw[start + i - 1]);
            }
            int n = end - start;
            double t = 0.0D;
            double frame = 1000.0D / 120.0D;
            int next = 0;
            while (next < n) {
                while (next < n && t >= next * 50.0D) {
                    yaw[start + next] = y;
                    pitch[start + next] = p;
                    next++;
                }
                double dt = frame * (0.85D + 0.3D * rnd.nextDouble());
                double fi = t / 50.0D;
                int i0 = Math.min((int) fi, n - 1);
                int i1 = Math.min(i0 + 1, n - 1);
                double f = i1 == i0 ? 0.0D : fi - i0;
                double targetYaw = unwrapped[i0] + (unwrapped[i1] - unwrapped[i0]) * f;
                double targetPitch = rec.bearingPitch[start + i0]
                        + (rec.bearingPitch[start + i1] - rec.bearingPitch[start + i0]) * f;
                targetYaw = y + wrap(targetYaw - y);
                hand.frame(t, dt, targetYaw, targetPitch, y, p, step, counts);
                // Entity.setAngles with the counts of this frame.
                y = (float) ((double) y + counts[0] * step);
                p = (float) ((double) p - counts[1] * step);
                p = Math.max(-90.0F, Math.min(90.0F, p));
                t += dt;
            }
            start = end;
        }
        return new float[][]{yaw, pitch};
    }

    /** The clicker fitted to the trace, clicking through each recorded click series (gaps over 10 ticks end one). */
    static int[] playClicks(int[] real, HumanClicks.Skill skill, Random rnd) {
        HumanClicks clicks = new HumanClicks(skill, rnd);
        int[] out = new int[real.length * 2 + 16];
        int n = 0;
        int s = 0;
        double last = Double.NaN;
        while (s < real.length) {
            int e = s;
            while (e + 1 < real.length && real[e + 1] - real[e] <= 10) {
                e++;
            }
            double t = real[s] * 50.0D - rnd.nextDouble() * 50.0D;
            double endMs = real[e] * 50.0D;
            if (last == last) {
                clicks.stop(last);
            }
            clicks.start(t);
            while (t < endMs) {
                if (n == out.length) {
                    out = Arrays.copyOf(out, n * 2);
                }
                out[n++] = (int) Math.ceil(t / 50.0D);
                t += clicks.interval();
            }
            last = t;
            s = e + 1;
        }
        return Arrays.copyOf(out, n);
    }

    // ---- features --------------------------------------------------------------------------------------------------

    static final class Features {
        int n;
        double[] turnYaw;
        double[] turnPitch;
        double[] errorYaw;
        double[] errorPitch;
        double restYaw;
        double directionChanges;
    }

    /** Per-tick statistics over the fight ticks of {@code rec} with the given rotations. */
    static Features features(Recorded rec, float[] yaw, float[] pitch) {
        int cap = rec.size;
        double[] ty = new double[cap];
        double[] tp = new double[cap];
        double[] ey = new double[cap];
        double[] ep = new double[cap];
        int n = 0;
        int rest = 0;
        int turns = 0;
        for (int i = 1; i < rec.size; i++) {
            if (rec.tick[i] != rec.tick[i - 1] + 1 || rec.since[i] > FIGHT_TICKS || rec.distance[i] < MIN_DISTANCE
                    || rec.distance[i] > MAX_DISTANCE) {
                continue;
            }
            double dy = (double) yaw[i] - yaw[i - 1];
            double dp = (double) pitch[i] - pitch[i - 1];
            ty[n] = Math.abs(dy);
            tp[n] = Math.abs(dp);
            ey[n] = Math.abs(wrap(yaw[i] - rec.bearingYaw[i]));
            ep[n] = Math.abs(pitch[i] - rec.bearingPitch[i]);
            n++;
            if (dy == 0.0D) {
                rest++;
            }
            if (i >= 2 && rec.tick[i - 1] == rec.tick[i - 2] + 1 && dy * ((double) yaw[i - 1] - yaw[i - 2]) < 0.0D) {
                turns++;
            }
        }
        Features f = new Features();
        f.n = n;
        f.turnYaw = Arrays.copyOf(ty, n);
        f.turnPitch = Arrays.copyOf(tp, n);
        f.errorYaw = Arrays.copyOf(ey, n);
        f.errorPitch = Arrays.copyOf(ep, n);
        f.restYaw = n == 0 ? 0.0D : (double) rest / n;
        f.directionChanges = n == 0 ? 0.0D : (double) turns / n;
        return f;
    }

    /**
     * AimM's controller fit ({@code CorrectionCheck}) on the given rotations: the yaw turn regressed on the error left
     * at the tick before, the target's motion of the last three ticks, the last turn and a constant, over ticks between
     * attacks (10 either way) whose turns into them and the two before were there. Returns share minus momentum over
     * all such ticks, its largest value over windows of {@link #CORRECTION_WINDOW} of them, and the ticks.
     */
    static double[] correction(Recorded rec, float[] yaw, float[] pitch) {
        int[] nextAttack = new int[rec.size];
        int next = Integer.MAX_VALUE;
        for (int i = rec.size - 1; i >= 0; i--) {
            if (rec.since[i] == 0) {
                next = rec.tick[i];
            }
            nextAttack[i] = next == Integer.MAX_VALUE ? Integer.MAX_VALUE : next - rec.tick[i];
        }
        double[] all = new double[CORRECTION_TERMS * (CORRECTION_TERMS + 1)];
        double[] window = new double[all.length];
        double[] row = new double[CORRECTION_TERMS];
        int rows = 0;
        int inWindow = 0;
        double max = Double.NaN;
        for (int j = 3; j < rec.size; j++) {
            boolean usable = true;
            for (int k = j - 3; k <= j && usable; k++) {
                usable = rec.since[k] <= 10 && nextAttack[k] <= 10 && rec.distance[k] >= 1.0D
                        && rec.distance[k] <= 6.0D && (k == j - 3 || rec.tick[k] == rec.tick[k - 1] + 1
                        && (yaw[k] != yaw[k - 1] || pitch[k] != pitch[k - 1]));
            }
            if (!usable) {
                continue;
            }
            int c = j - 1;
            int b = j - 2;
            int a = j - 3;
            double error = wrap(rec.bearingYaw[c] - yaw[c]);
            if (Math.abs(error) > 10.0D) {
                continue;
            }
            row[0] = error;
            row[1] = wrap(rec.bearingYaw[b] - rec.bearingYaw[a]);
            row[2] = wrap(rec.bearingYaw[c] - rec.bearingYaw[b]);
            row[3] = wrap(rec.bearingYaw[j] - rec.bearingYaw[c]);
            row[4] = wrap((double) yaw[c] - yaw[b]);
            row[5] = 1.0D;
            double turn = wrap((double) yaw[j] - yaw[c]);
            accumulate(all, row, turn);
            accumulate(window, row, turn);
            rows++;
            if (++inWindow == CORRECTION_WINDOW) {
                double score = shareMinusMomentum(window);
                max = max != max || score > max ? score : max;
                Arrays.fill(window, 0.0D);
                inWindow = 0;
            }
        }
        double[] beta = rows < 50 ? null : solve(all);
        return new double[]{beta == null ? Double.NaN : beta[0] - beta[4], max, rows,
                beta == null ? Double.NaN : beta[0], beta == null ? Double.NaN : beta[4]};
    }

    /**
     * AutoClickerG's view of the clicks ({@code AutoClickerChecks.steady}): over the last 100 intervals within series
     * (gaps up to 20 ticks; a pause up to 60 keeps the window, a longer one clears it), judged every 10 at 5-10.5 CPS,
     * the variance over the least any whole-tick intervals with that mean can have. Returns its lowest value and the
     * longest run of judgements at most {@link #STEADY_MARGIN} (8 fail G).
     */
    static double[] steadiness(int[] ticks) {
        int[] window = new int[100];
        int n = 0;
        long sum = 0;
        long squares = 0;
        int run = 0;
        int longest = 0;
        double lowest = Double.NaN;
        for (int i = 1; i < ticks.length; i++) {
            int gap = ticks[i] - ticks[i - 1];
            if (gap > 60) {
                n = 0;
                sum = 0;
                squares = 0;
                run = 0;
                continue;
            }
            if (gap > 20) {
                continue;
            }
            int slot = n % 100;
            if (n >= 100) {
                sum -= window[slot];
                squares -= (long) window[slot] * window[slot];
            }
            window[slot] = gap;
            sum += gap;
            squares += (long) gap * gap;
            n++;
            if (n < 100 || n % 10 != 0) {
                continue;
            }
            double mean = sum / 100.0D;
            double cps = 20.0D / mean;
            if (cps < 5.0D || cps > 10.5D) {
                run = 0;
                continue;
            }
            double f = mean - Math.floor(mean);
            double excess = squares / 100.0D - mean * mean - f * (1.0D - f);
            lowest = lowest != lowest || excess < lowest ? excess : lowest;
            run = excess <= STEADY_MARGIN ? run + 1 : 0;
            longest = Math.max(longest, run);
        }
        return new double[]{lowest, longest};
    }

    static final double STEADY_MARGIN = 0.15D;

    /** {@link #judgeCorrection}'s result: a failure (null if none) and the report cell. */
    static final class CorrectionVerdict {
        final String failure;
        final String summary;

        CorrectionVerdict(String failure, String summary) {
            this.failure = failure;
            this.summary = summary;
        }
    }

    /**
     * Compares AimM's fit of the model's replays ({@link #correction} of each, {@link #CORRECTION_SEEDS} of them) with
     * the player's. Not judged only when the player has fewer than {@link #CORRECTION_MIN_ROWS} fit ticks (said in the
     * summary); otherwise a replay without a finite fit or with fewer than {@link #CORRECTION_COVERAGE} of the
     * player's ticks fails, and so does a mean further off than the limit.
     */
    static CorrectionVerdict judgeCorrection(double[] real, double[][] seeds) {
        int realRows = (int) real[2];
        if (realRows < CORRECTION_MIN_ROWS || real[0] != real[0]) {
            return new CorrectionVerdict(null, String.format(Locale.ROOT, "not judged: player %d ticks", realRows));
        }
        if (seeds.length == 0) {
            return new CorrectionVerdict("AimM fit: no replays", "no replays, fails");
        }
        int needed = (int) Math.ceil(CORRECTION_COVERAGE * realRows);
        double sum = 0.0D;
        double squares = 0.0D;
        int fewest = Integer.MAX_VALUE;
        for (int k = 0; k < seeds.length; k++) {
            double[] c = seeds[k];
            fewest = Math.min(fewest, (int) c[2]);
            if (c[0] != c[0] || c[2] < needed) {
                return new CorrectionVerdict(String.format(Locale.ROOT,
                        "AimM fit: replay %d has %s over %d ticks, the player %.2f over %d (needs a finite fit over %d)",
                        k, c[0] == c[0] ? String.format(Locale.ROOT, "%.2f", c[0]) : "no fit", (int) c[2], real[0],
                        realRows, needed), String.format(Locale.ROOT, "replay %d: %d ticks, fails", k, (int) c[2]));
            }
            sum += c[0];
            squares += c[0] * c[0];
        }
        int n = seeds.length;
        double mean = sum / n;
        double spread = n < 2 ? 0.0D : Math.sqrt(Math.max(0.0D, (squares - n * mean * mean) / (n - 1)));
        double allowed = MAX_CORRECTION_DIFF + 2.0D * spread * Math.sqrt(1.0D + 1.0D / n);
        String summary = String.format(Locale.ROOT, "%.2f (%d+) / %.2f (%d), %.2f", mean, fewest, real[0], realRows,
                allowed);
        if (Math.abs(mean - real[0]) > allowed) {
            return new CorrectionVerdict(String.format(Locale.ROOT, "AimM fit %.2f vs the player's %.2f (allowed %.2f)",
                    mean, real[0], allowed), summary);
        }
        return new CorrectionVerdict(null, summary);
    }

    static final int CORRECTION_TERMS = 6;
    static final int CORRECTION_WINDOW = 300;

    private static void accumulate(double[] m, double[] row, double y) {
        int w = CORRECTION_TERMS + 1;
        for (int r = 0; r < CORRECTION_TERMS; r++) {
            for (int k = 0; k < CORRECTION_TERMS; k++) {
                m[r * w + k] += row[r] * row[k];
            }
            m[r * w + CORRECTION_TERMS] += row[r] * y;
        }
    }

    private static double shareMinusMomentum(double[] normal) {
        double[] beta = solve(normal);
        return beta == null ? Double.NaN : beta[0] - beta[4];
    }

    /** Solves the normal equations (Gauss-Jordan, partial pivoting), or null if singular. */
    private static double[] solve(double[] normal) {
        int n = CORRECTION_TERMS;
        int w = n + 1;
        double[] m = normal.clone();
        for (int col = 0; col < n; col++) {
            int pivot = col;
            for (int r = col + 1; r < n; r++) {
                if (Math.abs(m[r * w + col]) > Math.abs(m[pivot * w + col])) {
                    pivot = r;
                }
            }
            if (Math.abs(m[pivot * w + col]) < 1e-12) {
                return null;
            }
            for (int k = 0; k < w; k++) {
                double t = m[col * w + k];
                m[col * w + k] = m[pivot * w + k];
                m[pivot * w + k] = t;
            }
            for (int r = 0; r < n; r++) {
                if (r != col) {
                    double f = m[r * w + col] / m[col * w + col];
                    for (int k = col; k < w; k++) {
                        m[r * w + k] -= f * m[col * w + k];
                    }
                }
            }
        }
        double[] beta = new double[n];
        for (int r = 0; r < n; r++) {
            beta[r] = m[r * w + n] / m[r * w + r];
        }
        return beta;
    }

    /** Two-sample Kolmogorov-Smirnov distance (ties stepped together). */
    static double ks(double[] a, double[] b) {
        double[] x = a.clone();
        double[] y = b.clone();
        Arrays.sort(x);
        Arrays.sort(y);
        int i = 0;
        int j = 0;
        double d = 0.0D;
        while (i < x.length && j < y.length) {
            double v = Math.min(x[i], y[j]);
            while (i < x.length && x[i] <= v) {
                i++;
            }
            while (j < y.length && y[j] <= v) {
                j++;
            }
            d = Math.max(d, Math.abs((double) i / x.length - (double) j / y.length));
        }
        return d;
    }

    /** Share of the intervals within click series (up to 10 ticks): 0 (same tick), 1, 2, 3, 4, 5-6, 7-10 ticks. */
    static double[] histogram(int[] ticks) {
        double[] h = new double[7];
        int n = 0;
        for (int i = 1; i < ticks.length; i++) {
            int v = ticks[i] - ticks[i - 1];
            if (v > 10) {
                continue;
            }
            h[v <= 4 ? v : v <= 6 ? 5 : 6]++;
            n++;
        }
        for (int i = 0; i < h.length; i++) {
            h[i] /= Math.max(1, n);
        }
        return h;
    }

    private static int intervals(int[] ticks) {
        int n = 0;
        for (int i = 1; i < ticks.length; i++) {
            if (ticks[i] - ticks[i - 1] <= 10) {
                n++;
            }
        }
        return n;
    }

    /** Clicks per second within series (intervals up to 10 ticks). */
    static double rate(int[] ticks) {
        int count = 0;
        long sum = 0;
        for (int i = 1; i < ticks.length; i++) {
            int v = ticks[i] - ticks[i - 1];
            if (v <= 10) {
                count++;
                sum += v;
            }
        }
        return 20.0D * count / Math.max(1L, sum);
    }

    /** Clicks per second within series, over each third of the trace's clicking span. */
    static double[] thirds(int[] ticks) {
        double[] out = new double[3];
        int first = ticks[0];
        int last = ticks[ticks.length - 1];
        for (int k = 0; k < 3; k++) {
            double lo = first + (last - first) * k / 3.0D;
            double hi = first + (last - first) * (k + 1) / 3.0D;
            int count = 0;
            long sum = 0;
            for (int i = 1; i < ticks.length; i++) {
                int v = ticks[i] - ticks[i - 1];
                if (ticks[i - 1] >= lo && ticks[i - 1] < hi && v <= 10) {
                    count++;
                    sum += v;
                }
            }
            out[k] = 20.0D * count / Math.max(1L, sum);
        }
        return out;
    }

    private static double wrap(double deg) {
        double d = deg % 360.0D;
        if (d >= 180.0D) {
            d -= 360.0D;
        } else if (d < -180.0D) {
            d += 360.0D;
        }
        return d;
    }
}
