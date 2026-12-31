package com.rajozost.anticheat.live;

import static org.junit.jupiter.api.Assertions.fail;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;

/**
 * XRayA on real modern servers ({@code docs/checks/xray.md}), each with another setting of Paper's own anti-xray: in solid
 * rock a player digs to random spots, and one with an X-ray module to the ores its client has. The player may not be
 * flagged, the other must be, and no client may keep an ore or a hole that is not there. {@code -Dlive.scenario=modern};
 * {@code -Dlive.xray=OFF,HIDE,NOISE,NOISE_AND_AIR,LAYERS}; report {@code live-test/build/live/live-modern-xray-report.md}.
 */
class LiveModernXrayTest {

    private static final int LONGEST_SECONDS = Integer.getInteger("live.xray.seconds", 240);
    private static final String DEEP = "{\"layers\":[{\"block\":\"bedrock\",\"height\":1},{\"block\":\"deepslate\","
            + "\"height\":63},{\"block\":\"stone\",\"height\":64}],\"biome\":\"plains\"}";
    private static final int Y = -30;
    private static final int APART = 120;

    private final List<String> problems = new ArrayList<>();
    private final StringBuilder report = new StringBuilder();

    @Test
    void findsWhoSeesTheOres() throws Exception {
        if (!"modern".equals(System.getProperty("live.scenario"))) {
            return;
        }
        ModernServer on = ModernServer.chosen();
        report.append("## X-ray på en moderne server (").append(on).append(")\n\n");
        ModernStates states;
        try (TestServer server = on.in("server-modern-xray")) {
            server.start(null);
            states = on.states(server, "modern-xray-states");
        }
        List<Thread> runs = new ArrayList<>();
        for (String mode : System.getProperty("live.xray", "OFF,NOISE").split(",")) {
            Thread run = new Thread(() -> {
                try {
                    run(on, AntiXray.valueOf(mode), states);
                } catch (Exception | AssertionError e) {
                    problem(mode + ": " + e);
                }
            }, mode);
            run.start();
            runs.add(run);
        }
        for (Thread run : runs) {
            run.join();
        }
        report.append(problems.isEmpty() ? "\nResultat: OK\n" : "\nResultat: FEJL\n");
        problems.forEach(p -> report.append("- ").append(p).append('\n'));
        Path file = Paths.get(System.getProperty("live.dir"), "live-modern-xray-report" + on.suffix() + ".md");
        Files.write(file, report.toString().getBytes(StandardCharsets.UTF_8));
        System.out.println(report);
        if (!problems.isEmpty()) {
            fail(problems.size() + " problem(s):\n" + String.join("\n", problems));
        }
    }

    private synchronized void problem(String text) {
        problems.add(text);
    }

    private synchronized void say(String text) {
        report.append("- ").append(text).append('\n');
    }

    private void run(ModernServer on, AntiXray mode, ModernStates states) throws Exception {
        try (TestServer server = mode.on(on.in("server-modern-xray-" + mode)).layers(DEEP).jvmArg("-Dlive.spawn.y=64")) {
            server.start(ModernServer.NO_SETBACKS);
            // Made-up ores all around: only those with an open side are worth a look.
            boolean noise = mode != AntiXray.OFF && mode != AntiXray.HIDE;
            List<ModernTunneler> diggers = Arrays.asList(new ModernTunneler(states, false, noise, 1L),
                    new ModernTunneler(states, true, noise, 2L));
            List<ModernClient> clients = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                clients.add(new ModernClient("127.0.0.1", server.joinPort(), i == 0 ? "Hand" : "Xray", diggers.get(i)));
            }
            server.awaitJoined(clients);
            begin(server, clients);
            diggers.forEach(d -> d.on(true));
            Path log = server.dataFolder().resolve("violations.log");
            for (int s = 0; s < LONGEST_SECONDS && flags(log, "Xray").size() < 2; s += 5) {
                Thread.sleep(5000L);
            }
            diggers.forEach(d -> d.on(false));
            // Nobody who cannot mine has places: all of them go.
            server.command("gamemode adventure Hand");
            server.command("gamemode adventure Xray");
            Thread.sleep(2000L);
            judge(mode, clients, diggers, log, server);
            clients.forEach(ModernClient::disconnect);
        }
    }

    private static void begin(TestServer server, List<ModernClient> clients) throws Exception {
        server.command("gamerule block_drops false");
        for (int i = 0; i < clients.size(); i++) {
            String name = clients.get(i).name;
            int x = APART * i;
            server.command("gamemode survival " + name);
            // Fast enough for a player who floats up its shaft, too: a fifth of the speed on the ground.
            server.command("item replace entity " + name + " hotbar.0 with diamond_pickaxe[unbreakable={},enchantments={"
                    + "\"minecraft:efficiency\":5}]");
            server.command("attribute " + name + " minecraft:block_break_speed base set 50");
            server.command("execute positioned " + x + " " + Y + " 0 run forceload add ~-40 ~-40 ~40 ~40");
            Thread.sleep(1500L);
            server.command("fill " + x + " " + Y + " 0 " + x + " " + (Y + 1) + " 0 air");
            server.command("tp " + name + " " + (x + 0.5D) + " " + Y + " 0.5");
        }
        Thread.sleep(4000L);
        server.command("tick rate 100"); // the clients' own ticks stay as long as they are; Cryon's waits are over sooner
    }

    private void judge(AntiXray mode, List<ModernClient> clients, List<ModernTunneler> diggers, Path log, TestServer server)
            throws Exception {
        for (int i = 0; i < 2; i++) {
            ModernTunneler d = diggers.get(i);
            String who = mode + " " + clients.get(i).name;
            if (clients.get(i).closed() != null) {
                problem(server.lost(who, clients.get(i).closed()));
            }
            int left = mode == AntiXray.NOISE_AND_AIR ? 0 : d.leftovers();
            say(who + ": " + d.digs() + " blokke, " + d.oresSeen() + " malme set, " + d.oresReached() + " væk ved ankomst, "
                    + flags(log, clients.get(i).name).size() + " flag, " + left + " rester");
            if (left > 0) {
                problem(who + " still has " + left + " ores or holes");
            }
        }
        flags(log, "Hand").forEach(f -> problem(mode + " player flagged: " + f));
        List<String> caught = flags(log, "Xray");
        if (caught.size() < 2 && mode != AntiXray.NOISE_AND_AIR) {
            problem(mode + " X-ray not confirmed: " + caught);
        }
        caught.forEach(this::say);
        for (String l : server.output(0)) {
            if (LiveModernServerTest.PLUGIN_ERROR.matcher(l).find()) {
                problem(mode + " server log: " + l.trim());
            }
        }
    }

    private static List<String> flags(Path log, String name) throws Exception {
        return Files.exists(log) ? Violations.read(log).of(name).stream().filter(f -> f.check.equals("XRayA"))
                .map(f -> f.line).collect(Collectors.toList()) : new ArrayList<>();
    }
}
