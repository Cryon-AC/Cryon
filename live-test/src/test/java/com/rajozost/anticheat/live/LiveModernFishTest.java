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
 * AutoFish on a real modern server ({@code docs/checks/autofish.md}): a hand and three AutoFishes ({@link ModernAngler})
 * fish at ponds of their own. The hand may not be flagged and takes no bait; the one that reels in on the sound's packet
 * is AutoFishA's, the two that wait as long as a hand are AutoFishB's. {@code -Dlive.scenario=modern}; report {@code
 * live-test/build/live/live-modern-fish-report.md}.
 */
class LiveModernFishTest {

    /** Three bites each, and a bait every 20-40 s of which every other is of the other kind. */
    private static final int SECONDS = Integer.getInteger("live.fish.seconds", 100);
    /** Farther than a splash is heard. */
    private static final int APART = 32;

    private final Map<ModernAngler.Way, ModernAngler> anglers = new EnumMap<>(ModernAngler.Way.class);
    private final Map<ModernAngler.Way, ModernClient> clients = new EnumMap<>(ModernAngler.Way.class);
    private final List<String> problems = new ArrayList<>();

    @Test
    void fishesByHandAndByAutoFish() throws Exception {
        if (!"modern".equals(System.getProperty("live.scenario"))) {
            return;
        }
        ModernServer on = ModernServer.chosen();
        StringBuilder report = new StringBuilder("## Fiskeri på en moderne server (" + on + ")\n\n");
        try (TestServer server = on.in("server-modern-fish")) {
            server.start(null);
            join(server);
            anglers.values().forEach(ModernAngler::start);
            Thread.sleep(SECONDS * 1000L);
            anglers.values().forEach(ModernAngler::stop);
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
            for (ModernAngler.Way way : ModernAngler.Way.values()) {
                judge(v, way, report);
            }
        }
        report.append(problems.isEmpty() ? "\nResultat: OK\n" : "\nResultat: FEJL\n");
        problems.forEach(p -> report.append("- ").append(p).append('\n'));
        Path file = Paths.get(System.getProperty("live.dir"), "live-modern-fish-report" + on.suffix() + ".md");
        Files.write(file, report.toString().getBytes(StandardCharsets.UTF_8));
        System.out.println(report);
        if (!problems.isEmpty()) {
            fail(problems.size() + " problem(s):\n" + String.join("\n", problems));
        }
    }

    private void join(TestServer server) throws Exception {
        int[] from = LiveModernPhaseTest.FROM;
        for (ModernAngler.Way way : ModernAngler.Way.values()) {
            ModernAngler angler = new ModernAngler(way, 1L + way.ordinal());
            anglers.put(way, angler);
            clients.put(way, new ModernClient("127.0.0.1", server.joinPort(), way.name(), angler));
        }
        server.awaitJoined(clients.values());
        server.command("gamerule spawn_mobs false");
        for (ModernAngler.Way way : ModernAngler.Way.values()) {
            int x = from[0] + APART * way.ordinal();
            server.command("forceload add " + (x - 4) + " " + from[2] + " " + (x + 4) + " " + (from[2] + 12));
            server.command("fill " + (x - 4) + " " + (from[1] - 1) + " " + (from[2] + 2) + " " + (x + 4) + " " + (from[1] - 1)
                    + " " + (from[2] + 12) + " water");
            server.command("gamemode survival " + way);
            server.command("item replace entity " + way + " hotbar.0 with fishing_rod");
            server.command("tp " + way + " " + (x + 0.5D) + " " + from[1] + " " + (from[2] + 0.5D) + " 0 25");
        }
        Thread.sleep(2000L);
        for (ModernAngler.Way way : ModernAngler.Way.values()) {
            server.command("enchant " + way + " lure 3"); // fifteen seconds sooner
            server.command("cryon trace " + way); // for whoever reads why the test failed
        }
        Thread.sleep(1000L);
    }

    private void judge(Violations v, ModernAngler.Way way, StringBuilder report) {
        ModernAngler a = anglers.get(way);
        report.append("- ").append(way).append(": ").append(a.bites()).append(" bid, trak ind ").append(a.reeled())
                .append(" gange, ").append(v.byCheck(way.name())).append('\n');
        if (a.bites() < 3) {
            problems.add(way + " had only " + a.bites() + " bites");
        }
        if (way == ModernAngler.Way.HAND) {
            v.of(way.name()).forEach(f -> problems.add("legit client flagged: " + f.line));
            if (a.reeled() > a.bites()) {
                problems.add("the hand reeled in without a bite");
            }
            return;
        }
        String by = way == ModernAngler.Way.SOUND ? "AutoFishA" : "AutoFishB";
        if (v.of(way.name()).stream().noneMatch(f -> f.check.equals(by))) {
            problems.add(way + " should be flagged by " + by + ": " + v.byCheck(way.name()));
        }
    }
}
