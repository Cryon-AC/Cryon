package com.rajozost.anticheat.live;

import static org.junit.jupiter.api.Assertions.fail;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

/**
 * Healing potions and bows on a real modern server ({@code docs/checks/autopot.md}, {@code fastbow.md}): each {@link
 * ModernThrower} stands apart from the others and throws or shoots, and the server hurts it now and then. The hands may
 * not be flagged by any rule; the modules must be confirmed by theirs. {@code -Dlive.scenario=modern}; report {@code
 * live-test/build/live/live-modern-throw-report.md}.
 */
class LiveModernThrowTest {

    /** Times the server hurts each: AutoPotC judges from 40 heals on. */
    private static final int HURTS = Integer.getInteger("live.throw.hurts", 60);
    private static final int THROWS = 20;
    private static final int APART = 8;
    /** Before 1.20.5 an item's stack size can't be changed: they get a new potion before each hurt. */
    private static final boolean STACKS = ModernServer.chosen().hasReachAttributes();
    private static final String POTION = "splash_potion[potion_contents={potion:\"minecraft:strong_healing\"},"
            + "max_stack_size=64]" + (STACKS ? " 64" : "");

    private final Map<ModernThrower.Way, ModernThrower> throwers = new EnumMap<>(ModernThrower.Way.class);
    private final Map<ModernThrower.Way, ModernClient> clients = new EnumMap<>(ModernThrower.Way.class);
    private final List<String> problems = new ArrayList<>();

    @Test
    void throwsAndShots() throws Exception {
        if (!"modern".equals(System.getProperty("live.scenario"))) {
            return;
        }
        ModernServer on = ModernServer.chosen();
        StringBuilder report = new StringBuilder("## Potter og bue på en moderne server (" + on + ")\n\n");
        try (TestServer server = on.in("server-modern-throw")) {
            server.start(null);
            join(server);
            play(server);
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
            throwers.forEach((way, thrower) -> judge(v, way, thrower, report));
        }
        report.append(problems.isEmpty() ? "\nResultat: OK\n" : "\nResultat: FEJL\n");
        problems.forEach(p -> report.append("- ").append(p).append('\n'));
        Path file = Paths.get(System.getProperty("live.dir"), "live-modern-throw-report" + on.suffix() + ".md");
        Files.write(file, report.toString().getBytes(StandardCharsets.UTF_8));
        System.out.println(report);
        if (!problems.isEmpty()) {
            fail(problems.size() + " problem(s):\n" + String.join("\n", problems));
        }
    }

    private void join(TestServer server) throws Exception {
        int[] from = LiveModernPhaseTest.FROM;
        for (ModernThrower.Way way : ModernThrower.Way.values()) {
            ModernThrower thrower = new ModernThrower(way, way.ordinal() + 1L, THROWS);
            throwers.put(way, thrower);
            clients.put(way, new ModernClient("127.0.0.1", server.joinPort(), way.name(), thrower));
        }
        server.awaitJoined(clients.values());
        for (ModernThrower.Way way : ModernThrower.Way.values()) {
            int x = from[0] + APART * way.ordinal();
            server.command("gamemode survival " + way);
            server.command("forceload add " + x + " " + from[2]);
            server.command("tp " + way + " " + (x + 0.5D) + " " + from[1] + " " + (from[2] + 0.5D));
            server.command("item replace entity " + way + " hotbar.0 with " + (way.shoots() ? "bow" : POTION));
            server.command("item replace entity " + way + " inventory.0 with arrow 64");
        }
        Thread.sleep(3000L);
    }

    private void play(TestServer server) throws Exception {
        throwers.values().forEach(ModernThrower::start);
        for (int i = 0; i < HURTS; i++) {
            Thread.sleep(1100L);
            for (ModernThrower.Way way : ModernThrower.Way.values()) {
                if (!STACKS && !way.shoots()) {
                    server.command("item replace entity " + way + " hotbar.0 with " + POTION);
                }
                if (way.waits() || i % 6 == 0) {
                    server.command("damage " + way + " 2");
                }
            }
        }
        for (int i = 0; i < 300 && !throwers.get(ModernThrower.Way.HAND).done(); i++) {
            Thread.sleep(100L);
        }
    }

    private void judge(Violations v, ModernThrower.Way way, ModernThrower thrower, StringBuilder report) {
        report.append("- ").append(way).append(": ").append(thrower.used()).append(way.shoots() ? " skud: " : " kast: ")
                .append(v.byCheck(way.name())).append('\n');
        if (thrower.used() < THROWS / 2) {
            problems.add(way + " used its item only " + thrower.used() + " times");
        }
        List<String> by = by(way);
        for (Violations.Entry flag : v.of(way.name())) {
            // One failure says nothing of a player.
            if (way.legit() && flag.line.contains("confirmed=true")) {
                problems.add("legit client flagged: " + flag.line);
            }
        }
        for (String rule : by) {
            if (v.of(way.name()).stream().noneMatch(f -> f.check.equals(rule) && f.line.contains("confirmed=true"))) {
                problems.add(way + " should be flagged by " + rule + ": " + v.byCheck(way.name()));
            }
        }
    }

    /** The rules that must confirm it, or none for a hand. */
    private static List<String> by(ModernThrower.Way way) {
        switch (way) {
            case SILENT:
            case MODULE:
                return Arrays.asList("AutoPotB");
            case REFLEX:
                return Arrays.asList("AutoPotC");
            case BOWAIM:
                return Arrays.asList("FastBowB");
            default:
                return Collections.emptyList();
        }
    }
}
