package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.rajozost.anticheat.spigot.engine.legacy.IdCells;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Chunk;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.junit.jupiter.api.Test;

/**
 * {@link TraceBlocks} writes exactly what the plain scan (every cell through {@code World.getBlockAt} and a boxed map,
 * {@link Reference}) wrote: same cells, same order, every tick, while the player walks, teleports, changes world, the
 * blocks around it change, chunks load and unload, and segments reset.
 */
class TraceBlocksTest {

    private static long boxCells;

    @Test
    void writesWhatThePlainScanWrote() {
        long cells = 0;
        for (int seed = 0; seed < 40; seed++) {
            cells += run(seed, 400);
        }
        // The scenarios must actually write something (and changes, not only the first surroundings).
        assertEquals(true, cells > 100_000, "cells written: " + cells);
        assertEquals(true, boxCells > 10_000, "cells in named boxes: " + boxCells);
    }

    private static long run(long seed, int ticks) {
        Random rnd = new Random(seed);
        FakeWorld[] worlds = {new FakeWorld(rnd.nextLong()), new FakeWorld(rnd.nextLong())};
        TraceBlocks fast = new TraceBlocks(new IdCells());
        Reference plain = new Reference();
        int w = 0;
        double x = rnd.nextInt(64) - 32 + rnd.nextDouble();
        double y = 4.0D + rnd.nextInt(3);
        double z = rnd.nextInt(64) - 32 + rnd.nextDouble();
        long written = 0;
        // The replay's view from the records alone: blocks written, cells inside a named box; a reset voids both.
        Map<Long, Integer> known = new HashMap<>();
        Set<Long> scanned = new HashSet<>();
        for (int t = 0; t < ticks; t++) {
            int roll = rnd.nextInt(100);
            if (roll < 2) {
                w ^= 1;
            } else if (roll < 4) {
                x += rnd.nextInt(200) - 100;
                z += rnd.nextInt(200) - 100;
            } else if (roll < 6) {
                fast.reset();
                plain.reset();
            } else {
                x += (rnd.nextDouble() - 0.5D) * (rnd.nextInt(4) == 0 ? 3.0D : 0.6D);
                z += (rnd.nextDouble() - 0.5D) * (rnd.nextInt(4) == 0 ? 3.0D : 0.6D);
                y = Math.max(-3.0D, Math.min(258.0D, y + (rnd.nextDouble() - 0.5D) * 0.8D));
            }
            FakeWorld world = worlds[w];
            // Changes near the player, chunks loading and unloading.
            for (int i = rnd.nextInt(6); i > 0; i--) {
                world.set((int) Math.floor(x) + rnd.nextInt(19) - 9, (int) Math.floor(y) + rnd.nextInt(12) - 5,
                        (int) Math.floor(z) + rnd.nextInt(19) - 9, rnd.nextInt(5) == 0 ? 0 : rnd.nextInt(200) << 4
                                | rnd.nextInt(16));
            }
            if (rnd.nextInt(10) == 0) {
                world.toggle(((int) Math.floor(x) >> 4) + rnd.nextInt(3) - 1,
                        ((int) Math.floor(z) >> 4) + rnd.nextInt(3) - 1);
            }
            int n = fast.scan(world.proxy, x, y, z);
            int m = plain.scan(world.proxy, x, y, z);
            assertEquals(m, n, "seed " + seed + " tick " + t + ": count");
            assertArrayEquals(Arrays.copyOf(plain.out, m * 4), Arrays.copyOf(fast.result(), n * 4),
                    "seed " + seed + " tick " + t + ": cells");
            written += n;
            boolean box = fast.takeNewBox();
            if (box && fast.boxReset()) {
                known.clear();
                scanned.clear();
            }
            int[] out = fast.result();
            for (int i = 0; i < n; i++) {
                known.put(FakeWorld.cellKey(out[i * 4], out[i * 4 + 1], out[i * 4 + 2]), out[i * 4 + 3]);
            }
            if (box && fast.boxY1() >= fast.boxY0()) {
                // Every cell of a box named this tick was read this tick: the replay must hold its exact state,
                // air included, whatever was written or forgotten before.
                for (int cx = fast.boxX0(); cx <= fast.boxX1(); cx++) {
                    for (int cz = fast.boxZ0(); cz <= fast.boxZ1(); cz++) {
                        for (int cy = fast.boxY0(); cy <= fast.boxY1(); cy++) {
                            long k = FakeWorld.cellKey(cx, cy, cz);
                            scanned.add(k);
                            assertEquals(world.state(cx, cy, cz), (int) known.getOrDefault(k, 0),
                                    "seed " + seed + " tick " + t + ": replayed state at " + cx + "," + cy + "," + cz);
                        }
                    }
                }
            }
        }
        boxCells += scanned.size();
        return written;
    }

    /** Blocks by position (a flat-ish default terrain plus changes), chunks loaded unless toggled off. */
    private static final class FakeWorld {
        final UUID id = UUID.randomUUID();
        final long salt;
        final Map<Long, Integer> changed = new HashMap<>();
        final Set<Long> unloaded = new HashSet<>();
        final World proxy;

        FakeWorld(long salt) {
            this.salt = salt;
            proxy = (World) Proxy.newProxyInstance(World.class.getClassLoader(), new Class<?>[] {World.class},
                    (p, m, a) -> {
                        switch (m.getName()) {
                            case "getUID":
                                return id;
                            case "isChunkLoaded":
                                return !unloaded.contains(chunkKey((Integer) a[0], (Integer) a[1]));
                            case "getChunkAt":
                                return chunk((Integer) a[0], (Integer) a[1]);
                            case "getBlockAt":
                                return block((Integer) a[0], (Integer) a[1], (Integer) a[2]);
                            case "hashCode":
                                return System.identityHashCode(p);
                            case "equals":
                                return p == a[0];
                            default:
                                throw new UnsupportedOperationException(m.getName());
                        }
                    });
        }

        int state(int x, int y, int z) {
            Integer c = changed.get(cellKey(x, y, z));
            if (c != null) {
                return c;
            }
            if (y < 1) {
                return 7 << 4;
            }
            long h = (x * 0x9E3779B97F4A7C15L) ^ (z * 0xC2B2AE3D27D4EB4FL) ^ salt;
            h ^= h >>> 29;
            int ground = 3 + (int) ((h & 0x7FFFFFFFL) % 3);
            if (y < ground) {
                return (int) ((h >>> 8) & 1) == 0 ? 3 << 4 : 1 << 4 | (int) ((h >>> 12) & 7);
            }
            return (h >>> 20) % 23 == 0 && y < ground + 2 ? 35 << 4 | (int) ((h >>> 40) & 15) : 0;
        }

        void set(int x, int y, int z, int state) {
            if (y >= 0 && y <= 255) {
                changed.put(cellKey(x, y, z), state);
            }
        }

        void toggle(int cx, int cz) {
            long k = chunkKey(cx, cz);
            if (!unloaded.remove(k)) {
                unloaded.add(k);
            }
        }

        Chunk chunk(int cx, int cz) {
            return (Chunk) Proxy.newProxyInstance(Chunk.class.getClassLoader(), new Class<?>[] {Chunk.class},
                    (p, m, a) -> {
                        switch (m.getName()) {
                            case "getBlock":
                                return block(cx << 4 | ((Integer) a[0] & 15), (Integer) a[1],
                                        cz << 4 | ((Integer) a[2] & 15));
                            case "getX":
                                return cx;
                            case "getZ":
                                return cz;
                            default:
                                throw new UnsupportedOperationException(m.getName());
                        }
                    });
        }

        Block block(int x, int y, int z) {
            int s = state(x, y, z);
            return (Block) Proxy.newProxyInstance(Block.class.getClassLoader(), new Class<?>[] {Block.class},
                    (p, m, a) -> {
                        switch (m.getName()) {
                            case "getTypeId":
                                return s >> 4;
                            case "getData":
                                return (byte) (s & 15);
                            default:
                                throw new UnsupportedOperationException(m.getName());
                        }
                    });
        }

        static long chunkKey(int cx, int cz) {
            return (long) cx << 32 | (cz & 0xFFFFFFFFL);
        }

        static long cellKey(int x, int y, int z) {
            return ((long) x & 0x3FFFFFFL) << 38 | ((long) y & 0xFFFL) << 26 | ((long) z & 0x3FFFFFFL);
        }
    }

    /** The scan as it was before the chunk lookups, the window and the primitive map. */
    private static final class Reference {
        private static final int FIRST_RADIUS = 8;
        private static final int FIRST_DOWN = 4;
        private static final int FIRST_UP = 5;
        private static final int RADIUS = 4;
        private static final int DOWN = 3;
        private static final int UP = 4;
        private static final int MAX_CELLS = 1_000_000;

        private final Map<Long, Integer> written = new HashMap<>();
        private UUID world;
        int[] out = new int[256];
        private int count;

        @SuppressWarnings("deprecation")
        int scan(World w, double x, double y, double z) {
            count = 0;
            boolean first = !w.getUID().equals(world) || written.size() > MAX_CELLS;
            if (first) {
                written.clear();
                world = w.getUID();
            }
            int r = first ? FIRST_RADIUS : RADIUS;
            int bx = floor(x);
            int by = floor(y);
            int bz = floor(z);
            int y0 = Math.max(0, by - (first ? FIRST_DOWN : DOWN));
            int y1 = Math.min(255, by + (first ? FIRST_UP : UP));
            for (int cx = bx - r; cx <= bx + r; cx++) {
                for (int cz = bz - r; cz <= bz + r; cz++) {
                    if (!w.isChunkLoaded(cx >> 4, cz >> 4)) {
                        continue;
                    }
                    for (int cy = y0; cy <= y1; cy++) {
                        Block b = w.getBlockAt(cx, cy, cz);
                        int state = b.getTypeId() << 4 | (b.getData() & 0xF);
                        Integer old = written.put(key(cx, cy, cz), state);
                        if (old == null ? state != 0 : old != state) {
                            add(cx, cy, cz, state);
                        }
                    }
                }
            }
            return count;
        }

        void reset() {
            written.clear();
            world = null;
        }

        private void add(int x, int y, int z, int state) {
            if (count * 4 + 4 > out.length) {
                out = Arrays.copyOf(out, out.length * 2);
            }
            int i = count * 4;
            out[i] = x;
            out[i + 1] = y;
            out[i + 2] = z;
            out[i + 3] = state;
            count++;
        }

        private static long key(int x, int y, int z) {
            return ((long) x & 0x3FFFFFFL) << 38 | ((long) y & 0xFFFL) << 26 | ((long) z & 0x3FFFFFFL);
        }

        private static int floor(double v) {
            int i = (int) v;
            return v < i ? i - 1 : i;
        }
    }
}
