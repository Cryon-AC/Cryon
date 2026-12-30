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
import java.util.Random;

import org.junit.jupiter.api.Test;

/**
 * Chests on a real modern server ({@code docs/checks/cheststealer.md}): each {@link ModernLooter} empties its own, filled
 * again and again. The two hands may not be flagged by any rule; the stealers must be confirmed by theirs. The server
 * must agree with every slot the clicks said they changed. {@code -Dlive.scenario=modern}; report {@code
 * live-test/build/live/live-modern-chest-report.md}.
 */
class LiveModernChestTest {

    private static final int ROUNDS = Integer.getInteger("live.chest.rounds", 12);
    /** Of a chest's slots: so many hold stone and so many something else each. */
    private static final int STONES = 9;
    private static final String[] OTHERS = {"dirt", "cobblestone", "sand", "gravel", "coal", "diamond", "emerald",
        "iron_ingot", "gold_ingot", "string", "feather", "flint", "paper"};
    private static final int APART = 8;

    private final Map<ModernLooter.Way, ModernLooter> looters = new EnumMap<>(ModernLooter.Way.class);
    private final Map<ModernLooter.Way, ModernClient> clients = new EnumMap<>(ModernLooter.Way.class);
    private final Random random = new Random(Long.getLong("live.chest.seed", 1L));
    private final List<String> problems = new ArrayList<>();

    @Test
    void chests() throws Exception {
        if (!"modern".equals(System.getProperty("live.scenario"))) {
            return;
        }
        ModernServer on = ModernServer.chosen();
        StringBuilder report = new StringBuilder("## Kister på en moderne server (" + on + ")\n\n");
        try (TestServer server = on.in("server-modern-chest")) {
            server.start(null);
            join(server);
            for (int i = 0; i < ROUNDS; i++) {
                round(server);
            }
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
            looters.forEach((way, looter) -> judge(v, way, looter, on.ofTheBots(), report));
        }
        report.append(problems.isEmpty() ? "\nResultat: OK\n" : "\nResultat: FEJL\n");
        problems.forEach(p -> report.append("- ").append(p).append('\n'));
        Path file = Paths.get(System.getProperty("live.dir"), "live-modern-chest-report" + on.suffix() + ".md");
        Files.write(file, report.toString().getBytes(StandardCharsets.UTF_8));
        System.out.println(report);
        if (!problems.isEmpty()) {
            fail(problems.size() + " problem(s):\n" + String.join("\n", problems));
        }
    }

    private static String chest(ModernLooter.Way way) {
        int[] from = LiveModernPhaseTest.FROM;
        return from[0] + APART * way.ordinal() + " " + from[1] + " " + (from[2] + 2);
    }

    private void join(TestServer server) throws Exception {
        int[] from = LiveModernPhaseTest.FROM;
        for (ModernLooter.Way way : ModernLooter.Way.values()) {
            ModernLooter looter = new ModernLooter(way, way.ordinal() + 1L);
            looters.put(way, looter);
            clients.put(way, new ModernClient("127.0.0.1", server.joinPort(), way.name(), looter));
        }
        server.awaitJoined(clients.values());
        for (ModernLooter.Way way : ModernLooter.Way.values()) {
            server.command("gamemode survival " + way);
            server.command("forceload add " + (from[0] + APART * way.ordinal()) + " " + from[2]);
            server.command("setblock " + chest(way) + " chest");
            server.command("tp " + way + " " + (from[0] + APART * way.ordinal() + 0.5D) + " " + from[1] + " "
                    + (from[2] + 0.5D));
        }
        Thread.sleep(3000L);
    }

    private void round(TestServer server) throws Exception {
        for (ModernLooter.Way way : ModernLooter.Way.values()) {
            server.command("clear " + way);
            server.command("data merge block " + chest(way) + " {Items:[" + items() + "]}");
        }
        Thread.sleep(700L);
        looters.values().forEach(ModernLooter::loot);
        for (int i = 0; i < 300 && looters.values().stream().anyMatch(ModernLooter::looting); i++) {
            Thread.sleep(100L);
        }
        Thread.sleep(300L);
    }

    private String items() {
        List<Integer> slots = new ArrayList<>();
        for (int i = 0; i < ModernLooter.SLOTS; i++) {
            slots.add(i);
        }
        Collections.shuffle(slots, random);
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < STONES + OTHERS.length; i++) {
            b.append(i == 0 ? "" : ",").append("{Slot:").append(slots.get(i)).append("b,id:\"minecraft:")
                    .append(i < STONES ? "stone" : OTHERS[i - STONES]).append("\",count:1}");
        }
        return b.toString();
    }

    private void judge(Violations v, ModernLooter.Way way, ModernLooter looter, boolean direct, StringBuilder report) {
        report.append("- ").append(way).append(": ").append(looter.looted()).append(" slots, ")
                .append(looter.corrections()).append(" rettet: ").append(v.byCheck(way.name())).append('\n');
        if (looter.looted() < ROUNDS * (STONES + OTHERS.length)) {
            problems.add(way + " took only " + looter.looted() + " slots");
        }
        if (direct && looter.corrections() > 0) {
            problems.add("the server had " + looter.corrections() + " slots otherwise than " + way);
        }
        List<String> by = by(way);
        boolean caught = false;
        for (Violations.Entry flag : v.of(way.name())) {
            // One failure says nothing of a player.
            boolean confirmed = flag.line.contains("confirmed=true");
            caught |= confirmed && by.contains(flag.check);
            if (confirmed && by.isEmpty()) {
                problems.add("legit client flagged: " + flag.line);
            }
        }
        if (!by.isEmpty() && !caught) {
            problems.add(way + " should be flagged by one of " + by + ": " + v.byCheck(way.name()));
        }
    }

    /** The rules that must confirm it, or none for a hand. */
    private static List<String> by(ModernLooter.Way way) {
        switch (way) {
            case INSTANT:
                return Arrays.asList("ChestStealerA", "ChestStealerB");
            case DELAYED:
                return Arrays.asList("ChestStealerD");
            case TURNS:
                return Arrays.asList("InventoryWalkB");
            default:
                return Collections.emptyList();
        }
    }
}
