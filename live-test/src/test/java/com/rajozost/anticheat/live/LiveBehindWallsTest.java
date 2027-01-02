package com.rajozost.anticheat.live;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.live.net.Buf;
import com.rajozost.anticheat.live.net.Connection;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;

/**
 * Anti-ESP's {@code behind-walls} on a real server (docs/checks/anti-esp.md): a player in a closed stone room, and a
 * client outside that writes down every packet about it. {@code -Dlive.scenario=behindwalls}.
 */
class LiveBehindWallsTest {

    private static final String TARGET = "Target";

    @Test
    void behindWalls() throws Exception {
        if (!"behindwalls".equals(System.getProperty("live.scenario"))) {
            return;
        }
        try (TestServer server = ModernServer.forOldClients("server-behindwalls")) {
            server.helper(Paths.get(System.getProperty("live.helper")));
            server.start(null);
            Walk walk = new Walk();
            Bot target = new Bot(TARGET, 11L, walk);
            join(server, target, 300.5);
            server.command("fill 297 3 297 303 9 303 stone");
            server.command("fill 298 4 298 302 8 302 air");
            server.command("give " + TARGET + " iron_sword 1");
            server.command("give " + TARGET + " fishing_rod 1");
            Watcher viewer = new Watcher();
            join(server, viewer, 312.5);

            await("a standing player is sent", () -> viewer.sees(target), viewer);
            walk.sneak = true;
            await("a sneaking one is taken away", () -> !viewer.has(), viewer);
            Thread.sleep(500);
            assertNothingSaid(viewer, walk);

            // It has moved by the time it stands up: the client has to have it at the very place.
            walk.sneak = false;
            await("standing up brings it back", () -> viewer.sees(target), viewer);
            assertTrue(viewer.swords > 1, "its sword is sent again");
            assertMovesAlong(viewer, target, walk);

            walk.sneak = true;
            await("hidden again", () -> !viewer.has(), viewer);
            server.command("fill 303 4 298 303 8 302 air");
            await("seen through the opening", () -> viewer.sees(target), viewer);
            assertMovesAlong(viewer, target, walk);
            server.command("fill 303 4 298 303 8 302 stone");
            await("the opening is closed", () -> !viewer.has(), viewer);

            // Its client has the line of a hidden player only if the player comes first.
            walk.rod = true;
            Thread.sleep(200);
            walk.cast = true;
            await("its hook is out", () -> viewer.sees(target) && viewer.hooks == 1, viewer);
            walk.cast = true;
            await("the hook is back", () -> !viewer.has(), viewer);

            // The client opens the wall it digs a trip before the server does.
            server.command("tp Viewer 304.5 4 300.5 90 0");
            Thread.sleep(1000);
            assertTrue(!viewer.has());
            viewer.dig = true;
            await("its client may open the wall", () -> viewer.sees(target), viewer);
            viewer.dig = false;
            await("it let go", () -> !viewer.has(), viewer);
            server.command("tp Viewer 312.5 4 300.5 0 0");

            set(server, "off");
            await("off: everybody is sent", () -> viewer.sees(target), viewer);
            set(server, "all");
            walk.sneak = false;
            await("all: a standing one is hidden", () -> !viewer.has(), viewer);
            Thread.sleep(500);
            assertNothingSaid(viewer, walk);

            // The server's own way of taking it away and sending it again.
            server.command("tp Viewer 900.5 4 300.5");
            Thread.sleep(3000);
            assertTrue(!viewer.has());
            server.command("tp Viewer 312.5 4 300.5");
            Thread.sleep(3000);
            assertTrue(!viewer.has(), "hidden from the first packet on");
            int spawns = viewer.spawns;
            server.command("tp " + TARGET + " 308.5 4 300.5");
            await("in the open", () -> viewer.sees(target), viewer);
            assertEquals(spawns + 1, viewer.spawns);

            if (!ModernServer.OLD_CLIENTS) { // ViaVersion does not take a /reload
                // Players who are online over a /reload are not judged until they join again.
                server.command("tp " + TARGET + " 300.5 4 300.5");
                await("back in the room", () -> !viewer.has(), viewer);
                server.command("reload");
                await("a stopping plugin sends everybody", () -> viewer.sees(target), viewer);
            }

            target.disconnect();
            await("it leaves", () -> !viewer.has(), viewer);
            viewer.disconnect();
            server.close();
            List<String> log = server.output(0);
            List<String> errors = LiveServerTest.pluginErrors(log);
            assertTrue(errors.isEmpty(), () -> String.join("\n", errors));
            Violations flags = Violations.read(server.dataFolder().resolve("violations.log"));
            assertTrue(flags.of(TARGET).isEmpty() && flags.of("Viewer").isEmpty(),
                    () -> flags.byCheck(TARGET) + " " + flags.byCheck("Viewer"));
        }
    }

    private static void assertNothingSaid(Watcher viewer, Walk walk) throws InterruptedException {
        int before = viewer.aboutHidden;
        walk.forward = 1;
        Thread.sleep(1500);
        walk.forward = 0;
        Thread.sleep(500);
        assertEquals(before, viewer.aboutHidden, "packets about a player the client does not have");
    }

    /** Ends where the server has it, after moves told relative to the place it appeared at. */
    private static void assertMovesAlong(Watcher viewer, Bot target, Walk walk) throws InterruptedException {
        for (int way : new int[] {-1, 1}) {
            walk.forward = way;
            Thread.sleep(700);
            walk.forward = 0;
            await("moves along", () -> viewer.sees(target), viewer);
        }
    }

    private static void set(TestServer server, String value) throws Exception {
        Path config = server.dataFolder().resolve("config.yml");
        String text = new String(Files.readAllBytes(config), StandardCharsets.UTF_8);
        String changed = text.replaceAll("(?m)^(\\s+behind-walls:).*$", "$1 '" + value + "'");
        assertTrue(!changed.equals(text), "the setting is in the config");
        Files.write(config, changed.getBytes(StandardCharsets.UTF_8));
        server.command("cryon reload");
    }

    private static void join(TestServer server, Bot bot, double x) throws Exception {
        bot.go = true;
        bot.connect("127.0.0.1", server.port);
        await(bot.name + " joins", () -> bot.spawned, bot);
        server.command("tp " + bot.name + " " + x + " 4 300.5 0 0");
        Thread.sleep(2000);
    }

    private static void await(String what, BooleanSupplier done, Bot about) throws InterruptedException {
        for (int i = 0; i < 100 && !done.getAsBoolean(); i++) {
            Thread.sleep(100);
        }
        assertTrue(done.getAsBoolean(), () -> what + ": " + about);
        System.out.println("Behind walls: " + what);
    }

    /** Stands still, sneaks and walks as told. */
    private static final class Walk implements Bot.Script {
        volatile boolean sneak;
        volatile int forward;
        /** Uses the rod once: throws the hook or takes it back. */
        volatile boolean cast;
        volatile boolean rod;

        @Override
        public void tick(Bot b) {
            b.selectSlot(rod ? 1 : 0);
            if (cast) {
                b.send(0x08, new Buf().writeLong(-1L).writeByte(255).writeItem(346, 1, 0).writeByte(0).writeByte(0)
                        .writeByte(0));
                cast = false;
            }
            b.sneakKey = sneak;
            b.forward = forward;
        }
    }

    private static final class Watcher extends Bot {
        private volatile int id = -1;
        private volatile boolean has;
        private volatile RemotePlayer shown;
        volatile int spawns;
        volatile int swords;
        /** Fishing hooks it was sent while it had their owner. */
        volatile int hooks;
        /** The attack key, down on the wall before it: it never lasts until the block breaks. */
        volatile boolean dig;
        private boolean digs;
        /** Packets that name it while the client does not have it. */
        volatile int aboutHidden;

        Watcher() {
            super("Viewer", 22L, b -> ((Watcher) b).look());
        }

        /** The bot's thread. Not by name: the anti-ESP gives everyone the same. */
        private void look() {
            if (dig != digs) {
                digs = dig;
                assertTrue(dig(dig), "a block under the crosshair");
            }
            shown = players().stream().filter(r -> r.entityId == id).findFirst().orElse(null);
        }

        @Override
        public String toString() {
            RemotePlayer r = shown;
            return "id " + id + (has ? " there" : " gone") + ", spawns " + spawns + ", shown at "
                    + (r == null ? null : r.serverX / 32.0D + " " + r.serverY / 32.0D + " " + r.serverZ / 32.0D);
        }

        boolean has() {
            return has;
        }

        /** Has it, less than a rounding of 1/32 block from where it is. */
        boolean sees(Bot target) {
            RemotePlayer r = has ? shown : null;
            return r != null && Math.abs(r.serverX / 32.0D - target.p.x) < 0.05D
                    && Math.abs(r.serverY / 32.0D - target.p.y) < 0.05D && Math.abs(r.serverZ / 32.0D - target.p.z) < 0.05D;
        }

        @Override
        protected void receive(int packet, Buf in) {
            read(packet, Buf.wrap(in.toArray(), 0, in.readable()));
            super.receive(packet, in);
        }

        private void read(int packet, Buf in) {
            if (packet == 0x0C) {
                int spawned = in.readVarInt();
                if (in.readUuid().equals(Connection.offlineUuid(TARGET))) { // the plugin's traps are players too
                    id = spawned;
                    has = true;
                    spawns++;
                }
            } else if (packet == 0x0E) {
                in.readVarInt();
                hooks += in.readByte() == 90 && has ? 1 : 0;
            } else if (packet == 0x13) {
                for (int n = in.readVarInt(); n > 0; n--) {
                    if (in.readVarInt() == id) {
                        aboutHidden += has ? 0 : 1;
                        has = false;
                    }
                }
            } else if (packet == 0x04 || packet == 0x0B || packet == 0x12 || packet >= 0x14 && packet <= 0x1E) {
                int about = packet == 0x1A || packet == 0x1B ? in.readInt() : in.readVarInt();
                if (about == id) {
                    aboutHidden += has ? 0 : 1;
                    swords += packet == 0x04 && in.readShort() == 0 && in.readItem()[0] == 267 ? 1 : 0;
                }
            }
        }
    }
}
