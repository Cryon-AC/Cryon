package com.rajozost.anticheat.live;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.live.net.Buf;
import com.rajozost.anticheat.live.script.Archer;
import com.rajozost.anticheat.live.script.Dummy;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * The arrow path blocker on a real server: two archers shoot at each other. Each client has the cube while it draws, never
 * within reach, never in the way of an arrow, which would bounce off it, and none in watch-only mode; nobody flags.
 * {@code -Dlive.scenario=arrowpath}.
 */
class LiveArrowPathTest {

    private static final int WATCH_SECONDS = 8;
    private static final int SECONDS = 40;
    /** It lets the arrows that were in the air before it was on land first. */
    private static final int START_SECONDS = 4;
    private static final int ARROW = 60;
    private static final int MAGMA_CUBE = 62;

    /** Reads what the client is told of cubes and arrows, in the order of the wire. */
    private static final class Watcher extends Bot {
        final Archer archer;
        volatile int cubes;
        volatile int ownArrows;
        volatile int bounced;
        volatile int drawnTicks;
        volatile int coveredTicks;
        volatile double nearest = Double.MAX_VALUE;
        private final List<double[]> arrows = new ArrayList<>();
        private int cube = -1;
        private double x;
        private double y;
        private double z;

        Watcher(String name, long seed) {
            this(name, seed, new Archer());
        }

        private Watcher(String name, long seed, Archer archer) {
            super(name, seed, archer);
            this.archer = archer;
        }

        @Override
        protected void handle(int id, Buf in) {
            Buf copy = Buf.wrap(in.array(), in.readerIndex(), in.readable());
            if (id == 0x0E) {
                copy.readVarInt();
                if (copy.readByte() == ARROW) {
                    double[] arrow = {copy.readInt() / 32.0D, copy.readInt() / 32.0D, copy.readInt() / 32.0D, 0, 0, 0};
                    copy.skip(2);
                    ownArrows += copy.readInt() == entityId ? 1 : 0;
                    for (int i = 3; i < 6; i++) {
                        arrow[i] = copy.readShort() / 8000.0D; // no shooter here is entity 0, whose arrows have none
                    }
                    arrows.add(arrow);
                }
            } else if (id == 0x0F) {
                int entity = copy.readVarInt();
                if (copy.readUnsignedByte() == MAGMA_CUBE) {
                    cube = entity;
                    cubes++;
                    x = copy.readInt() / 32.0D;
                    y = copy.readInt() / 32.0D;
                    z = copy.readInt() / 32.0D;
                }
            } else if (id == 0x13) {
                for (int n = copy.readVarInt(); n > 0; n--) {
                    cube = copy.readVarInt() == cube ? -1 : cube;
                }
            }
            super.handle(id, in);
        }

        @Override
        protected void afterTick() {
            super.afterTick();
            arrows.removeIf(this::fly);
            if (archer.drawing) {
                drawnTicks++;
                coveredTicks += cube >= 0 ? 1 : 0;
            }
            if (cube >= 0) {
                double dx = Math.max(0.0D, Math.abs(x - p.x) - 2.04D);
                double dz = Math.max(0.0D, Math.abs(z - p.z) - 2.04D);
                double eye = p.y + eyeHeight();
                double dy = Math.max(0.0D, Math.max(y - eye, eye - y - 4.08D));
                nearest = Math.min(nearest, Math.sqrt(dx * dx + dy * dy + dz * dz));
            }
        }

        /** One tick of an arrow, as the client flies it; true if it is done with. */
        private boolean fly(double[] a) {
            for (int i = 0; i < 20; i++) {
                if (cube >= 0 && Math.abs(a[0] - x) < 2.34D && Math.abs(a[2] - z) < 2.34D && a[1] > y - 0.3D
                        && a[1] < y + 4.38D) {
                    bounced++;
                    return true;
                }
                a[0] += a[3] / 20.0D;
                a[1] += a[4] / 20.0D;
                a[2] += a[5] / 20.0D;
            }
            a[3] *= 0.99D;
            a[4] = a[4] * 0.99D - 0.05D;
            a[5] *= 0.99D;
            return a[1] < 4.0D; // the floor
        }

        @Override
        public String toString() {
            return name + ": " + archer.shots + " shots, " + ownArrows + " own arrows, " + cubes + " cubes, " + coveredTicks
                    + " of " + drawnTicks + " drawn ticks, nearest " + nearest + ", arrows it turned back " + bounced;
        }
    }

    @Test
    void arrowPath() throws Exception {
        if (!"arrowpath".equals(System.getProperty("live.scenario"))) {
            return;
        }
        Path dir = Paths.get(System.getProperty("live.dir"));
        Path cache = Paths.get(System.getProperty("live.cache", dir.resolve("cache").toString()));
        Path java = Paths.get(System.getProperty("live.java",
                Paths.get(System.getProperty("java.home"), "bin", "java").toString()));
        List<Watcher> bots = Arrays.asList(new Watcher("ArcherOne", 1L), new Watcher("ArcherTwo", 2L));
        // Its game stands still now and then: arrow and cube reach it at once, the arrow not yet flown.
        bots.get(1).hitchPerSecond = 1.0D;
        bots.get(1).hitchMaxMs = 500;
        Bot bystander = new Bot("Bystander", 3L, new Dummy());
        try (TestServer server = new TestServer(dir.resolve("server-arrowpath"), cache, java,
                Paths.get(System.getProperty("live.plugin")))) {
            server.start("watch-only: true\narrow-path-blocker:\n  enabled: true\n");
            bystander.go = false;
            bystander.connect("127.0.0.1", server.port);
            await("entity 0 joins", () -> bystander.spawned);
            for (Watcher bot : bots) {
                bot.go = false;
                bot.connect("127.0.0.1", server.port);
                await(bot.name + " joins", () -> bot.spawned);
                server.command("effect " + bot.name + " resistance 1000000 255 true");
                // Each shot wears the bow: its new stack, read late, ends the next draw, and the held button draws again.
                server.command("give " + bot.name + " bow 1 0 {ench:[{id:51,lvl:1}]}");
                server.command("give " + bot.name + " arrow 64");
                server.command("cryon trace " + bot.name); // for whoever reads why the test failed
            }
            server.command("tp ArcherOne 0.5 4 0.5 0 0");
            server.command("tp ArcherTwo 0.5 4 22.5 180 0");
            Thread.sleep(1_000);
            bots.forEach(b -> b.go = true);
            Thread.sleep(WATCH_SECONDS * 1000L);
            for (Watcher bot : bots) {
                assertTrue(bot.ownArrows > 0, bot + " in watch-only mode");
                assertEquals(0, bot.cubes, bot + " in watch-only mode");
            }
            server.command("cryon watch off");
            Thread.sleep(START_SECONDS * 1000L);
            for (Watcher bot : bots) {
                bot.drawnTicks = 0;
                bot.coveredTicks = 0;
            }
            Thread.sleep(SECONDS * 1000L);
            bots.forEach(b -> b.go = false);
            Thread.sleep(1_500);
            bots.forEach(Bot::disconnect);
            bystander.disconnect();
            server.close();

            bots.forEach(System.out::println);
            Violations log = Violations.read(server.dataFolder().resolve("violations.log"));
            for (Watcher bot : bots) {
                assertTrue(bot.coveredTicks > bot.drawnTicks * (bot.hitchPerSecond > 0.0D ? 0.25D : 0.4D), bot.toString());
                assertEquals(0, bot.bounced, bot.toString());
                assertTrue(bot.nearest > 4.6D, bot.toString());
                assertTrue(bot.ownArrows >= bot.archer.shots - 2, bot.toString());
                List<String> flags = log.of(bot.name).stream().filter(e -> !e.check.equals("ClientE")).map(e -> e.line)
                        .collect(Collectors.toList());
                assertTrue(flags.isEmpty(), "a legit player: " + flags);
            }
            List<String> errors = LiveServerTest.pluginErrors(server.output(0));
            assertTrue(errors.isEmpty(), () -> String.join("\n", errors));
        }
    }

    private static void await(String what, BooleanSupplier done) throws InterruptedException {
        for (int i = 0; i < 300 && !done.getAsBoolean(); i++) {
            Thread.sleep(100);
        }
        assertTrue(done.getAsBoolean(), what);
    }
}
