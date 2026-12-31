package com.rajozost.anticheat.live;

import com.rajozost.anticheat.live.net.LagProxy;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.fail;

/**
 * Players with an elytra, rockets and a Riptide trident on a real server ({@link ModernFlyer}): the honest ones are
 * never flagged nor set back, each way to cheat with them is. {@code -Dlive.flight.seconds}, {@code -Dlive.flight.seed}.
 */
class LiveModernFlightTest {

    private static final long SECONDS = Long.getLong("live.flight.seconds", 60L);
    /** The middle of the field. */
    private static final int[] AT = {-200, ModernServer.GROUND, -200};
    private static final int PILLARS = 24;
    private static final int[] TRIDENTS = {1, 2, 3};
    /** Of the ticks an honest one moves in. */
    private static final double MIN_JUDGED = 0.5D;
    private static final int MIN_CHEATED = 5;
    private static final int MIN_FLAGS = 3;
    private static final Pattern JUDGED = Pattern.compile("Session of (\\S+) closed: .*, (\\d+) of \\d+ moves judged");

    private final List<String> problems = new ArrayList<>();
    private final Map<String, ModernFlyer> flyers = new LinkedHashMap<>();
    private final Map<String, Integer> judged = new HashMap<>();

    @Test
    void flyersAndCheaters() throws Exception {
        if (!"modern".equals(System.getProperty("live.scenario"))) {
            return;
        }
        Path dir = Paths.get(System.getProperty("live.dir"));
        ModernServer on = ModernServer.chosen();
        long seed = Long.getLong("live.flight.seed", 1L);
        for (String name : new String[] {"LegitNear", "LegitFar", "LegitNear2", "LegitFar2"}) {
            flyers.put(name, new ModernFlyer(seed + flyers.size(), ModernFlyer.Way.HONEST));
        }
        for (ModernFlyer.Way way : ModernFlyer.Way.values()) {
            if (way != ModernFlyer.Way.HONEST) {
                flyers.put(way.name(), new ModernFlyer(seed + flyers.size(), way));
            }
        }
        StringBuilder report = new StringBuilder("## Elytra, raketter og Riptide på en moderne server (" + on + ")\n\n");
        try (TestServer server = on.in("server-modern-flight")) {
            server.start(null);
            ModernStates names = on.states(server, "modern-flight-states");
            try (LagProxy near = new LagProxy(server.joinPort(), new LagProxy.Profile("near", 25, 10, 0.0D), seed);
                 LagProxy far = new LagProxy(server.joinPort(), new LagProxy.Profile("far", 90, 30, 0.5D), seed + 1)) {
                run(server, names, new LagProxy[] {near, far}, new Random(seed));
            }
            for (Map.Entry<String, ModernFlyer> e : flyers.entrySet()) {
                Files.write(dir.resolve("modern-flight-" + e.getKey() + ".txt"), e.getValue().ticks(), StandardCharsets.UTF_8);
            }
            for (String l : server.output(0)) {
                Matcher m = JUDGED.matcher(l);
                if (m.find()) {
                    judged.put(m.group(1), Integer.parseInt(m.group(2)));
                }
                if (LiveModernServerTest.PLUGIN_ERROR.matcher(l).find() || l.contains("<--[HERE]")) {
                    problems.add("server log: " + l.trim());
                }
            }
            flags(Violations.read(server.dataFolder().resolve("violations.log")), report);
        }
        report.append(problems.isEmpty() ? "\nResultat: OK\n" : "\nResultat: FEJL\n");
        for (String p : problems) {
            report.append("- ").append(p).append('\n');
        }
        Files.write(dir.resolve("live-modern-flight-report" + on.suffix() + ".md"),
                report.toString().getBytes(StandardCharsets.UTF_8));
        System.out.println(report);
        if (!problems.isEmpty()) {
            fail(problems.size() + " problem(s):\n" + String.join("\n", problems));
        }
    }

    private void run(TestServer server, ModernStates states, LagProxy[] links, Random random) throws Exception {
        List<ModernClient> clients = new ArrayList<>();
        for (Map.Entry<String, ModernFlyer> e : flyers.entrySet()) {
            e.getValue().field(states, AT[0], AT[1], AT[2], TRIDENTS[clients.size() / 2 % TRIDENTS.length]);
            server.command("cryon trace " + e.getKey()); // for whoever reads why the test failed
            clients.add(new ModernClient("127.0.0.1", links[clients.size() % links.length].port, e.getKey(), e.getValue()));
        }
        server.awaitJoined(clients);
        server.command("gamerule spawn_mobs false");
        server.command("weather rain 100000");
        server.command("tp @a " + AT[0] + " " + AT[1] + " " + AT[2]);
        Thread.sleep(3000L);
        field(server);
        LiveModernPhaseTest.ready(server, clients, 1.0F);
        for (ModernClient c : clients) {
            wears(server, c.name, true);
            server.command("item replace entity " + c.name + " hotbar.1 with trident[unbreakable={},enchantments={"
                    + "\"minecraft:riptide\":" + TRIDENTS[clients.indexOf(c) / 2 % TRIDENTS.length] + "}]");
            server.command("effect give " + c.name + " minecraft:water_breathing infinite 0 true");
            server.command("tp " + c.name + " " + (AT[0] + random.nextInt(60) - 30) + " " + (AT[1] + 25) + " "
                    + (AT[2] + random.nextInt(60) - 30));
        }
        Thread.sleep(6000L); // until the rain falls at the clients too
        for (ModernFlyer f : flyers.values()) {
            f.rains(true);
            f.moves(true);
        }
        server.command("livekb start 23,31,47 1 0.35 0.4 0.25 " + String.join(" ", flyers.keySet()));
        // For as long again at the most, until the honest ones did all of it too.
        for (long s = 0; s < SECONDS * 4 || s < 2 * SECONDS * 4 && !allFlew(); s++) {
            if (s % 40 == 0) {
                server.command("item replace entity @a hotbar.0 with firework_rocket 64");
            }
            change(server, clients.get((int) (s % clients.size())).name, random);
            Thread.sleep(250L);
        }
        server.command("livekb stop");
        for (ModernFlyer f : flyers.values()) {
            f.moves(false);
        }
        Thread.sleep(3000L);
        for (ModernClient c : clients) {
            setBacks(server, c.name);
            if (c.closed() != null) {
                problems.add(server.lost(c.name, c.closed()));
            }
            c.disconnect();
        }
        Thread.sleep(1000L);
    }

    private static void wears(TestServer server, String name, boolean elytra) throws Exception {
        server.command("item replace entity " + name + " armor.chest with "
                + (elytra && !name.equals("BARE") ? "elytra[unbreakable={}]" : "air"));
    }

    /** What a server does to one player that flies. */
    private static void change(TestServer server, String name, Random random) throws Exception {
        int what = random.nextInt(16);
        if (what == 0) {
            server.command("execute as " + name + " at @s run tp @s ~ ~0.75 ~"); // relative: it keeps its motion
        } else if (what == 1) {
            server.command("tp " + name + " " + (AT[0] + random.nextInt(60) - 30) + " " + (AT[1] + 25) + " "
                    + (AT[2] + random.nextInt(60) - 30));
        } else if (what == 2) {
            server.command("effect give " + name + " minecraft:slow_falling 3 0 true");
        } else if (what == 3) {
            server.command("effect give " + name + " minecraft:levitation 1 1 true"); // which ends a glide
        } else if (what == 4) {
            wears(server, name, false);
            Thread.sleep(500L);
            wears(server, name, true);
        } else if (what == 5) {
            server.command("effect give " + name + " minecraft:speed 5 1 true");
        } else if (what == 6) {
            server.command("execute at " + name + " run summon minecraft:" + (ModernServer.chosen().hasGearAttributes()
                    ? "wind_charge ~0.4 ~0.3 ~ {Motion:[0.0,-1.0,0.0]}"
                    : "creeper ~0.4 ~0.3 ~ {ignited:1b,Fuse:0s,ExplosionRadius:1b}"));
        }
    }

    /** Pillars to fly into, a pool and a floor of slime to land in, on the ground of the flat world. */
    private static void field(TestServer server) throws Exception {
        Random random = new Random(7L);
        for (int i = 0; i < PILLARS; i++) {
            int x = AT[0] + random.nextInt(70) - 35;
            int z = AT[2] + random.nextInt(70) - 35;
            int wide = random.nextInt(4);
            fill(server, x, z, x + wide, z + wide, AT[1], AT[1] + 4 + random.nextInt(24), i % 4 == 0 ? "glass" : "stone");
        }
        fill(server, AT[0] - 10, AT[2] - 10, AT[0] + 2, AT[2] + 2, AT[1] - 3, AT[1] - 1, "water");
        fill(server, AT[0] + 8, AT[2] + 8, AT[0] + 16, AT[2] + 16, AT[1] - 1, AT[1] - 1, "slime_block");
        Thread.sleep(2000L);
    }

    private static void fill(TestServer server, int x, int z, int x2, int z2, int y, int y2, String block) throws Exception {
        server.command("fill " + x + " " + y + " " + z + " " + x2 + " " + y2 + " " + z2 + " minecraft:" + block + " strict");
    }

    /** The server puts who flies as no client can back, and no one else. */
    private void setBacks(TestServer server, String name) throws Exception {
        int setbacks = ModernServer.setBacks(server, name);
        if (setbacks > 0 == name.startsWith("Legit")) {
            problems.add(name + " was set back " + setbacks + " times");
        }
    }

    private boolean allFlew() {
        return flyers.entrySet().stream().allMatch(e -> !e.getKey().startsWith("Legit") || flew(e.getValue()));
    }

    private static boolean flew(ModernFlyer f) {
        return f.glided() >= 5 && f.thrown() >= 3 && f.carried() >= 5;
    }

    private void flags(Violations v, StringBuilder report) {
        for (Map.Entry<String, ModernFlyer> e : flyers.entrySet()) {
            String name = e.getKey();
            ModernFlyer f = e.getValue();
            Map<String, Integer> seen = v.byCheck(name);
            int moves = judged.getOrDefault(name, 0);
            report.append("- ").append(name).append(": ").append(f.walked()).append(" ticks i bevægelse (").append(moves)
                    .append(" bedømt, ").append(f.unsure()).append(" usikre), ").append(f.flown()).append(", ")
                    .append(f.cheated()).append(" ticks snydt: ").append(seen).append('\n');
            if (name.startsWith("Legit")) {
                if (moves < f.walked() * MIN_JUDGED || !flew(f)) {
                    problems.add(name + " was judged in " + moves + " of " + f.walked() + " ticks: " + f.flown());
                }
                for (Violations.Entry flag : v.of(name)) {
                    problems.add("legit client flagged: " + flag.line);
                }
            } else {
                int flags = seen.values().stream().mapToInt(Integer::intValue).sum();
                if (f.cheated() < MIN_CHEATED || flags < MIN_FLAGS) {
                    problems.add(name + " cheated " + f.cheated() + " ticks, flagged " + flags);
                }
            }
        }
    }
}
