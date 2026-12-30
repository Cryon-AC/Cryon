package com.rajozost.anticheat.live;

import static org.junit.jupiter.api.Assertions.fail;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;

import org.junit.jupiter.api.Test;

/**
 * AntiFireball on a real modern server ({@code docs/checks/antifireball.md}): fireballs fly past a hand that hits them
 * under its crosshair and two modules ({@link ModernPuncher}), as a ghast shoots them. The hand may not be flagged; the
 * module that hits what is near is AntiFireballA's, the one that hits small ones AntiFireballB's. {@code
 * -Dlive.scenario=modern}; report {@code live-test/build/live/live-modern-fireball-report.md}.
 */
class LiveModernFireballTest {

    /** Fireballs past each, every one small in this many. */
    private static final int BALLS = Integer.getInteger("live.fireballs", 45);
    private static final int SMALL = 4;
    /** Farther than a client is shown a fireball (4 chunks). */
    private static final int APART = 96;

    private final Map<ModernPuncher.Way, ModernPuncher> punchers = new EnumMap<>(ModernPuncher.Way.class);
    private final Map<ModernPuncher.Way, ModernClient> clients = new EnumMap<>(ModernPuncher.Way.class);
    private final List<String> problems = new ArrayList<>();
    private final Random random = new Random(7L);

    @Test
    void fireballsByHandAndByAntiFireball() throws Exception {
        if (!"modern".equals(System.getProperty("live.scenario"))) {
            return;
        }
        ModernServer on = ModernServer.chosen();
        StringBuilder report = new StringBuilder("## Ildkugler på en moderne server (" + on + ")\n\n");
        try (TestServer server = on.in("server-modern-fireball")) {
            server.start(null);
            join(server);
            for (int ball = 0; ball < BALLS; ball++) {
                for (ModernPuncher.Way way : ModernPuncher.Way.values()) {
                    shoot(server, x(way) + 0.5D, ball % SMALL == SMALL - 1, on.compareTo(ModernServer.V1_21_1) >= 0);
                }
                Thread.sleep(2000L + random.nextInt(500));
                server.command("kill @e[type=fireball]");
                server.command("kill @e[type=small_fireball]");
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
            for (ModernPuncher.Way way : ModernPuncher.Way.values()) {
                judge(v, way, report);
            }
        }
        report.append(problems.isEmpty() ? "\nResultat: OK\n" : "\nResultat: FEJL\n");
        problems.forEach(p -> report.append("- ").append(p).append('\n'));
        Path file = Paths.get(System.getProperty("live.dir"), "live-modern-fireball-report" + on.suffix() + ".md");
        Files.write(file, report.toString().getBytes(StandardCharsets.UTF_8));
        System.out.println(report);
        if (!problems.isEmpty()) {
            fail(problems.size() + " problem(s):\n" + String.join("\n", problems));
        }
    }

    private static int x(ModernPuncher.Way way) {
        return LiveModernPhaseTest.FROM[0] + APART * way.ordinal();
    }

    private void join(TestServer server) throws Exception {
        int[] from = LiveModernPhaseTest.FROM;
        for (ModernPuncher.Way way : ModernPuncher.Way.values()) {
            ModernPuncher puncher = new ModernPuncher(way, 1L + way.ordinal());
            punchers.put(way, puncher);
            clients.put(way, new ModernClient("127.0.0.1", server.joinPort(), way.name(), puncher));
        }
        server.awaitJoined(clients.values());
        for (String rule : new String[] {"spawn_mobs", "doMobSpawning", "mob_griefing", "mobGriefing"}) {
            server.command("gamerule " + rule + " false");
        }
        for (ModernPuncher.Way way : ModernPuncher.Way.values()) {
            server.command("gamemode survival " + way);
            server.command("tp " + way + " " + (x(way) + 0.5D) + " " + from[1] + " " + (from[2] + 0.5D) + " 0 0");
        }
        Thread.sleep(3000L);
        for (ModernPuncher.Way way : ModernPuncher.Way.values()) {
            server.command("cryon trace " + way); // for whoever reads why the test failed
        }
        Thread.sleep(1000L);
    }

    /** From up in front of the player to a point beside its head, near enough to hit and too far to be hit by. */
    private void shoot(TestServer server, double x, boolean small, boolean speeds) throws Exception {
        double angle = Math.toRadians(-50.0D + random.nextInt(100));
        double far = 14.0D + random.nextInt(12);
        double side = (random.nextBoolean() ? 1.0D : -1.0D) * (1.8D + random.nextDouble() * 0.6D);
        double eyeY = LiveModernPhaseTest.FROM[1] + 1.62D;
        double eyeZ = LiveModernPhaseTest.FROM[2] + 0.5D;
        double[] to = {x + side * Math.cos(angle), eyeY + random.nextDouble() * 0.5D, eyeZ + side * Math.sin(angle)};
        double[] at = {x - far * Math.sin(angle), eyeY + 3.0D + random.nextInt(4), eyeZ + far * Math.cos(angle)};
        double[] by = {to[0] - at[0], to[1] - at[1], to[2] - at[2]};
        double length = Math.sqrt(by[0] * by[0] + by[1] * by[1] + by[2] * by[2]);
        String direction = String.format(Locale.ROOT, "[%.6fd,%.6fd,%.6fd]", by[0] / length * 0.1D,
                by[1] / length * 0.1D, by[2] / length * 0.1D);
        server.command(String.format(Locale.ROOT, "summon %s %.4f %.4f %.4f {%s,ExplosionPower:0b}",
                small ? "small_fireball" : "fireball", at[0], at[1], at[2],
                speeds ? "Motion:" + direction + ",acceleration_power:0.1d" : "power:" + direction));
    }

    private void judge(Violations v, ModernPuncher.Way way, StringBuilder report) {
        int hits = punchers.get(way).hits();
        report.append("- ").append(way).append(": ramte ").append(hits).append(" af ").append(BALLS).append(", ")
                .append(v.byCheck(way.name())).append('\n');
        if (hits < BALLS / 3) {
            problems.add(way + " hit only " + hits);
        }
        if (way == ModernPuncher.Way.PUNCHER) {
            v.of(way.name()).forEach(f -> problems.add("legit client flagged: " + f.line));
            return;
        }
        String by = way == ModernPuncher.Way.BALLAURA ? "AntiFireballA" : "AntiFireballB";
        if (v.of(way.name()).stream().noneMatch(f -> f.check.equals(by))) {
            problems.add(way + " should be flagged by " + by + ": " + v.byCheck(way.name()));
        }
    }
}
