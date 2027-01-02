package com.rajozost.anticheat.live;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.live.net.Buf;
import com.rajozost.anticheat.live.net.Connection;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;

/**
 * Anti-ESP's {@code behind-walls: all} for the server's own clients: what one is told of a player in a closed room, which
 * opens and closes. {@code -Dlive.scenario=modern} (LIVE-TEST.md). For 1.8 clients there: {@link LiveBehindWallsTest}.
 */
class LiveModernBehindWallsTest {

    private static final String TARGET = "Target";

    @Test
    void behindWalls() throws Exception {
        if (!"modern".equals(System.getProperty("live.scenario"))) {
            return;
        }
        List<String> log = new ArrayList<>();
        Told viewer = new Told();
        int[] at = LiveModernPhaseTest.FROM;
        int x = at[0];
        int y = at[1];
        int z = at[2];
        String room = "fill " + (x - 2) + " " + y + " " + (z - 2) + " " + (x + 2) + " " + (y + 4) + " " + (z + 2);
        String inside = "fill " + (x - 1) + " " + y + " " + (z - 1) + " " + (x + 1) + " " + (y + 3) + " " + (z + 1) + " air";
        String door = "fill " + (x + 2) + " " + y + " " + (z - 1) + " " + (x + 2) + " " + (y + 3) + " " + (z + 1);
        try (TestServer server = ModernServer.chosen().in("server-modern-behindwalls")) {
            server.start("anti-esp:\n  behind-walls: all\n");
            ModernClient target = new ModernClient("127.0.0.1", server.joinPort(), TARGET, new Told());
            await("the target joins", () -> target.ticks() > 20, viewer);
            server.command("gamemode survival @a");
            server.command("tp " + TARGET + " " + (x + 0.5D) + " " + y + " " + (z + 0.5D));
            Thread.sleep(1500L);
            server.command(room + " stone");
            server.command(inside);
            ModernClient seeing = new ModernClient("127.0.0.1", server.joinPort(), "Viewer", viewer);
            await("the viewer joins", () -> seeing.ticks() > 20, viewer);
            server.command("gamemode survival Viewer");
            server.command("tp Viewer " + (x + 10.5D) + " " + y + " " + (z + 0.5D));
            Thread.sleep(2000L);
            assertTrue(!viewer.has, () -> "behind the wall: " + viewer);
            server.command("tp " + TARGET + " " + (x + 0.9D) + " " + y + " " + (z + 0.2D));
            Thread.sleep(500L);
            server.command(door + " glass");
            await("seen through glass", () -> viewer.has, viewer);
            assertEquals(x + 0.9D, viewer.x, 1.0e-9D);
            assertEquals(z + 0.2D, viewer.z, 1.0e-9D);
            server.command(door + " stone");
            await("the opening is closed", () -> !viewer.has, viewer);
            int before = viewer.aboutHidden;
            server.command("tp " + TARGET + " " + (x + 0.5D) + " " + y + " " + (z + 0.5D));
            Thread.sleep(1000L);
            assertEquals(before, viewer.aboutHidden, "packets about a player the client does not have");
            server.command("tp " + TARGET + " " + (x + 5.5D) + " " + y + " " + (z + 0.5D));
            await("in the open", () -> viewer.has, viewer);
            assertEquals("null null", target.closed() + " " + seeing.closed(), "both could read every packet");
            target.disconnect();
            await("it leaves", () -> !viewer.has, viewer);
            seeing.disconnect();
            Thread.sleep(500L);
            log.addAll(server.output(0));
        }
        log.removeIf(l -> !LiveModernServerTest.PLUGIN_ERROR.matcher(l).find() && !l.contains("behind walls"));
        assertEquals("[]", log.toString());
    }

    private static void await(String what, BooleanSupplier done, Told viewer) throws InterruptedException {
        for (int i = 0; i < 150 && !done.getAsBoolean(); i++) {
            Thread.sleep(100L);
        }
        assertTrue(done.getAsBoolean(), () -> what + ": " + viewer);
        System.out.println("Behind walls: " + what);
    }

    /** Stands still and writes down what its client is told of the target. */
    private static final class Told implements ModernClient.Script {

        private static final int ADD_ENTITY = 0x01;
        private static final int REMOVE_ENTITIES = 0x4B;
        /** What moves, turns, dresses or describes an entity: its id comes first. */
        private static final List<Integer> ABOUT = Arrays.asList(0x23, 0x33, 0x34, 0x36, 0x61, 0x64, 0x81, 0x82);

        private int id = -1;
        volatile boolean has;
        volatile double x;
        volatile double z;
        /** Packets that name it while the client does not have it. */
        volatile int aboutHidden;

        @Override
        public String toString() {
            return "id " + id + (has ? " there at " + x + " " + z : " gone");
        }

        @Override
        public void packet(int packet, Buf in) {
            if (packet == ADD_ENTITY) {
                int entity = in.readVarInt();
                if (in.readUuid().equals(Connection.offlineUuid(TARGET))) {
                    id = entity;
                    in.readVarInt();
                    x = in.readDouble();
                    in.readDouble();
                    z = in.readDouble();
                    has = true;
                }
            } else if (packet == REMOVE_ENTITIES) {
                for (int n = in.readVarInt(); n > 0; n--) {
                    if (in.readVarInt() == id) {
                        aboutHidden += has ? 0 : 1;
                        has = false;
                    }
                }
            } else if (ABOUT.contains(packet) && id != -1 && in.readVarInt() == id) {
                aboutHidden += has ? 0 : 1;
            }
        }

        @Override
        public void tick(int tick, Connection out) {
        }

        @Override
        public float yaw(int tick, float now) {
            return now;
        }
    }
}
