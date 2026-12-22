package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.killaura.KillAuraChecks;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Opt-in research tool (AimK, AimL): replays the looks and attacks of every trace under -Dgcdfix=<dir>[,<dir>] through
 * KillAuraChecks as they are, and once per GCD fix with every turn away from calm (an attack within 20 ticks) made by
 * that fix instead: the same whole steps, applied once per tick from the last sent angle. The last run ("one frame")
 * applies them as one frame of the client's own arithmetic ({@code Entity.setAngles} once per tick, no fix). Writes one
 * line per trace and run to -Dgcdfix.out (default gcdfix.tsv): AimK and AimL judged, failures, violations, the tick of
 * the first violation, AimL's longest run on one frame and the float profile.
 */
class GcdFixReplayStatsTest {

    private static final int TARGET = 1_000_000;
    private static final String[] NAMES = {"f^3*1.2F", "pow*1.2F", "f1*0.15D,float add", "f1*0.15D double",
            "double f^3*1.2,float add", "double f^3*1.2 double", "one frame"};
    /** Share of the fight in which the fix turns ({@code -Dgcdfix.share}): an assist that lets go now and then. */
    private static final double SHARE = Double.parseDouble(System.getProperty("gcdfix.share", "1.0"));
    private static final int STRETCH_TICKS = 10;
    private static final CheckConfig CONFIG = config();
    private static final Pattern SLIDER = Pattern.compile("sensitivity slider (\\d+)/142");
    private static final Pattern EDITED = Pattern.compile("sensitivity (\\S+) in options");

    @Test
    @EnabledIfSystemProperty(named = "gcdfix", matches = ".+")
    void stats() throws Exception {
        List<File> files = new ArrayList<>();
        for (String d : System.getProperty("gcdfix").split(",")) {
            collect(new File(d), files);
        }
        try (PrintWriter w = new PrintWriter(System.getProperty("gcdfix.out", "gcdfix.tsv"), "UTF-8")) {
            w.println("file\trun\tticks\tfightTicks\tjudged\tfailures\tviolations\tfirstViolationTick\tjudgedL"
                    + "\tfailuresL\tviolationsL\tfirstViolationTickL\tlongestL\tprofile");
            for (File f : files) {
                Looks looks;
                try {
                    looks = read(f);
                } catch (Exception e) {
                    continue;
                }
                String profile = run(f.getName(), looks, -1, 0.0F, w);
                Matcher m = SLIDER.matcher(profile);
                Matcher e = EDITED.matcher(profile);
                float sensitivity = m.find() ? (float) Integer.parseInt(m.group(1)) / 142.0F
                        : e.find() ? Float.parseFloat(e.group(1)) : Float.NaN;
                if (!Float.isNaN(sensitivity)) {
                    for (int formula = 0; formula < NAMES.length; formula++) {
                        run(f.getName(), looks, formula, sensitivity, w);
                    }
                }
                w.flush();
            }
        }
    }

    /** The defaults, AimK at {@code -Dgcdfix.margin} when set. */
    private static CheckConfig config() {
        CheckConfig c = CheckConfig.defaults();
        String margin = System.getProperty("gcdfix.margin");
        if (margin == null) {
            return c;
        }
        CheckSettings s = c.get(CheckType.AIM_K);
        return c.with(CheckType.AIM_K, new CheckSettings(s.enabled, s.alerts, s.threshold, s.decay,
                Double.parseDouble(margin)));
    }

    private static void collect(File dir, List<File> files) {
        File[] list = dir.listFiles();
        if (list == null) {
            return;
        }
        Arrays.sort(list);
        for (File f : list) {
            if (f.isDirectory()) {
                collect(f, files);
            } else if (f.getName().endsWith(".actrace")) {
                files.add(f);
            }
        }
    }

    static final class Looks {
        int n;
        float[] yaw = new float[1024];
        float[] pitch = new float[1024];
        boolean[] look = new boolean[1024];
        boolean[] attack = new boolean[1024];

        void add(float y, float p, boolean l, boolean a) {
            if (n == yaw.length) {
                yaw = Arrays.copyOf(yaw, 2 * n);
                pitch = Arrays.copyOf(pitch, 2 * n);
                look = Arrays.copyOf(look, 2 * n);
                attack = Arrays.copyOf(attack, 2 * n);
            }
            yaw[n] = y;
            pitch[n] = p;
            look[n] = l;
            attack[n] = a;
            n++;
        }
    }

    private static Looks read(File file) throws Exception {
        Looks t = new Looks();
        try (InputStream in = new BufferedInputStream(new FileInputStream(file))) {
            TraceReader reader = new TraceReader(in);
            PlayerContext ctx = new PlayerContext(reader.uuid(), reader.playerName());
            boolean[] attacked = {false};
            ctx.addAttackListener((p, r) -> attacked[0] = true);
            ctx.addTickListener((p, nanos) -> {
                // A server rotation is a jump no mouse made: leave the tick out (as the check does).
                t.add(p.self().yaw(), p.self().pitch(), p.self().hasLook() && !p.rotationForcedThisTick(),
                        attacked[0]);
                attacked[0] = false;
            });
            try {
                reader.replay(ctx);
            } catch (java.io.EOFException e) {
                // Cut off: keep what was read.
            }
        }
        return t;
    }

    private static String run(String name, Looks t, int formula, float sensitivity, PrintWriter w) {
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "r");
        List<Object> raised = new ArrayList<>();
        KillAuraChecks checks = new KillAuraChecks(() -> CONFIG, raised::add);
        ctx.addAttackListener(checks);
        ctx.addTickListener(checks);
        ctx.addFlagListener(checks);
        ctx.serverJoinGame(0, 1);
        ctx.serverSpawnPlayer(2, TARGET, 80, 64 * 32, 16);
        ctx.serverTransaction(2, 0, (short) -1, false);
        ctx.clientTransaction(3, 0, (short) -1, true);
        boolean[] fight = new boolean[t.n];
        int last = -100;
        for (int i = 0; i < t.n; i++) {
            last = t.attack[i] ? i : last;
            fight[i] = i - last <= 20;
        }
        last = Integer.MAX_VALUE / 2;
        int fightTicks = 0;
        for (int i = t.n - 1; i >= 0; i--) {
            last = t.attack[i] ? i : last;
            fight[i] |= last - i <= 20;
            fightTicks += fight[i] ? 1 : 0;
        }
        Random stretches = new Random(7L);
        boolean assist = false;
        long time = 10;
        float yaw = 0.0F;
        float pitch = 0.0F;
        int firstViolation = -1;
        int firstViolationL = -1;
        for (int i = 0; i < t.n; i++) {
            if (i % STRETCH_TICKS == 0) {
                assist = stretches.nextDouble() < SHARE;
            }
            boolean aimed = formula >= 0 && assist && fight[i] && i > 0 && t.look[i] && t.look[i - 1];
            if (aimed) {
                yaw = aura(formula, sensitivity, yaw, t.yaw[i - 1], t.yaw[i], false);
                pitch = aura(formula, sensitivity, pitch, t.pitch[i - 1], t.pitch[i], true);
            } else {
                yaw = t.yaw[i];
                pitch = t.pitch[i];
            }
            if (t.attack[i]) {
                ctx.clientSwing(time++);
                ctx.clientAttack(time++, TARGET);
            }
            ctx.clientFlying(time++, true, 0.5, 64, 0.5, true, yaw, pitch, t.look[i]);
            if (firstViolation < 0 && checks.violations(CheckType.AIM_K) > 0) {
                firstViolation = i;
            }
            if (firstViolationL < 0 && checks.violations(CheckType.AIM_L) > 0) {
                firstViolationL = i;
            }
        }
        String profile = checks.floatProfile();
        w.printf("%s\t%s\t%d\t%d\t%d\t%d\t%d\t%d\t%d\t%d\t%d\t%d\t%d\t%s%n", name,
                formula < 0 ? "as-is" : NAMES[formula], t.n, fightTicks, checks.judged(CheckType.AIM_K),
                checks.failures(CheckType.AIM_K), checks.violations(CheckType.AIM_K), firstViolation,
                checks.judged(CheckType.AIM_L), checks.failures(CheckType.AIM_L), checks.violations(CheckType.AIM_L),
                firstViolationL, checks.longestOneFrameRun(), profile);
        return profile;
    }

    /** The real turn from {@code from} to {@code to} in whole steps, applied once to {@code sent} by a GCD fix. */
    private static float aura(int formula, float sensitivity, float sent, float from, float to, boolean pitch) {
        float f = sensitivity * 0.6F + 0.2F;
        float f1 = f * f * f * 8.0F;
        double step = (double) f1 * 0.15D;
        double d = (double) to - (double) from;
        int k = (int) Math.rint((pitch ? -d : d) / step);
        if (k == 0) {
            return sent;
        }
        double fd = sensitivity * 0.6D + 0.2D;
        double pure = fd * fd * fd * 1.2D;
        float delta;
        switch (formula) {
            case 0:
                delta = (float) k * (f * f * f * 1.2F);
                break;
            case 1:
                delta = (float) k * ((float) Math.pow(f, 3.0D) * 1.2F);
                break;
            case 2:
                delta = (float) (k * step);
                break;
            case 3:
                return (float) (pitch ? sent - k * step : sent + k * step);
            case 4:
                delta = (float) (k * pure);
                break;
            case 5:
                return (float) (pitch ? sent - k * pure : sent + k * pure);
            default:
                // One frame of the whole counts, as Entity.setAngles turns (no GCD fix).
                float p = (float) ((double) sent - (double) ((float) k * f1) * 0.15D);
                return pitch ? Math.max(-90.0F, Math.min(90.0F, p)) : (float) ((double) sent + (double) ((float) k * f1) * 0.15D);
        }
        return pitch ? sent - delta : sent + delta;
    }
}
