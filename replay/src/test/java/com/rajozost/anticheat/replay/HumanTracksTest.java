package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.killaura.KillAuraChecks;
import com.rajozost.anticheat.core.check.killaura.KillAuraSimulation;
import com.rajozost.anticheat.core.check.killaura.KillAuraSimulation.SmoothShape;
import com.rajozost.anticheat.core.sim.HumanHand;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * The fitted hands in the recorded fights of the legit corpus ({@link FightTracks}), alone, made more precise, with an
 * aim assist on top, and replaced by a smoothing aura: how long the crosshair is on the target, and what the Aim and
 * KillAura checks say ({@code docs/checks/aim.md}, AimP). Not in CI; writes {@code build/human-tracks.md}.
 *
 * <p>{@code ./gradlew :replay:test --tests '*HumanTracksTest*' -Dhumantracks=true [-Dhumantracks.match=<regex on the
 * variant>] [-Dhumantracks.long=true] [-Dhumantracks.seeds=n] [-Dhumantracks.each=true]}: {@code long} plays all 14
 * traces' fights (20 minutes) per hand instead of its own trace's, {@code each} adds a line per session.
 */
class HumanTracksTest {

    private static final Path OUT = Paths.get("build", "human-tracks.md");
    private static final int HANDS = HumanHand.CORPUS.length;

    /** What one session showed. {@code flags}: failures and confirmed ones per check. */
    private static final class Session {
        private final double aimed;
        private final double error;
        private final double score;
        private final double reflex;
        private final long windows;
        private final Map<CheckType, long[]> flags;

        private Session(KillAuraSimulation.Stats stats, KillAuraChecks checks, Map<CheckType, long[]> flags) {
            aimed = (double) stats.aimedTicks / stats.fightTicks;
            error = stats.yawErrorSum / stats.fightTicks;
            score = checks.correctionScore();
            reflex = checks.reflexScore();
            windows = checks.judged(CheckType.AIM_P);
            this.flags = flags;
        }

        private boolean confirmed() {
            return flags.values().stream().anyMatch(f -> f[1] > 0);
        }
    }

    private static Map<String, Consumer<KillAuraSimulation.Profile>> variants() {
        Map<String, Consumer<KillAuraSimulation.Profile>> all = new LinkedHashMap<>();
        all.put("hand", p -> { });
        for (double q : new double[]{0.7D, 0.4D, 0.2D, 0.0D}) {
            all.put("better hand " + q, p -> p.humanHand = better(p.humanHand, q));
        }
        for (double share : new double[]{0.05D, 0.1D, 0.2D, 0.3D, 0.5D}) {
            all.put("assist " + share, p -> {
                p.assistShare = share;
                p.assistPitch = true;
            });
        }
        // The settings that hid the shapes best from AimM on standing opponents (holes.tsv, aim-smoothing-*).
        all.put("aura linear 5.47", aura(SmoothShape.LINEAR, 5.47D, 0.0D, 2.6D, 0.8D));
        all.put("aura eased 0.28", aura(SmoothShape.EASED, 0.28D, 0.0D, 2.4D, 0.91D));
        all.put("aura momentum 1", aura(SmoothShape.MOMENTUM, 1.0D, 0.236D, 2.76D, 0.91D));
        all.put("aura jitter 0.87", aura(SmoothShape.SHARE, 0.87D, 0.0D, 2.65D, 0.75D));
        // Only the yaw. The assist on a hand leaves the pitch to the hand, the aura leaves it still.
        for (double share : new double[]{0.2D, 0.5D}) {
            all.put("yaw assist " + share, p -> p.assistShare = share);
        }
        for (double share : new double[]{0.2D, 0.5D, 1.0D}) {
            all.put("yaw-only aura " + share, aura(SmoothShape.SHARE, share, 0.0D, 1.0D, 0.0D)
                    .andThen(p -> p.smoothYawOnly = true));
        }
        return all;
    }

    /** The hand with its delay, noise and dead zone at {@code q} of the fitted ones: 0 is a perfect one. */
    private static HumanHand.Skill better(HumanHand.Skill s, double q) {
        return new HumanHand.Skill(s.trace, s.sensitivity, s.delayMs * q, s.prediction, s.gain, s.deadZoneDeg * q,
                s.refractoryMs * q, s.motorNoise * q, s.aimNoiseDeg * q, s.offsetSdDeg * q, s.offsetTauMs,
                s.pitchGain + (1.0D - s.pitchGain) * (1.0D - q), s.glancesPerSecond * q, s.tremorCounts,
                s.moveMs * (0.4D + 0.6D * q), s.pitchBiasDeg * q, s.inertiaMs * q, s.driftCounts * q);
    }

    private static Consumer<KillAuraSimulation.Profile> aura(SmoothShape shape, double strength, double momentum,
                                                             double noiseDeg, double noiseCorr) {
        return p -> {
            p.aura = KillAuraSimulation.Aura.SMOOTH;
            p.smoothShape = shape;
            p.smoothMin = strength;
            p.smoothMax = strength;
            p.smoothMouseCounts = true;
            p.smoothFrames = true;
            p.smoothMomentum = momentum;
            p.smoothNoiseDeg = noiseDeg;
            p.smoothNoiseCorr = noiseCorr;
        };
    }

    private static Session play(int k, Consumer<KillAuraSimulation.Profile> variant) {
        int hand = k % HANDS;
        KillAuraSimulation.Profile p = SimScenarios.fighter(hand, Boolean.getBoolean("humantracks.long")
                ? FightTracks.all(hand) : FightTracks.of(HumanHand.CORPUS[hand]));
        p.stutterPerSecond = 0.02D;
        variant.accept(p);
        Map<CheckType, long[]> flags = new TreeMap<>();
        KillAuraChecks checks = new KillAuraChecks(CheckConfig::defaults, v -> {
            long[] f = flags.computeIfAbsent(v.check, t -> new long[2]);
            f[0]++;
            f[1] += v.confirmed ? 1 : 0;
        });
        PlayerContext player = new PlayerContext(new UUID(2L, k), "sim");
        player.addListeners(checks);
        KillAuraSimulation sim = new KillAuraSimulation(p, 77L + k);
        sim.run(player);
        return new Session(sim.stats(), checks, flags);
    }

    @Test
    @EnabledIfSystemProperty(named = "humantracks", matches = "true")
    void tracks() throws IOException {
        int sessions = HANDS * Integer.getInteger("humantracks.seeds", 1);
        String match = System.getProperty("humantracks.match", ".*");
        List<String> out = new ArrayList<>();
        out.add("| Variant | Confirmed | Crosshair on target | Yaw error | AimM score | AimP score (windows)"
                + " | Failures/confirmed (sessions confirmed) |");
        out.add("|---|---|---|---|---|---|---|");
        for (Map.Entry<String, Consumer<KillAuraSimulation.Profile>> v : variants().entrySet()) {
            if (!v.getKey().matches(match)) {
                continue;
            }
            List<Session> played = IntStream.range(0, sessions).parallel().mapToObj(k -> play(k, v.getValue()))
                    .collect(Collectors.toList());
            out.add(line(v.getKey(), played));
            if (Boolean.getBoolean("humantracks.each")) {
                for (int k = 0; k < sessions; k++) {
                    out.add(line("- " + HumanHand.CORPUS[k % HANDS].trace, played.subList(k, k + 1)));
                }
            }
        }
        Files.createDirectories(OUT.getParent());
        Files.write(OUT, out, StandardCharsets.UTF_8);
    }

    private static String line(String name, List<Session> played) {
        Map<CheckType, long[]> flags = new TreeMap<>();
        for (Session s : played) {
            s.flags.forEach((type, f) -> {
                long[] sum = flags.computeIfAbsent(type, t -> new long[3]);
                sum[0] += f[0];
                sum[1] += f[1];
                sum[2] += f[1] > 0 ? 1 : 0;
            });
        }
        return String.format(Locale.ROOT, "| %s | %d of %d | %.3f | %.2f | %.2f | %.1f (%d) | %s |", name,
                played.stream().filter(Session::confirmed).count(), played.size(),
                played.stream().mapToDouble(s -> s.aimed).average().orElse(0.0D),
                played.stream().mapToDouble(s -> s.error).average().orElse(0.0D),
                played.stream().mapToDouble(s -> s.score).max().orElse(0.0D),
                played.stream().mapToDouble(s -> s.reflex).max().orElse(0.0D),
                played.stream().mapToLong(s -> s.windows).sum(),
                flags.entrySet().stream().map(e -> e.getKey().id() + " " + e.getValue()[0] + "/" + e.getValue()[1]
                        + " (" + e.getValue()[2] + ")").collect(Collectors.joining(", ")));
    }
}
