package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.CombatChecks;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.autoclicker.AutoClickerChecks;
import com.rajozost.anticheat.core.check.killaura.KillAuraSimulation.Aura;
import com.rajozost.anticheat.core.check.killaura.KillAuraSimulation.Profile;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * KillAura and AutoClicker for 1.9+ clients (ViaVersion) against {@link KillAuraSimulation} as a 1.12.2 and a 1.21.1
 * client (attack before its swing, no flying packet for an idle tick): every legitimate profile of
 * {@link KillAuraChecksTest} fails nothing; an aura without swings fails KillAuraA, one that hits two players a tick
 * fails KillAuraB.
 */
class ViaKillAuraSimulationTest {

    private static final int[] PROTOCOLS = {340, 767};
    private static final int SEEDS = 3;

    static final class Run {
        final Map<CheckType, Integer> failed = new EnumMap<>(CheckType.class);
        final Map<CheckType, Integer> confirmed = new EnumMap<>(CheckType.class);
        KillAuraChecks aura;
        AutoClickerChecks clicker;
        KillAuraSimulation.Stats stats;
        PlayerContext ctx;

        int failed(CheckType t) {
            return failed.getOrDefault(t, 0);
        }
    }

    static Run run(Profile profile, int protocol, long seed) {
        profile.protocol = protocol;
        Run r = new Run();
        r.ctx = new PlayerContext(UUID.randomUUID(), "sim");
        ViolationSink sink = v -> {
            r.failed.merge(v.check, 1, Integer::sum);
            if (v.confirmed) {
                r.confirmed.merge(v.check, 1, Integer::sum);
            }
        };
        r.aura = new KillAuraChecks(CheckConfig::defaults, sink);
        r.clicker = new AutoClickerChecks(CheckConfig::defaults, sink);
        r.ctx.addListeners(r.aura);
        r.ctx.addListeners(r.clicker);
        KillAuraSimulation sim = new KillAuraSimulation(profile, seed);
        sim.run(r.ctx);
        r.stats = sim.stats();
        return r;
    }

    /**
     * The checks the 1.9+ branches judge; the aim checks of KillAuraChecks wait for the 1.9+ aim. KillAuraI (trigger)
     * is left out as in {@link KillAuraChecksTest}: the simulated hand clicks at random times, not like a hand that
     * reacts to the crosshair, and fails it as often as a 1.8 client (20 seeds: 3 of 460 runs for 1.8, 1.12.2 and
     * 1.21.1 each); {@link ViaTriggerTest} judges it.
     */
    private static final CheckType[] JUDGED = {CheckType.KILLAURA_A, CheckType.KILLAURA_B, CheckType.AUTOCLICKER_A, CheckType.AUTOCLICKER_B, CheckType.AUTOCLICKER_C, CheckType.AUTOCLICKER_D,
            CheckType.AUTOCLICKER_E, CheckType.AUTOCLICKER_F, CheckType.AUTOCLICKER_G, CheckType.AUTOCLICKER_H,
            CheckType.AUTOCLICKER_I, CheckType.AUTOCLICKER_J};

    @Test
    void legitClientsFailNothing() {
        List<String> problems = new ArrayList<>();
        for (int protocol : PROTOCOLS) {
            for (Profile profile : KillAuraChecksTest.legitProfiles()) {
                for (long seed = 1; seed <= SEEDS; seed++) {
                    Run r = run(profile, protocol, seed);
                    for (CheckType t : JUDGED) {
                        if (r.failed(t) > 0) {
                            problems.add(protocol + " " + profile.name + " seed " + seed + ": " + t + " " + r.failed(t));
                        }
                    }
                    if (seed == 1) {
                        System.out.printf("%d %-32s attacks %5d, A judged %5d, B judged %5d, I windows %3d,"
                                        + " skipped ticks %5d of %6d, unsure spans %5d, unknown intervals %4d of %5d clicks,"
                                + " no swing %d%n", protocol, profile.name, r.stats.attacks,
                                r.aura.judged(CheckType.KILLAURA_A), r.aura.judged(CheckType.KILLAURA_B),
                                r.aura.judged(CheckType.KILLAURA_I), r.stats.skippedTicks, r.stats.ticks,
                                r.clicker.unsureSpans(), r.clicker.unknownIntervals(), r.clicker.clicks(),
                                r.ctx.attacksWithoutSwing());
                    }
                }
            }
        }
        assertTrue(problems.isEmpty(), String.join("\n", problems));
    }

    /** The same fights (teleports, respawns, high ping, idle ticks among them) fail neither Reach nor Hitbox. */
    @Test
    void legitFightsStayInReach() {
        List<String> problems = new ArrayList<>();
        for (int protocol : new int[] {340, 754, 767}) {
            for (Profile profile : KillAuraChecksTest.legitProfiles()) {
                for (long seed = 1; seed <= SEEDS; seed++) {
                    profile.protocol = protocol;
                    String run = protocol + " " + profile.name + " seed " + seed + ": ";
                    PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "sim");
                    ctx.addListeners(new CombatChecks(CheckConfig::defaults, v -> problems.add(run + v.check + " "
                            + v.detail)));
                    new KillAuraSimulation(profile, seed).run(ctx);
                }
            }
        }
        assertTrue(problems.isEmpty(), String.join("\n", problems));
    }

    @Test
    void auraWithoutSwingFailsA() {
        for (int protocol : PROTOCOLS) {
            Profile p = new Profile().named("no swing");
            p.aura = Aura.NO_SWING;
            p.durationMs = 30_000;
            Run r = run(p, protocol, 1);
            assertTrue(r.stats.attacks > 0);
            assertEquals(r.stats.attacks, r.ctx.attacksWithoutSwing(), protocol + ": every attack without its swing");
            assertTrue(r.aura.violations(CheckType.KILLAURA_A) > 0, protocol + ": confirmed");
        }
    }

    /**
     * 1.8.9's packet order holds for 1.9+ too: an aura that resets its sprint before the attack, and one that attacks
     * from its movement event, fail KillAuraA. The simulated player strafes slowly, so only the packets' timing proves its
     * ticks and ten failures confirm; still caught in every run.
     */
    @Test
    void aurasInTheWrongOrderFailA() {
        for (int protocol : PROTOCOLS) {
            for (Aura aura : new Aura[]{Aura.SPRINT_RESET, Aura.POST}) {
                for (long seed = 1; seed <= SEEDS; seed++) {
                    Profile p = new Profile().named(aura.name());
                    p.aura = aura;
                    p.durationMs = 60_000;
                    Run r = run(p, protocol, seed);
                    assertTrue(r.aura.violations(CheckType.KILLAURA_A) > 0, protocol + " " + aura + " seed " + seed
                            + ": failed " + r.aura.failures(CheckType.KILLAURA_A) + " of "
                            + r.aura.judged(CheckType.KILLAURA_A));
                }
            }
        }
    }

    /** A hand's W-taps and double taps change the sprint after the tick's attack, never before it. */
    @Test
    void handSprintResetsPassA() {
        for (int protocol : PROTOCOLS) {
            for (KillAuraSimulation.SprintReset reset : new KillAuraSimulation.SprintReset[]{
                    KillAuraSimulation.SprintReset.HAND, KillAuraSimulation.SprintReset.DOUBLE_TAP}) {
                for (long seed = 1; seed <= SEEDS; seed++) {
                    Profile p = new Profile().named(reset.name());
                    p.sprintReset = reset;
                    Run r = run(p, protocol, seed);
                    assertTrue(r.aura.judged(CheckType.KILLAURA_A) > 0);
                    assertEquals(0, r.failed(CheckType.KILLAURA_A), protocol + " " + reset + " seed " + seed);
                }
            }
        }
    }

    @Test
    void auraOnTwoPlayersATickFailsB() {
        for (int protocol : PROTOCOLS) {
            Profile p = new Profile().named("multi");
            p.aura = Aura.MULTI;
            p.durationMs = 30_000;
            Run r = run(p, protocol, 1);
            assertTrue(r.aura.violations(CheckType.KILLAURA_B) > 0, protocol + ": " + r.failed);
            assertEquals(0, r.failed(CheckType.KILLAURA_A), protocol + ": swings after each attack");
        }
    }
    /** Clickers in place of the hand, with their delay bounds in ms, and the seeds of 3 a 1.9+ client must fail. */
    private static final double[][] CLICKERS = {{50, 50}, {70, 130}, {63, 70}, {98, 102}};
    private static final String[] CLICKER_NAMES = {"every tick", "bounded 8-14 cps", "tight 15 cps", "fixed 10 cps"};
    private static final int[] CLICKER_SEEDS_CAUGHT = {3, 3, 3, 1};

    /**
     * Clickers on a steady connection (40 ms): a 1.9+ client is caught like a 1.8 one where its ticks are known, by
     * the same checks (every tick D/E/I, bounded H, tight B/E, fixed G). A fixed 10 clicks/s needs AutoClickerG's 170
     * intervals in a row whole, which skipped ticks break up (1.12.2 sends no flying packet in a tick without a move
     * of 0.03 or a turn). With 80 ms of jitter a 1.9+ client's intervals are mostly of unknown length and not judged
     * (printed only): no false flag, but no detection either.
     */
    @Test
    void clickersAreCaughtLikeOnOneEight() {
        List<String> missed = new ArrayList<>();
        for (int c = 0; c < CLICKERS.length; c++) {
            for (String net : new String[]{"40 ms", "250 ms, 80 ms jitter"}) {
                for (int protocol : new int[]{47, 340, 767}) {
                    StringBuilder line = new StringBuilder(String.format("%-17s %-21s %3d:", CLICKER_NAMES[c], net,
                            protocol));
                    int caughtSeeds = 0;
                    for (long seed = 1; seed <= SEEDS; seed++) {
                        Profile p = new Profile().named(CLICKER_NAMES[c]);
                        p.clickMinMs = CLICKERS[c][0];
                        p.clickMaxMs = CLICKERS[c][1];
                        if (net.startsWith("250")) {
                            p.pingMs = 250;
                            p.jitterMs = 80;
                        }
                        Run r = run(p, protocol, seed);
                        Map<CheckType, Integer> caught = new EnumMap<>(CheckType.class);
                        for (Map.Entry<CheckType, Integer> e : r.confirmed.entrySet()) {
                            if (e.getKey().family().equals("AutoClicker")) {
                                caught.put(e.getKey(), e.getValue());
                            }
                        }
                        line.append(String.format("  %s unknown %d/%d", caught, r.clicker.unknownIntervals(),
                                r.clicker.clicks()));
                        caughtSeeds += caught.isEmpty() ? 0 : 1;
                    }
                    System.out.println(line);
                    int needed = protocol == 47 && !net.startsWith("250") ? SEEDS : CLICKER_SEEDS_CAUGHT[c];
                    if (!net.startsWith("250") && caughtSeeds < needed) {
                        missed.add(CLICKER_NAMES[c] + " " + net + " " + protocol + ": " + caughtSeeds + " of " + SEEDS);
                    }
                }
            }
        }
        assertTrue(missed.isEmpty(), String.join("\n", missed));
    }
}
