package com.rajozost.anticheat.core.check.lag;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.pingspoof.KnockbackOrderChecks;
import com.rajozost.anticheat.core.check.pingspoof.PingSpoofChecks;
import com.rajozost.anticheat.core.check.tickbase.TickBaseChecks;
import com.rajozost.anticheat.core.check.timer.TimerChecks;
import com.rajozost.anticheat.core.sim.NetworkSimulation;
import com.rajozost.anticheat.core.sim.NetworkSimulation.Cheat;
import com.rajozost.anticheat.core.sim.NetworkSimulation.Config;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.core.check.lag.lift.FightLiftChecks;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The lag families (Backtrack A-C, F, G; FakeLag A, C, D; Blink B, D-G; TickBase; PingSpoof A-H; Timer) on 1.9+
 * clients through ViaVersion, with the scenarios of {@link LagNetworkSimulationTest}: each
 * release's tick rule (idle ticks skipped, ViaVersion's idle filler, 1.21.2+'s tick end), its attack order and its
 * keep-alive handling ({@link NetworkSimulation}, "1.9+ clients"), plus the bypass modes of open-source clients
 * against a moving target ({@link #bypasses}).
 */
class ViaLagSimulationTest {

    /**
     * Seeds per scenario; {@code VIALAG_SEEDS}, {@code VIALAG_CLIENT} and {@code VIALAG_SCENARIO} narrow a research run,
     * {@code VIALAG_IDLE} sets the share of idle spans.
     */
    private static final int SEEDS = System.getenv("VIALAG_SEEDS") != null
            ? Integer.parseInt(System.getenv("VIALAG_SEEDS")) : 4;
    /**
     * Caught on 1.8.9 but not on a client that skips idle ticks, for a reason outside these families: TimerRange's slow
     * ticks look like skipped ones, and TimerB judges such a client only over ticks proven adjacent (Timer's version
     * branch, docs/CLIENT-1.9.md). Asserted for 1.21.2+ with the tick end.
     */
    private static final java.util.Set<String> SKIPPING_MISSES = java.util.Collections.singleton("aimed: TimerRange");
    /**
     * BacktrackH has no ticks to judge a client by that skips the idle ones, so BacktrackI is left, and that takes more
     * fights than there are in two minutes: such a client gets five.
     */
    private static final java.util.Set<String> LONGER = new java.util.HashSet<>(java.util.Arrays.asList(
            "Backtrack 100 ms", "Backtrack 200 ms on bad wifi"));
    /**
     * Seeds a 1.9+ client may trail 1.8.9 by in one scenario: the luck of four seeds, not a weaker check. Smart Backtrack
     * on an 80 ms line, the one scenario that trails (3/4 against 4/4), is 51/60 against 49/60 over 60 seeds.
     */
    private static final int SEED_NOISE = 1;
    private static final int RATE_SEEDS = 2;
    /** Share of a cheater's fighting spans spent standing still without turning. */
    private static final double FIGHT_IDLE_SHARE = 0.1D;

    /** A 1.9+ client setup: protocol, ViaVersion's idle filler, the 1.21.2+ tick end. */
    static final class Client {
        final int protocol;
        final boolean filler;
        final boolean tickEnd;
        final int server;

        Client(int protocol, boolean filler, boolean tickEnd) {
            this(protocol, filler, tickEnd, Protocols.V1_8);
        }

        /** On a modern server, which sees every tick a 1.21.2+ client ends. */
        Client(int protocol, int server) {
            this(protocol, false, Protocols.sendsTickEnd(protocol), server);
        }

        private Client(int protocol, boolean filler, boolean tickEnd, int server) {
            this.protocol = protocol;
            this.filler = filler;
            this.tickEnd = tickEnd;
            this.server = server;
        }

        void apply(Config c) {
            // The player walks (1.8.9 too, so the reference moves the same): a 1.9+ client skips only its idle spans.
            c.stepping = true;
            if (System.getenv("VIALAG_IDLE") != null) {
                c.idleShare = Double.parseDouble(System.getenv("VIALAG_IDLE"));
            }
            c.protocol = protocol;
            c.viaFiller = filler;
            c.tickEnd = tickEnd;
            c.server = server;
        }

        @Override
        public String toString() {
            return Protocols.name(protocol) + (filler ? " filler" : "") + (tickEnd ? " tick end" : "")
                    + (server == Protocols.V1_8 ? "" : " on " + Protocols.name(server));
        }
    }

    /** Players of modern servers: of the server's release, older and newer. */
    static List<Client> modern() {
        List<Client> list = new ArrayList<>();
        list.add(new Client(Protocols.V1_20_5, Protocols.V1_20_5));
        list.add(new Client(Protocols.V1_21, Protocols.V1_21_11));
        list.add(new Client(Protocols.V1_21_11, Protocols.V1_21_11));
        list.add(new Client(Protocols.V26_4, Protocols.V26_4));
        return list;
    }

    static List<Client> clients() {
        List<Client> list = new ArrayList<>();
        for (int protocol : new int[]{340, 754, 763, 767}) {
            list.add(new Client(protocol, false, false));
            list.add(new Client(protocol, true, false));
        }
        list.add(new Client(769, false, true));
        list.add(new Client(769, true, false));
        list.addAll(modern());
        return list;
    }

    /** Failures per check of one run with every lag family registered; confirmed ones also in {@code confirmed}. */
    static Map<CheckType, Integer> run(Config cfg, Map<CheckType, Integer> confirmed) {
        Map<CheckType, Integer> failures = new EnumMap<>(CheckType.class);
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "via");
        Consumer<Violation> count = v -> {
            failures.merge(v.check, 1, Integer::sum);
            if (v.confirmed) {
                confirmed.merge(v.check, 1, Integer::sum);
            }
        };
        ctx.addListeners(new TimerChecks(CheckConfig::defaults, count::accept));
        ctx.addListeners(new TickBaseChecks(CheckConfig::defaults, count::accept));
        ctx.addListeners(new BacktrackWaitChecks(CheckConfig::defaults, count::accept));
        ctx.addListeners(new FightLiftChecks(CheckConfig::defaults, count::accept));
        ctx.addListeners(new FlushChecks(CheckConfig::defaults, count::accept));
        ctx.addListeners(new LagChecks(CheckConfig::defaults, count::accept));
        ctx.addListeners(new PingSpoofChecks(CheckConfig::defaults, count::accept));
        ctx.addListeners(new KnockbackOrderChecks(CheckConfig::defaults, count::accept));
        new NetworkSimulation(cfg, ctx).run();
        return failures;
    }

    /**
     * Legit and cheat runs with a moving target the client aims at (SimScenarios' network scenarios: the bypass modes of
     * open-source clients), so a 1.9+ client turns in every tick of a fight.
     */
    static List<LagNetworkSimulationTest.Scenario> aimed() {
        List<LagNetworkSimulationTest.Scenario> list = new ArrayList<>();
        list.add(new LagNetworkSimulationTest.Scenario("aimed: good line", c -> c.movingTarget = true));
        list.add(new LagNetworkSimulationTest.Scenario("aimed: 80 ms, jitter 15, 0.5 % loss", c -> {
            c.movingTarget = true;
            c.down.baseMs = c.up.baseMs = 40;
            c.down.jitterMs = c.up.jitterMs = 15;
            c.down.loss = c.up.loss = 0.005;
        }));
        list.add(new LagNetworkSimulationTest.Scenario("aimed: 150 ms, jitter 40, Wi-Fi bursts 0.5/s", c -> {
            c.movingTarget = true;
            c.down.baseMs = c.up.baseMs = 75;
            c.down.jitterMs = c.up.jitterMs = 40;
            c.down.burstsPerSecond = 0.5;
        }));
        list.add(new LagNetworkSimulationTest.Scenario("aimed: 300 ms, jitter 40, 1 % loss", c -> {
            c.movingTarget = true;
            c.down.baseMs = c.up.baseMs = 150;
            c.down.jitterMs = c.up.jitterMs = 40;
            c.down.loss = c.up.loss = 0.01;
        }));
        return list;
    }

    static List<LagNetworkSimulationTest.Scenario> bypasses() {
        List<LagNetworkSimulationTest.Scenario> list = new ArrayList<>();
        for (long ms : new long[]{150, 300, 600, 1500, 3000}) {
            list.add(aimedCheat("Blink " + ms + " ms, answers pass", c -> {
                c.cheat = Cheat.BLINK;
                c.cheatMs = ms;
                c.blinkPassesAnswers = true;
            }));
            list.add(aimedCheat("Blink " + ms + " ms, answers pass, 2 a tick after", c -> {
                c.cheat = Cheat.BLINK;
                c.cheatMs = ms;
                c.blinkPassesAnswers = true;
                c.blinkDrain = 2;
            }));
        }
        for (long ms : new long[]{600, 1500, 3000}) {
            list.add(aimedCheat("lag switch " + ms + " ms", c -> {
                c.cheat = Cheat.BLINK;
                c.cheatMs = ms;
                c.blinkHoldsKeepAlives = true;
                c.blinkHoldsIncoming = true;
            }));
        }
        list.add(aimedCheat("smart Backtrack 100-150 ms, chance 50 %", c -> {
            c.cheat = Cheat.SMART_BACKTRACK;
            c.cheatMinMs = 100;
            c.cheatMs = 150;
            c.cheatChance = 0.5D;
        }));
        list.add(aimedCheat("smart Backtrack 100-150 ms on an 80 ms line", c -> {
            c.cheat = Cheat.SMART_BACKTRACK;
            c.cheatMinMs = 100;
            c.cheatMs = 150;
            c.cheatChance = 0.5D;
            c.down.baseMs = c.up.baseMs = 40;
            c.down.jitterMs = c.up.jitterMs = 15;
        }));
        list.add(aimedCheat("random FakeLag 300-600 ms", c -> {
            c.cheat = Cheat.RANDOM_FAKELAG;
            c.cheatMinMs = 300;
            c.cheatMs = 600;
        }));
        list.add(aimedCheat("PingSpoof, keep-alives held 500 ms", c -> {
            c.cheat = Cheat.PINGSPOOF_KEEPALIVE;
            c.cheatMs = 500;
        }));
        list.add(aimedCheat("PingSpoof, keep-alives and transactions held 500 ms", c -> {
            c.cheat = Cheat.PINGSPOOF;
            c.cheatMs = 500;
        }));
        list.add(aimedCheat("Timer Pulse 0.5x / 2x", c -> c.cheat = Cheat.TIMER_PULSE));
        for (Cheat cheat : new Cheat[]{Cheat.TICKBASE_CHARGE, Cheat.TICKBASE_PAST, Cheat.TICKBASE_FUTURE}) {
            list.add(aimedCheat(cheat.name(), c -> {
                c.cheat = cheat;
                c.strafeHalfWidth = 3.0D;
            }));
        }
        list.add(aimedCheat("TICKBASE_PAST, 2 ticks", c -> {
            c.cheat = Cheat.TICKBASE_PAST;
            c.tickShift = 2;
            c.strafeHalfWidth = 3.0D;
        }));
        list.add(aimedCheat("TimerRange", c -> {
            c.cheat = Cheat.TIMER_RANGE;
            c.strafeHalfWidth = 3.0D;
        }));
        list.add(aimedCheat("selective Backtrack 250 ms", c -> {
            c.cheat = Cheat.SELECTIVE_BACKTRACK;
            c.cheatMs = 250;
            c.strafeHalfWidth = 3.0D;
        }));
        return list;
    }

    private static LagNetworkSimulationTest.Scenario aimedCheat(String name, Consumer<Config> setup) {
        return new LagNetworkSimulationTest.Scenario("aimed: " + name, c -> {
            c.movingTarget = true;
            setup.accept(c);
        });
    }

    /**
     * Legit: no 1.9+ client confirms anything (scenarios the 1.8.9 matrix calls indistinguishable excepted). Cheats the
     * 1.8.9 matrix must catch: each 1.9+ client is confirmed in as many seeds as 1.8.9, give or take {@link #SEED_NOISE}
     * ({@link #SKIPPING_MISSES} excepted); known misses are only printed. Every client walks ({@link Config#stepping}),
     * the 1.8.9 reference too, so the two differ only in what the protocol sends.
     */
    @Test
    void matrix() {
        StringBuilder out = new StringBuilder();
        List<String> problems = new ArrayList<>();
        List<Client> clients = new ArrayList<>();
        clients.add(new Client(Protocols.V1_8, false, false));
        clients.addAll(clients());
        List<LagNetworkSimulationTest.Scenario> legit = new ArrayList<>(LagNetworkSimulationTest.legit());
        legit.addAll(aimed());
        List<LagNetworkSimulationTest.Scenario> cheats = new ArrayList<>(LagNetworkSimulationTest.cheats());
        cheats.addAll(bypasses());
        String only = System.getenv("VIALAG_CLIENT");
        String scenario = System.getenv("VIALAG_SCENARIO");
        if (scenario != null) {
            legit.removeIf(x -> !x.name.contains(scenario));
            cheats.removeIf(x -> !x.name.contains(scenario));
        }
        Map<String, Integer> oneEight = new java.util.HashMap<>();
        for (Client client : clients) {
            boolean reference = client.protocol == Protocols.V1_8;
            if (!reference && only != null && !client.toString().contains(only)) {
                continue;
            }
            for (LagNetworkSimulationTest.Scenario s : legit) {
                if (reference) {
                    continue;
                }
                Map<CheckType, Integer> total = new EnumMap<>(CheckType.class);
                Map<CheckType, Integer> confirmed = new EnumMap<>(CheckType.class);
                for (int seed = 1; seed <= SEEDS; seed++) {
                    Config c = s.config(seed);
                    client.apply(c);
                    run(c, confirmed).forEach((k, v) -> total.merge(k, v, Integer::sum));
                }
                out.append(String.format("%-22s legit  %-60s %s confirmed %s%s%n", client, s.name, total, confirmed,
                        s.indistinguishable ? " (indistinguishable)" : ""));
                if (!s.indistinguishable && !confirmed.isEmpty()) {
                    problems.add(client + " legit " + s.name + " confirmed " + confirmed);
                }
            }
            for (LagNetworkSimulationTest.Scenario s : cheats) {
                Map<CheckType, Integer> total = new EnumMap<>(CheckType.class);
                int caught = 0;
                for (int seed = 1; seed <= SEEDS; seed++) {
                    Map<CheckType, Integer> confirmed = new EnumMap<>(CheckType.class);
                    Config c = s.config(seed);
                    client.apply(c);
                    // A cheater who fights moves or turns in most ticks; one standing still with the mouse untouched
                    // gives the inbound checks no ticks to prove its connection by.
                    c.fightIdleShare = FIGHT_IDLE_SHARE;
                    if (Protocols.skipsTicks(client.protocol, client.tickEnd) && LONGER.contains(s.name)) {
                        c.durationMs = 300_000;
                        c.fights = new long[][]{{20_000, 45_000}, {65_000, 90_000}, {105_000, 115_000},
                                {140_000, 170_000}, {190_000, 205_000}, {230_000, 260_000}, {275_000, 290_000}};
                    }
                    run(c, confirmed).forEach((k, v) -> total.merge(k, v, Integer::sum));
                    if (!confirmed.isEmpty()) {
                        caught++;
                    }
                }
                if (reference) {
                    oneEight.put(s.name, caught);
                }
                int bar = oneEight.getOrDefault(s.name, 0);
                out.append(String.format("%-22s cheat  %-60s confirmed in %d/%d (1.8.9: %d) %s%s%n", client, s.name,
                        caught, SEEDS, bar, total, s.mustCatch ? "" : " (known miss on 1.8.9)"));
                boolean exempt = !s.mustCatch
                        || Protocols.skipsTicks(client.protocol, client.tickEnd) && SKIPPING_MISSES.contains(s.name);
                if (caught < bar - SEED_NOISE && !exempt) {
                    problems.add(client + " cheat " + s.name + " confirmed in " + caught + "/" + SEEDS + ", 1.8.9 in "
                            + bar);
                }
            }
        }
        System.out.println(out);
        assertTrue(problems.isEmpty(), problems + "\n" + out);
    }

    /** A server that {@code /tick rate} slows down, and its players with it, or speeds up. */
    @Test
    void legitUnderTickRates() {
        List<String> problems = new ArrayList<>();
        List<LagNetworkSimulationTest.Scenario> legit = new ArrayList<>(LagNetworkSimulationTest.legit());
        legit.addAll(aimed());
        for (Client client : modern().subList(0, 2)) {
            for (float rate : new float[]{5.0F, 10.0F, 40.0F}) {
                for (LagNetworkSimulationTest.Scenario s : legit) {
                    Map<CheckType, Integer> confirmed = new EnumMap<>(CheckType.class);
                    Map<CheckType, Integer> total = new EnumMap<>(CheckType.class);
                    for (int seed = 1; seed <= RATE_SEEDS; seed++) {
                        Config c = s.config(seed);
                        client.apply(c);
                        c.tickRate(rate);
                        run(c, confirmed).forEach((k, v) -> total.merge(k, v, Integer::sum));
                    }
                    if (!s.indistinguishable && !confirmed.isEmpty()) {
                        problems.add(client + " at " + rate + ", " + s.name + ": " + total + " confirmed " + confirmed);
                    }
                }
            }
        }
        assertTrue(problems.isEmpty(), String.join("\n", problems));
    }
}
