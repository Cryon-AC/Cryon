package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.killaura.KillAuraSimulation.Profile;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Red team item 3 (false flags): the legit hand of {@link KillAuraSimulation} over a grid of sensitivities (0-200 %,
 * the low end where one mouse count is a hundredth of a degree and the high end where it is over 3 degrees) and frame
 * rates, in long fights, with cinematic camera and a zoom that scales the mouse. Prints every Aim/KillAura failure.
 *
 * <p>The simulated hand closes the angle to its aim point exponentially and its turns are not drawn from real hands, so
 * AimF/AimH/AimI fail it now and then at every sensitivity (the red team's floor). Asserted: AimD, which failed this
 * hand hundreds of times at 104-200 % (a tracking hand turns by the same few whole counts of 0.16-0.6 degree tick after
 * tick), stays at the floor of 100 % on the plain profiles.
 */
class AimSensitivityTest {

    private static final int SEEDS = 3;
    private static final float[] SENSITIVITIES = {0.0F, 0.02F, 0.05F, 0.1F, 0.2F, 0.35F, 0.5F, 0.52F, 0.6F, 0.65F, 0.75F, 0.9F,
            1.0F};
    private static final double[] FPS = {20, 30, 60, 144, 400};

    static List<Profile> grid() {
        List<Profile> list = new ArrayList<>();
        for (float s : SENSITIVITIES) {
            for (double fps : FPS) {
                Profile p = KillAuraChecksTest.longFights(new Profile().named(String.format("sens %.0f%%, %.0f fps",
                        s * 200, fps)));
                p.sensitivity = s;
                p.fps = fps;
                p.durationMs = 180_000;
                list.add(p);
            }
            Profile c = new Profile().named(String.format("sens %.0f%%, cinematic in fights", s * 200));
            c.sensitivity = s;
            c.cinematicInFightPerSecond = 0.3;
            list.add(c);
            Profile z = new Profile().named(String.format("sens %.0f%%, scaled zoom", s * 200));
            z.sensitivity = s;
            z.scaledZoomPerSecond = 0.3;
            list.add(z);
        }
        return list;
    }

    @Test
    void legitHandAtEverySensitivityNeverFails() {
        StringBuilder out = new StringBuilder(String.format(
                "Aim/KillAura, legit hand, sensitivity x fps grid, %d seeds: failures (confirmed)%n", SEEDS));
        List<String> failed = new ArrayList<>();
        List<String> repeats = new ArrayList<>();
        for (Profile p : grid()) {
            Map<CheckType, int[]> hits = new EnumMap<>(CheckType.class);
            for (long seed = 1; seed <= SEEDS; seed++) {
                PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "sim");
                KillAuraChecks checks = new KillAuraChecks(CheckConfig::defaults, v -> {
                    int[] h = hits.computeIfAbsent(v.check, k -> new int[2]);
                    h[0]++;
                    if (v.confirmed) {
                        h[1]++;
                    }
                });
                ctx.addAttackListener(checks);
                ctx.addTickListener(checks);
                new KillAuraSimulation(p, seed).run(ctx);
            }
            StringBuilder line = new StringBuilder();
            hits.forEach((k, v) -> line.append(' ').append(k.id()).append(' ').append(v[0]).append(" (").append(v[1])
                    .append(')'));
            out.append(String.format("  %-34s%s%n", p, line.length() == 0 ? " -" : line));
            if (line.length() > 0) {
                failed.add(p + ":" + line);
            }
            int[] n = hits.get(CheckType.AIM_N);
            assertTrue(n == null || n[0] == 0, "AimN false failure on " + p);
            int[] d = hits.get(CheckType.AIM_D);
            if (p.cinematicInFightPerSecond == 0 && p.scaledZoomPerSecond == 0 && d != null && d[1] > 2) {
                repeats.add(p + ": AimD " + d[1] + " confirmed");
            }
        }
        System.out.print(out);
        assertTrue(repeats.isEmpty(), "AimD on a legit hand: " + repeats);
    }

    /**
     * Ten minutes against a strafing player: AimH's run now and then fits a real player's hand by chance, more often with
     * a coarse mouse step. These hands (fitted to the corpus) were confirmed at every sensitivity from 100 % on while a
     * run weighed the same everywhere and only a turn without any share passed.
     */
    @Test
    void fittedHandsInLongFightsAreNotSmoothing() {
        List<String> confirmed = IntStream.of(0, 1, 3, 4, 5, 13).boxed()
                .flatMap(hand -> Stream.of(0.5F, 0.6F, 0.75F, 1.0F).map(s -> new Object[]{hand, s})).parallel()
                .map(o -> {
                    Profile p = AimReflexTest.hand((Integer) o[0], 0.0D, 1, 10);
                    p.sensitivity = (Float) o[1];
                    int[] n = new int[1];
                    PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "sim");
                    KillAuraChecks checks = new KillAuraChecks(CheckConfig::defaults, v -> {
                        if (v.check == CheckType.AIM_H && v.confirmed) {
                            n[0]++;
                        }
                    });
                    ctx.addAttackListener(checks);
                    ctx.addTickListener(checks);
                    new KillAuraSimulation(p, 1L).run(ctx);
                    return n[0] == 0 ? "" : "hand " + o[0] + " at " + o[1] + ": " + n[0];
                }).filter(s -> !s.isEmpty()).collect(Collectors.toList());
        assertTrue(confirmed.isEmpty(), "AimH on a legit hand: " + confirmed);
    }
}
