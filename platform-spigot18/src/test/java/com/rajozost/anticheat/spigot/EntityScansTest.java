package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import java.util.stream.Stream;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.WorldBorder;
import org.bukkit.entity.Boat;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.util.Vector;
import org.junit.jupiter.api.Test;

/**
 * The drain lanes' entity scans take turns (#144): Spigot 1.8.8's {@code UnsafeList} hands two threads scanning the same
 * chunk section one pooled iterator. The fake world here counts scans that overlap another one, the way the shared
 * iterator would break.
 */
class EntityScansTest {

    private static final int LANES = 4;
    private static final int ROUNDS = 150;

    /** A chunk section's entity list as far as a scan goes: counts scans that run while another one does. */
    private static final class Section {
        final AtomicInteger inside = new AtomicInteger();
        final AtomicInteger overlaps = new AtomicInteger();
        final AtomicInteger scans = new AtomicInteger();
        final List<Entity> entities;

        Section(List<Entity> entities) {
            this.entities = entities;
        }

        List<Entity> scan() {
            if (inside.incrementAndGet() > 1) {
                overlaps.incrementAndGet();
            }
            try {
                // Long enough for another lane to start its own scan meanwhile, on any number of cores.
                LockSupport.parkNanos(20_000L);
                return new ArrayList<>(entities);
            } finally {
                inside.decrementAndGet();
                scans.incrementAndGet();
            }
        }
    }

    @Test
    void predictionAndMotionScansFromParallelLanesTakeTurns() throws Exception {
        Section section = new Section(new ArrayList<>());
        World world = world(section);
        Player player = player(world, section);
        section.entities.add(boat(world, 1.0D, 64.0D, 1.0D));

        AtomicInteger blocked = new AtomicInteger();
        run(lane -> {
            BukkitPredictionWorld prediction = new BukkitPredictionWorld(null, null, new ConcurrentHashMap<>());
            BukkitMotionView motion = new BukkitMotionView(null);
            for (int i = 0; i < ROUNDS; i++) {
                long now = 1_000_000_000L + i * 50_000_000L;
                prediction.use(player, null, null, now);
                motion.use(player, null, now, Long.MIN_VALUE);
                // A boat a block away blocks both: the scans' results are read as before.
                if (!prediction.alone(0.2D, 64.0D, 0.2D, 0.8D, 65.8D, 0.8D)
                        && !motion.alone(0.2D, 64.0D, 0.2D, 0.8D, 65.8D, 0.8D)) {
                    blocked.incrementAndGet();
                }
            }
        });

        assertEquals(2 * LANES * ROUNDS, section.scans.get());
        assertEquals(LANES * ROUNDS, blocked.get());
        assertEquals(0, section.overlaps.get(), "entity scans from two lanes overlapped");
    }

    /** Without {@link EntityScans} the same lanes do overlap: the harness above would see the race. */
    @Test
    void theHarnessSeesUnguardedScansOverlap() throws Exception {
        Section section = new Section(Collections.emptyList());
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (section.overlaps.get() == 0 && System.nanoTime() < deadline) {
            run(lane -> {
                for (int i = 0; i < ROUNDS; i++) {
                    section.scan();
                }
            });
        }
        assertTrue(section.overlaps.get() > 0);
    }

    /**
     * Files that scan entities only on the main thread outside the drains: {@link PlayerObstacles} (in
     * {@code WallService.prepare}, before the lanes start).
     */
    private static final java.util.Set<String> MAIN_THREAD_ONLY = Collections.singleton("PlayerObstacles.java");

    /** Every other Bukkit entity scan in the plugin goes through {@link EntityScans}. */
    @Test
    void noOtherEntityScanInThePlugin() throws IOException {
        Path sources = root().resolve("platform-spigot18/src/main/java/com/rajozost/anticheat/spigot");
        TreeSet<String> found = new TreeSet<>();
        try (Stream<Path> files = Files.walk(sources)) {
            for (Path f : (Iterable<Path>) files.filter(p -> p.toString().endsWith(".java"))::iterator) {
                String name = f.getFileName().toString();
                if (name.equals("EntityScans.java") || MAIN_THREAD_ONLY.contains(name)) {
                    continue;
                }
                String text = new String(Files.readAllBytes(f), StandardCharsets.UTF_8);
                if (text.contains("getNearbyEntities(") || text.contains("getEntitiesByClass")
                        || text.contains(".getEntities()")) {
                    found.add(sources.relativize(f).toString());
                }
            }
        }
        assertTrue(found.isEmpty(), "entity scans outside EntityScans: use it, or add the file to MAIN_THREAD_ONLY if "
                + "it scans only on the main thread outside the drains: " + found);
    }

    private interface Lane {
        void run(int lane) throws Exception;
    }

    /** {@link #LANES} threads start together and each runs {@code body}, like {@code ParallelDrain}'s lanes. */
    private static void run(Lane body) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread[] threads = new Thread[LANES];
        for (int i = 0; i < LANES; i++) {
            final int lane = i;
            threads[i] = new Thread(() -> {
                try {
                    start.await();
                    body.run(lane);
                } catch (Throwable t) {
                    failure.compareAndSet(null, t);
                }
            }, "lane-" + i);
            threads[i].start();
        }
        start.countDown();
        for (Thread t : threads) {
            t.join(30_000L);
            assertFalse(t.isAlive(), "a lane hung");
        }
        if (failure.get() != null) {
            throw new AssertionError(failure.get());
        }
    }

    private static World world(Section section) {
        WorldBorder border = (WorldBorder) Proxy.newProxyInstance(WorldBorder.class.getClassLoader(),
                new Class<?>[] {WorldBorder.class}, (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getSize":
                            return 60_000_000.0D;
                        case "getCenter":
                            return new Location(null, 0.0D, 0.0D, 0.0D);
                        default:
                            throw new UnsupportedOperationException(method.getName());
                    }
                });
        return (World) Proxy.newProxyInstance(World.class.getClassLoader(), new Class<?>[] {World.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getWorldBorder":
                            return border;
                        case "getNearbyEntities":
                            return section.scan();
                        case "hashCode":
                            return System.identityHashCode(proxy);
                        case "equals":
                            return proxy == args[0];
                        default:
                            throw new UnsupportedOperationException(method.getName());
                    }
                });
    }

    private static Player player(World world, Section section) {
        UUID id = new UUID(1L, 2L);
        return (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[] {Player.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getUniqueId":
                            return id;
                        case "getWorld":
                            return world;
                        case "getLocation":
                            Location into = (Location) args[0];
                            into.setWorld(world);
                            into.setX(0.5D);
                            into.setY(64.0D);
                            into.setZ(0.5D);
                            return into;
                        case "getNearbyEntities":
                            return section.scan();
                        case "hashCode":
                            return System.identityHashCode(proxy);
                        case "equals":
                            return proxy == args[0];
                        default:
                            throw new UnsupportedOperationException(method.getName());
                    }
                });
    }

    private static Entity boat(World world, double x, double y, double z) {
        return (Entity) Proxy.newProxyInstance(Boat.class.getClassLoader(), new Class<?>[] {Boat.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getLocation":
                            Location into = (Location) args[0];
                            into.setWorld(world);
                            into.setX(x);
                            into.setY(y);
                            into.setZ(z);
                            return into;
                        case "getVelocity":
                            return new Vector(0.0D, 0.0D, 0.0D);
                        case "getEntityId":
                            return 7;
                        case "hashCode":
                            return System.identityHashCode(proxy);
                        case "equals":
                            return proxy == args[0];
                        default:
                            throw new UnsupportedOperationException(method.getName());
                    }
                });
    }

    /** Gradle runs this from the module; IDEs may run it from the repository root. */
    private static Path root() {
        Path here = Paths.get("").toAbsolutePath();
        while (here != null && !Files.isRegularFile(here.resolve("STATUS.md"))) {
            here = here.getParent();
        }
        assertTrue(here != null, "Repository STATUS.md not found");
        return here;
    }
}
