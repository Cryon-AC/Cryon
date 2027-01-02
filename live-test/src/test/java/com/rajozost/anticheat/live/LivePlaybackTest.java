package com.rajozost.anticheat.live;

import com.rajozost.anticheat.live.net.Buf;
import com.rajozost.anticheat.live.script.Dummy;
import com.rajozost.anticheat.live.script.Fighter;
import com.rajozost.anticheat.replay.clip.ClipReader;
import org.junit.jupiter.api.Test;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code /cryon play} on a real server: a reach cheat is flagged, the fight is saved, and a staff member far away sees it
 * again while a bystander at the place is told of nobody new. Then through the cheat's eyes, back home, and once more with
 * a lost connection in the middle. {@code -Dlive.scenario=playback}.
 */
class LivePlaybackTest {

    /** What {@code /cryon play} shows around the flag. */
    private static final int BEFORE_SECONDS = 10;
    private static final int AFTER_SECONDS = 5;

    /** A client that notes what it is told of others, and like vanilla's sends no movement through another's eyes. */
    private static final class Viewer extends Bot {
        final Set<Integer> spawnedIds = ConcurrentHashMap.newKeySet();
        final Set<String> bars = ConcurrentHashMap.newKeySet();
        volatile int camera = -1;
        volatile int swings;
        volatile int hurts;
        volatile int moves;
        private volatile boolean sneak;

        Viewer(String name, long seed) {
            super(name, seed, new Dummy() {
                @Override
                public void tick(Bot b) {
                    super.tick(b);
                    b.sneakKey = ((Viewer) b).sneak;
                }
            });
            go = true;
        }

        /** Presses the sneak key for half a second. */
        void sneakOnce() throws InterruptedException {
            sneak = true;
            Thread.sleep(500);
            sneak = false;
        }

        @Override
        protected void handle(int id, Buf in) {
            Buf copy = Buf.wrap(in.array(), in.readerIndex(), in.readable());
            switch (id) {
                case 0x02: {
                    String text = copy.readString();
                    if (copy.readByte() == 2) {
                        bars.add(text);
                    }
                    break;
                }
                case 0x0B: {
                    copy.readVarInt();
                    swings += copy.readUnsignedByte() == 0 ? 1 : 0;
                    break;
                }
                case 0x0C: {
                    int spawned = copy.readVarInt();
                    copy.skip(16 + 3 * 4 + 2 + 2); // UUID, place, look, item
                    Object flags = copy.readMetadata().get(0);
                    // TriggerBotC's invisible players are no figures.
                    if (!(flags instanceof Byte) || ((Byte) flags & 0x20) == 0) {
                        spawnedIds.add(spawned);
                    }
                    break;
                }
                case 0x18:
                    moves += spawnedIds.contains(copy.readVarInt()) ? 1 : 0;
                    break;
                case 0x1A:
                    copy.readInt();
                    hurts += copy.readByte() == 2 ? 1 : 0;
                    break;
                case 0x43:
                    camera = copy.readVarInt();
                    break;
                default:
                    break;
            }
            super.handle(id, in);
        }

        boolean away() {
            return camera != -1 && camera != entityId;
        }

        @Override
        protected void sendFlying(double x, double y, double z, float yaw, float pitch, boolean ground) {
            if (!away()) {
                super.sendFlying(x, y, z, yaw, pitch, ground);
            }
        }
    }

    @Test
    void playback() throws Exception {
        if (!"playback".equals(System.getProperty("live.scenario"))) {
            return;
        }
        Path dir = Paths.get(System.getProperty("live.dir"));
        Path cache = Paths.get(System.getProperty("live.cache", dir.resolve("cache").toString()));
        Path java = Paths.get(System.getProperty("live.java",
                Paths.get(System.getProperty("java.home"), "bin", "java").toString()));
        Bot cheat = new Bot("Cheat", 1L, new Fighter("Victim"));
        cheat.entityReach = 3.8D;
        Bot victim = new Bot("Victim", 2L, new Dummy());
        Viewer staff = new Viewer("Staff", 3L);
        Viewer bystander = new Viewer("Bystander", 4L);
        try (TestServer server = new TestServer(dir.resolve("server-playback"), cache, java,
                Paths.get(System.getProperty("live.plugin")))) {
            server.helper(Paths.get(System.getProperty("live.helper")));
            server.start(null);
            for (Bot bot : new Bot[]{cheat, victim, staff, bystander}) {
                bot.connect("127.0.0.1", server.port);
                await(bot.name + " joins", () -> bot.spawned);
            }
            server.command("op Staff");
            server.command("cryon test on");
            server.command("effect Victim resistance 1000 3");
            server.command("effect Victim regeneration 1000 3");
            server.command("tp Victim 0.5 4 5.5 180 0");
            server.command("tp Cheat 0.5 4 0.5 0 0");
            server.command("tp Bystander 8.5 4 0.5 90 0");
            server.command("tp Staff 300.5 4 300.5 45 0");
            Thread.sleep(1500);
            cheat.go = true;
            Path saved = server.dataFolder().resolve("replays").resolve("test");
            // One saved for another check first may have the reach flag in its name and outside the seconds that play.
            Map<String, Boolean> replays = new TreeMap<>();
            await("a replay of its reach is saved", () -> showing(saved, "ReachA", replays) != null);
            cheat.go = false;
            String number = showing(saved, "ReachA", replays).split("_")[0];
            Thread.sleep(1000);

            // Far away it knows nobody; the figures come to it alone.
            Set<Integer> before = new TreeSet<>(bystander.spawnedIds);
            staff.spawnedIds.clear();
            staff.swings = 0;
            staff.hurts = 0;
            staff.chatMessage("/cryon play " + Integer.parseInt(number));
            await("the staff is a spectator", () -> staff.gameMode == 3);
            await("a whole replay", () -> staff.chat.stream().anyMatch(l -> l.contains("The replay is over")));
            Set<Integer> figures = new TreeSet<>(staff.spawnedIds);
            figures.remove(cheat.entityId);
            figures.remove(victim.entityId);
            figures.remove(bystander.entityId);
            assertEquals(2, figures.size(), "figures: " + staff.spawnedIds);
            System.out.println("figures " + figures + ", swings " + staff.swings + ", hurts " + staff.hurts + ", moves "
                    + staff.moves + ", bars " + staff.bars.size());
            staff.bars.stream().limit(5).forEach(System.out::println);
            assertTrue(staff.swings > 10, "swings: " + staff.swings);
            assertTrue(staff.hurts > 0, "hurts: " + staff.hurts);
            assertTrue(staff.moves > 50, "moves: " + staff.moves);
            assertTrue(staff.chat.stream().anyMatch(l -> l.contains(" flagged ") && l.contains("Reach (A)")),
                    "the flag is told");
            assertTrue(staff.bars.stream().anyMatch(l -> l.contains("Hit from 3.")), "the reach is told");
            assertEquals(before, new TreeSet<>(bystander.spawnedIds), "nobody else is told of the figures");

            // Through the cheat's eyes, longer than a client may be silent for, and out again.
            staff.chatMessage("/cryon play again");
            staff.chatMessage("/cryon play eyes");
            await("another's eyes", staff::away);
            assertTrue(figures.contains(staff.camera), "camera " + staff.camera);
            Thread.sleep(8000);
            staff.sneakOnce();
            await("its own eyes", () -> !staff.away());
            // A click on a figure looks through it too; leaving then gives its own eyes back first.
            RemotePlayer clicked = staff.players().stream().filter(r -> "Opponent".equals(r.name)).findFirst().get();
            staff.hit(clicked);
            await("the clicked player's eyes", () -> staff.camera == clicked.entityId);
            staff.chatMessage("/cryon play stop");
            await("back home", () -> staff.gameMode == 0 && Math.hypot(staff.p.x - 300.5D, staff.p.z - 300.5D) < 1.0D);
            assertTrue(!staff.away(), "its own eyes at home");
            Thread.sleep(500);
            assertTrue(staff.players().stream().noneMatch(r -> figures.contains(r.entityId)), "the figures are gone");

            // A lost connection in the middle: put back at the next join.
            staff.chatMessage("/cryon play " + number);
            await("a spectator again", () -> staff.gameMode == 3);
            Thread.sleep(3000);
            staff.disconnect();
            Thread.sleep(1500);
            Viewer again = new Viewer("Staff", 5L);
            again.connect("127.0.0.1", server.port);
            await("back home after the lost connection", () -> again.spawned && again.gameMode == 0
                    && Math.hypot(again.p.x - 300.5D, again.p.z - 300.5D) < 1.0D);
            Thread.sleep(2000);
            for (Bot bot : new Bot[]{cheat, victim, again, bystander}) {
                bot.disconnect();
            }
            server.close();
            Violations log = Violations.read(server.dataFolder().resolve("violations.log"));
            assertEquals(Collections.emptyMap(), log.byCheck("Staff"), "no check minds the watching");
            assertEquals(Collections.emptyMap(), log.byCheck("Bystander"));
            List<String> errors = LiveServerTest.pluginErrors(server.output(0));
            assertTrue(errors.isEmpty(), () -> String.join("\n", errors));
        }
    }

    /** The first replay in {@code folder} that shows a flag of {@code check} as it plays; {@code read}: those looked at. */
    private static String showing(Path folder, String check, Map<String, Boolean> read) {
        if (!Files.isDirectory(folder)) {
            return null;
        }
        try (Stream<Path> all = Files.list(folder)) {
            all.filter(f -> f.toString().endsWith(".actrace")).forEach(f ->
                    read.computeIfAbsent(f.getFileName().toString(), name -> shows(f, check)));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return read.entrySet().stream().filter(Map.Entry::getValue).map(Map.Entry::getKey).findFirst().orElse(null);
    }

    private static boolean shows(Path replay, String check) {
        try (InputStream in = new BufferedInputStream(Files.newInputStream(replay))) {
            return ClipReader.read(in, BEFORE_SECONDS, AFTER_SECONDS).flags.stream().anyMatch(f -> f.check.equals(check));
        } catch (IOException e) {
            throw new UncheckedIOException(replay.toString(), e);
        }
    }

    private static void await(String what, BooleanSupplier done) throws InterruptedException {
        for (int i = 0; i < 600 && !done.getAsBoolean(); i++) {
            Thread.sleep(100);
        }
        assertTrue(done.getAsBoolean(), what);
    }
}
