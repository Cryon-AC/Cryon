package com.rajozost.anticheat.core.check.wtap;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.hitselect.HitSelectChecks;
import com.rajozost.anticheat.core.check.killaura.KillAuraSimulation;
import com.rajozost.anticheat.core.check.killaura.KillAuraSimulation.Profile;
import com.rajozost.anticheat.core.check.killaura.KillAuraSimulation.SprintReset;
import com.rajozost.anticheat.core.check.shift.ShiftChecks;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WTap, HitSelect and Shift for every 1.9+ group of releases (ViaVersion) against {@link KillAuraSimulation} with that
 * release's click order, pick and omitted ticks: hands that reset their sprint every way fail nothing on any network,
 * and the modules the 1.8 scenarios catch are caught by the same checks. The simulated player strafes slowly, so only
 * the timing proves its ticks; a running player's move proves the tick too.
 */
class ViaResetSimulationTest {

    /** 1.8.9 (the reference), 1.9, 1.14.4, 1.21.1 and 1.21.11 (with the translator's tick end). */
    private static final int[] PROTOCOLS = {47, 107, 498, 767, 774};
    /** Ping, jitter (ms). */
    private static final double[][] NETWORKS = {{40, 10}, {120, 40}, {250, 80}};
    private static final int SEEDS = 2;

    private static final class Run {
        final Map<CheckType, Integer> failed = new EnumMap<>(CheckType.class);
        final Map<CheckType, Integer> confirmed = new EnumMap<>(CheckType.class);
        final WTapChecks wtap;
        final HitSelectChecks select;
        final ShiftChecks shift;
        final KillAuraSimulation.Stats stats;

        Run(Profile profile, long seed) {
            PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "sim");
            ViolationSink sink = v -> {
                failed.merge(v.check, 1, Integer::sum);
                if (v.confirmed) {
                    confirmed.merge(v.check, 1, Integer::sum);
                }
            };
            wtap = new WTapChecks(CheckConfig::defaults, sink);
            select = new HitSelectChecks(CheckConfig::defaults, sink);
            shift = new ShiftChecks(CheckConfig::defaults, sink);
            ctx.addListeners(wtap);
            ctx.addListeners(select);
            ctx.addListeners(shift);
            KillAuraSimulation sim = new KillAuraSimulation(profile, seed);
            sim.run(ctx);
            stats = sim.stats();
        }

        @Override
        public String toString() {
            return String.format("attacks %4d, skipped ticks %4d of %5d, resets %3d, locked %3d, unsure %3d, actions %4d,"
                    + " samples %3d, unsure %3d, clicks/s level %.1f, failed %s, confirmed %s", stats.attacks,
                    stats.skippedTicks, stats.ticks, wtap.judged(), wtap.lockJudged(), wtap.unsureResets(),
                    wtap.judgedActions(), select.samples(), select.unsure(), shift.level(ShiftChecks.CLICKS), failed, confirmed);
        }
    }

    private static Profile profile(String name, int protocol, double[] net, Consumer<Profile> shape) {
        Profile p = new Profile().named(name);
        p.protocol = protocol;
        p.tickEnd = Protocols.sendsTickEnd(protocol);
        p.pingMs = net[0];
        p.jitterMs = net[1];
        p.reportSelfFlags = true;
        p.durationMs = 600_000;
        shape.accept(p);
        return p;
    }

    private static Map<String, Consumer<Profile>> hands() {
        Map<String, Consumer<Profile>> hands = new LinkedHashMap<>();
        hands.put("w-tap by hand", p -> {
            p.sprintReset = SprintReset.HAND;
            p.resetChance = 0.5D;
        });
        hands.put("w-tap by hand, 12 cps", p -> {
            p.sprintReset = SprintReset.HAND;
            p.resetChance = 0.5D;
            p.cps = 12;
        });
        hands.put("rhythmic w-tap", p -> {
            p.sprintReset = SprintReset.HAND;
            p.handDelays = KillAuraSimulation.handDelaysWith(0, 0.27D);
            p.resetRepeat = 0.2D;
        });
        hands.put("double tap", p -> p.sprintReset = SprintReset.DOUBLE_TAP);
        hands.put("double tap, longest window", p -> {
            p.sprintReset = SprintReset.DOUBLE_TAP;
            p.sprintWindow = Protocols.doubleTapWindow(p.protocol);
        });
        hands.put("blockhit", p -> {
            p.sprintReset = SprintReset.BLOCK_HIT;
            p.resetChance = 0.5D;
            p.resetDelayMax = 1;
            p.resetHoldMax = 2;
        });
        return hands;
    }

    @Test
    void handsFailNothingOnAnyRelease() {
        List<String> problems = new ArrayList<>();
        Map<String, Double> rates = new LinkedHashMap<>();
        for (Map.Entry<String, Consumer<Profile>> hand : hands().entrySet()) {
            for (int protocol : PROTOCOLS) {
                for (double[] net : NETWORKS) {
                    for (long seed = 1; seed <= SEEDS; seed++) {
                        Profile p = profile(hand.getKey(), protocol, net, hand.getValue());
                        p.durationMs = 300_000;
                        Run r = new Run(p, seed);
                        if (seed == 1) {
                            System.out.printf("%-26s %3d %3.0f ms: %s%n", hand.getKey(), protocol, net[0], r);
                        }
                        // ShiftA's click rate counts time, not the flying packets a skipping client leaves out.
                        rates.putIfAbsent(hand.getKey(), r.shift.level(ShiftChecks.CLICKS));
                        double rate = r.shift.level(ShiftChecks.CLICKS) / rates.get(hand.getKey());
                        if (!(rate > 0.85D && rate < 1.15D)) {
                            problems.add(hand.getKey() + " " + protocol + " " + net[0] + " ms seed " + seed
                                    + ": click rate x" + rate);
                        }
                        if (!r.failed.isEmpty()) {
                            problems.add(hand.getKey() + " " + protocol + " " + net[0] + " ms seed " + seed + ": "
                                    + r.failed);
                        }
                    }
                }
            }
        }
        assertTrue(problems.isEmpty(), String.join("\n", problems));
    }

    /** Every release: {@code check} confirms the module on the first {@code networks} networks, on each seed. */
    private static void caught(String name, CheckType check, int networks, Consumer<Profile> shape) {
        List<String> problems = new ArrayList<>();
        for (int protocol : PROTOCOLS) {
            for (int n = 0; n < networks; n++) {
                for (long seed = 1; seed <= SEEDS; seed++) {
                    Run r = new Run(profile(name, protocol, NETWORKS[n], shape), seed);
                    System.out.printf("%-26s %3d %3.0f ms: %s%n", name, protocol, NETWORKS[n][0], r);
                    if (!r.confirmed.containsKey(check)) {
                        problems.add(name + " " + protocol + " " + NETWORKS[n][0] + " ms seed " + seed + ": " + check
                                + " not in " + r.confirmed);
                    }
                }
            }
        }
        assertTrue(problems.isEmpty(), String.join("\n", problems));
    }

    @Test
    void perfectResetFailsA() {
        caught("module, up 1", CheckType.WTAP_A, NETWORKS.length, p -> p.sprintReset = SprintReset.MODULE);
    }

    /** 18 of 20 locked, with every reset an echo or a skipped tick may explain left out: only a steady network has them. */
    @Test
    void resetInTheHitTickFailsD() {
        caught("module, up 1-3", CheckType.WTAP_D, 1, p -> {
            p.sprintReset = SprintReset.MODULE;
            p.resetHoldMax = 3;
        });
    }

    @Test
    void fixedDelayFailsE() {
        caught("module, 2 ticks later", CheckType.WTAP_E, NETWORKS.length, p -> {
            p.sprintReset = SprintReset.MODULE;
            p.resetDelayMin = 2;
            p.resetDelayMax = 2;
            p.resetHoldMax = 2;
        });
    }

    @Test
    void hitSelectFailsA() {
        caught("hit select", CheckType.HITSELECT_A, NETWORKS.length, p -> {
            p.cps = 12;
            p.hitSelectWait = 10;
        });
    }
}
