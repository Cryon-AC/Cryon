package com.rajozost.anticheat.live;

import static org.junit.jupiter.api.Assertions.fail;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

/**
 * The packet rules on a real modern server ({@code docs/checks/badpackets.md}, {@code nuker.md}, {@code jump.md}): each
 * {@link ModernPresser} stands apart from the others. The hand may not be flagged by any rule; what the others make up
 * must be confirmed. {@code -Dlive.scenario=modern}; report {@code live-test/build/live/live-modern-packets-report.md}.
 */
class LiveModernPacketsTest {

    /** Rounds of ten seconds. */
    private static final int ROUNDS = Integer.getInteger("live.packets.rounds", 4);
    private static final int APART = 8;

    private final Map<ModernPresser.Way, ModernPresser> pressers = new EnumMap<>(ModernPresser.Way.class);
    private final Map<ModernPresser.Way, ModernClient> clients = new EnumMap<>(ModernPresser.Way.class);
    private final List<String> problems = new ArrayList<>();

    @Test
    void pressesAndMadeUpPackets() throws Exception {
        if (!"modern".equals(System.getProperty("live.scenario"))) {
            return;
        }
        ModernServer on = ModernServer.chosen();
        StringBuilder report = new StringBuilder("## Pakker ingen klient sender, på en moderne server (" + on + ")\n\n");
        try (TestServer server = on.in("server-modern-packets")) {
            server.start(null);
            join(server);
            play();
            for (ModernClient c : clients.values()) {
                if (c.closed() != null) {
                    problems.add(c.name + " lost its connection: " + c.closed());
                }
                c.disconnect();
            }
            Thread.sleep(1000L);
            for (String l : server.output(0)) {
                if (LiveModernServerTest.PLUGIN_ERROR.matcher(l).find()) {
                    problems.add("server log: " + l.trim());
                }
            }
            Violations v = Violations.read(server.dataFolder().resolve("violations.log"));
            for (ModernPresser.Way way : ModernPresser.Way.values()) {
                judge(v, way, report);
            }
        }
        report.append(problems.isEmpty() ? "\nResultat: OK\n" : "\nResultat: FEJL\n");
        problems.forEach(p -> report.append("- ").append(p).append('\n'));
        Path file = Paths.get(System.getProperty("live.dir"), "live-modern-packets-report" + on.suffix() + ".md");
        Files.write(file, report.toString().getBytes(StandardCharsets.UTF_8));
        System.out.println(report);
        if (!problems.isEmpty()) {
            fail(problems.size() + " problem(s):\n" + String.join("\n", problems));
        }
    }

    private void join(TestServer server) throws Exception {
        int[] from = LiveModernPhaseTest.FROM;
        for (ModernPresser.Way way : ModernPresser.Way.values()) {
            ModernPresser presser = new ModernPresser(way);
            pressers.put(way, presser);
            clients.put(way, new ModernClient("127.0.0.1", server.joinPort(), way.name(), presser));
        }
        server.awaitJoined(clients.values());
        for (ModernPresser.Way way : ModernPresser.Way.values()) {
            int x = from[0] + APART * way.ordinal();
            server.command("gamemode survival " + way);
            server.command("forceload add " + x + " " + from[2]);
            server.command("tp " + way + " " + (x + 0.5D) + " " + from[1] + " " + (from[2] + 0.5D));
            server.command("item replace entity " + way + " hotbar.0 with bow");
            server.command("item replace entity " + way + " hotbar.2 with brush");
            server.command("item replace entity " + way + " weapon.offhand with shield");
            server.command("item replace entity " + way + " inventory.0 with arrow 64");
        }
        Thread.sleep(3000L);
    }

    private void play() throws Exception {
        pressers.values().forEach(ModernPresser::start);
        ModernPresser hand = pressers.get(ModernPresser.Way.HAND);
        for (int i = 0; i < ROUNDS * 150 && hand.rounds() < ROUNDS; i++) {
            Thread.sleep(100L);
        }
        if (hand.rounds() < ROUNDS) {
            problems.add("only " + hand.rounds() + " rounds");
        }
    }

    private void judge(Violations v, ModernPresser.Way way, StringBuilder report) {
        report.append("- ").append(way).append(": ").append(v.byCheck(way.name())).append('\n');
        List<Violations.Entry> flags = v.of(way.name());
        if (way.legit()) {
            for (Violations.Entry flag : flags) {
                problems.add("legit client flagged: " + flag.line);
            }
        } else if (flags.stream().noneMatch(f -> f.check.equals(by(way)) && f.line.contains("confirmed=true"))) {
            problems.add(way + " should be flagged by " + by(way) + ": " + v.byCheck(way.name()));
        }
    }

    private static String by(ModernPresser.Way way) {
        switch (way) {
            case NUKER:
                return "NukerA";
            case RELEASER:
                return "BadPacketsI";
            case REPEATER:
                return "BadPacketsD";
            default:
                return "JumpB";
        }
    }
}
