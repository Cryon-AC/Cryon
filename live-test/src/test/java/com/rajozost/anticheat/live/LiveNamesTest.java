package com.rajozost.anticheat.live;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.live.net.Buf;
import com.rajozost.anticheat.live.script.Dummy;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * Anti-ESP's made-up names on a real server (docs/checks/anti-esp.md): ranks, a number in the tab list and the health below
 * the names look to a client as they do without them, while no profile, team or health of a player's tells anything.
 * {@code -Dlive.scenario=names}.
 */
class LiveNamesTest {

    private static final String VIEWER = "Mason";

    @Test
    void names() throws Exception {
        if (!"names".equals(System.getProperty("live.scenario"))) {
            return;
        }
        try (TestServer server = ModernServer.forOldClients("server-names")) {
            server.helper(Paths.get(System.getProperty("live.helper")));
            server.start("anti-esp:\n  names: true\nmigrations:\n  anti-esp-names-on: true\n");
            for (String c : new String[] {"objectives add hp health HP", "objectives setdisplay belowName hp",
                    "objectives add num dummy", "objectives setdisplay list num", "teams add 1admin", "teams add 2vip",
                    "teams join 1admin Zoe", "teams join 2vip Abe", "players set Zoe num 14", "players set Nils num 3"}) {
                server.command("scoreboard " + c);
            }
            Seen viewer = new Seen(VIEWER, 1L);
            join(server, viewer, 300.5);
            Bot near = new Bot("Zoe", 2L, new Dummy());
            join(server, near, 303.5);
            Bot far = new Bot("Abe", 3L, new Dummy());
            join(server, far, 325.5);
            Bot last = new Bot("Nils", 4L, new Dummy());
            join(server, last, 326.5);

            await("the order", () -> "[Mason, Nils, Zoe, Abe]".equals(viewer.tab().toString()), viewer);
            assertEquals("{Abe=null, Mason=null, Nils=3, Zoe=14}", viewer.list().toString());
            await("the line", () -> viewer.lines().contains("20 HP"), viewer);
            assertEquals(1, viewer.lines().size(), "the others are more than 10 blocks off: " + viewer);

            // A new rank, a new score, a wound: all reach the one who looks.
            server.command("scoreboard teams join 2vip Zoe");
            await("the new order", () -> "[Mason, Nils, Abe, Zoe]".equals(viewer.tab().toString()), viewer);
            server.command("scoreboard teams join 2vip " + VIEWER);
            await("the viewer's own rank", () -> "[Nils, Abe, Mason, Zoe]".equals(viewer.tab().toString()), viewer);
            server.command("scoreboard players set Zoe num 15");
            await("the new score", () -> Integer.valueOf(15).equals(viewer.list().get("Zoe")), viewer);
            server.command("effect Zoe 7 1 0");
            await("the wound", () -> viewer.lines().stream().anyMatch(l -> l.matches("1\\d HP")), viewer);
            server.command("tp Zoe 320.5 4 300.5");
            await("no line from afar", () -> viewer.lines().isEmpty(), viewer);
            server.command("tp Zoe 303.5 4 300.5");
            await("and back", () -> viewer.lines().size() == 1, viewer);
            last.disconnect();
            await("one leaves", () -> "[Abe, Mason, Zoe]".equals(viewer.tab().toString()), viewer);
            System.out.println("Names: " + viewer);

            viewer.disconnect();
            near.disconnect();
            far.disconnect();
            server.close();
            List<String> log = server.output(0);
            assertFalse(log.stream().anyMatch(l -> l.contains("WARN") && l.contains("Anti-ESP")), () -> String.join("\n", log));
            List<String> errors = LiveServerTest.pluginErrors(log);
            assertTrue(errors.isEmpty(), () -> String.join("\n", errors));
        }
    }

    private static void join(TestServer server, Bot bot, double x) throws Exception {
        bot.connect("127.0.0.1", server.port);
        await(bot.name + " joins", () -> bot.spawned, bot);
        server.command("tp " + bot.name + " " + x + " 4 300.5 0 0");
        Thread.sleep(4000); // for the first 3 s nothing hurts a player
    }

    private static void await(String what, BooleanSupplier done, Object seen) throws InterruptedException {
        for (int i = 0; i < 150 && !done.getAsBoolean(); i++) {
            Thread.sleep(100);
        }
        assertTrue(done.getAsBoolean(), () -> what + ": " + seen);
    }

    /** A 1.8.9 client's tab list, scoreboard and armor stands; it throws where the client does. */
    private static final class Seen extends Bot {
        /** By UUID: the profile's name and the text shown. */
        private final Map<UUID, String[]> entries = new HashMap<>();
        private final Map<String, String> teamOf = new HashMap<>();
        private final List<String> teams = new ArrayList<>();
        private final Map<String, Integer> num = new HashMap<>();
        private final Map<Integer, String> stands = new TreeMap<>();

        Seen(String name, long seed) {
            super(name, seed, new Dummy());
        }

        /** {@code GuiPlayerTabOverlay.PlayerComparator}, and what the line says. */
        synchronized List<String> tab() {
            return entries.values().stream().sorted(Comparator.<String[], String>comparing(
                    e -> teamOf.getOrDefault(e[0], "")).thenComparing(e -> e[0])).map(Seen::real)
                    .collect(Collectors.toList());
        }

        /** The number the list draws at each name. */
        synchronized Map<String, Integer> list() {
            Map<String, Integer> all = new TreeMap<>();
            entries.values().forEach(e -> all.put(real(e), num.get(e[0])));
            return all;
        }

        private static String real(String[] entry) {
            if (!entry[0].equals(VIEWER)) {
                assertTrue(entry[0].matches("#[0-9A-Z]{6}ANTICHEAT"), entry[0]);
            }
            return entry[1] == null ? entry[0] : entry[1].replaceAll(".*\"text\":\"(\\w+)\".*|\"(\\w+)\"", "$1$2");
        }

        synchronized List<String> lines() {
            return stands.values().stream().filter(s -> s.endsWith(" HP")).collect(Collectors.toList());
        }

        @Override
        public synchronized String toString() {
            return tab() + " " + list() + " " + stands.values() + " " + teamOf;
        }

        @Override
        protected void receive(int packet, Buf in) {
            read(packet, Buf.wrap(in.toArray(), 0, in.readable()));
            super.receive(packet, in);
        }

        private synchronized void read(int packet, Buf in) {
            if (packet == 0x0F) {
                int id = in.readVarInt();
                in.skip(1 + 12 + 3 + 6);
                stands.put(id, String.valueOf(in.readMetadata().get(2)));
            } else if (packet == 0x13) {
                for (int n = in.readVarInt(); n > 0; n--) {
                    stands.remove(in.readVarInt());
                }
            } else if (packet == 0x1C) {
                int id = in.readVarInt();
                Object text = stands.containsKey(id) ? in.readMetadata().get(2) : null;
                if (text != null) {
                    stands.put(id, text.toString());
                }
            } else if (packet == 0x38) {
                info(in);
            } else if (packet == 0x3C) {
                String owner = in.readString();
                boolean gone = in.readByte() == 1;
                if (in.readString().equals("num")) {
                    num.put(owner, gone ? null : (Integer) in.readVarInt());
                }
            } else if (packet == 0x3E) {
                team(in);
            }
        }

        private void info(Buf in) {
            int action = in.readVarInt();
            for (int n = in.readVarInt(); n > 0; n--) {
                UUID id = in.readUuid();
                if (action == 0) {
                    String name = in.readString();
                    for (int p = in.readVarInt(); p > 0; p--) {
                        in.readString();
                        in.readString();
                        if (in.readByte() != 0) {
                            in.readString();
                        }
                    }
                    in.readVarInt();
                    in.readVarInt();
                    entries.put(id, new String[] {name, in.readByte() != 0 ? in.readString() : null});
                } else if (action == 1 || action == 2) {
                    in.readVarInt();
                } else if (action == 3) {
                    String text = in.readByte() != 0 ? in.readString() : null;
                    if (entries.containsKey(id)) {
                        entries.get(id)[1] = text;
                    }
                } else {
                    entries.remove(id);
                }
            }
        }

        private void team(Buf in) {
            String team = in.readString();
            int mode = in.readByte();
            assertEquals(mode != 0, teams.contains(team), "mode " + mode + " of team " + team);
            if (mode == 1) {
                teams.remove(team);
                teamOf.values().removeIf(team::equals);
                return;
            }
            if (mode == 0 || mode == 2) {
                in.readString();
                in.readString();
                in.readString();
                in.readByte();
                in.readString();
                in.readByte();
            }
            if (mode == 0) {
                teams.add(team);
            }
            for (int n = mode == 2 ? 0 : in.readVarInt(); n > 0; n--) {
                String member = in.readString();
                if (mode == 4) {
                    assertTrue(teamOf.remove(member, team), member + " was not in " + team);
                } else {
                    teamOf.put(member, team);
                }
            }
        }
    }
}
