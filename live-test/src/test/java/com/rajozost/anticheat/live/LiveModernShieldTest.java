package com.rajozost.anticheat.live;

import com.rajozost.anticheat.live.net.Buf;
import com.rajozost.anticheat.live.net.Connection;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The anti-ESP on a modern server, by what a second client is told of a player who is hurt, healed and under effects:
 * {@code ./gradlew :live-test:test --tests '*LiveModernShieldTest' -Dlive.scenario=modern} (LIVE-TEST.md).
 */
class LiveModernShieldTest {

    private static final String TARGET = "Target";
    private static final int PEARLS = 11;
    /** {@code max_absorption}, {@code max_health} and {@code movement_speed} among 1.21.11's attributes. */
    private static final List<Integer> HIDDEN = Arrays.asList(18, 19, 22);

    @Test
    void othersTellNothing() throws Exception {
        if (!"modern".equals(System.getProperty("live.scenario"))) {
            return;
        }
        ModernServer on = ModernServer.chosen();
        List<String> log = new ArrayList<>();
        Told target = new Told(true);
        Told viewer = new Told(false);
        try (TestServer server = on.in("server-modern-shield")) {
            // The marker of the migration that once turned an old default equipment off.
            server.start("anti-esp:\n  equipment: true\nmigrations:\n  anti-esp-names-on: true\n");
            ModernClient hurt = new ModernClient("127.0.0.1", server.joinPort(), TARGET, target);
            await("the target joins", () -> target.id >= 0);
            Thread.sleep(3000L);
            int[] at = LiveModernPhaseTest.FROM;
            String place = " " + (at[0] + 0.5D) + " " + at[1] + " ";
            server.command("gamemode survival " + TARGET);
            server.command("tp " + TARGET + place + (at[2] + 0.5D));
            server.command("give " + TARGET + " ender_pearl " + PEARLS);
            ModernClient seen = new ModernClient("127.0.0.1", server.joinPort(), "Viewer", viewer);
            await("the viewer joins", () -> viewer.id >= 0);
            Thread.sleep(3000L);
            server.command("tp Viewer" + place + (at[2] + 4.5D));
            await("the viewer sees the target", () -> !viewer.of("health").isEmpty());
            for (int i = 0; i < 20 && !target.lowest(16.0F); i++) {
                server.command("effect give " + TARGET + " instant_damage 1 0");
                Thread.sleep(1500L);
            }
            for (String e : new String[] {"health_boost 1000 4", "speed 1000 2", "absorption 1000 3", "instant_health 1 2",
                    "instant_damage 1 1"}) {
                server.command("effect give " + TARGET + " " + e);
                Thread.sleep(300L);
            }
            await("the target knows of all of it", () -> target.of("health").size() > 2 && target.lowest(16.0F)
                    && !target.of("particles").isEmpty() && target.of("effects").size() > 2);
            Thread.sleep(2000L);
            assertEquals("[20.0]", viewer.of("health").toString());
            assertEquals("[]", viewer.of("absorption").toString());
            assertEquals("[]", viewer.of("particles").toString());
            assertEquals("[]", viewer.of("effects").toString());
            assertTrue(viewer.of("attributes").stream().noneMatch(HIDDEN::contains), viewer::toString);
            assertEquals(1, viewer.healths, "one health, however often the real one changed");
            if (Connection.BOTS == Connection.PROTOCOL_1_21_11) {
                assertTrue(target.of("attributes").containsAll(HIDDEN.subList(1, 3)), target::toString);
                assertEquals("[1]", viewer.of("held").toString());
            }
            server.command("kill " + TARGET);
            await("the target dies for the viewer too", () -> viewer.of("health").contains(0.0F));
            assertEquals("null null", hurt.closed() + " " + seen.closed(), "both could read every packet");
            hurt.disconnect();
            seen.disconnect();
            Thread.sleep(1000L);
            log.addAll(server.output(0));
        } finally {
            System.out.println("Target: " + target + "\nViewer: " + viewer);
        }
        log.removeIf(l -> !LiveModernServerTest.PLUGIN_ERROR.matcher(l).find() && !l.contains("Anti-ESP"));
        assertEquals("[]", log.toString());
    }

    private static void await(String what, BooleanSupplier done) throws InterruptedException {
        for (int i = 0; i < 300 && !done.getAsBoolean(); i++) {
            Thread.sleep(100L);
        }
        assertTrue(done.getAsBoolean(), what);
    }

    /** Stands still and writes down what its client is told of the target: itself, or the one other player. */
    private static final class Told implements ModernClient.Script {

        private static final int ADD_ENTITY = 0x01;
        private static final int LOGIN = 0x30;
        private static final int SET_ENTITY_DATA = 0x61;
        private static final int SET_EQUIPMENT = 0x64;
        private static final int UPDATE_ATTRIBUTES = 0x81;
        private static final int UPDATE_MOB_EFFECT = 0x82;
        /** {@code Player.DATA_PLAYER_ABSORPTION_ID} of the bots' release. */
        private static final int ABSORPTION = Connection.BOTS >= 773 ? 17 : 15;

        private final boolean self;
        volatile int id = -1;
        private int target = -1;
        /** How often a health came. */
        volatile int healths;
        /** Every value of a kind once. */
        private final Map<String, Set<Object>> told = new TreeMap<>();

        Told(boolean self) {
            this.self = self;
        }

        synchronized Set<Object> of(String kind) {
            return new TreeSet<>(told.getOrDefault(kind, new TreeSet<>()));
        }

        boolean lowest(float below) {
            return of("health").stream().anyMatch(h -> (Float) h < below);
        }

        private synchronized void tell(String kind, Object value) {
            told.computeIfAbsent(kind, k -> new TreeSet<>()).add(value);
        }

        @Override
        public synchronized String toString() {
            return told.toString();
        }

        @Override
        public void packet(int packet, Buf in) {
            switch (packet) {
                case LOGIN:
                    id = in.readInt();
                    target = self ? id : -1;
                    break;
                case ADD_ENTITY: {
                    int entity = in.readVarInt();
                    if (!self && in.readUuid().equals(Connection.offlineUuid(TARGET))) {
                        target = entity;
                    }
                    break;
                }
                case SET_ENTITY_DATA:
                    if (in.readVarInt() == target) {
                        data(in);
                    }
                    break;
                case SET_EQUIPMENT:
                    if (Connection.BOTS == Connection.PROTOCOL_1_21_11 && in.readVarInt() == target
                            && (in.readByte() & 0x7F) == 0) {
                        int count = in.readVarInt();
                        if (count > 0) {
                            tell("held", count);
                        }
                    }
                    break;
                case UPDATE_ATTRIBUTES:
                    if (in.readVarInt() == target) {
                        attributes(in);
                    }
                    break;
                case UPDATE_MOB_EFFECT:
                    if (in.readVarInt() == target) {
                        tell("effects", in.readVarInt());
                    }
                    break;
                default:
                    break;
            }
        }

        private void data(Buf in) {
            for (int index = in.readUnsignedByte(); index != 0xFF; index = in.readUnsignedByte()) {
                int type = in.readVarInt();
                Object value;
                if (type == 0) {
                    value = in.readByte();
                } else if (type == 3) {
                    value = in.readFloat();
                } else if (type == 8) {
                    value = in.readBoolean();
                } else if (type == 1 || index == 6 || index == 10 || index == 15) { // a pose, how many particles, a hand
                    value = in.readVarInt();
                } else {
                    return; // nothing that comes after the health when a player appears
                }
                if (index == 9) {
                    healths++;
                    tell("health", value);
                } else if (index == ABSORPTION) {
                    tell("absorption", value);
                } else if (index == 10) {
                    tell("particles", value);
                    if (type != 1 && (Integer) value > 0) {
                        return;
                    }
                }
            }
        }

        private void attributes(Buf in) {
            for (int n = in.readVarInt(); n > 0; n--) {
                tell("attributes", in.readVarInt());
                in.readDouble();
                for (int m = in.readVarInt(); m > 0; m--) {
                    in.readString();
                    in.readDouble();
                    in.readVarInt();
                }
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
