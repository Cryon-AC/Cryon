package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.movement.BlockTable;
import com.rajozost.anticheat.replay.TraceReader;
import com.rajozost.anticheat.replay.TraceWriter;
import com.rajozost.anticheat.spigot.engine.PacketBlocks;
import com.rajozost.anticheat.spigot.engine.TraceCells;
import com.rajozost.anticheat.replay.NoOpConnectionEvents;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

/**
 * The blocks of a modern server through a trace file: the states a reader has rebuilt say the same of every cell around
 * the player as the server's own table, below y = 0 and above y = 255 too, from the reset on that starts a segment.
 */
class TraceStatesTest {

    private static final int STATES = 60;

    @Test
    void aReaderRebuildsTheStatesOfEveryCell() throws Exception {
        for (int seed = 0; seed < 20; seed++) {
            Random r = new Random(seed);
            BlockTable table = table(r);
            Cells cells = new Cells(table, r.nextLong());
            TraceBlocks blocks = new TraceBlocks(cells);
            Rebuilt rebuilt = new Rebuilt();
            double x = r.nextInt(64) - 32;
            double y = new int[] {-60, 0, 70, 255, 316}[seed % 5];
            double z = r.nextInt(64) - 32;
            for (int tick = 0; tick < 300; tick++) {
                boolean reset = r.nextInt(50) == 0;
                if (reset) {
                    blocks.reset();
                }
                x += r.nextDouble() - 0.5D;
                y += (r.nextDouble() - 0.5D) * 0.5D;
                z += r.nextDouble() - 0.5D;
                for (int i = r.nextInt(5); i > 0; i--) {
                    cells.changed.put(Arrays.asList((int) x + r.nextInt(7) - 3, (int) y + r.nextInt(5) - 2,
                            (int) z + r.nextInt(7) - 3), r.nextInt(STATES + 2) - 1);
                }
                blocks.prepare(cells.world, x, y, z);
                TraceBlocks.News news = blocks.news();
                if (reset) {
                    rebuilt = new Rebuilt(); // a segment knows nothing of those before it
                }
                if (news != null) {
                    ByteArrayOutputStream file = new ByteArrayOutputStream();
                    try (TraceWriter writer = new TraceWriter(file, "states", UUID.randomUUID(), "")) {
                        news.write(tick, writer);
                    }
                    new TraceReader(new ByteArrayInputStream(file.toByteArray())).replay(rebuilt);
                }
                same(cells, rebuilt, (int) Math.floor(x), (int) Math.floor(y), (int) Math.floor(z));
            }
            assertTrue(rebuilt.named > 10, "seed " + seed + ": " + rebuilt.named + " states named");
        }
    }

    private static void same(Cells cells, Rebuilt rebuilt, int x, int y, int z) {
        BlockTable read = rebuilt.states.build();
        for (int bx = x - 4; bx <= x + 4; bx++) {
            for (int by = y - 3; by <= y + 4; by++) {
                for (int bz = z - 4; bz <= z + 4; bz++) {
                    int is = cells.state(0, bx, by, bz);
                    int told = rebuilt.cells.getOrDefault(Arrays.asList(bx, by, bz), 0);
                    String at = bx + ", " + by + ", " + bz;
                    assertEquals(is, told, at);
                    if (BlockTable.holds(is)) {
                        assertArrayEquals(cells.table.boxes(is), read.boxes(is), at);
                        assertArrayEquals(cells.table.outline(is), read.outline(is), at);
                        assertEquals(cells.table.friction(is), read.friction(is), at);
                        assertEquals(cells.table.speed(is), read.speed(is), at);
                        assertEquals(cells.table.jump(is), read.jump(is), at);
                        assertEquals(cells.table.fluid(is), read.fluid(is), at);
                        assertEquals(cells.table.traits(is), read.traits(is), at);
                        assertEquals(cells.table.fullCube(is), read.fullCube(is), at);
                    }
                }
            }
        }
    }

    private static BlockTable table(Random r) {
        BlockTable.Builder all = new BlockTable.Builder();
        for (int i = 0; all.build().size() < STATES; i++) {
            double[] boxes = new double[6 * r.nextInt(5)];
            for (int edge = 0; edge < boxes.length; edge++) {
                boxes[edge] = r.nextInt(17) / 16.0D;
            }
            boolean cube = r.nextInt(4) == 0;
            all.add(cube ? new double[] {0, 0, 0, 1, 1, 1} : boxes, cube || r.nextBoolean() ? new double[] {0, 0, 0, 1, 1, 1}
                    : boxes, r.nextInt(3) == 0 ? 0.98F : 0.6F, r.nextInt(3) == 0 ? 0.4F : 1.0F, 1.0F, r.nextInt(48), r.nextInt()
                    & ~BlockTable.UNSURE);
        }
        return all.build();
    }

    private static final class Rebuilt extends NoOpConnectionEvents {
        final BlockTable.Builder states = new BlockTable.Builder();
        final Map<Object, Integer> cells = new HashMap<>();
        int named;

        @Override
        public void traceScan(long nanos, boolean reset, int x0, int y0, int z0, int x1, int y1, int z1) {
            if (reset) {
                cells.clear();
            }
        }

        @Override
        public void traceBlockState(long nanos, int state, double[] boxes, double[] outline, float friction, float speed,
                                    float jump, int fluid, int traits) {
            named++;
            states.put(state, boxes, outline, friction, speed, jump, fluid, traits);
        }

        @Override
        public void traceBlock(long nanos, int x, int y, int z, int state) {
            cells.put(Arrays.asList(x, y, z), state);
        }
    }

    /** Ground of every state, with holes, and blocks whose shape is not known. */
    private static final class Cells implements TraceCells {
        final BlockTable table;
        final long salt;
        final Map<Object, Integer> changed = new HashMap<>();
        final World world;

        Cells(BlockTable table, long salt) {
            this.table = table;
            this.salt = salt;
            UUID id = UUID.randomUUID();
            world = (World) Proxy.newProxyInstance(World.class.getClassLoader(), new Class<?>[] {World.class},
                    (p, m, a) -> id);
        }

        @Override
        public int lowest() {
            return -2047;
        }

        @Override
        public int highest() {
            return 2047;
        }

        @Override
        public BlockTable table() {
            return table;
        }

        @Override
        public void enter(Player player, PacketBlocks shown) {
        }

        @Override
        public void leave() {
        }

        @Override
        public boolean column(int i, World in, int chunkX, int chunkZ) {
            return true;
        }

        @Override
        public int state(int i, int x, int y, int z) {
            int is = changed.getOrDefault(Arrays.asList(x, y, z),
                    new Random(salt ^ x * 73_856_093L ^ y * 19_349_663L ^ z * 83_492_791L).nextInt(2 * STATES) - 1);
            return is < 0 ? ConnectionEvents.STATE_UNKNOWN : is < STATES ? BlockTable.FIRST + is : 0;
        }
    }
}
